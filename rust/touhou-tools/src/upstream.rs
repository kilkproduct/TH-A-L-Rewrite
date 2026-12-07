//! Pure-`std` replacements for `scripts/fetch-eagler-upstream.sh` and `scripts/build-th08-android.py`.
//!
//! - `fetch_eagler_upstream`: fetches and verifies pinned upstream C++ engine repositories
//!   (`eagler-upstream`, `th15-upstream`, `th17-upstream`, `th20-upstream`) with exact SHA pins.
//! - `build_android_rust` / `stage_th08`: stages a clean copy of `android/app/src/main/rust/th08-upstream`,
//!   applies anchor-verified `org.touhou.android` private-storage, `TouchBoardView`, and `thcrap`
//!   patches without modifying the submodule, and cross-compiles both `libtouhou_rust.so`
//!   (`rust/launcher-core`) and `libth08.so` (`th08`) with 16 KiB ELF page alignment.

use std::collections::HashSet;
use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;

pub const PINNED_EAGLER_SHA: &str = "5f6f3381d3a003490c80ef0d7e0f62db8d57cc7a";
pub const EAGLER_URL: &str = "https://github.com/Ritosa2333/eagler-touhou.git";

pub const PINNED_TH15_SHA: &str = "8865550470233157283e255abe674bb25ef4c380";
pub const TH15_URL: &str = "https://github.com/saekaze/th15-switch.git";

pub const PINNED_TH17_SHA: &str = "2b4ade94307ad5787915b1f2cfa50c707f811107";
pub const PINNED_TH17_UPSTREAM_SHA: &str = "61b48d3882fab77fe660871da0d1d8ff04a8937b";
pub const TH17_URL: &str = "https://github.com/saekaze/th17-switch.git";

pub const PINNED_TH20_SHA: &str = "6b4c9f545a890215e931d5cf750df80952be5c5c";
pub const PINNED_TH20_UPSTREAM_SHA: &str = "85941f0d564cf10378d2af6b14d41a000bd27612";
pub const PINNED_TH20_LIBDEFLATE_SHA: &str = "2335c047e91cac6fd04cb0fd2769380395149f15";
pub const PINNED_TH20_ZLIB_SHA: &str = "51b7f2abdade71cd9bb0e7a373ef2610ec6f9daf";
pub const PINNED_TH20_LLVM_SHA: &str = "c13b7485b87909fcf739f62cfa382b55407433c0";
pub const PINNED_TH20_SDL3_SHA: &str = "f87239e71e42da91ca317a12eefb82cfbf3393eb";
pub const TH20_URL: &str = "https://github.com/saekaze/th20-switch.git";

const EAGLER_SPARSE_PATHS: &[&str] = &[
    "common/include/**",
    "ports/th13/web/cpp/**",
    "ports/th13/portable/**",
    "ports/th13/LICENSE*",
    "ports/th14/runtimes/th12/th12_web/cpp/**",
    "ports/th14/runtimes/th12/portable/**",
    "ports/th14/LICENSE*",
    "ports/th16/web/cpp/**",
    "ports/th16/portable/**",
    "ports/th16/LICENSE*",
    "ports/th19/web/cpp/**",
    "ports/th19/portable/**",
    "ports/th19/LICENSE*",
];

fn run_git(dir: &Path, args: &[&str]) -> Result<String, String> {
    let out = Command::new("git")
        .arg("-C")
        .arg(dir)
        .args(args)
        .output()
        .map_err(|e| format!("Failed invoking git {:?}: {e}", args))?;
    if !out.status.success() {
        return Err(format!(
            "git -C {} {:?} failed: {}",
            dir.display(),
            args,
            String::from_utf8_lossy(&out.stderr)
        ));
    }
    Ok(String::from_utf8_lossy(&out.stdout).trim().to_string())
}

fn verify_pin(dir: &Path, expected_sha: &str, label: &str) -> Result<(), String> {
    let actual = run_git(dir, &["rev-parse", "HEAD"]).unwrap_or_default();
    if actual != expected_sha {
        return Err(format!(
            "{label} SHA mismatch: got '{actual}', expected '{expected_sha}'"
        ));
    }
    Ok(())
}

fn fetch_repo(cpp_dir: &Path, name: &str, url: &str, sha: &str, sentinel: &str) -> Result<PathBuf, String> {
    let dest = cpp_dir.join(name);
    if dest.join(".git").is_dir() && dest.join(sentinel).is_file() && verify_pin(&dest, sha, name).is_ok() {
        println!("{name} already pinned at {sha}");
        return Ok(dest);
    }
    let _ = fs::remove_dir_all(&dest);
    fs::create_dir_all(&dest).map_err(|e| format!("Failed creating {}: {e}", dest.display()))?;
    run_git(&dest, &["init", "-q"])?;
    run_git(&dest, &["remote", "add", "origin", url])?;
    run_git(&dest, &["fetch", "--depth", "1", "origin", sha])?;
    run_git(&dest, &["checkout", "-q", "FETCH_HEAD"])?;
    verify_pin(&dest, sha, name)?;
    println!("Fetched {name} cleanly at {sha}");
    Ok(dest)
}

fn command_in_path(bin: &str) -> bool {
    Command::new("sh")
        .args(["-c", &format!("command -v {bin} >/dev/null 2>&1")])
        .status()
        .map(|s| s.success())
        .unwrap_or(false)
}

fn run_upstream_bash(cwd: &Path, script: &Path, label: &str) -> Result<(), String> {
    let status = Command::new("bash")
        .arg(script)
        .current_dir(cwd)
        .status()
        .map_err(|e| format!("Failed invoking {label}: {e}"))?;
    if !status.success() {
        return Err(format!("{label} exited with status {status}"));
    }
    Ok(())
}

