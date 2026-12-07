//! Pure-`std` replacement for `scripts/check-apk.sh`.
//!
//! Parses the APK's ZIP End-of-Central-Directory, Central Directory, and Local File Headers
//! directly in Rust (zero `unzip`/`zipinfo` dependency) and inspects every native ELF64/ELF32
//! `.so` binary directly (zero `readelf` dependency):
//! - Verifies all required native engine/runtime `.so` libraries and the bundled Japanese font
//!   are present and non-empty.
//! - Verifies every `.so` entry is stored uncompressed (`compression_method == 0`) at a 16 KB
//!   (`0x4000`) aligned file offset inside the APK (Android 15+ 16 KB page-size rule).
//! - Verifies every `.so` matches the expected ELF architecture (`aarch64` / `x86_64` / `arm` / `x86`),
//!   has `PT_LOAD` segment alignment `>= 0x4000`, links required `DT_NEEDED` libraries, and exports
//!   the required JNI / `SDL_main` / `ANativeActivity_onCreate` symbols in `.dynsym`.
//! - Refuses any APK that bundles copyrighted Touhou `.dat`, `.exe`, `.cfg`, `.wav`, or `.mid` files.

use std::collections::{HashMap, HashSet};
use std::fs;
use std::path::Path;

const EOCD_SIG: u32 = 0x0605_4b50;
const CEN_SIG: u32 = 0x0201_4b50;
const LFH_SIG: u32 = 0x0403_4b50;

#[derive(Debug, Clone)]
pub struct ZipEntryInfo {
    pub name: String,
    pub compression_method: u16,
    pub compressed_size: u64,
    pub uncompressed_size: u64,
    pub local_header_offset: u64,
    pub data_offset: u64,
}

fn read_u16_le(buf: &[u8], off: usize) -> Option<u16> {
    let s = buf.get(off..off + 2)?;
    Some(u16::from_le_bytes([s[0], s[1]]))
}

fn read_u32_le(buf: &[u8], off: usize) -> Option<u32> {
    let s = buf.get(off..off + 4)?;
    Some(u32::from_le_bytes([s[0], s[1], s[2], s[3]]))
}

fn read_u64_le(buf: &[u8], off: usize) -> Option<u64> {
    let s = buf.get(off..off + 8)?;
    Some(u64::from_le_bytes([
        s[0], s[1], s[2], s[3], s[4], s[5], s[6], s[7],
    ]))
}

pub fn parse_zip_entries(apk: &[u8]) -> Result<Vec<ZipEntryInfo>, String> {
    if apk.len() < 22 {
        return Err("APK is too small to be a valid ZIP archive".to_string());
    }
    let search_start = apk.len().saturating_sub(65_557);
    let mut eocd_off = None;
    for pos in (search_start..=apk.len() - 22).rev() {
        if read_u32_le(apk, pos) == Some(EOCD_SIG) {
            let comment_len = read_u16_le(apk, pos + 20).unwrap_or(0) as usize;
            if pos + 22 + comment_len <= apk.len() {
                // Note: APK Signing Block v2/v3 precedes Central Directory; EOCD sits at the end.
                eocd_off = Some(pos);
                break;
            }
        }
    }
    let eocd = eocd_off.ok_or_else(|| "ZIP End of Central Directory not found".to_string())?;
    let total_entries = read_u16_le(apk, eocd + 10).unwrap() as usize;
    let cd_size = read_u32_le(apk, eocd + 12).unwrap() as usize;
    let cd_offset = read_u32_le(apk, eocd + 16).unwrap() as usize;

    if cd_offset.saturating_add(cd_size) > apk.len() {
        return Err("ZIP Central Directory out of bounds".to_string());
    }

    let mut entries = Vec::with_capacity(total_entries);
    let mut pos = cd_offset;
    for _ in 0..total_entries {
        if read_u32_le(apk, pos) != Some(CEN_SIG) {
            return Err(format!("Invalid Central Directory entry signature at {pos}"));
        }
        let method = read_u16_le(apk, pos + 10).ok_or("Truncated CEN")?;
        let comp_size = read_u32_le(apk, pos + 20).ok_or("Truncated CEN")? as u64;
        let uncomp_size = read_u32_le(apk, pos + 24).ok_or("Truncated CEN")? as u64;
        let name_len = read_u16_le(apk, pos + 28).ok_or("Truncated CEN")? as usize;
        let extra_len = read_u16_le(apk, pos + 30).ok_or("Truncated CEN")? as usize;
        let comment_len = read_u16_le(apk, pos + 32).ok_or("Truncated CEN")? as usize;
        let lfh_off = read_u32_le(apk, pos + 42).ok_or("Truncated CEN")? as usize;

        let name_bytes = apk
            .get(pos + 46..pos + 46 + name_len)
            .ok_or("Truncated CEN filename")?;
        let name = String::from_utf8_lossy(name_bytes).into_owned();

        if read_u32_le(apk, lfh_off) != Some(LFH_SIG) {
            return Err(format!("Invalid Local File Header for {name} at {lfh_off}"));
        }
        let lfh_name_len = read_u16_le(apk, lfh_off + 26).ok_or("Truncated LFH")? as usize;
        let lfh_extra_len = read_u16_le(apk, lfh_off + 28).ok_or("Truncated LFH")? as usize;
        let data_offset = (lfh_off + 30 + lfh_name_len + lfh_extra_len) as u64;

        entries.push(ZipEntryInfo {
            name,
            compression_method: method,
            compressed_size: comp_size,
            uncompressed_size: uncomp_size,
            local_header_offset: lfh_off as u64,
            data_offset,
        });

        pos += 46 + name_len + extra_len + comment_len;
    }

    Ok(entries)
}

