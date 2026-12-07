//! Pure-`std` Rust implementation of `AppUpdater`:
//! - `SemVer` (strict stable release tags + loose installed `versionName` parsing + monotonic `versionCode`)
//! - Trusted GitHub HTTPS URL & 64-hex SHA-256 validators + constant-time SHA-256 comparison
//! - Streaming file SHA-256 & `ApkIntegrityVerifier`
//! - `SHA256SUMS.txt`, `update-manifest.json`, and GitHub Releases API JSON parser
//! - Human-readable byte formatting

use std::collections::{HashMap, HashSet};
use std::fs::File;
use std::io::BufReader;
use std::path::Path;
use touhou_cp932::crypto::{
    constant_time_sha256_hex_eq, hex_encode, is_valid_sha256_hex, sha256_reader,
};
use touhou_cp932::json::{JsonNumber, JsonValue};

pub const MAX_APK_BYTES: i64 = 512 * 1024 * 1024;
pub const MANIFEST_ASSET_NAME: &str = "update-manifest.json";
pub const CHECKSUMS_ASSET_NAME: &str = "SHA256SUMS.txt";

pub const TRUSTED_DOWNLOAD_HOSTS: &[&str] = &[
    "github.com",
    "api.github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "github-releases.githubusercontent.com",
];

pub const PREFERRED_APK_NAMES: &[&str] = &[
    "TH Android Launcher.apk",
    "TH.Android.Launcher.apk",
    "TH-Android-Launcher.apk",
    "Touhou-Native-Android-Universal.apk",
];

#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub struct SemVer {
    pub major: i32,
    pub minor: i32,
    pub patch: i32,
}

impl SemVer {
    pub fn to_version_code(self) -> i64 {
        (self.major as i64) * 10_000 + (self.minor as i64) * 100 + (self.patch as i64)
    }

    pub fn as_string(self) -> String {
        format!("{}.{}.{}", self.major, self.minor, self.patch)
    }

    fn parse_uint_no_leading_zero(seg: &str) -> Option<i32> {
        if seg.is_empty() || (seg.len() > 1 && seg.starts_with('0')) {
            return None;
        }
        if !seg.bytes().all(|b| b.is_ascii_digit()) {
            return None;
        }
        seg.parse::<i32>().ok()
    }

    pub fn parse_stable(raw: &str) -> Option<Self> {
        let s = raw.trim();
        if s.is_empty() {
            return None;
        }
        let body = s.strip_prefix('v').unwrap_or(s);
        let mut parts = body.split('.');
        let major = Self::parse_uint_no_leading_zero(parts.next()?)?;
        let minor = Self::parse_uint_no_leading_zero(parts.next()?)?;
        let patch = Self::parse_uint_no_leading_zero(parts.next()?)?;
        if parts.next().is_some() {
            return None;
        }
        Some(Self {
            major,
            minor,
            patch,
        })
    }

    pub fn parse_installed(raw: &str) -> Option<Self> {
        let s = raw.trim();
        if s.is_empty() {
            return None;
        }
        let body = s.strip_prefix('v').unwrap_or(s);
        let core = match body.find(['-', '+']) {
            Some(idx) => &body[..idx],
            None => body,
        };
        Self::parse_stable(core)
    }
}

pub fn is_trusted_https_url(raw_url: &str) -> bool {
    let trimmed = raw_url.trim();
    if trimmed.is_empty() || trimmed.bytes().any(|b| b.is_ascii_whitespace() || b < 0x21) {
        return false;
    }
    let rest = match trimmed.get(0..8) {
        Some(prefix) if prefix.eq_ignore_ascii_case("https://") => &trimmed[8..],
        _ => return false,
    };
    let authority_end = rest.find(['/', '?', '#']).unwrap_or(rest.len());
    let authority = &rest[..authority_end];
    if authority.is_empty() || authority.contains('@') {
        return false;
    }
    let host = match authority.split_once(':') {
        Some((h, port)) => {
            if port.is_empty() || !port.bytes().all(|b| b.is_ascii_digit()) {
                return false;
            }
            h
        }
        None => authority,
    };
    let lower_host = host.to_ascii_lowercase();
    TRUSTED_DOWNLOAD_HOSTS.contains(&lower_host.as_str())
}