pub fn fetch_eagler_upstream(repo_root: &Path, target_eagler_dir: Option<&Path>) -> Result<(), String> {
    let cpp_dir = repo_root.join("android/app/src/main/cpp");
    let eagler_dir = target_eagler_dir
        .map(|p| p.to_path_buf())
        .unwrap_or_else(|| cpp_dir.join("eagler-upstream"));

    // 1. Eagler-Touhou (TH13, TH14, TH16, TH19)
    let eagler_ready = eagler_dir.join(".git").is_dir()
        && eagler_dir.join("ports/th13/web/cpp/sdl/Application.cpp").is_file()
        && eagler_dir
            .join("ports/th14/runtimes/th12/th12_web/cpp/sdl/Application.cpp")
            .is_file()
        && eagler_dir.join("ports/th16/web/cpp/sdl/Application.cpp").is_file()
        && eagler_dir.join("ports/th19/web/cpp/sdl/Application.cpp").is_file()
        && verify_pin(&eagler_dir, PINNED_EAGLER_SHA, "eagler-upstream").is_ok();

    if eagler_ready {
        println!("eagler-upstream already pinned at {PINNED_EAGLER_SHA}");
    } else {
        let _ = fs::remove_dir_all(&eagler_dir);
        fs::create_dir_all(&eagler_dir)
            .map_err(|e| format!("Failed creating {}: {e}", eagler_dir.display()))?;
        run_git(&eagler_dir, &["init", "-q"])?;
        run_git(&eagler_dir, &["remote", "add", "origin", EAGLER_URL])?;
        run_git(&eagler_dir, &["config", "core.sparseCheckout", "true"])?;
        let mut sc_args = vec!["sparse-checkout", "set", "--no-cone"];
        sc_args.extend_from_slice(EAGLER_SPARSE_PATHS);
        run_git(&eagler_dir, &sc_args)?;
        run_git(
            &eagler_dir,
            &["fetch", "--depth", "1", "--filter=blob:none", "origin", PINNED_EAGLER_SHA],
        )?;
        run_git(&eagler_dir, &["checkout", "-q", "FETCH_HEAD"])?;
        verify_pin(&eagler_dir, PINNED_EAGLER_SHA, "eagler-upstream")?;
        println!("Fetched eagler-upstream cleanly at {PINNED_EAGLER_SHA}");
    }

    // 2. TH15 (saekaze/th15-switch)
    fetch_repo(
        &cpp_dir,
        "th15-upstream",
        TH15_URL,
        PINNED_TH15_SHA,
        "src/Application.cpp",
    )?;

    // 3. TH17 (saekaze/th17-switch + pinned eagler-touhou/ports/th17)
    let th17_dir = fetch_repo(
        &cpp_dir,
        "th17-upstream",
        TH17_URL,
        PINNED_TH17_SHA,
        "scripts/fetch_upstream.sh",
    )?;
    if !th17_dir
        .join("upstream/ports/th17/web/cpp/sdl/Application.cpp")
        .is_file()
    {
        run_upstream_bash(
            &th17_dir,
            &th17_dir.join("scripts/fetch_upstream.sh"),
            "th17-upstream/scripts/fetch_upstream.sh",
        )?;
    }
    verify_pin(
        &th17_dir.join("upstream"),
        PINNED_TH17_UPSTREAM_SHA,
        "th17-upstream/upstream",
    )?;

    // 4. TH20 (saekaze/th20-switch + pinned third_party + optional wasm2c C generation)
    let th20_dir = fetch_repo(
        &cpp_dir,
        "th20-upstream",
        TH20_URL,
        PINNED_TH20_SHA,
        "scripts/fetch_upstream.sh",
    )?;
    if !th20_dir.join("third_party/libdeflate/libdeflate.h").is_file() {
        run_upstream_bash(
            &th20_dir,
            &th20_dir.join("scripts/fetch_upstream.sh"),
            "th20-upstream/scripts/fetch_upstream.sh",
        )?;
    }
    verify_pin(
        &th20_dir.join("upstream"),
        PINNED_TH20_UPSTREAM_SHA,
        "th20-upstream/upstream",
    )?;
    verify_pin(
        &th20_dir.join("third_party/libdeflate"),
        PINNED_TH20_LIBDEFLATE_SHA,
        "th20-upstream/third_party/libdeflate",
    )?;
    verify_pin(
        &th20_dir.join("third_party/zlib"),
        PINNED_TH20_ZLIB_SHA,
        "th20-upstream/third_party/zlib",
    )?;
    verify_pin(
        &th20_dir.join("third_party/llvm"),
        PINNED_TH20_LLVM_SHA,
        "th20-upstream/third_party/llvm",
    )?;
    verify_pin(
        &th20_dir.join("third_party/sdl3"),
        PINNED_TH20_SDL3_SHA,
        "th20-upstream/third_party/sdl3",
    )?;

    if !th20_dir.join("generated/th20.h").is_file() {
        let require_wasm = env::var("REQUIRE_TH20_WASM").unwrap_or_default() == "1";
        if command_in_path("wasm2c") && command_in_path("clang-18") {
            run_upstream_bash(
                &th20_dir,
                &th20_dir.join("scripts/build_wasm.sh"),
                "th20-upstream/scripts/build_wasm.sh",
            )?;
        } else if require_wasm {
            return Err("wasm2c / clang-18 required to generate TH20 C sources".to_string());
        } else {
            println!("Skipping TH20 wasm2c generation (clang-18/wasm2c not installed on host)");
        }
    }

    Ok(())
}

// ============================================================================
// TH08 staging + patching + Android Rust cross-compilation
// ============================================================================

const EXCLUDED_TOP_LEVEL: &[&str] = &[".git", "android", "target", ".github"];

fn sync_tree_walk(
    src_root: &Path,
    cur_src: &Path,
    dst_root: &Path,
    is_top: bool,
    seen_rel: &mut HashSet<PathBuf>,
) -> Result<(), String> {
    let rel_dir = cur_src
        .strip_prefix(src_root)
        .map_err(|e| format!("strip_prefix error: {e}"))?;
    let target_dir = dst_root.join(rel_dir);
    fs::create_dir_all(&target_dir)
        .map_err(|e| format!("Failed creating {}: {e}", target_dir.display()))?;

    let entries = fs::read_dir(cur_src)
        .map_err(|e| format!("Failed reading {}: {e}", cur_src.display()))?;
    for entry in entries {
        let entry = entry.map_err(|e| format!("Dir entry error: {e}"))?;
        let name_os = entry.file_name();
        let name = name_os.to_string_lossy();
        let sp = entry.path();
        let file_type = entry
            .file_type()
            .map_err(|e| format!("file_type error on {}: {e}", sp.display()))?;
        if file_type.is_dir() {
            if name == ".git" || (is_top && EXCLUDED_TOP_LEVEL.contains(&name.as_ref())) {
                continue;
            }
            let rel_child = sp.strip_prefix(src_root).unwrap().to_path_buf();
            seen_rel.insert(rel_child);
            sync_tree_walk(src_root, &sp, dst_root, false, seen_rel)?;
        } else if file_type.is_file() {
            let rel_file = sp.strip_prefix(src_root).unwrap().to_path_buf();
            seen_rel.insert(rel_file.clone());
            let dp = dst_root.join(&rel_file);
            let mut unchanged = false;
            if let (Ok(sm), Ok(dm)) = (fs::metadata(&sp), fs::metadata(&dp)) {
                if sm.len() == dm.len() {
                    if let (Ok(st), Ok(dt)) = (sm.modified(), dm.modified()) {
                        unchanged = st == dt;
                    }
                }
            }
            if !unchanged {
                fs::copy(&sp, &dp).map_err(|e| {
                    format!("Failed copying {} -> {}: {e}", sp.display(), dp.display())
                })?;
            }
        }
    }
    Ok(())
}