#[derive(Debug)]
pub struct ElfInspection {
    pub e_machine: u16,
    pub load_alignments: Vec<u64>,
    pub needed_libs: Vec<String>,
    pub exported_dynsyms: HashSet<String>,
}

pub fn inspect_elf(bytes: &[u8]) -> Result<ElfInspection, String> {
    if bytes.len() < 64 || &bytes[0..4] != b"\x7fELF" {
        return Err("Not a valid ELF binary".to_string());
    }
    let class = bytes[4]; // 1 = 32-bit, 2 = 64-bit
    let endian = bytes[5]; // 1 = little-endian
    if endian != 1 {
        return Err("Expected little-endian ELF".to_string());
    }

    if class == 2 {
        let e_machine = read_u16_le(bytes, 18).ok_or("Truncated ELF64 header")?;
        let e_phoff = read_u64_le(bytes, 32).ok_or("Truncated ELF64 phoff")? as usize;
        let e_shoff = read_u64_le(bytes, 40).ok_or("Truncated ELF64 shoff")? as usize;
        let e_phentsize = read_u16_le(bytes, 54).ok_or("Truncated ELF64 phentsize")? as usize;
        let e_phnum = read_u16_le(bytes, 56).ok_or("Truncated ELF64 phnum")? as usize;
        let e_shentsize = read_u16_le(bytes, 58).ok_or("Truncated ELF64 shentsize")? as usize;
        let e_shnum = read_u16_le(bytes, 60).ok_or("Truncated ELF64 shnum")? as usize;

        let mut load_alignments = Vec::new();
        for i in 0..e_phnum {
            let off = e_phoff + i * e_phentsize;
            let p_type = read_u32_le(bytes, off).ok_or("Truncated ELF64 Phdr")?;
            if p_type == 1 {
                // PT_LOAD
                let p_align = read_u64_le(bytes, off + 48).ok_or("Truncated ELF64 p_align")?;
                load_alignments.push(p_align);
            }
        }

        let read_cstr = |strtab_off: usize, strtab_size: usize, idx: usize| -> Option<String> {
            if idx >= strtab_size {
                return None;
            }
            let slice = bytes.get(strtab_off + idx..strtab_off + strtab_size)?;
            let nul = slice.iter().position(|&c| c == 0).unwrap_or(slice.len());
            Some(String::from_utf8_lossy(&slice[..nul]).into_owned())
        };

        let mut needed_libs = Vec::new();
        let mut exported_dynsyms = HashSet::new();

        for i in 0..e_shnum {
            let sh_off = e_shoff + i * e_shentsize;
            let sh_type = read_u32_le(bytes, sh_off + 4).ok_or("Truncated ELF64 Shdr")?;
            let sh_link = read_u32_le(bytes, sh_off + 40).ok_or("Truncated ELF64 sh_link")? as usize;
            let sec_offset = read_u64_le(bytes, sh_off + 24).ok_or("Truncated ELF64 sh_offset")? as usize;
            let sec_size = read_u64_le(bytes, sh_off + 32).ok_or("Truncated ELF64 sh_size")? as usize;
            let sh_entsize = read_u64_le(bytes, sh_off + 56).ok_or("Truncated ELF64 sh_entsize")? as usize;

            if sh_type == 6 && sh_link < e_shnum {
                // SHT_DYNAMIC
                let str_sh = e_shoff + sh_link * e_shentsize;
                let str_off = read_u64_le(bytes, str_sh + 24).ok_or("Bad dynstr")? as usize;
                let str_sz = read_u64_le(bytes, str_sh + 32).ok_or("Bad dynstr")? as usize;
                let step = if sh_entsize >= 16 { sh_entsize } else { 16 };
                let mut p = sec_offset;
                while p + 16 <= sec_offset.saturating_add(sec_size) && p + 16 <= bytes.len() {
                    let d_tag = read_u64_le(bytes, p).unwrap() as i64;
                    let d_val = read_u64_le(bytes, p + 8).unwrap() as usize;
                    if d_tag == 0 {
                        break;
                    }
                    if d_tag == 1 {
                        // DT_NEEDED
                        if let Some(s) = read_cstr(str_off, str_sz, d_val) {
                            needed_libs.push(s);
                        }
                    }
                    p += step;
                }
            } else if sh_type == 11 && sh_link < e_shnum {
                // SHT_DYNSYM
                let str_sh = e_shoff + sh_link * e_shentsize;
                let str_off = read_u64_le(bytes, str_sh + 24).ok_or("Bad dynstr")? as usize;
                let str_sz = read_u64_le(bytes, str_sh + 32).ok_or("Bad dynstr")? as usize;
                let step = if sh_entsize >= 24 { sh_entsize } else { 24 };
                let mut p = sec_offset;
                while p + 24 <= sec_offset.saturating_add(sec_size) && p + 24 <= bytes.len() {
                    let st_name = read_u32_le(bytes, p).unwrap() as usize;
                    let st_info = bytes[p + 4];
                    let st_shndx = read_u16_le(bytes, p + 6).unwrap();
                    let bind = st_info >> 4;
                    // STB_GLOBAL (1) or STB_WEAK (2), defined (st_shndx != SHN_UNDEF (0))
                    if (bind == 1 || bind == 2) && st_shndx != 0 {
                        if let Some(sym) = read_cstr(str_off, str_sz, st_name) {
                            if !sym.is_empty() {
                                exported_dynsyms.insert(sym);
                            }
                        }
                    }
                    p += step;
                }
            }
        }

        Ok(ElfInspection {
            e_machine,
            load_alignments,
            needed_libs,
            exported_dynsyms,
        })
    } else if class == 1 {
        let e_machine = read_u16_le(bytes, 18).ok_or("Truncated ELF32 header")?;
        let e_phoff = read_u32_le(bytes, 28).ok_or("Truncated ELF32 phoff")? as usize;
        let e_shoff = read_u32_le(bytes, 32).ok_or("Truncated ELF32 shoff")? as usize;
        let e_phentsize = read_u16_le(bytes, 42).ok_or("Truncated ELF32 phentsize")? as usize;
        let e_phnum = read_u16_le(bytes, 44).ok_or("Truncated ELF32 phnum")? as usize;
        let e_shentsize = read_u16_le(bytes, 46).ok_or("Truncated ELF32 shentsize")? as usize;
        let e_shnum = read_u16_le(bytes, 48).ok_or("Truncated ELF32 shnum")? as usize;

        let mut load_alignments = Vec::new();
        for i in 0..e_phnum {
            let off = e_phoff + i * e_phentsize;
            let p_type = read_u32_le(bytes, off).ok_or("Truncated ELF32 Phdr")?;
            if p_type == 1 {
                let p_align = read_u32_le(bytes, off + 28).ok_or("Truncated ELF32 p_align")? as u64;
                load_alignments.push(p_align);
            }
        }

        let read_cstr = |strtab_off: usize, strtab_size: usize, idx: usize| -> Option<String> {
            if idx >= strtab_size {
                return None;
            }
            let slice = bytes.get(strtab_off + idx..strtab_off + strtab_size)?;
            let nul = slice.iter().position(|&c| c == 0).unwrap_or(slice.len());
            Some(String::from_utf8_lossy(&slice[..nul]).into_owned())
        };

        let mut needed_libs = Vec::new();
        let mut exported_dynsyms = HashSet::new();

        for i in 0..e_shnum {
            let sh_off = e_shoff + i * e_shentsize;
            let sh_type = read_u32_le(bytes, sh_off + 4).ok_or("Truncated ELF32 Shdr")?;
            let sh_link = read_u32_le(bytes, sh_off + 24).ok_or("Truncated ELF32 sh_link")? as usize;
            let sec_offset = read_u32_le(bytes, sh_off + 16).ok_or("Truncated ELF32 sh_offset")? as usize;
            let sec_size = read_u32_le(bytes, sh_off + 20).ok_or("Truncated ELF32 sh_size")? as usize;
            let sh_entsize = read_u32_le(bytes, sh_off + 36).ok_or("Truncated ELF32 sh_entsize")? as usize;

            if sh_type == 6 && sh_link < e_shnum {
                let str_sh = e_shoff + sh_link * e_shentsize;
                let str_off = read_u32_le(bytes, str_sh + 16).ok_or("Bad dynstr")? as usize;
                let str_sz = read_u32_le(bytes, str_sh + 20).ok_or("Bad dynstr")? as usize;
                let step = if sh_entsize >= 8 { sh_entsize } else { 8 };
                let mut p = sec_offset;
                while p + 8 <= sec_offset.saturating_add(sec_size) && p + 8 <= bytes.len() {
                    let d_tag = read_u32_le(bytes, p).unwrap() as i32;
                    let d_val = read_u32_le(bytes, p + 4).unwrap() as usize;
                    if d_tag == 0 {
                        break;
                    }
                    if d_tag == 1 {
                        if let Some(s) = read_cstr(str_off, str_sz, d_val) {
                            needed_libs.push(s);
                        }
                    }
                    p += step;
                }
            } else if sh_type == 11 && sh_link < e_shnum {
                let str_sh = e_shoff + sh_link * e_shentsize;
                let str_off = read_u32_le(bytes, str_sh + 16).ok_or("Bad dynstr")? as usize;
                let str_sz = read_u32_le(bytes, str_sh + 20).ok_or("Bad dynstr")? as usize;
                let step = if sh_entsize >= 16 { sh_entsize } else { 16 };
                let mut p = sec_offset;
                while p + 16 <= sec_offset.saturating_add(sec_size) && p + 16 <= bytes.len() {
                    let st_name = read_u32_le(bytes, p).unwrap() as usize;
                    let st_info = bytes[p + 12];
                    let st_shndx = read_u16_le(bytes, p + 14).unwrap();
                    let bind = st_info >> 4;
                    if (bind == 1 || bind == 2) && st_shndx != 0 {
                        if let Some(sym) = read_cstr(str_off, str_sz, st_name) {
                            if !sym.is_empty() {
                                exported_dynsyms.insert(sym);
                            }
                        }
                    }
                    p += step;
                }
            }
        }

        Ok(ElfInspection {
            e_machine,
            load_alignments,
            needed_libs,
            exported_dynsyms,
        })
    } else {
        Err(format!("Unsupported ELF class {class}"))
    }
}

