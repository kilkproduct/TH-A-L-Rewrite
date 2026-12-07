//! Pure-`std` replacement for `scripts/load-signing-keystore.py` and the release manifest step.

use std::env;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::Command;
use touhou_cp932::crypto::{base64_decode_strict, sha256_hex};
use touhou_cp932::json::{JsonNumber, JsonValue};

#[cfg(unix)]
use std::os::unix::fs::PermissionsExt;

const KEYSTORE_MAGIC_PREFIXES: &[&[u8]] = &[
    b"\xfe\xed\xfe\xed", // JKS
    b"\xce\xce\xce\xce", // JCEKS
    b"\x30\x82",         // PKCS12 (DER SEQUENCE, 2-byte length)
    b"\x30\x80",         // PKCS12 (BER indefinite-length SEQUENCE)
    b"\x30\x83",         // PKCS12 (DER SEQUENCE, 3-byte length)
    b"\x30\x84",         // PKCS12 (DER SEQUENCE, 4-byte length)
];

#[derive(Debug)]
struct KeystoreError {
    title: &'static str,
    message: String,
}

impl KeystoreError {
    fn new(title: &'static str, message: impl Into<String>) -> Self {
        Self {
            title,
            message: message.into(),
        }
    }
}

fn emit_error(title: &str, message: &str) {
    eprintln!("::error title={title}::{message}");
}

fn emit_warning(title: &str, message: &str) {
    eprintln!("::warning title={title}::{message}");
}

fn emit_mask(secret: &str) {
    if !secret.is_empty() {
        println!("::add-mask::{secret}");
    }
}

fn write_kv(path_opt: Option<&str>, pairs: &[(&str, &str)]) -> Result<(), String> {
    let Some(path) = path_opt.filter(|p| !p.is_empty()) else {
        return Ok(());
    };
    let mut file = OpenOptions::new()
        .create(true)
        .append(true)
        .open(path)
        .map_err(|e| format!("Failed opening {path}: {e}"))?;
    for &(key, value) in pairs {
        if value.contains('\n') || value.contains('\r') {
            return Err(format!("Refusing to write multiline value for {key}"));
        }
        writeln!(file, "{key}={value}").map_err(|e| format!("Failed writing to {path}: {e}"))?;
    }
    Ok(())
}

pub fn decode_keystore_bytes(raw_b64: &str) -> Result<Vec<u8>, String> {
    decode_keystore_b64(raw_b64, "ANDROID_KEYSTORE_BASE64").map_err(|e| e.message)
}

fn decode_keystore_b64(raw: &str, secret_name: &str) -> Result<Vec<u8>, KeystoreError> {
    let mut trimmed = raw.trim_start_matches('\u{feff}').trim();
    if trimmed.len() >= 2
        && ((trimmed.starts_with('\'') && trimmed.ends_with('\''))
            || (trimmed.starts_with('"') && trimmed.ends_with('"')))
    {
        trimmed = &trimmed[1..trimmed.len() - 1];
    }
    let mut cleaned = String::with_capacity(trimmed.len());
    for ch in trimmed.chars() {
        if ch.is_whitespace() || matches!(ch, '\u{00a0}' | '\u{200b}' | '\u{feff}') {
            continue;
        }
        match ch {
            '-' => cleaned.push('+'),
            '_' => cleaned.push('/'),
            other => cleaned.push(other),
        }
    }
    if cleaned.is_empty() {
        return Err(KeystoreError::new(
            "Signing keystore empty",
            format!("{secret_name} is empty after trimming whitespace."),
        ));
    }

    let invalid_count = cleaned
        .chars()
        .filter(|c| !matches!(c, 'A'..='Z' | 'a'..='z' | '0'..='9' | '+' | '/' | '='))
        .count();
    if invalid_count > 0 {
        return Err(KeystoreError::new(
            "Invalid signing keystore base64",
            format!(
                "{secret_name} contains {invalid_count} non-base64 character(s) (cleaned length {}). \
                 Re-encode the .jks file with 'base64 -w 0 <keystore.jks>' and paste the entire text.",
                cleaned.len()
            ),
        ));
    }

    let rem = cleaned.len() % 4;
    if rem == 1 {
        return Err(KeystoreError::new(
            "Truncated signing keystore base64",
            format!(
                "{secret_name} has invalid base64 length ({}, mod 4 == 1). \
                 The copied text appears truncated; copy the entire base64 string again.",
                cleaned.len()
            ),
        ));
    }
    if rem == 2 || rem == 3 {
        for _ in 0..(4 - rem) {
            cleaned.push('=');
        }
    }

    let data = base64_decode_strict(&cleaned).map_err(|_| {
        KeystoreError::new(
            "Invalid signing keystore base64",
            format!(
                "{secret_name} could not be decoded as base64 (cleaned length {}).",
                cleaned.len()
            ),
        )
    })?;

    let valid_magic = KEYSTORE_MAGIC_PREFIXES
        .iter()
        .any(|prefix| data.starts_with(prefix));
    if data.len() < 64 || !valid_magic {
        return Err(KeystoreError::new(
            "Invalid signing keystore file",
            format!(
                "Decoded {secret_name} ({} bytes) is not a valid JKS or PKCS12 keystore. \
                 Make sure you base64-encoded the .jks/.keystore file itself.",
                data.len()
            ),
        ));
    }
    Ok(data)
}