fn prune_stale(dst_root: &Path, cur_dst: &Path, seen_rel: &HashSet<PathBuf>) {
    let Ok(entries) = fs::read_dir(cur_dst) else {
        return;
    };
    for entry in entries.flatten() {
        let dp = entry.path();
        let Ok(rel) = dp.strip_prefix(dst_root) else {
            continue;
        };
        if dp.is_dir() {
            prune_stale(dst_root, &dp, seen_rel);
            if !seen_rel.contains(rel) {
                let _ = fs::remove_dir_all(&dp);
            }
        } else if !seen_rel.contains(rel) {
            let _ = fs::remove_file(&dp);
        }
    }
}

pub fn sync_th08_tree(src: &Path, dst: &Path) -> Result<(), String> {
    if !src.join("Cargo.toml").is_file() {
        return Err(format!(
            "TH08 upstream source missing at {} (Cargo.toml not found). \
             Initialize submodule android/app/src/main/rust/th08-upstream first.",
            src.display()
        ));
    }
    fs::create_dir_all(dst).map_err(|e| format!("Failed creating {}: {e}", dst.display()))?;
    let mut seen_rel = HashSet::new();
    sync_tree_walk(src, src, dst, true, &mut seen_rel)?;
    prune_stale(dst, dst, &seen_rel);
    Ok(())
}

fn replace_exact(path: &Path, old: &str, new: &str, label: &str) -> Result<(), String> {
    let text = fs::read_to_string(path)
        .map_err(|e| format!("Failed reading {}: {e}", path.display()))?;
    if !new.is_empty() && text.contains(new) && !text.contains(old) {
        return Ok(());
    }
    if new.is_empty() && !text.contains(old) {
        return Ok(());
    }
    let count = text.matches(old).count();
    if count != 1 {
        return Err(format!(
            "Anchor mismatch for {label} in {} (expected 1 occurrence, found {count})",
            path.display()
        ));
    }
    let updated = text.replacen(old, new, 1);
    if updated != text {
        fs::write(path, updated)
            .map_err(|e| format!("Failed writing {}: {e}", path.display()))?;
    }
    Ok(())
}

pub fn patch_staged_th08_workspace(stage: &Path) -> Result<(), String> {
    // 1. Isolate TH08 private storage to filesDir/games/th08 and filesDir/saves/th08
    let lib_rs = stage.join("src/lib.rs");
    let old_lib_block = r#"    let data = app.internal_data_path();
    crashlog::set_dir(data.as_deref());
    std::panic::set_hook(Box::new(|info| log::error!("panic: {info}")));
    crashlog::install_panic_hook();
    // A second GameActivity created before the first was destroyed (same process): winit allows one event loop per
    // process, so this one finishes and the first exits the process on its Destroy.
    static STARTED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
    if STARTED.swap(true, std::sync::atomic::Ordering::AcqRel) {
        log::warn!("lifecycle: second GameActivity in this process; it closes");
        return;
    }
    let imported = data.as_ref().map(|d| d.join("game"));
    let dirs = settings::PlatformDirs {
        config: data.clone(),
        save: data,
        soundfonts: Vec::new(),
    };
    let mut s = settings::Settings::game_environment(dirs);
    launch_once(&mut s);
    let legacy = app.external_data_path().map(|e| e.join("game"));
    let game = match imported.iter().find(|d| launcher::is_game_dir(d)) {
        Some(d) => Some(d.clone()),
        None => {
            if let Some(apk) = sources::ApkAssetSource::new(app.asset_manager()) {
                log::info!("game files bundled in the APK: {:?}", apk.names_list());
                app::run_android(app, Some(th08_core::assets::Source::new(apk)), s);
                end_game_process();
            }
            legacy.filter(|d| launcher::is_game_dir(d)).or(imported)
        }
    };"#;

    let new_lib_block = r#"    let data = app.internal_data_path();
    let saves = data.as_ref().map(|d| d.join("saves").join("th08"));
    if let Some(ref d) = saves {
        let _ = std::fs::create_dir_all(d);
    }
    crashlog::set_dir(saves.as_deref());
    std::panic::set_hook(Box::new(|info| log::error!("panic: {info}")));
    crashlog::install_panic_hook();
    // A second GameActivity created before the first was destroyed (same process): winit allows one event loop per
    // process, so this one finishes and the first exits the process on its Destroy.
    static STARTED: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);
    if STARTED.swap(true, std::sync::atomic::Ordering::AcqRel) {
        log::warn!("lifecycle: second GameActivity in this process; it closes");
        return;
    }
    let imported = data.as_ref().map(|d| d.join("games").join("th08"));
    let dirs = settings::PlatformDirs {
        config: saves.clone(),
        save: saves,
        soundfonts: Vec::new(),
    };
    let mut s = settings::Settings::game_environment(dirs);
    s.touch.mode = crate::platform::touch::TouchMode::Off;
    s.pause_unfocused = false;
    if let Some(ref dir) = imported {
        let font = dir.join("msgothic.ttc");
        if font.is_file() {
            s.font = Some(font.to_string_lossy().into_owned());
        }
    }
    let game = imported;"#;

    replace_exact(&lib_rs, old_lib_block, new_lib_block, "android_main private storage layout")?;

    let old_launch_once = r#"// The Compose launcher's settings for this start only (developer rows): `key = value` lines in