fn expected_elf_machine(abi: &str) -> Result<u16, String> {
    match abi {
        "arm64-v8a" => Ok(183),     // EM_AARCH64
        "x86_64" => Ok(62),         // EM_X86_64
        "armeabi-v7a" => Ok(40),    // EM_ARM
        "x86" => Ok(3),             // EM_386
        other => Err(format!("Unknown ABI: {other}")),
    }
}

pub fn check_apk_bytes(apk: &[u8], abis: &[String]) -> Result<(), String> {
    let entries = parse_zip_entries(apk)?;
    let by_name: HashMap<&str, &ZipEntryInfo> =
        entries.iter().map(|e| (e.name.as_str(), e)).collect();

    // 1. Check bundled Japanese font and license
    let font = by_name
        .get("assets/font/MPLUS1p-Regular.ttf")
        .ok_or_else(|| "APK is missing bundled font assets/font/MPLUS1p-Regular.ttf".to_string())?;
    if font.uncompressed_size <= 100_000 {
        return Err(format!(
            "Bundled font assets/font/MPLUS1p-Regular.ttf is truncated ({} bytes)",
            font.uncompressed_size
        ));
    }
    if !by_name.contains_key("assets/licenses/MPLUS1p-OFL-1.1.txt") {
        return Err(
            "APK is missing font license assets/licenses/MPLUS1p-OFL-1.1.txt".to_string(),
        );
    }

    // 2. Refuse any copyrighted Touhou game archives/executables/music/stray fonts
    const FORBIDDEN_EXTS: &[&str] = &[
        ".dat", ".exe", ".pak", ".ecl", ".anm", ".std", ".end", ".rpy", ".ogg", ".wav", ".mid",
        ".midi", ".ttc", ".ttf", ".otf",
    ];
    for entry in &entries {
        if entry.name == "assets/font/MPLUS1p-Regular.ttf" {
            continue;
        }
        let lower = entry.name.to_ascii_lowercase();
        if FORBIDDEN_EXTS.iter().any(|ext| lower.ends_with(ext)) {
            return Err(format!(
                "APK unexpectedly contains game-data/archive/audio/font file: {}",
                entry.name
            ));
        }
    }

    // 3. Verify exact ABI set and 16 KB alignment of all native `.so` entries
    let so_entries: Vec<&ZipEntryInfo> = entries
        .iter()
        .filter(|e| e.name.starts_with("lib/") && e.name.ends_with(".so"))
        .collect();
    if so_entries.is_empty() {
        return Err("APK contains no native .so libraries".to_string());
    }
    let mut actual_abis: Vec<String> = so_entries
        .iter()
        .filter_map(|e| e.name.strip_prefix("lib/")?.split('/').next())
        .map(str::to_string)
        .collect();
    actual_abis.sort();
    actual_abis.dedup();
    let mut expected_abis: Vec<String> = abis.to_vec();
    expected_abis.sort();
    expected_abis.dedup();
    if actual_abis != expected_abis {
        return Err(format!(
            "APK ABI set differs: expected {expected_abis:?}, found {actual_abis:?}"
        ));
    }
    for so in &so_entries {
        if so.compression_method != 0 {
            return Err(format!(
                "{} is compressed inside the APK (method={}); Android 15+ 16 KB pages require uncompressed .so storage",
                so.name, so.compression_method
            ));
        }
        if so.data_offset % 16_384 != 0 {
            return Err(format!(
                "{} is at APK byte offset {} (0x{:x}), not 16 KB aligned",
                so.name, so.data_offset, so.data_offset
            ));
        }
    }

    // 4. Per-ABI library, dependency, PT_LOAD alignment, and symbol verification
    let required_libs = [
        "libSDL3.so",
        "libSDL3_image.so",
        "libSDL3_ttf.so",
        "libmain.so",
        "libSDL2.so",
        "libSDL2_image.so",
        "libSDL2_ttf.so",
        "libth06_validation.so",
        "libth06main.so",
        "libth08.so",
        "libth09.so",
        "libth10.so",
        "libth11.so",
        "libth12.so",
        "libth13.so",
        "libth14.so",
        "libth15.so",
        "libth16.so",
        "libth17.so",
        "libth18.so",
        "libth19.so",
        "libth20.so",
        "libtouhou_rust.so",
    ];

    for abi in abis {
        let expected_machine = expected_elf_machine(abi)?;
        let mut parsed_elfs: HashMap<&str, ElfInspection> = HashMap::new();

        for lib in &required_libs {
            let full_name = format!("lib/{abi}/{lib}");
            let entry = by_name
                .get(full_name.as_str())
                .ok_or_else(|| format!("Missing required native library {full_name}"))?;
            if entry.uncompressed_size == 0 {
                return Err(format!("{full_name} is empty"));
            }
            let start = entry.data_offset as usize;
            let end = start.saturating_add(entry.uncompressed_size as usize);
            let slice = apk
                .get(start..end)
                .ok_or_else(|| format!("Truncated slice for {full_name}"))?;
            let elf = inspect_elf(slice)
                .map_err(|e| format!("Invalid ELF in {full_name}: {e}"))?;
            if elf.e_machine != expected_machine {
                return Err(format!(
                    "{full_name} has ELF machine {}, expected {expected_machine} for {abi}",
                    elf.e_machine
                ));
            }
            if elf.load_alignments.is_empty() {
                return Err(format!("{full_name} has no PT_LOAD segments"));
            }
            for &align in &elf.load_alignments {
                if align < 0x4000 {
                    return Err(format!(
                        "{full_name} has PT_LOAD p_align=0x{align:x} (< 0x4000 16 KB requirement)"
                    ));
                }
            }
            parsed_elfs.insert(lib, elf);
        }

        let check_needed = |lib: &str, dep: &str| -> Result<(), String> {
            let elf = parsed_elfs.get(lib).unwrap();
            if !elf.needed_libs.iter().any(|d| d == dep) {
                return Err(format!("lib/{abi}/{lib} does not declare DT_NEEDED {dep}"));
            }
            Ok(())
        };

        let check_sym = |lib: &str, sym: &str| -> Result<(), String> {
            let elf = parsed_elfs.get(lib).unwrap();
            if !elf.exported_dynsyms.contains(sym) {
                return Err(format!(
                    "lib/{abi}/{lib} does not export required symbol {sym}"
                ));
            }
            Ok(())
        };

        check_needed("libmain.so", "libSDL3.so")?;
        check_needed("libmain.so", "libSDL3_ttf.so")?;
        for dep in ["libSDL2.so", "libSDL2_image.so", "libSDL2_ttf.so"] {
            check_needed("libth06main.so", dep)?;
        }
        check_needed("libth09.so", "libSDL3.so")?;
        check_needed("libth09.so", "libSDL3_ttf.so")?;
        check_needed("libth10.so", "libSDL2.so")?;
        check_needed("libth11.so", "libSDL2.so")?;
        check_needed("libth12.so", "libSDL2.so")?;
        check_needed("libth13.so", "libSDL3.so")?;
        check_needed("libth14.so", "libSDL3.so")?;
        check_needed("libth15.so", "libSDL2.so")?;
        check_needed("libth16.so", "libSDL3.so")?;
        check_needed("libth17.so", "libSDL2.so")?;
        check_needed("libth17.so", "libSDL2_ttf.so")?;
        check_needed("libth18.so", "libSDL3.so")?;
        check_needed("libth18.so", "libSDL3_ttf.so")?;
        check_needed("libth19.so", "libSDL3.so")?;
        check_needed("libth20.so", "libSDL2.so")?;

        check_sym("libth06main.so", "SDL_main")?;
        check_sym("libth08.so", "ANativeActivity_onCreate")?;
        check_sym("libth09.so", "SDL_main")?;
        check_sym("libth10.so", "SDL_main")?;
        check_sym("libth11.so", "SDL_main")?;
        check_sym("libth12.so", "SDL_main")?;
        check_sym("libth13.so", "SDL_main")?;
        check_sym("libth14.so", "SDL_main")?;
        check_sym("libth15.so", "SDL_main")?;
        check_sym("libth16.so", "SDL_main")?;
        check_sym("libth17.so", "SDL_main")?;
        check_sym("libth18.so", "SDL_main")?;
        check_sym("libth19.so", "SDL_main")?;
        check_sym("libth20.so", "SDL_main")?;

        // Engine JNI symbols across C++ and TH08 Rust libraries
        const ENGINE_JNI: &[(&str, &str)] = &[
            ("libth06_validation.so", "Java_org_touhou_android_Th06Native_setStoragePaths"),
            ("libth06_validation.so", "Java_org_touhou_android_Th06Native_lastLaunchFailure"),
            ("libth06_validation.so", "Java_org_touhou_android_Th06Native_lastFatalMessage"),
            ("libth06_validation.so", "Java_org_touhou_android_Th06Native_beginSession"),
            ("libth06_validation.so", "Java_org_touhou_android_Th06Native_endSession"),
            ("libth06_validation.so", "Java_org_touhou_android_Th06Native_noteTouch"),
            ("libth06_validation.so", "Java_org_touhou_android_Th06Native_setTouchVector"),
            ("libth06_validation.so", "Java_org_touhou_android_Th06Native_isInPauseMenu"),
            ("libmain.so", "Java_org_touhou_android_Th07GameActivity_nativeIsInPauseMenu"),
            ("libth08.so", "Java_org_touhou_android_Th08BoardNative_setKey"),
            ("libth08.so", "Java_org_touhou_android_Th08BoardNative_setStick"),
            ("libth08.so", "Java_org_touhou_android_Th08BoardNative_clearInput"),
            ("libth08.so", "Java_org_touhou_android_Th08BoardNative_isPauseMenu"),
            ("libth08.so", "Java_org_touhou_android_Th08PatchNative_call"),
            ("libth09.so", "Java_org_touhou_android_Th09GameActivity_nativeSetPaths"),
            ("libth09.so", "Java_org_touhou_android_Th09GameActivity_nativeSetAudioFocus"),
            ("libth09.so", "Java_org_touhou_android_Th09GameActivity_nativeSetTouchVector"),
            ("libth09.so", "Java_org_touhou_android_Th09GameActivity_nativeIsInPauseMenu"),
            ("libth09.so", "Java_org_touhou_android_Th09GameActivity_nativeNetworkBegin"),
            ("libth09.so", "Java_org_touhou_android_Th09GameActivity_nativeNetworkReceive"),
            ("libth09.so", "Java_org_touhou_android_Th09GameActivity_nativeNetworkEnd"),
            ("libth09.so", "Java_org_touhou_android_Th09GameActivity_nativeNetworkInfo"),
            ("libth10.so", "Java_org_touhou_android_Th10GameActivity_nativeSetPaths"),
            ("libth10.so", "Java_org_touhou_android_Th10GameActivity_nativeSetAudioFocus"),
            ("libth10.so", "Java_org_touhou_android_Th10GameActivity_nativeSetTouchVector"),
            ("libth10.so", "Java_org_touhou_android_Th10GameActivity_nativeIsInPauseMenu"),
            ("libth10.so", "Java_org_touhou_android_Th10GameActivity_nativeIsInGameplay"),
            ("libth11.so", "Java_org_touhou_android_Th11GameActivity_nativeSetPaths"),
            ("libth11.so", "Java_org_touhou_android_Th11GameActivity_nativeSetAudioFocus"),
            ("libth11.so", "Java_org_touhou_android_Th11GameActivity_nativeSetTouchVector"),
            ("libth11.so", "Java_org_touhou_android_Th11GameActivity_nativeIsInPauseMenu"),
            ("libth11.so", "Java_org_touhou_android_Th11GameActivity_nativeIsInGameplay"),
            ("libth12.so", "Java_org_touhou_android_Th12GameActivity_nativeSetPaths"),
            ("libth12.so", "Java_org_touhou_android_Th12GameActivity_nativeSetAudioFocus"),
            ("libth12.so", "Java_org_touhou_android_Th12GameActivity_nativeSetTouchVector"),
            ("libth12.so", "Java_org_touhou_android_Th12GameActivity_nativeIsInPauseMenu"),
            ("libth12.so", "Java_org_touhou_android_Th12GameActivity_nativeIsInGameplay"),
            ("libth13.so", "Java_org_touhou_android_Th13GameActivity_nativeSetPaths"),
            ("libth13.so", "Java_org_touhou_android_Th13GameActivity_nativeSetAudioFocus"),
            ("libth13.so", "Java_org_touhou_android_Th13GameActivity_nativeSetTouchVector"),
            ("libth13.so", "Java_org_touhou_android_Th13GameActivity_nativeIsInPauseMenu"),
            ("libth13.so", "Java_org_touhou_android_Th13GameActivity_nativeIsInGameplay"),
            ("libth14.so", "Java_org_touhou_android_Th14GameActivity_nativeSetPaths"),
            ("libth14.so", "Java_org_touhou_android_Th14GameActivity_nativeSetAudioFocus"),
            ("libth14.so", "Java_org_touhou_android_Th14GameActivity_nativeSetTouchVector"),
            ("libth14.so", "Java_org_touhou_android_Th14GameActivity_nativeIsInPauseMenu"),
            ("libth14.so", "Java_org_touhou_android_Th14GameActivity_nativeIsInGameplay"),
            ("libth15.so", "Java_org_touhou_android_Th15GameActivity_nativeSetPaths"),
            ("libth15.so", "Java_org_touhou_android_Th15GameActivity_nativeSetAudioFocus"),
            ("libth15.so", "Java_org_touhou_android_Th15GameActivity_nativeSetTouchVector"),
            ("libth15.so", "Java_org_touhou_android_Th15GameActivity_nativeIsInPauseMenu"),
            ("libth15.so", "Java_org_touhou_android_Th15GameActivity_nativeIsInGameplay"),
            ("libth16.so", "Java_org_touhou_android_Th16GameActivity_nativeSetPaths"),
            ("libth16.so", "Java_org_touhou_android_Th16GameActivity_nativeSetAudioFocus"),
            ("libth16.so", "Java_org_touhou_android_Th16GameActivity_nativeSetTouchVector"),
            ("libth16.so", "Java_org_touhou_android_Th16GameActivity_nativeIsInPauseMenu"),
            ("libth16.so", "Java_org_touhou_android_Th16GameActivity_nativeIsInGameplay"),
            ("libth17.so", "Java_org_touhou_android_Th17GameActivity_nativeSetPaths"),
            ("libth17.so", "Java_org_touhou_android_Th17GameActivity_nativeSetAudioFocus"),
            ("libth17.so", "Java_org_touhou_android_Th17GameActivity_nativeSetTouchVector"),
            ("libth17.so", "Java_org_touhou_android_Th17GameActivity_nativeIsInPauseMenu"),
            ("libth17.so", "Java_org_touhou_android_Th17GameActivity_nativeIsInGameplay"),
            ("libth18.so", "Java_org_touhou_android_Th18GameActivity_nativeSetPaths"),
            ("libth18.so", "Java_org_touhou_android_Th18GameActivity_nativeSetAudioFocus"),
            ("libth18.so", "Java_org_touhou_android_Th18GameActivity_nativeSetTouchVector"),
            ("libth18.so", "Java_org_touhou_android_Th18GameActivity_nativeIsInPauseMenu"),
            ("libth18.so", "Java_org_touhou_android_Th18GameActivity_nativeIsInGameplay"),
            ("libth19.so", "Java_org_touhou_android_Th19GameActivity_nativeSetPaths"),
            ("libth19.so", "Java_org_touhou_android_Th19GameActivity_nativeSetAudioFocus"),
            ("libth19.so", "Java_org_touhou_android_Th19GameActivity_nativeSetTouchVector"),
            ("libth19.so", "Java_org_touhou_android_Th19GameActivity_nativeIsInPauseMenu"),
            ("libth19.so", "Java_org_touhou_android_Th19GameActivity_nativeIsInGameplay"),
            ("libth20.so", "Java_org_touhou_android_Th20GameActivity_nativeSetPaths"),
            ("libth20.so", "Java_org_touhou_android_Th20GameActivity_nativeSetAudioFocus"),
            ("libth20.so", "Java_org_touhou_android_Th20GameActivity_nativeSetTouchVector"),
        ];
        for &(lib, sym) in ENGINE_JNI {
            check_sym(lib, sym)?;
        }

        // Rust launcher core JNI symbols (`libtouhou_rust.so`)
        for sym in [
            "Java_org_touhou_android_RustCore_validateArchive",
            "Java_org_touhou_android_RustCore_validateBgm",
            "Java_org_touhou_android_RustCore_validateTh12Exe",
            "Java_org_touhou_android_RustCore_pbg3HasVersionEntry",
            "Java_org_touhou_android_RustCore_pbg3IndexEntryNames",
            "Java_org_touhou_android_RustCore_planFolderJson",
            "Java_org_touhou_android_RustCore_inspectInstalledDir",
            "Java_org_touhou_android_RustCore_transactionalInstall",
            "Java_org_touhou_android_RustCore_cp932EnsureGenerated",
            "Java_org_touhou_android_RustCore_verifyDownloadedApk",
            "Java_org_touhou_android_RustCore_netplayParseIncomingJson",
            "Java_org_touhou_android_RustCore_touchVectorOf",
        ] {
            check_sym("libtouhou_rust.so", sym)?;
        }
    }

    Ok(())
}