fn unique_non_empty(values: Vec<String>) -> Vec<String> {
    let mut out = Vec::new();
    for v in values {
        if !v.is_empty() && !out.contains(&v) {
            out.push(v);
        }
    }
    out
}

fn run_keytool(args: &[&str], extra_env: &[(&str, &str)]) -> Result<(bool, String, String), KeystoreError> {
    let mut cmd = Command::new("keytool");
    cmd.args(args);
    for &(k, v) in extra_env {
        cmd.env(k, v);
    }
    let out = cmd.output().map_err(|e| {
        KeystoreError::new(
            "keytool execution failed",
            format!("Failed running keytool: {e}"),
        )
    })?;
    Ok((
        out.status.success(),
        String::from_utf8_lossy(&out.stdout).into_owned(),
        String::from_utf8_lossy(&out.stderr).into_owned(),
    ))
}

fn parse_private_key_aliases(keytool_output: &str) -> Vec<String> {
    let mut aliases = Vec::new();
    for line in keytool_output.lines() {
        if line.contains("PrivateKeyEntry") {
            if let Some((alias, _)) = line.split_once(',') {
                let a = alias.trim();
                if !a.is_empty() {
                    aliases.push(a.to_string());
                }
            }
        }
    }
    aliases
}

fn verify_keystore(
    keystore_path: &Path,
    raw_storepass: &str,
    raw_alias: &str,
    raw_keypass: &str,
    label: &str,
) -> Result<(String, String, String), KeystoreError> {
    let storepass_candidates = unique_non_empty(vec![
        raw_storepass.to_string(),
        raw_storepass.trim_end_matches(&['\r', '\n'][..]).to_string(),
        raw_storepass.trim().to_string(),
        raw_keypass.to_string(),
        raw_keypass.trim().to_string(),
    ]);
    if storepass_candidates.is_empty() {
        return Err(KeystoreError::new(
            "Missing keystore password",
            format!("Keystore password for {label} is empty."),
        ));
    }

    let ks_str = keystore_path.to_string_lossy().into_owned();
    let mut working_storepass = None;
    let mut list_output = String::new();
    let mut last_err = String::new();

    for cand in &storepass_candidates {
        let (ok, stdout, stderr) = run_keytool(
            &["-list", "-keystore", &ks_str, "-storepass:env", "KT_STOREPASS"],
            &[("KT_STOREPASS", cand.as_str())],
        )?;
        if ok {
            working_storepass = Some(cand.clone());
            list_output = stdout;
            break;
        }
        let combined = if !stderr.trim().is_empty() {
            stderr.trim()
        } else {
            stdout.trim()
        };
        if let Some(line) = combined.lines().last() {
            last_err = line.chars().take(160).collect();
        }
    }

    let Some(storepass) = working_storepass else {
        return Err(KeystoreError::new(
            "Keystore password rejected",
            format!(
                "Could not open {label} keystore with ANDROID_KEYSTORE_PASSWORD. Last keytool detail: {last_err}"
            ),
        ));
    };

    let aliases = parse_private_key_aliases(&list_output);
    if aliases.is_empty() {
        return Err(KeystoreError::new(
            "No signing key in keystore",
            format!("{label} keystore opened successfully but contains no PrivateKeyEntry."),
        ));
    }

    let trimmed_alias = raw_alias.trim();
    let matched_alias = if !trimmed_alias.is_empty() {
        aliases
            .iter()
            .find(|a| a.eq_ignore_ascii_case(trimmed_alias))
            .cloned()
    } else {
        None
    };
    let alias = match matched_alias {
        Some(a) => a,
        None if aliases.len() == 1 => {
            println!("Notice: keystore contains a single PrivateKeyEntry; using it automatically.");
            aliases[0].clone()
        }
        None => {
            return Err(KeystoreError::new(
                "Signing key alias not found",
                format!(
                    "ANDROID_KEY_ALIAS did not match any of the {} PrivateKeyEntry aliases in {label} keystore.",
                    aliases.len()
                ),
            ));
        }
    };

    let keypass_candidates = unique_non_empty(vec![
        raw_keypass.to_string(),
        raw_keypass.trim_end_matches(&['\r', '\n'][..]).to_string(),
        raw_keypass.trim().to_string(),
        storepass.clone(),
    ]);
    let probe_p12 = keystore_path
        .parent()
        .unwrap_or_else(|| Path::new("."))
        .join(".probe-unlock.p12");
    let probe_str = probe_p12.to_string_lossy().into_owned();
    let mut working_keypass = None;

    for cand in &keypass_candidates {
        let _ = fs::remove_file(&probe_p12);
        let (ok, _, _) = run_keytool(
            &[
                "-importkeystore",
                "-srckeystore",
                &ks_str,
                "-srcstorepass:env",
                "KT_STOREPASS",
                "-srcalias",
                &alias,
                "-srckeypass:env",
                "KT_KEYPASS",
                "-destkeystore",
                &probe_str,
                "-deststoretype",
                "PKCS12",
                "-deststorepass:env",
                "KT_DESTPASS",
                "-destkeypass:env",
                "KT_DESTPASS",
                "-noprompt",
            ],
            &[
                ("KT_STOREPASS", storepass.as_str()),
                ("KT_KEYPASS", cand.as_str()),
                ("KT_DESTPASS", "probe-ephemeral-pass"),
            ],
        )?;
        let _ = fs::remove_file(&probe_p12);
        if ok {
            working_keypass = Some(cand.clone());
            break;
        }
    }

    let Some(keypass) = working_keypass else {
        return Err(KeystoreError::new(
            "Signing key password rejected",
            format!(
                "Opened {label} keystore and found the key entry, but ANDROID_KEY_PASSWORD could not unlock the private key."
            ),
        ));
    };

    Ok((storepass, alias, keypass))
}