// `<internal>/launch.cfg`, applied over port.cfg and env, then deleted.
#[cfg(target_os = "android")]
fn launch_once(s: &mut settings::Settings) {
    let Some(path) = s.dirs.config.as_ref().map(|d| d.join("launch.cfg")) else {
        return;
    };
    let Ok(text) = std::fs::read_to_string(&path) else {
        return;
    };
    let _ = std::fs::remove_file(&path);
    for l in text
        .lines()
        .map(str::trim)
        .filter(|l| !l.is_empty() && !l.starts_with('#'))
    {
        if let Some((k, v)) = l.split_once('=')
            && let Err(e) = s.set_from(settings::Origin::Cli, k.trim(), v.trim())
        {
            log::error!("launch.cfg: {l:?}: {e}");
        }
    }
}"#;
    replace_exact(&lib_rs, old_launch_once, "", "remove th08-rs launch_once script")?;

    // 2. Remove th08-rs's Android BackBridge JNI script
    let back_rs = stage.join("src/platform/back.rs");
    let old_back_rs = fs::read_to_string(&back_rs)
        .map_err(|e| format!("Failed reading {}: {e}", back_rs.display()))?;
    let new_back_rs = r#"//! Android BackBridge removed: org.touhou.android uses only standard Activity lifecycle.

#[cfg(target_os = "android")]
pub fn bind(_window: &std::sync::Arc<winit::window::Window>) {}

pub fn callback_active() -> bool {
    false
}

pub fn take() -> u32 {
    0
}
"#;
    if old_back_rs.contains("org.th08.port.BackBridge") || old_back_rs != new_back_rs {
        fs::write(&back_rs, new_back_rs)
            .map_err(|e| format!("Failed writing {}: {e}", back_rs.display()))?;
    }

    // 3. Remove th08-rs's Android GestureExclusion JNI script
    let gestures_rs = stage.join("src/platform/gestures.rs");
    let old_gestures_rs = fs::read_to_string(&gestures_rs)
        .map_err(|e| format!("Failed reading {}: {e}", gestures_rs.display()))?;
    let new_gestures_rs = r#"//! Android GestureExclusion removed: org.touhou.android uses the shared TouchBoardView.

pub fn set_exclusion(_: &[[i32; 4]]) {}
"#;
    if old_gestures_rs.contains("org.th08.port.GestureExclusion") || old_gestures_rs != new_gestures_rs {
        fs::write(&gestures_rs, new_gestures_rs)
            .map_err(|e| format!("Failed writing {}: {e}", gestures_rs.display()))?;
    }

    // 4. Replace GameImport JNI script with Th08BoardNative
    let gameimport_rs = stage.join("src/gameimport.rs");
    let old_gameimport = r#"#[unsafe(no_mangle)]
pub extern "system" fn Java_org_th08_port_GameImport_call<'c>(
    mut env: jni::EnvUnowned<'c>,
    _class: jni::objects::JClass<'c>,
    req: jni::objects::JString<'c>,
) -> jni::objects::JString<'c> {
    env.with_env(|env| -> jni::errors::Result<jni::objects::JString<'c>> {
        let r = req.try_to_string(env)?;
        jni::objects::JString::from_str(env, th08_repack::import::bridge::handle(&r))
    })
    .resolve::<jni::errors::ThrowRuntimeExAndDefault>()
}"#;
    let new_gameimport = r#"#[unsafe(no_mangle)]
pub extern "system" fn Java_org_touhou_android_Th08BoardNative_setKey<'c>(
    _env: jni::EnvUnowned<'c>,
    _class: jni::objects::JClass<'c>,
    key_code: jni::sys::jint,
    down: jni::sys::jint,
) {
    th08_core::input::board_set_key(key_code, down != 0);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_touhou_android_Th08BoardNative_setStick<'c>(
    _env: jni::EnvUnowned<'c>,
    _class: jni::objects::JClass<'c>,
    x: jni::sys::jfloat,
    y: jni::sys::jfloat,
) {
    th08_core::input::board_set_stick(x, y);
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_touhou_android_Th08BoardNative_clearInput<'c>(
    _env: jni::EnvUnowned<'c>,
    _class: jni::objects::JClass<'c>,
) {
    th08_core::input::board_clear();
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_touhou_android_Th08BoardNative_isPauseMenu<'c>(
    _env: jni::EnvUnowned<'c>,
    _class: jni::objects::JClass<'c>,
) -> jni::sys::jint {
    i32::from(th08_core::input::board_is_pause_menu())
}"#;
    replace_exact(&gameimport_rs, old_gameimport, new_gameimport, "Th08BoardNative JNI bindings")?;

    // 4b. Rebind th08-thcrap Packs JNI bridge to Th08PatchNative
    let translations_rs = stage.join("src/translations.rs");
    replace_exact(
        &translations_rs,
        "pub extern \"system\" fn Java_org_th08_port_Packs_call<'c>(",
        "pub extern \"system\" fn Java_org_touhou_android_Th08PatchNative_call<'c>(",
        "Th08PatchNative JNI binding",
    )?;

    // 5. Add atomic shared-TouchBoard key/stick/pulse bridge in th08-core::input
    let input_rs = stage.join("crates/th08-core/src/input.rs");
    let old_input_tail = r#"        i.tick();
        assert_eq!((i.held, i.prev), (0, SHOT | BOMB));
    }
}"#;
    let new_input_tail = r#"        i.tick();
        assert_eq!((i.held, i.prev), (0, SHOT | BOMB));
    }
}