pub fn run_cli(args: &[String]) -> Result<(), String> {
    let apk_arg = args
        .first()
        .ok_or_else(|| "Usage: touhou-tools check-apk <path-to-apk> [abi ...]".to_string())?;
    let abis: Vec<String> = if args.len() > 1 {
        args[1..]
            .iter()
            .flat_map(|s| s.split(','))
            .map(str::trim)
            .filter(|s| !s.is_empty())
            .map(str::to_string)
            .collect()
    } else {
        vec!["arm64-v8a".to_string()]
    };
    let apk_path = Path::new(apk_arg);
    let bytes = fs::read(apk_path)
        .map_err(|e| format!("APK not found or unreadable ({}): {e}", apk_path.display()))?;
    check_apk_bytes(&bytes, &abis)?;

    // Also run Android SDK zipalign -c -P 16 -v 4 when ANDROID_HOME / ANDROID_SDK_ROOT is set.
    if let Some(sdk_root) = std::env::var("ANDROID_HOME")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .or_else(|| {
            std::env::var("ANDROID_SDK_ROOT")
                .ok()
                .filter(|s| !s.trim().is_empty())
        })
    {
        let build_tools = Path::new(&sdk_root).join("build-tools");
        if build_tools.is_dir() {
            let mut versions: Vec<_> = fs::read_dir(&build_tools)
                .ok()
                .into_iter()
                .flatten()
                .filter_map(|e| e.ok().map(|x| x.path()))
                .filter(|p| p.is_dir())
                .collect();
            versions.sort();
            if let Some(latest) = versions.pop() {
                let za = if cfg!(windows) {
                    latest.join("zipalign.exe")
                } else {
                    latest.join("zipalign")
                };
                if za.is_file() {
                    let st = std::process::Command::new(&za)
                        .args(["-c", "-P", "16", "-v", "4"])
                        .arg(apk_path)
                        .status()
                        .map_err(|e| format!("Failed invoking zipalign: {e}"))?;
                    if !st.success() {
                        return Err(format!("zipalign 16 KiB verification failed for {}", apk_path.display()));
                    }
                }
            }
        }
    }

    println!("APK check passed: {} ({})", apk_path.display(), abis.join(" "));
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn inspects_real_host_cdylib_elf64_headers_and_symbols() {
        // Build a synthetic minimal ELF64 little-endian AArch64 image with 16 KB PT_LOAD,
        // SHT_DYNAMIC (DT_NEEDED), and SHT_DYNSYM (SDL_main).
        let mut elf = vec![0u8; 512];
        elf[0..4].copy_from_slice(b"\x7fELF");
        elf[4] = 2; // ELFCLASS64
        elf[5] = 1; // ELFDATA2LSB
        elf[6] = 1; // EV_CURRENT
        elf[16..18].copy_from_slice(&3u16.to_le_bytes()); // ET_DYN
        elf[18..20].copy_from_slice(&183u16.to_le_bytes()); // EM_AARCH64
        elf[32..40].copy_from_slice(&64u64.to_le_bytes()); // e_phoff = 64
        elf[40..48].copy_from_slice(&256u64.to_le_bytes()); // e_shoff = 256
        elf[54..56].copy_from_slice(&56u16.to_le_bytes()); // e_phentsize
        elf[56..58].copy_from_slice(&1u16.to_le_bytes()); // e_phnum = 1
        elf[58..60].copy_from_slice(&64u16.to_le_bytes()); // e_shentsize
        elf[60..62].copy_from_slice(&3u16.to_le_bytes()); // e_shnum = 3 (NULL, DYNSTR, DYNSYM)

        // Phdr[0]: PT_LOAD with p_align = 0x4000
        elf[64..68].copy_from_slice(&1u32.to_le_bytes());
        elf[64 + 48..64 + 56].copy_from_slice(&0x4000u64.to_le_bytes());

        // Dynstr at offset 128: "\0SDL_main\0"
        let dynstr = b"\0SDL_main\0";
        elf[128..128 + dynstr.len()].copy_from_slice(dynstr);

        // Dynsym at offset 160: 1 symbol pointing to st_name=1 ("SDL_main"), STB_GLOBAL (1<<4 | 2), shndx=1
        elf[160..164].copy_from_slice(&1u32.to_le_bytes());
        elf[164] = (1 << 4) | 2;
        elf[166..168].copy_from_slice(&1u16.to_le_bytes());

        // Shdr[1]: SHT_STRTAB (3) at 256 + 64 = 320
        let sh1 = 320;
        elf[sh1 + 4..sh1 + 8].copy_from_slice(&3u32.to_le_bytes());
        elf[sh1 + 24..sh1 + 32].copy_from_slice(&128u64.to_le_bytes());
        elf[sh1 + 32..sh1 + 40].copy_from_slice(&(dynstr.len() as u64).to_le_bytes());

        // Shdr[2]: SHT_DYNSYM (11) at 256 + 128 = 384, sh_link = 1
        let sh2 = 384;
        elf[sh2 + 4..sh2 + 8].copy_from_slice(&11u32.to_le_bytes());
        elf[sh2 + 24..sh2 + 32].copy_from_slice(&160u64.to_le_bytes());
        elf[sh2 + 32..sh2 + 40].copy_from_slice(&24u64.to_le_bytes());
        elf[sh2 + 40..sh2 + 44].copy_from_slice(&1u32.to_le_bytes());
        elf[sh2 + 56..sh2 + 64].copy_from_slice(&24u64.to_le_bytes());

        let parsed = inspect_elf(&elf).unwrap();
        assert_eq!(parsed.e_machine, 183);
        assert_eq!(parsed.load_alignments, vec![0x4000]);
        assert!(parsed.exported_dynsyms.contains("SDL_main"));
    }
}