pub fn parse_sha256_sums(content: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    for raw_line in content.lines() {
        let line = raw_line.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let mut iter = line.char_indices();
        let mut ws_start = None;
        for (idx, ch) in &mut iter {
            if ch.is_whitespace() {
                ws_start = Some(idx);
                break;
            }
        }
        let split_at = match ws_start {
            Some(s) => s,
            None => continue,
        };
        let hash = line[..split_at].to_ascii_lowercase();
        let rest = line[split_at..].trim_start();
        let cleaned = rest.strip_prefix('*').unwrap_or(rest);
        let file_name = cleaned.rsplit('/').next().unwrap_or(cleaned);
        if is_valid_sha256_hex(&hash) && !file_name.is_empty() {
            if let Some(existing) = out.iter_mut().find(|(k, _)| k == file_name) {
                existing.1 = hash;
            } else {
                out.push((file_name.to_string(), hash));
            }
        }
    }
    out
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct UpdateRelease {
    pub version: SemVer,
    pub version_code: Option<i64>,
    pub apk_name: String,
    pub apk_url: String,
    pub sha256: String,
    pub size_bytes: i64,
    pub release_notes: String,
    pub html_url: String,
}

impl UpdateRelease {
    pub fn is_newer_than(&self, installed: SemVer, installed_vc: i64) -> bool {
        if self.version <= installed {
            return false;
        }
        if let Some(vc) = self.version_code {
            if vc <= installed_vc {
                return false;
            }
        }
        true
    }

    pub fn to_json(&self) -> JsonValue {
        JsonValue::Object(vec![
            (
                "versionName".to_string(),
                JsonValue::Str(self.version.as_string()),
            ),
            (
                "versionCode".to_string(),
                match self.version_code {
                    Some(vc) => JsonValue::Number(JsonNumber::Int(vc)),
                    None => JsonValue::Null,
                },
            ),
            ("apkName".to_string(), JsonValue::Str(self.apk_name.clone())),
            ("apkUrl".to_string(), JsonValue::Str(self.apk_url.clone())),
            ("sha256".to_string(), JsonValue::Str(self.sha256.clone())),
            (
                "sizeBytes".to_string(),
                JsonValue::Number(JsonNumber::Int(self.size_bytes)),
            ),
            (
                "releaseNotes".to_string(),
                JsonValue::Str(self.release_notes.clone()),
            ),
            ("htmlUrl".to_string(), JsonValue::Str(self.html_url.clone())),
        ])
    }
}

pub fn parse_manifest_json(
    manifest_json: &str,
    fallback_notes: &str,
    fallback_html_url: &str,
) -> Option<UpdateRelease> {
    let obj = JsonValue::parse(manifest_json).ok()?;
    let ver = SemVer::parse_stable(obj.get_str("versionName")?)?;
    let apk_name = obj.get_str("apkName")?.trim().to_string();
    let apk_url = obj.get_str("apkUrl")?.trim().to_string();
    let sha256 = obj.get_str("sha256")?.trim().to_ascii_lowercase();
    let size_bytes = obj.get_i64("sizeBytes")?;
    if !apk_name.to_ascii_lowercase().ends_with(".apk") {
        return None;
    }
    if !is_trusted_https_url(&apk_url) || !is_valid_sha256_hex(&sha256) {
        return None;
    }
    if size_bytes <= 0 || size_bytes > MAX_APK_BYTES {
        return None;
    }
    let vc = match obj.get("versionCode") {
        None | Some(JsonValue::Null) => None,
        Some(v) => v.as_i64().filter(|&c| c > 0),
    };
    let notes_raw = obj.get_str("releaseNotes").unwrap_or("").trim();
    let notes = if notes_raw.is_empty() {
        fallback_notes.trim().to_string()
    } else {
        notes_raw.to_string()
    };
    let html_raw = obj.get_str("htmlUrl").unwrap_or("").trim();
    let html_url = if html_raw.is_empty() {
        fallback_html_url.trim().to_string()
    } else {
        html_raw.to_string()
    };

    Some(UpdateRelease {
        version: ver,
        version_code: vc,
        apk_name,
        apk_url,
        sha256,
        size_bytes,
        release_notes: notes,
        html_url,
    })
}

pub fn find_latest_stable_update(
    releases_array_json: &str,
    installed_version: SemVer,
    installed_version_code: i64,
    mut fetch_text: impl FnMut(&str) -> Option<String>,
) -> Option<UpdateRelease> {
    let parsed = JsonValue::parse(releases_array_json).ok()?;
    let array = parsed.as_array()?;
    let mut best: Option<UpdateRelease> = None;

    for rel in array {
        if rel.get_bool("draft").unwrap_or(false) || rel.get_bool("prerelease").unwrap_or(false) {
            continue;
        }
        let tag_version = match rel.get_str("tag_name").and_then(SemVer::parse_stable) {
            Some(v) => v,
            None => continue,
        };
        if tag_version <= installed_version {
            continue;
        }
        if let Some(ref b) = best {
            if tag_version <= b.version {
                continue;
            }
        }

        let assets = match rel.get_array("assets") {
            Some(a) => a,
            None => continue,
        };
        let release_notes = rel.get_str("body").unwrap_or("").trim().to_string();
        let html_url = rel.get_str("html_url").unwrap_or("").trim().to_string();

        let mut manifest_url: Option<String> = None;
        let mut checksums_url: Option<String> = None;
        let mut apk_name: Option<String> = None;
        let mut apk_url: Option<String> = None;
        let mut apk_size: i64 = -1;

        for asset in assets {
            let name = asset.get_str("name").unwrap_or("").trim();
            let url = asset.get_str("browser_download_url").unwrap_or("").trim();
            let size = asset.get_i64("size").unwrap_or(-1);
            if !is_trusted_https_url(url) {
                continue;
            }
            if name == MANIFEST_ASSET_NAME {
                manifest_url = Some(url.to_string());
            } else if name == CHECKSUMS_ASSET_NAME {
                checksums_url = Some(url.to_string());
            } else if PREFERRED_APK_NAMES.contains(&name)
                || (apk_url.is_none() && name.to_ascii_lowercase().ends_with(".apk"))
            {
                apk_name = Some(name.to_string());
                apk_url = Some(url.to_string());
                apk_size = size;
            }
        }

        let (apk_name, apk_url) = match (apk_name, apk_url) {
            (Some(n), Some(u)) if apk_size > 0 && apk_size <= MAX_APK_BYTES => (n, u),
            _ => continue,
        };

        let mut candidate: Option<UpdateRelease> = None;
        if let Some(ref murl) = manifest_url {
            if let Some(body) = fetch_text(murl) {
                if let Some(p) = parse_manifest_json(&body, &release_notes, &html_url) {
                    if p.version == tag_version && p.apk_name == apk_name {
                        candidate = Some(p);
                    }
                }
            }
        }

        if candidate.is_none() {
            if let Some(ref surl) = checksums_url {
                if let Some(sums_body) = fetch_text(surl) {
                    let map: HashMap<String, String> =
                        parse_sha256_sums(&sums_body).into_iter().collect();
                    if let Some(expected_sha) = map.get(&apk_name) {
                        candidate = Some(UpdateRelease {
                            version: tag_version,
                            version_code: Some(tag_version.to_version_code()),
                            apk_name,
                            apk_url,
                            sha256: expected_sha.clone(),
                            size_bytes: apk_size,
                            release_notes,
                            html_url,
                        });
                    }
                }
            }
        }

        if let Some(cand) = candidate {
            if cand.is_newer_than(installed_version, installed_version_code)
                && best.as_ref().map(|b| cand.version > b.version).unwrap_or(true)
            {
                best = Some(cand);
            }
        }
    }

    best
}

pub fn compute_file_sha256(path: &Path) -> Result<String, String> {
    let f = File::open(path).map_err(|e| format!("Failed opening {}: {e}", path.display()))?;
    let mut reader = BufReader::new(f);
    let digest =
        sha256_reader(&mut reader).map_err(|e| format!("Failed reading {}: {e}", path.display()))?;
    Ok(hex_encode(&digest))
}

pub fn verify_downloaded_apk_metadata(
    apk_path: &Path,
    expected_sha256: &str,
    installed_pkg: Option<&str>,
    installed_vc: i64,
    installed_certs: &[String],
    archive_pkg: Option<&str>,
    archive_vc: i64,
    archive_certs: &[String],
) -> Result<(), String> {
    let meta = match std::fs::metadata(apk_path) {
        Ok(m) if m.is_file() && m.len() > 0 => m,
        _ => return Err("Downloaded APK file is missing or empty.".to_string()),
    };
    if meta.len() as i64 > MAX_APK_BYTES {
        return Err("Downloaded APK exceeds the maximum allowed size.".to_string());
    }
    if !is_valid_sha256_hex(expected_sha256) {
        return Err("Release checksum metadata is invalid.".to_string());
    }
    let actual_sha =
        compute_file_sha256(apk_path).map_err(|_| "Could not compute APK checksum.".to_string())?;
    if !constant_time_sha256_hex_eq(&actual_sha, expected_sha256) {
        return Err("Downloaded APK checksum mismatch.".to_string());
    }

    let inst_pkg =
        installed_pkg.ok_or_else(|| "Could not read installed app signature.".to_string())?;
    if installed_certs.is_empty() {
        return Err("Installed app has no readable signing certificates.".to_string());
    }
    let arch_pkg =
        archive_pkg.ok_or_else(|| "Downloaded file is not a valid Android package.".to_string())?;
    if arch_pkg != inst_pkg {
        return Err(format!(
            "APK package ID mismatch (expected {inst_pkg}, got {arch_pkg})."
        ));
    }
    if archive_vc <= installed_vc {
        return Err(format!(
            "APK versionCode ({archive_vc}) is not newer than installed ({installed_vc})."
        ));
    }
    if archive_certs.is_empty() {
        return Err("Downloaded APK has no readable signing certificates.".to_string());
    }
    let inst_set: HashSet<&str> = installed_certs.iter().map(|s| s.as_str()).collect();
    if !archive_certs.iter().any(|c| inst_set.contains(c.as_str())) {
        return Err(
            "Downloaded APK signing certificate does not match the installed app.".to_string(),
        );
    }
    Ok(())
}

pub fn format_bytes_human(bytes: i64) -> String {
    if bytes < 0 {
        return "Unknown size".to_string();
    }
    let kb = 1024.0;
    let mb = kb * 1024.0;
    let gb = mb * 1024.0;
    let b = bytes as f64;
    if b >= gb {
        format!("{:.2} GB", b / gb)
    } else if b >= mb {
        format!("{:.1} MB", b / mb)
    } else if b >= kb {
        format!("{:.0} KB", b / kb)
    } else {
        format!("{bytes} B")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn semver_url_and_manifest_validation_enforce_strict_rules() {
        assert_eq!(
            SemVer::parse_stable("v1.2.3"),
            Some(SemVer {
                major: 1,
                minor: 2,
                patch: 3
            })
        );
        assert_eq!(SemVer::parse_stable("1.2.3-rc.1"), None);
        assert_eq!(
            SemVer::parse_installed("0.2.0-phase3-debug"),
            Some(SemVer {
                major: 0,
                minor: 2,
                patch: 0
            })
        );
        assert_eq!(
            SemVer {
                major: 1,
                minor: 2,
                patch: 3
            }
            .to_version_code(),
            10203
        );

        assert!(is_trusted_https_url(
            "https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.0.0/app.apk"
        ));
        assert!(!is_trusted_https_url("http://github.com/app.apk"));
        assert!(!is_trusted_https_url("https://evil.example.com/app.apk"));

        let sums = "# comment\n0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef  *TH Android Launcher.apk\n";
        let parsed_sums = parse_sha256_sums(sums);
        assert_eq!(parsed_sums.len(), 1);
        assert_eq!(parsed_sums[0].0, "TH Android Launcher.apk");
    }
}