mod android_board {
    use super::{BOMB, DOWN, FOCUS, LEFT, PAUSE, RIGHT, SHOT, UP};
    use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU64, Ordering};

    // Android KeyEvent keycodes emitted by the shared TouchBoardView overlay.
    const KEYCODE_DPAD_UP: i32 = 19;
    const KEYCODE_DPAD_DOWN: i32 = 20;
    const KEYCODE_DPAD_LEFT: i32 = 21;
    const KEYCODE_DPAD_RIGHT: i32 = 22;
    const KEYCODE_X: i32 = 52;
    const KEYCODE_Z: i32 = 54;
    const KEYCODE_SHIFT_LEFT: i32 = 59;
    const KEYCODE_ESCAPE: i32 = 111;

    static KEYS: AtomicU16 = AtomicU16::new(0);
    static PULSE: AtomicU16 = AtomicU16::new(0);
    static STICK: AtomicU64 = AtomicU64::new(0);
    static PAUSE_MENU: AtomicBool = AtomicBool::new(false);

    const fn map_key(key_code: i32) -> u16 {
        match key_code {
            KEYCODE_DPAD_UP => UP,
            KEYCODE_DPAD_DOWN => DOWN,
            KEYCODE_DPAD_LEFT => LEFT,
            KEYCODE_DPAD_RIGHT => RIGHT,
            KEYCODE_Z => SHOT,
            KEYCODE_X => BOMB,
            KEYCODE_SHIFT_LEFT => FOCUS,
            KEYCODE_ESCAPE => PAUSE,
            _ => 0,
        }
    }

    pub fn set_key(key_code: i32, down: bool) {
        let bit = map_key(key_code);
        if bit == 0 {
            return;
        }
        if down {
            KEYS.fetch_or(bit, Ordering::AcqRel);
        } else {
            KEYS.fetch_and(!bit, Ordering::AcqRel);
        }
    }

    pub fn pulse(bit: u16) {
        if bit != 0 {
            PULSE.fetch_or(bit, Ordering::AcqRel);
        }
    }

    pub fn poll() -> u16 {
        KEYS.load(Ordering::Acquire) | PULSE.swap(0, Ordering::AcqRel)
    }

    pub fn set_stick(x: f32, y: f32) {
        if !x.is_finite() || !y.is_finite() {
            STICK.store(0, Ordering::Release);
            return;
        }
        let mag_sq = x * x + y * y;
        if mag_sq <= 1e-6 {
            STICK.store(0, Ordering::Release);
            return;
        }
        let (cx, cy) = if mag_sq > 1.0 {
            let inv = 1.0 / mag_sq.sqrt();
            (x * inv, y * inv)
        } else {
            (x, y)
        };
        let packed = (u64::from(cx.to_bits()) << 32) | u64::from(cy.to_bits());
        STICK.store(packed, Ordering::Release);
    }

    pub fn stick() -> Option<(f32, f32)> {
        let packed = STICK.load(Ordering::Acquire);
        if packed == 0 {
            return None;
        }
        let x = f32::from_bits((packed >> 32) as u32);
        let y = f32::from_bits(packed as u32);
        if !x.is_finite() || !y.is_finite() || (x == 0.0 && y == 0.0) {
            return None;
        }
        Some((x, y))
    }

    pub fn set_pause_menu(active: bool) {
        PAUSE_MENU.store(active, Ordering::Release);
    }

    pub fn is_pause_menu() -> bool {
        PAUSE_MENU.load(Ordering::Acquire)
    }

    pub fn clear() {
        KEYS.store(0, Ordering::Release);
        PULSE.store(0, Ordering::Release);
        STICK.store(0, Ordering::Release);
        PAUSE_MENU.store(false, Ordering::Release);
    }
}

pub fn board_set_key(key_code: i32, down: bool) {
    android_board::set_key(key_code, down);
}

pub fn board_pulse(bit: u16) {
    android_board::pulse(bit);
}

pub fn board_poll() -> u16 {
    android_board::poll()
}

pub fn board_set_stick(x: f32, y: f32) {
    android_board::set_stick(x, y);
}

pub fn board_stick() -> Option<(f32, f32)> {
    android_board::stick()
}

pub fn board_set_pause_menu(active: bool) {
    android_board::set_pause_menu(active);
}

pub fn board_is_pause_menu() -> bool {
    android_board::is_pause_menu()
}

pub fn board_clear() {
    android_board::clear();
}

#[cfg(test)]
mod board_tests {
    use super::*;