pub fn run_load_signing_keystore_cli(args: &[String]) -> Result<(), String> {
    let mut required: Option<bool> = None;
    let mut output_dir_arg: Option<String> = None;

    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--required" => required = Some(true),
            "--optional" => required = Some(false),
            "--output-dir" => {
                i += 1;
                output_dir_arg = Some(
                    args.get(i)
                        .ok_or("--output-dir requires a value")?
                        .clone(),
                );
            }
            other => return Err(format!("Unknown load-signing-keystore flag: {other}")),
        }
        i += 1;
    }
    let is_required = required.unwrap_or(true);

    let out_dir = match output_dir_arg.filter(|s| !s.is_empty()) {
        Some(d) => PathBuf::from(d),
        None => {
            let tmp = env::var("RUNNER_TEMP").unwrap_or_else(|_| "/tmp".to_string());
            PathBuf::from(tmp).join("signing")
        }
    };
    fs::create_dir_all(&out_dir)
        .map_err(|e| format!("Failed creating {}: {e}", out_dir.display()))?;
    #[cfg(unix)]
    let _ = fs::set_permissions(&out_dir, fs::Permissions::from_mode(0o700));

    let gh_output = env::var("GITHUB_OUTPUT").ok();
    let gh_env = env::var("GITHUB_ENV").ok();

    let rel_b64 = env::var("ANDROID_KEYSTORE_BASE64").unwrap_or_default();
    let rel_storepass = env::var("ANDROID_KEYSTORE_PASSWORD").unwrap_or_default();
    let rel_alias = env::var("ANDROID_KEY_ALIAS").unwrap_or_default();
    let rel_keypass = env::var("ANDROID_KEY_PASSWORD").unwrap_or_default();

    let dbg_b64 = env::var("ANDROID_DEBUG_KEYSTORE_BASE64").unwrap_or_default();
    let dbg_storepass = env::var("ANDROID_DEBUG_KEYSTORE_PASSWORD")
        .ok()
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "android".to_string());
    let dbg_alias = env::var("ANDROID_DEBUG_KEY_ALIAS")
        .ok()
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| "touhou-debug".to_string());
    let dbg_keypass = env::var("ANDROID_DEBUG_KEY_PASSWORD")
        .ok()
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| dbg_storepass.clone());

    let attempt = || -> Result<bool, KeystoreError> {
        if !rel_b64.trim().is_empty() {
            if rel_storepass.trim().is_empty() && rel_keypass.trim().is_empty() {
                return Err(KeystoreError::new(
                    "Missing ANDROID_KEYSTORE_PASSWORD",
                    "ANDROID_KEYSTORE_BASE64 is set, so ANDROID_KEYSTORE_PASSWORD must also be set in repository Secrets.",
                ));
            }
            let data = decode_keystore_b64(&rel_b64, "ANDROID_KEYSTORE_BASE64")?;
            let ks_path = out_dir.join("th-android-launcher-release.jks");
            fs::write(&ks_path, &data)
                .map_err(|e| KeystoreError::new("Keystore write failed", e.to_string()))?;
            #[cfg(unix)]
            let _ = fs::set_permissions(&ks_path, fs::Permissions::from_mode(0o600));

            let (storepass, alias, keypass) =
                verify_keystore(&ks_path, &rel_storepass, &rel_alias, &rel_keypass, "release")?;
            emit_mask(&storepass);
            emit_mask(&keypass);
            let ks_str = ks_path.to_string_lossy().into_owned();
            write_kv(
                gh_env.as_deref(),
                &[
                    ("VERIFIED_KEYSTORE_PASSWORD", &storepass),
                    ("VERIFIED_KEY_PASSWORD", &keypass),
                ],
            )
            .map_err(|e| KeystoreError::new("GITHUB_ENV write failed", e))?;
            write_kv(
                gh_output.as_deref(),
                &[
                    ("mode", "release"),
                    ("keystore_path", &ks_str),
                    ("key_alias", &alias),
                ],
            )
            .map_err(|e| KeystoreError::new("GITHUB_OUTPUT write failed", e))?;
            println!(
                "Loaded and verified release signing keystore ({} bytes).",
                data.len()
            );
            return Ok(true);
        }

        if !dbg_b64.trim().is_empty() {
            let data = decode_keystore_b64(&dbg_b64, "ANDROID_DEBUG_KEYSTORE_BASE64")?;
            let ks_path = out_dir.join("th-android-launcher-debug.jks");
            fs::write(&ks_path, &data)
                .map_err(|e| KeystoreError::new("Keystore write failed", e.to_string()))?;
            #[cfg(unix)]
            let _ = fs::set_permissions(&ks_path, fs::Permissions::from_mode(0o600));

            let (storepass, alias, keypass) =
                verify_keystore(&ks_path, &dbg_storepass, &dbg_alias, &dbg_keypass, "debug")?;
            emit_mask(&storepass);
            emit_mask(&keypass);
            let ks_str = ks_path.to_string_lossy().into_owned();
            write_kv(
                gh_env.as_deref(),
                &[
                    ("VERIFIED_KEYSTORE_PASSWORD", &storepass),
                    ("VERIFIED_KEY_PASSWORD", &keypass),
                ],
            )
            .map_err(|e| KeystoreError::new("GITHUB_ENV write failed", e))?;
            write_kv(
                gh_output.as_deref(),
                &[
                    ("mode", "debug"),
                    ("keystore_path", &ks_str),
                    ("key_alias", &alias),
                ],
            )
            .map_err(|e| KeystoreError::new("GITHUB_OUTPUT write failed", e))?;
            println!(
                "Loaded and verified persistent debug signing keystore ({} bytes).",
                data.len()
            );
            return Ok(true);
        }

        Ok(false)
    };

    match attempt() {
        Ok(true) => Ok(()),
        Ok(false) => {
            if is_required {
                let msg = "Configure ANDROID_KEYSTORE_BASE64 and ANDROID_KEYSTORE_PASSWORD \
                           (plus ANDROID_KEY_ALIAS and ANDROID_KEY_PASSWORD) in GitHub Settings -> \
                           Secrets and variables -> Actions before running a release.";
                emit_error("Missing signing keystore secrets", msg);
                Err(msg.to_string())
            } else {
                write_kv(
                    gh_output.as_deref(),
                    &[("mode", "ephemeral"), ("keystore_path", ""), ("key_alias", "")],
                )?;
                println!(
                    "No persistent signing secrets set; falling back to ephemeral debug keystore."
                );
                Ok(())
            }
        }
        Err(err) => {
            if is_required {
                emit_error(err.title, &err.message);
                Err(err.message)
            } else {
                emit_warning(
                    err.title,
                    &format!(
                        "{} Falling back to ephemeral debug keystore for CI build.",
                        err.message
                    ),
                );
                write_kv(
                    gh_output.as_deref(),
                    &[("mode", "ephemeral"), ("keystore_path", ""), ("key_alias", "")],
                )?;
                Ok(())
            }
        }
    }
}