    #[test]
    fn board_input_roundtrip() {
        board_clear();
        assert_eq!(board_poll(), 0);
        assert_eq!(board_stick(), None);
        assert!(!board_is_pause_menu());

        board_set_key(54, true); // KEYCODE_Z -> SHOT
        board_set_key(59, true); // KEYCODE_SHIFT_LEFT -> FOCUS
        board_set_key(47, true); // KEYCODE_S -> ignored
        assert_eq!(board_poll(), SHOT | FOCUS);

        board_set_key(54, false);
        assert_eq!(board_poll(), FOCUS);

        board_pulse(PAUSE);
        assert_eq!(board_poll(), FOCUS | PAUSE);
        assert_eq!(board_poll(), FOCUS);

        board_set_stick(3.0, 4.0);
        let (sx, sy) = board_stick().expect("clamped stick");
        assert!((sx - 0.6).abs() < 1e-5);
        assert!((sy - 0.8).abs() < 1e-5);

        board_set_stick(f32::NAN, 0.5);
        assert_eq!(board_stick(), None);

        board_set_pause_menu(true);
        assert!(board_is_pause_menu());

        board_clear();
        assert_eq!(board_poll(), 0);
        assert_eq!(board_stick(), None);
        assert!(!board_is_pause_menu());
    }
}"#;
    replace_exact(&input_rs, old_input_tail, new_input_tail, "th08-core android_board input bridge")?;

    // 5b. Publish TH08 pause / game-over menu state each frame
    let game_rs = stage.join("crates/th08-core/src/game.rs");
    replace_exact(
        &game_rs,
        "        crate::effect::register_pending(self);\n        self.w.frame += 1;\n        f",
        "        crate::effect::register_pending(self);\n        crate::input::board_set_pause_menu(self.w.game.paused != 0 || self.w.game.game_over != 0);\n        self.w.frame += 1;\n        f",
        "th08-core pause menu state publisher",
    )?;

    // 6. Apply continuous analog stick vector during live non-replay play
    let player_rs = stage.join("crates/th08-core/src/player.rs");
    let old_player_move = r#"        let (mut vx, mut vy) = match self.direction {
            1 => (0.0, -ortho),
            2 => (0.0, ortho),
            3 => (-ortho, 0.0),
            4 => (ortho, 0.0),
            5 => (-diag, -diag),
            6 => (diag, -diag),
            7 => (-diag, diag),
            8 => (diag, diag),
            _ => (0.0, 0.0),
        };"#;
    let new_player_move = r#"        let analog = if (*sys.flags & crate::gamemgr::F_REPLAY) == 0 {
            crate::input::board_stick()
        } else {
            None
        };
        const ANDROID_SPEED_BOOST: f32 = 1.15;
        let (mut vx, mut vy) = if let Some((sx, sy)) = analog {
            (sx * ortho * ANDROID_SPEED_BOOST, sy * ortho * ANDROID_SPEED_BOOST)
        } else {
            match self.direction {
                1 => (0.0, -ortho),
                2 => (0.0, ortho),
                3 => (-ortho, 0.0),
                4 => (ortho, 0.0),
                5 => (-diag, -diag),
                6 => (diag, -diag),
                7 => (-diag, diag),
                8 => (diag, diag),
                _ => (0.0, 0.0),
            }
        };"#;
    replace_exact(&player_rs, old_player_move, new_player_move, "player analog stick movement")?;

    // 7. Merge shared TouchBoard input into InputMux::poll
    let platform_rs = stage.join("src/platform.rs");
    let old_mux = r#"impl InputMux {
    // Focus loss stands in for a failing device read on every source (see `Keyboard::failed`).
    pub fn set_focus(&mut self, focused: bool) {
        self.keyboard.set_focus(focused);
        self.touch.set_focus(focused);
    }

    // One Input_Poll (touch pulses advance per poll). Vanilla th08 is single-player: player 1's word
    // stays 0.
    pub fn poll(&mut self) -> Words {
        let mut w = [0; MAX_PLAYERS];
        w[0] = self.keyboard.word() | self.touch.poll();
        w
    }
}"#;
    let new_mux = r#"impl InputMux {
    // Focus loss stands in for a failing device read on every source (see `Keyboard::failed`).
    pub fn set_focus(&mut self, focused: bool) {
        self.keyboard.set_focus(focused);
        self.touch.set_focus(focused);
        if !focused {
            th08_core::input::board_clear();
        }
    }

    // One Input_Poll (touch pulses advance per poll). Vanilla th08 is single-player: player 1's word
    // stays 0.
    pub fn poll(&mut self) -> Words {
        let mut w = [0; MAX_PLAYERS];
        w[0] = self.keyboard.word() | self.touch.poll() | th08_core::input::board_poll();
        w
    }
}"#;
    replace_exact(&platform_rs, old_mux, new_mux, "InputMux shared TouchBoard merge")?;

    // 8. Disable th08-rs overlays & PortMenu on Android
    let app_rs = stage.join("src/app.rs");
    let old_overlays = r#"                // Touch overlay: drawn by the renderer after the blit.
                if r.settings.touch.active() {
                    gfx(&mut r.ctx).overlay =
                        Some(Box::new(crate::platform::overlay::TouchOverlay::new(
                            crate::i18n::resolve(r.settings.language),
                        )));
                }
                gfx(&mut r.ctx).hud =
                    Some(Box::new(crate::platform::overlay::TransportOverlay::new(
                        crate::i18n::resolve(r.settings.language),
                    )));"#;
    let new_overlays = r#"                // th08-rs overlays (TouchOverlay, TransportOverlay) disabled on Android.
                #[cfg(not(target_os = "android"))]
                {
                    if r.settings.touch.active() {
                        gfx(&mut r.ctx).overlay =
                            Some(Box::new(crate::platform::overlay::TouchOverlay::new(
                                crate::i18n::resolve(r.settings.language),
                            )));
                    }
                    gfx(&mut r.ctx).hud =
                        Some(Box::new(crate::platform::overlay::TransportOverlay::new(
                            crate::i18n::resolve(r.settings.language),
                        )));
                }"#;
    replace_exact(&app_rs, old_overlays, new_overlays, "disable th08-rs overlays on Android")?;

    let old_port_menu = r#"    fn open_port_menu(&mut self) {
        let Shell::Running(mut r) = std::mem::replace(&mut self.shell, Shell::Loading) else {
            return;
        };"#;
    let new_port_menu = r#"    fn open_port_menu(&mut self) {
        #[cfg(target_os = "android")]
        {
            if let Shell::Running(r) = &self.shell
                && in_stage(r)
            {
                th08_core::input::board_pulse(th08_core::input::PAUSE);
            }
            return;
        }
        #[allow(unreachable_code)]
        let Shell::Running(mut r) = std::mem::replace(&mut self.shell, Shell::Loading) else {
            return;
        };"#;
    replace_exact(&app_rs, old_port_menu, new_port_menu, "disable th08-rs PortMenu on Android")?;

    let old_reattach = r#"        if let Shell::Running(r) = &mut self.shell {
            r.held_dirty = true;
            if in_stage(r) {
                self.open_port_menu();
            } else {
                r.pacer.resume(Instant::now());
            }
        }"#;
    let new_reattach = r#"        if let Shell::Running(r) = &mut self.shell {
            r.held_dirty = true;
            if in_stage(r) {
                #[cfg(target_os = "android")]
                {
                    th08_core::input::board_pulse(th08_core::input::PAUSE);
                    r.pacer.resume(Instant::now());
                }
                #[cfg(not(target_os = "android"))]
                self.open_port_menu();
            } else {
                r.pacer.resume(Instant::now());
            }
        }"#;
    replace_exact(&app_rs, old_reattach, new_reattach, "Android reattach native pause")?;

    Ok(())
}

struct AbiTarget {
    abi: &'static str,
    rust_triple: &'static str,
    clang_triple: &'static str,
    env_key: &'static str,
    cc_key: &'static str,
}

const ABI_TARGETS: &[AbiTarget] = &[
    AbiTarget {
        abi: "arm64-v8a",
        rust_triple: "aarch64-linux-android",
        clang_triple: "aarch64-linux-android",
        env_key: "AARCH64_LINUX_ANDROID",
        cc_key: "aarch64_linux_android",
    },
    AbiTarget {
        abi: "x86_64",
        rust_triple: "x86_64-linux-android",
        clang_triple: "x86_64-linux-android",
        env_key: "X86_64_LINUX_ANDROID",
        cc_key: "x86_64_linux_android",
    },
    AbiTarget {
        abi: "armeabi-v7a",
        rust_triple: "armv7-linux-androideabi",
        clang_triple: "armv7a-linux-androideabi",
        env_key: "ARMV7_LINUX_ANDROIDEABI",
        cc_key: "armv7_linux_androideabi",
    },
    AbiTarget {
        abi: "x86",
        rust_triple: "i686-linux-android",
        clang_triple: "i686-linux-android",
        env_key: "I686_LINUX_ANDROID",
        cc_key: "i686_linux_android",
    },
];

fn host_prebuilt_tag() -> Result<&'static str, String> {
    match (env::consts::OS, env::consts::ARCH) {
        ("linux", "x86_64") => Ok("linux-x86_64"),
        ("macos", _) => Ok("darwin-x86_64"),
        ("windows", "x86_64") => Ok("windows-x86_64"),
        (os, arch) => Err(format!("Unsupported NDK host platform: {os}/{arch}")),
    }
}

fn find_ndk_dir(explicit: Option<&str>, repo_root: &Path) -> Result<PathBuf, String> {
    if let Some(d) = explicit.filter(|s| !s.is_empty()) {
        let p = PathBuf::from(d);
        if p.is_dir() {
            return Ok(p);
        }
    }
    for key in ["ANDROID_NDK_HOME", "ANDROID_NDK_ROOT", "NDK_HOME"] {
        if let Ok(val) = env::var(key) {
            let p = PathBuf::from(val.trim());
            if !val.trim().is_empty() && p.is_dir() {
                return Ok(p);
            }
        }
    }

    let mut sdk_candidates = Vec::new();
    for key in ["ANDROID_SDK_ROOT", "ANDROID_HOME"] {
        if let Ok(val) = env::var(key) {
            if !val.trim().is_empty() {
                sdk_candidates.push(PathBuf::from(val.trim()));
            }
        }
    }
    let local_props = repo_root.join("android/local.properties");
    if let Ok(text) = fs::read_to_string(&local_props) {
        for line in text.lines() {
            if let Some(rest) = line.strip_prefix("sdk.dir=") {
                let raw = rest.trim().replace("\\:", ":").replace("\\\\", "\\");
                if !raw.is_empty() {
                    sdk_candidates.push(PathBuf::from(raw));
                }
            }
        }
    }

    for sdk in sdk_candidates {
        let ndk_root = sdk.join("ndk");
        if ndk_root.is_dir() {
            let mut versions: Vec<PathBuf> = fs::read_dir(&ndk_root)
                .ok()
                .into_iter()
                .flatten()
                .filter_map(|e| e.ok().map(|x| x.path()))
                .filter(|p| p.is_dir())
                .collect();
            versions.sort();
            if let Some(latest) = versions.pop() {
                return Ok(latest);
            }
        }
        let bundle = sdk.join("ndk-bundle");
        if bundle.is_dir() {
            return Ok(bundle);
        }
    }

    Err("Android NDK not found. Set ANDROID_NDK_HOME or ANDROID_SDK_ROOT.".to_string())
}