/// Formats a Unix epoch timestamp (UTC) as ISO-8601 `YYYY-MM-DDTHH:MM:SSZ` using Howard Hinnant's
/// civil-from-days algorithm.
pub fn format_utc_iso8601(epoch_secs: u64) -> String {
    let days = (epoch_secs / 86_400) as i64;
    let secs_of_day = epoch_secs % 86_400;
    let hour = secs_of_day / 3600;
    let minute = (secs_of_day % 3600) / 60;
    let second = secs_of_day % 60;

    let z = days + 719_468;
    let era = if z >= 0 { z } else { z - 146_096 } / 146_097;
    let doe = (z - era * 146_097) as u64;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365;
    let y = (yoe as i64) + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let year = if m <= 2 { y + 1 } else { y };

    format!("{year:04}-{m:02}-{d:02}T{hour:02}:{minute:02}:{second:02}Z")
}

/// Pure-Rust replacement for the inline Python release-manifest & `SHA256SUMS.txt` writer
/// in `.github/workflows/android-release.yml`.
#[allow(clippy::too_many_arguments)]
pub fn write_release_manifest(
    apk_path: &Path,
    release_assets_json_path: &Path,
    notes_path: &Path,
    sums_out: &Path,
    manifest_out: &Path,
    version_name: &str,
    version_code: i64,
    release_tag: &str,
    repository: &str,
    published_at: &str,
) -> Result<(), String> {
    let apk_bytes = fs::read(apk_path)
        .map_err(|e| format!("Failed to read APK {}: {e}", apk_path.display()))?;
    let sha = sha256_hex(&apk_bytes);
    let size = apk_bytes.len() as u64;
    let notes = fs::read_to_string(notes_path)
        .map_err(|e| format!("Failed to read {}: {e}", notes_path.display()))?
        .trim()
        .to_string();

    let assets_raw = fs::read_to_string(release_assets_json_path)
        .map_err(|e| format!("Failed to read {}: {e}", release_assets_json_path.display()))?;
    let parsed = JsonValue::parse(&assets_raw)
        .map_err(|e| format!("Invalid release-assets.json: {e}"))?;
    let assets = parsed
        .get_array("assets")
        .ok_or_else(|| "release-assets.json missing 'assets' array".to_string())?;

    let apk_asset = assets
        .iter()
        .find(|a| {
            a.get_str("name")
                .map(|n| n.to_ascii_lowercase().ends_with(".apk"))
                .unwrap_or(false)
        })
        .ok_or_else(|| "ERROR: Published release has no live .apk asset".to_string())?;

    let live_name = apk_asset
        .get_str("name")
        .ok_or_else(|| "APK asset missing name".to_string())?;
    let live_url = apk_asset
        .get_str("url")
        .or_else(|| apk_asset.get_str("browser_download_url"))
        .ok_or_else(|| "APK asset missing url".to_string())?;

    let mut sums = format!("{sha}  TH Android Launcher.apk\n");
    if live_name != "TH Android Launcher.apk" {
        sums.push_str(&format!("{sha}  {live_name}\n"));
    }
    fs::write(sums_out, sums)
        .map_err(|e| format!("Failed writing {}: {e}", sums_out.display()))?;

    let html_url = format!("https://github.com/{repository}/releases/tag/{release_tag}");
    let manifest = JsonValue::Object(vec![
        ("schemaVersion".to_string(), JsonValue::Number(JsonNumber::Int(1))),
        (
            "versionName".to_string(),
            JsonValue::Str(version_name.to_string()),
        ),
        (
            "versionCode".to_string(),
            JsonValue::Number(JsonNumber::Int(version_code)),
        ),
        ("apkName".to_string(), JsonValue::Str(live_name.to_string())),
        ("apkUrl".to_string(), JsonValue::Str(live_url.to_string())),
        ("sha256".to_string(), JsonValue::Str(sha)),
        (
            "sizeBytes".to_string(),
            JsonValue::Number(JsonNumber::Uint(size)),
        ),
        ("releaseNotes".to_string(), JsonValue::Str(notes)),
        ("htmlUrl".to_string(), JsonValue::Str(html_url)),
        (
            "publishedAt".to_string(),
            JsonValue::Str(published_at.to_string()),
        ),
    ]);

    fs::write(manifest_out, format!("{}\n", manifest.to_string_pretty()))
        .map_err(|e| format!("Failed writing {}: {e}", manifest_out.display()))?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::time::{SystemTime, UNIX_EPOCH};
    use touhou_cp932::crypto::base64_encode;

    #[test]
    fn decodes_valid_keystore_and_rejects_short_or_corrupt_b64() {
        let mut fake_jks = vec![0xfe, 0xed, 0xfe, 0xed];
        fake_jks.extend_from_slice(&[0x5A; 80]);
        let b64 = base64_encode(&fake_jks);
        // Also test URL-safe / unpadded / whitespace tolerance
        let unpadded = b64.trim_end_matches('=');
        let decoded = decode_keystore_bytes(&format!("  \"{unpadded}\"\n")).unwrap();
        assert_eq!(decoded, fake_jks);

        assert!(decode_keystore_bytes("not-valid-base64!!!").is_err());
        assert!(decode_keystore_bytes(&base64_encode(&[0u8; 80])).is_err());
        assert!(decode_keystore_bytes(&base64_encode(b"short")).is_err());
    }

    #[test]
    fn formats_iso8601_utc_and_writes_release_manifest() {
        assert_eq!(format_utc_iso8601(0), "1970-01-01T00:00:00Z");
        assert_eq!(format_utc_iso8601(1_733_443_200), "2024-12-06T00:00:00Z");

        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let dir = env::temp_dir().join(format!("signing-test-{nanos}"));
        fs::create_dir_all(&dir).unwrap();

        let apk = dir.join("TH Android Launcher.apk");
        let assets = dir.join("assets.json");
        let notes = dir.join("notes.md");
        let sums = dir.join("SHA256SUMS.txt");
        let manifest = dir.join("update-manifest.json");

        fs::write(&apk, b"dummy-apk-payload").unwrap();
        fs::write(
            &assets,
            r#"{"assets":[{"name":"TH.Android.Launcher.apk","url":"https://github.com/kilkproduct/TH-Android-Launcher/releases/download/v1.2.0/TH.Android.Launcher.apk"}]}"#,
        )
        .unwrap();
        fs::write(&notes, "Release notes body\n").unwrap();

        write_release_manifest(
            &apk,
            &assets,
            &notes,
            &sums,
            &manifest,
            "1.2.0",
            10200,
            "v1.2.0",
            "kilkproduct/TH-Android-Launcher",
            "2026-12-06T00:00:00Z",
        )
        .unwrap();

        let sums_txt = fs::read_to_string(&sums).unwrap();
        assert!(sums_txt.contains("TH Android Launcher.apk"));
        assert!(sums_txt.contains("TH.Android.Launcher.apk"));

        let parsed = JsonValue::parse(&fs::read_to_string(&manifest).unwrap()).unwrap();
        assert_eq!(parsed.get_str("versionName"), Some("1.2.0"));
        assert_eq!(parsed.get_i64("versionCode"), Some(10200));
        assert_eq!(parsed.get_str("apkName"), Some("TH.Android.Launcher.apk"));

        let _ = fs::remove_dir_all(&dir);
    }
}