pub fn build_android_rust(repo_root: &Path, args: &[String]) -> Result<(), String> {
    let mut abis_csv = "arm64-v8a".to_string();
    let mut min_sdk = 26u32;
    let mut profile = "release".to_string();
    let mut jni_libs_dir = repo_root.join("android/app/build/th08-jniLibs");
    let mut th08_src = repo_root.join("android/app/src/main/rust/th08-upstream");
    let mut stage_dir = repo_root.join("android/app/build/th08-rust-src");
    let mut th08_target_dir = repo_root.join("android/app/build/th08-cargo-target");
    let mut core_target_dir = repo_root.join("android/app/build/rust-core-cargo-target");
    let mut ndk_dir_arg: Option<String> = None;
    let mut stage_only = false;

    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--src" => {
                i += 1;
                th08_src = PathBuf::from(args.get(i).ok_or("--src requires a value")?);
            }
            "--stage-dir" => {
                i += 1;
                stage_dir = PathBuf::from(args.get(i).ok_or("--stage-dir requires a value")?);
            }
            "--target-dir" => {
                i += 1;
                th08_target_dir =
                    PathBuf::from(args.get(i).ok_or("--target-dir requires a value")?);
            }
            "--core-target-dir" => {
                i += 1;
                core_target_dir =
                    PathBuf::from(args.get(i).ok_or("--core-target-dir requires a value")?);
            }
            "--out-dir" | "--jni-libs-dir" => {
                i += 1;
                jni_libs_dir = PathBuf::from(args.get(i).ok_or("--out-dir requires a value")?);
            }
            "--ndk" | "--ndk-dir" => {
                i += 1;
                ndk_dir_arg = Some(args.get(i).ok_or("--ndk requires a value")?.clone());
            }
            "--abis" => {
                i += 1;
                abis_csv = args.get(i).ok_or("--abis requires a value")?.clone();
            }
            "--min-sdk" => {
                i += 1;
                min_sdk = args
                    .get(i)
                    .ok_or("--min-sdk requires a value")?
                    .parse()
                    .map_err(|_| "Invalid --min-sdk integer")?;
            }
            "--profile" => {
                i += 1;
                profile = args.get(i).ok_or("--profile requires a value")?.clone();
            }
            "--stage-only" => {
                stage_only = true;
            }
            other => return Err(format!("Unknown build-android-rust flag: {other}")),
        }
        i += 1;
    }

    sync_th08_tree(&th08_src, &stage_dir)?;
    patch_staged_th08_workspace(&stage_dir)?;
    println!("[th08] staged and patched cleanly at {}", stage_dir.display());

    if stage_only {
        return Ok(());
    }

    let cargo = env::var("CARGO").unwrap_or_else(|_| "cargo".to_string());
    let ndk_dir = find_ndk_dir(ndk_dir_arg.as_deref(), repo_root)?;
    let host_tag = host_prebuilt_tag()?;
    let toolchain_bin = ndk_dir
        .join("toolchains/llvm/prebuilt")
        .join(host_tag)
        .join("bin");
    if !toolchain_bin.is_dir() {
        return Err(format!(
            "NDK LLVM toolchain bin not found: {}",
            toolchain_bin.display()
        ));
    }

    let ext = if env::consts::OS == "windows" { ".cmd" } else { "" };
    let ar_ext = if env::consts::OS == "windows" { ".exe" } else { "" };
    let llvm_ar = toolchain_bin.join(format!("llvm-ar{ar_ext}"));
    let llvm_ranlib = toolchain_bin.join(format!("llvm-ranlib{ar_ext}"));
    let llvm_strip = toolchain_bin.join(format!("llvm-strip{ar_ext}"));

    let rust_manifest = repo_root.join("rust/Cargo.toml");
    let staged_th08_manifest = stage_dir.join("Cargo.toml");
    let profile_dir = if profile == "dev" || profile == "debug" {
        "debug"
    } else {
        profile.as_str()
    };

    let abis: Vec<&str> = abis_csv
        .split(',')
        .map(|s| s.trim())
        .filter(|s| !s.is_empty())
        .collect();
    if abis.is_empty() {
        return Err("No ABIs specified for Android Rust build".to_string());
    }

    for abi in abis {
        let target = ABI_TARGETS
            .iter()
            .find(|t| t.abi == abi)
            .ok_or_else(|| format!("Unsupported Android ABI: {abi}"))?;

        let clang = toolchain_bin.join(format!("{}{}-clang{}", target.clang_triple, min_sdk, ext));
        let clangxx =
            toolchain_bin.join(format!("{}{}-clang++{}", target.clang_triple, min_sdk, ext));
        if !clang.is_file() {
            return Err(format!("NDK clang wrapper not found: {}", clang.display()));
        }

        let _ = Command::new("rustup")
            .args(["target", "add", target.rust_triple])
            .status();

        let target_rustflags_key = format!("CARGO_TARGET_{}_RUSTFLAGS", target.env_key);
        let existing_flags = env::var(&target_rustflags_key).unwrap_or_default();
        let page_flag = "-C link-arg=-Wl,-z,max-page-size=16384";
        let page_align_flags = if existing_flags.contains(page_flag) {
            existing_flags
        } else {
            format!("{existing_flags} {page_flag}").trim().to_string()
        };

        let configure_ndk_env = |cmd: &mut Command| {
            cmd.env(format!("CARGO_TARGET_{}_LINKER", target.env_key), &clang)
                .env(format!("CC_{}", target.cc_key), &clang)
                .env(format!("CXX_{}", target.cc_key), &clangxx)
                .env(format!("AR_{}", target.cc_key), &llvm_ar)
                .env(format!("RANLIB_{}", target.cc_key), &llvm_ranlib)
                .env("ANDROID_NDK_HOME", &ndk_dir)
                .env("ANDROID_NDK_ROOT", &ndk_dir)
                .env(&target_rustflags_key, &page_align_flags);
        };

        // 1. Build `libtouhou_rust.so` (`launcher-core`)
        let mut core_cmd = Command::new(&cargo);
        core_cmd
            .arg("build")
            .arg("--manifest-path")
            .arg(&rust_manifest)
            .arg("-p")
            .arg("launcher-core")
            .arg("--lib")
            .arg("--profile")
            .arg(&profile)
            .arg("--target")
            .arg(target.rust_triple)
            .arg("--target-dir")
            .arg(&core_target_dir);
        configure_ndk_env(&mut core_cmd);
        println!(
            "[RustCore] Building libtouhou_rust.so for {} ({}, {})...",
            abi, target.rust_triple, profile
        );
        let status = core_cmd
            .status()
            .map_err(|e| format!("Failed invoking cargo for launcher-core: {e}"))?;
        if !status.success() {
            return Err(format!("cargo build failed for launcher-core ({abi})"));
        }

        // 2. Build `libth08.so` (`th08` from staged workspace)
        let mut th08_cmd = Command::new(&cargo);
        th08_cmd
            .arg("build")
            .arg("--locked")
            .arg("--manifest-path")
            .arg(&staged_th08_manifest)
            .arg("--profile")
            .arg(&profile)
            .arg("--lib")
            .arg("-p")
            .arg("th08")
            .arg("--target")
            .arg(target.rust_triple)
            .arg("--target-dir")
            .arg(&th08_target_dir);
        configure_ndk_env(&mut th08_cmd);
        println!(
            "[th08] Building libth08.so for {} ({}, {})...",
            abi, target.rust_triple, profile
        );
        let status = th08_cmd
            .status()
            .map_err(|e| format!("Failed invoking cargo for th08: {e}"))?;
        if !status.success() {
            return Err(format!("cargo build failed for libth08.so ({abi})"));
        }

        let out_abi_dir = jni_libs_dir.join(abi);
        fs::create_dir_all(&out_abi_dir)
            .map_err(|e| format!("Failed creating {}: {e}", out_abi_dir.display()))?;

        let built_core = core_target_dir
            .join(target.rust_triple)
            .join(profile_dir)
            .join("libtouhou_rust.so");
        let built_th08 = th08_target_dir
            .join(target.rust_triple)
            .join(profile_dir)
            .join("libth08.so");

        let dst_core = out_abi_dir.join("libtouhou_rust.so");
        let dst_th08 = out_abi_dir.join("libth08.so");
        fs::copy(&built_core, &dst_core)
            .map_err(|e| format!("Failed copying libtouhou_rust.so: {e}"))?;
        fs::copy(&built_th08, &dst_th08)
            .map_err(|e| format!("Failed copying libth08.so: {e}"))?;

        if llvm_strip.is_file() {
            for dst in [&dst_core, &dst_th08] {
                let st = Command::new(&llvm_strip)
                    .args(["--strip-debug"])
                    .arg(dst)
                    .status()
                    .map_err(|e| format!("Failed running llvm-strip on {}: {e}", dst.display()))?;
                if !st.success() {
                    return Err(format!("llvm-strip failed on {}", dst.display()));
                }
            }
        }
        println!(
            "[rust] staged {} and {}",
            dst_core.display(),
            dst_th08.display()
        );
    }

    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn stages_and_patches_pinned_th08_upstream_idempotently() {
        let repo_root = Path::new(env!("CARGO_MANIFEST_DIR"))
            .parent()
            .unwrap()
            .parent()
            .unwrap();
        let src = repo_root.join("android/app/src/main/rust/th08-upstream");
        if !src.join("Cargo.toml").is_file() {
            return;
        }
        let stage = std::env::temp_dir().join(format!(
            "touhou-th08-stage-test-{}",
            std::process::id()
        ));
        let _ = fs::remove_dir_all(&stage);

        let args = vec![
            "--src".to_string(),
            src.to_string_lossy().into_owned(),
            "--stage-dir".to_string(),
            stage.to_string_lossy().into_owned(),
            "--stage-only".to_string(),
        ];
        build_android_rust(repo_root, &args).expect("first stage-only run");
        // Second run must also succeed idempotently
        patch_staged_th08_workspace(&stage).expect("idempotent re-patch");

        let lib_rs = fs::read_to_string(stage.join("src/lib.rs")).unwrap();
        let gameimport_rs = fs::read_to_string(stage.join("src/gameimport.rs")).unwrap();
        let translations_rs = fs::read_to_string(stage.join("src/translations.rs")).unwrap();
        assert!(gameimport_rs.contains("Java_org_touhou_android_Th08BoardNative_setKey"));
        assert!(translations_rs.contains("Java_org_touhou_android_Th08PatchNative_call"));
        assert!(lib_rs.contains(".join(\"games\").join(\"th08\")"));
        assert!(lib_rs.contains(".join(\"saves\").join(\"th08\")"));

        let _ = fs::remove_dir_all(&stage);
    }
}
