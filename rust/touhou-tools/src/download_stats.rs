//! Pure-`std` replacement for `scripts/update-download-stats.py` and `scripts/test_update_download_stats.py`.
//!
//! Fetches published releases from GitHub's Releases API (with RFC 5988 `Link: rel="next"`
//! pagination via `curl`), counts official universal APK assets across stable SemVer releases,
//! and updates `stats/downloads.json`, `stats/downloads-badge.json`, and `README.md` markers.

use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;
use std::time::{SystemTime, UNIX_EPOCH};
use touhou_cp932::json::{JsonNumber, JsonValue};

use crate::signing::format_utc_iso8601;

pub const DEFAULT_REPO: &str = "kilkproduct/TH-Android-Launcher";
pub const API_BASE: &str = "https://api.github.com";
pub const USER_AGENT: &str = "TH-Android-Launcher-Stats-Updater";
pub const MAX_PAGES: usize = 50;

pub const README_START_MARKER: &str = "<!-- DOWNLOAD_STATS_START -->";
pub const README_END_MARKER: &str = "<!-- DOWNLOAD_STATS_END -->";

pub const STAT_NOTE: &str = "Total downloads of official universal APK assets across stable GitHub releases. \
Measures APK asset downloads, not unique users or active installations.";

const EXCLUDED_TOKENS: &[&str] = &[
    "debug",
    "dev",
    "devel",
    "development",
    "test",
    "nightly",
    "alpha",
    "beta",
    "unsigned",
    "unaligned",
    "snapshot",
];

fn is_non_zero_leading_uint(s: &str) -> bool {
    if s.is_empty() || !s.bytes().all(|b| b.is_ascii_digit()) {
        return false;
    }
    s == "0" || !s.starts_with('0')
}

pub fn is_stable_semver_tag(tag: &str) -> bool {
    let trimmed = tag.trim();
    let core = trimmed.strip_prefix('v').unwrap_or(trimmed);
    let parts: Vec<&str> = core.split('.').collect();
    parts.len() == 3 && parts.iter().all(|p| is_non_zero_leading_uint(p))
}

pub fn is_stable_release(release: &JsonValue) -> bool {
    if !matches!(release, JsonValue::Object(_)) {
        return false;
    }
    if release.get_bool("draft").unwrap_or(false) || release.get_bool("prerelease").unwrap_or(false)
    {
        return false;
    }
    let tag = release.get_str("tag_name").unwrap_or("").trim();
    is_stable_semver_tag(tag)
}

fn has_excluded_apk_token(stem: &str) -> bool {
    let lower = stem.to_ascii_lowercase();
    for token in lower.split(|c: char| matches!(c, '.' | '_' | '-')) {
        if token.is_empty() {
            continue;
        }
        if EXCLUDED_TOKENS.contains(&token) {
            return true;
        }
        if let Some(rest) = token.strip_prefix("rc") {
            if rest.bytes().all(|b| b.is_ascii_digit()) {
                return true;
            }
        }
    }
    false
}

fn parse_optional_sep(s: &str) -> &str {
    s.strip_prefix([' ', '.', '_', '-']).unwrap_or(s)
}

fn matches_official_stem(stem: &str) -> bool {
    if stem.eq_ignore_ascii_case("Touhou-Native-Android-Universal") {
        return true;
    }
    let lower = stem.to_ascii_lowercase();
    let Some(r1) = lower.strip_prefix("th") else {
        return false;
    };
    let r1 = parse_optional_sep(r1);
    let Some(r2) = r1.strip_prefix("android") else {
        return false;
    };
    let r2 = parse_optional_sep(r2);
    let Some(r3) = r2.strip_prefix("launcher") else {
        return false;
    };
    if r3.is_empty() {
        return true;
    }
    let r4 = parse_optional_sep(r3);
    let ver = r4.strip_prefix('v').unwrap_or(r4);
    let parts: Vec<&str> = ver.split('.').collect();
    parts.len() == 3
        && parts
            .iter()
            .all(|p| !p.is_empty() && p.bytes().all(|b| b.is_ascii_digit()))
}

pub fn is_official_universal_apk(asset_name: &str) -> bool {
    let name = asset_name.trim();
    if name.len() <= 4 || !name[name.len() - 4..].eq_ignore_ascii_case(".apk") {
        return false;
    }
    let stem = &name[..name.len() - 4];
    if has_excluded_apk_token(stem) {
        return false;
    }
    matches_official_stem(stem)
}

pub fn parse_next_link(link_header: Option<&str>) -> Option<String> {
    let header = link_header?;
    for part in header.split(',') {
        let sections: Vec<&str> = part.split(';').map(str::trim).collect();
        if sections.len() < 2 {
            continue;
        }
        let url_part = sections[0];
        if !(url_part.starts_with('<') && url_part.ends_with('>')) {
            continue;
        }
        for &param in &sections[1..] {
            if param.eq_ignore_ascii_case("rel=\"next\"") {
                return Some(url_part[1..url_part.len() - 1].to_string());
            }
        }
    }
    None
}

pub fn format_with_commas(n: u64) -> String {
    let digits = n.to_string();
    let mut out = String::with_capacity(digits.len() + digits.len() / 3);
    for (idx, ch) in digits.chars().enumerate() {
        if idx > 0 && (digits.len() - idx) % 3 == 0 {
            out.push(',');
        }
        out.push(ch);
    }
    out
}

pub fn build_badge_payload(total_apk_downloads: u64) -> JsonValue {
    JsonValue::Object(vec![
        ("schemaVersion".to_string(), JsonValue::Number(JsonNumber::Int(1))),
        ("label".to_string(), JsonValue::Str("APK downloads".to_string())),
        (
            "message".to_string(),
            JsonValue::Str(format_with_commas(total_apk_downloads)),
        ),
        ("color".to_string(), JsonValue::Str("B51F2C".to_string())),
    ])
}

pub fn compute_download_stats(releases: &[JsonValue], repo: &str) -> JsonValue {
    let mut counted_releases = Vec::new();
    let mut total_downloads = 0u64;

    for release in releases {
        if !is_stable_release(release) {
            continue;
        }
        let tag = release.get_str("tag_name").unwrap_or("").trim().to_string();
        let published_at = release
            .get_str("published_at")
            .unwrap_or("")
            .trim()
            .to_string();
        let Some(assets_raw) = release.get_array("assets") else {
            continue;
        };

        let mut matched_assets: Vec<(String, u64)> = Vec::new();
        let mut release_total = 0u64;
        for asset in assets_raw {
            if !matches!(asset, JsonValue::Object(_)) {
                continue;
            }
            let name = asset.get_str("name").unwrap_or("").trim().to_string();
            if !is_official_universal_apk(&name) {
                continue;
            }
            let count = match asset.get("download_count") {
                Some(JsonValue::Bool(_)) => 0,
                Some(v) => v.as_i64().filter(|&n| n >= 0).map(|n| n as u64).unwrap_or(0),
                None => 0,
            };
            matched_assets.push((name, count));
            release_total += count;
        }

        if matched_assets.is_empty() {
            continue;
        }
        matched_assets.sort_by(|a, b| a.0.cmp(&b.0));

        let assets_json: Vec<JsonValue> = matched_assets
            .into_iter()
            .map(|(n, c)| {
                JsonValue::Object(vec![
                    ("name".to_string(), JsonValue::Str(n)),
                    ("downloads".to_string(), JsonValue::Number(JsonNumber::Uint(c))),
                ])
            })
            .collect();

        counted_releases.push((
            tag.clone(),
            JsonValue::Object(vec![
                ("tag".to_string(), JsonValue::Str(tag)),
                ("published_at".to_string(), JsonValue::Str(published_at)),
                ("assets".to_string(), JsonValue::Array(assets_json)),
                (
                    "apk_downloads".to_string(),
                    JsonValue::Number(JsonNumber::Uint(release_total)),
                ),
            ]),
        ));
        total_downloads += release_total;
    }

    let latest_tag = counted_releases
        .first()
        .map(|(t, _)| JsonValue::Str(t.clone()))
        .unwrap_or(JsonValue::Null);
    let stable_count = counted_releases.len() as u64;
    let release_vals: Vec<JsonValue> = counted_releases.into_iter().map(|(_, v)| v).collect();

    JsonValue::Object(vec![
        ("repository".to_string(), JsonValue::Str(repo.to_string())),
        ("metric".to_string(), JsonValue::Str("apk_downloads".to_string())),
        ("note".to_string(), JsonValue::Str(STAT_NOTE.to_string())),
        (
            "total_apk_downloads".to_string(),
            JsonValue::Number(JsonNumber::Uint(total_downloads)),
        ),
        (
            "stable_releases_counted".to_string(),
            JsonValue::Number(JsonNumber::Uint(stable_count)),
        ),
        ("latest_stable_release".to_string(), latest_tag),
        ("releases".to_string(), JsonValue::Array(release_vals)),
    ])
}

pub fn format_readme_stats_line(total_apk_downloads: u64, stable_releases_counted: u64) -> String {
    let release_word = if stable_releases_counted == 1 {
        "stable release"
    } else {
        "stable releases"
    };
    format!(
        "Cached release counter: **{} APK downloads** across {} {} ([breakdown](stats/downloads.json)). \
         Counts official universal APK asset downloads only, not unique users or installations.",
        format_with_commas(total_apk_downloads),
        stable_releases_counted,
        release_word
    )
}

pub fn update_readme_markers(
    readme_path: &Path,
    total_apk_downloads: u64,
    stable_releases_counted: u64,
) -> Result<bool, String> {
    if !readme_path.is_file() {
        return Ok(false);
    }
    let original = fs::read_to_string(readme_path)
        .map_err(|e| format!("Failed reading {}: {e}", readme_path.display()))?;
    let Some(start_idx) = original.find(README_START_MARKER) else {
        return Ok(false);
    };
    let Some(end_idx) = original.find(README_END_MARKER) else {
        return Ok(false);
    };
    if end_idx < start_idx {
        return Ok(false);
    }
    let line = format_readme_stats_line(total_apk_downloads, stable_releases_counted);
    let replacement = format!("{README_START_MARKER}\n{line}\n{README_END_MARKER}");
    let updated = format!(
        "{}{}{}",
        &original[..start_idx],
        replacement,
        &original[end_idx + README_END_MARKER.len()..]
    );
    if updated == original {
        return Ok(false);
    }
    fs::write(readme_path, updated)
        .map_err(|e| format!("Failed writing {}: {e}", readme_path.display()))?;
    Ok(true)
}

fn without_updated_at(val: &JsonValue) -> Option<String> {
    let JsonValue::Object(entries) = val else {
        return None;
    };
    let filtered: Vec<(String, JsonValue)> = entries
        .iter()
        .filter(|(k, _)| k != "updated_at")
        .cloned()
        .collect();
    Some(JsonValue::Object(filtered).to_string_pretty())
}

pub fn stats_data_changed(existing_path: &Path, new_data: &JsonValue) -> bool {
    let Ok(raw) = fs::read_to_string(existing_path) else {
        return true;
    };
    let Ok(existing) = JsonValue::parse(&raw) else {
        return true;
    };
    match (without_updated_at(&existing), without_updated_at(new_data)) {
        (Some(a), Some(b)) => a != b,
        _ => true,
    }
}

fn with_updated_at(stats: JsonValue, updated_at: String) -> JsonValue {
    let mut entries = match stats {
        JsonValue::Object(v) => v,
        other => return other,
    };
    entries.retain(|(k, _)| k != "updated_at");
    entries.push(("updated_at".to_string(), JsonValue::Str(updated_at)));
    JsonValue::Object(entries)
}

fn fetch_all_releases(repo: &str, token: Option<&str>) -> Result<Vec<JsonValue>, String> {
    let mut next_url = Some(format!("{API_BASE}/repos/{repo}/releases?per_page=100&page=1"));
    let mut all = Vec::new();
    let mut pages = 0usize;

    let nanos = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    let hdr_file = env::temp_dir().join(format!("touhou-stats-hdr-{nanos}.txt"));

    while let Some(url) = next_url {
        if pages >= MAX_PAGES {
            break;
        }
        pages += 1;
        let _ = fs::remove_file(&hdr_file);

        let mut cmd = Command::new("curl");
        cmd.args([
            "-fsSL",
            "--max-time",
            "20",
            "-D",
            &hdr_file.to_string_lossy(),
            "-H",
            "Accept: application/vnd.github+json",
            "-H",
            &format!("User-Agent: {USER_AGENT}"),
            "-H",
            "X-GitHub-Api-Version: 2022-11-28",
        ]);
        // Pass Authorization header via stdin (`-H @-`) so the token never appears in `ps` argv!
        let has_token = token.filter(|t| !t.trim().is_empty()).is_some();
        if has_token {
            cmd.args(["-H", "@-"]);
            cmd.stdin(std::process::Stdio::piped());
        }
        cmd.arg(&url);
        cmd.stdout(std::process::Stdio::piped());
        cmd.stderr(std::process::Stdio::piped());

        let mut child = cmd
            .spawn()
            .map_err(|e| format!("Failed invoking curl for GitHub Releases API: {e}"))?;
        if let Some(tok) = token.filter(|t| !t.trim().is_empty()) {
            if let Some(mut stdin) = child.stdin.take() {
                use std::io::Write as _;
                let _ = writeln!(stdin, "Authorization: Bearer {}", tok.trim());
            }
        }
        let out = child
            .wait_with_output()
            .map_err(|e| format!("Failed waiting for curl: {e}"))?;
        let hdr_text = fs::read_to_string(&hdr_file).unwrap_or_default();
        let _ = fs::remove_file(&hdr_file);

        if !out.status.success() {
            return Err("GitHub Releases API request failed".to_string());
        }

        let body = String::from_utf8_lossy(&out.stdout);
        let parsed = JsonValue::parse(&body)
            .map_err(|e| format!("Invalid JSON from GitHub Releases API: {e}"))?;
        let JsonValue::Array(page_items) = parsed else {
            return Err("Unexpected non-list response from GitHub Releases API".to_string());
        };
        if page_items.is_empty() {
            break;
        }
        all.extend(page_items);

        let link_line = hdr_text
            .lines()
            .rev()
            .find(|l| l.len() >= 5 && l[..5].eq_ignore_ascii_case("link:"))
            .map(|l| l[5..].trim());
        next_url = parse_next_link(link_line);
    }

    Ok(all)
}

fn write_json_pretty(path: &Path, val: &JsonValue) -> Result<(), String> {
    if let Some(parent) = path.parent() {
        if !parent.as_os_str().is_empty() {
            fs::create_dir_all(parent)
                .map_err(|e| format!("Failed creating {}: {e}", parent.display()))?;
        }
    }
    fs::write(path, format!("{}\n", val.to_string_pretty()))
        .map_err(|e| format!("Failed writing {}: {e}", path.display()))
}

pub fn run_cli(args: &[String]) -> Result<(), String> {
    let mut repo = DEFAULT_REPO.to_string();
    let mut stats_file = PathBuf::from("stats/downloads.json");
    let mut badge_file = PathBuf::from("stats/downloads-badge.json");
    let mut readme_file = PathBuf::from("README.md");
    let mut force_timestamp = false;

    let mut i = 0;
    while i < args.len() {
        match args[i].as_str() {
            "--repo" => {
                i += 1;
                repo = args.get(i).ok_or("--repo requires a value")?.clone();
            }
            "--stats-file" => {
                i += 1;
                stats_file = PathBuf::from(args.get(i).ok_or("--stats-file requires a value")?);
            }
            "--badge-file" => {
                i += 1;
                badge_file = PathBuf::from(args.get(i).ok_or("--badge-file requires a value")?);
            }
            "--readme" => {
                i += 1;
                readme_file = PathBuf::from(args.get(i).ok_or("--readme requires a value")?);
            }
            "--force-timestamp" => {
                force_timestamp = true;
            }
            other => return Err(format!("Unknown update-download-stats flag: {other}")),
        }
        i += 1;
    }

    let token = env::var("GITHUB_TOKEN").ok();
    let releases = fetch_all_releases(&repo, token.as_deref())?;
    let stats = compute_download_stats(&releases, &repo);

    let total = stats.get_u64("total_apk_downloads").unwrap_or(0);
    let stable_count = stats.get_u64("stable_releases_counted").unwrap_or(0);

    let changed = stats_data_changed(&stats_file, &stats);
    if changed || force_timestamp {
        let now_epoch = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map(|d| d.as_secs())
            .unwrap_or(0);
        let stamped = with_updated_at(stats, format_utc_iso8601(now_epoch));
        write_json_pretty(&stats_file, &stamped)?;
    }

    let badge = build_badge_payload(total);
    let badge_txt = format!("{}\n", badge.to_string_pretty());
    let existing_badge = fs::read_to_string(&badge_file).unwrap_or_default();
    if existing_badge != badge_txt {
        write_json_pretty(&badge_file, &badge)?;
    }

    update_readme_markers(&readme_file, total, stable_count)?;

    println!(
        "Verified {total} APK downloads across {stable_count} stable release(s) for {repo}."
    );
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn filters_only_stable_semver_releases() {
        let ok1 = JsonValue::parse(r#"{"tag_name":"v1.1.0","draft":false,"prerelease":false}"#).unwrap();
        let ok2 = JsonValue::parse(r#"{"tag_name":"2.0.1","draft":false,"prerelease":false}"#).unwrap();
        let draft = JsonValue::parse(r#"{"tag_name":"v1.1.0","draft":true,"prerelease":false}"#).unwrap();
        let pre = JsonValue::parse(r#"{"tag_name":"v1.1.0","draft":false,"prerelease":true}"#).unwrap();
        let rc = JsonValue::parse(r#"{"tag_name":"v1.2.0-rc.1","draft":false,"prerelease":false}"#).unwrap();
        let nightly = JsonValue::parse(r#"{"tag_name":"nightly","draft":false,"prerelease":false}"#).unwrap();

        assert!(is_stable_release(&ok1));
        assert!(is_stable_release(&ok2));
        assert!(!is_stable_release(&draft));
        assert!(!is_stable_release(&pre));
        assert!(!is_stable_release(&rc));
        assert!(!is_stable_release(&nightly));
    }

    #[test]
    fn filters_only_official_universal_apk_assets() {
        assert!(is_official_universal_apk("TH Android Launcher.apk"));
        assert!(is_official_universal_apk("TH.Android.Launcher.apk"));
        assert!(is_official_universal_apk("TH-Android-Launcher.apk"));
        assert!(is_official_universal_apk("TH-Android-Launcher-v1.1.0.apk"));
        assert!(is_official_universal_apk("Touhou-Native-Android-Universal.apk"));

        assert!(!is_official_universal_apk("SHA256SUMS.txt"));
        assert!(!is_official_universal_apk("update-manifest.json"));
        assert!(!is_official_universal_apk("source-code.tar.gz"));
        assert!(!is_official_universal_apk("TH-Android-Launcher-debug.apk"));
        assert!(!is_official_universal_apk("TH.Android.Launcher.dev.apk"));
        assert!(!is_official_universal_apk("TH-Android-Launcher-unsigned.apk"));
        assert!(!is_official_universal_apk("app-debug.apk"));
        assert!(!is_official_universal_apk("random-tool.apk"));
    }

    #[test]
    fn parses_rfc5988_next_link_header() {
        let header = r#"<https://api.github.com/repositories/1/releases?per_page=100&page=2>; rel="next", <https://api.github.com/repositories/1/releases?per_page=100&page=4>; rel="last""#;
        assert_eq!(
            parse_next_link(Some(header)).as_deref(),
            Some("https://api.github.com/repositories/1/releases?per_page=100&page=2")
        );
        assert_eq!(
            parse_next_link(Some(r#"<https://api.github.com/repositories/1/releases?page=1>; rel="prev""#)),
            None
        );
        assert_eq!(parse_next_link(None), None);
    }

    #[test]
    fn computes_stats_excluding_drafts_prereleases_and_non_apk_assets() {
        let releases_json = JsonValue::parse(
            r#"[
                {
                    "tag_name": "v2.0.0-beta.1",
                    "draft": false,
                    "prerelease": true,
                    "published_at": "2026-12-06T00:00:00Z",
                    "assets": [{"name": "TH.Android.Launcher.apk", "download_count": 99}]
                },
                {
                    "tag_name": "v1.9.0",
                    "draft": true,
                    "prerelease": false,
                    "published_at": "2026-12-05T20:00:00Z",
                    "assets": [{"name": "TH.Android.Launcher.apk", "download_count": 50}]
                },
                {
                    "tag_name": "v1.1.0",
                    "draft": false,
                    "prerelease": false,
                    "published_at": "2026-12-05T17:44:29Z",
                    "assets": [
                        {"name": "TH.Android.Launcher.apk", "download_count": 12},
                        {"name": "TH-Android-Launcher-debug.apk", "download_count": 7},
                        {"name": "SHA256SUMS.txt", "download_count": 4},
                        {"name": "update-manifest.json", "download_count": 6}
                    ]
                },
                {
                    "tag_name": "v1.0.0",
                    "draft": false,
                    "prerelease": false,
                    "published_at": "2026-11-01T12:00:00Z",
                    "assets": [
                        {"name": "Touhou-Native-Android-Universal.apk", "download_count": 5}
                    ]
                }
            ]"#,
        )
        .unwrap();
        let JsonValue::Array(items) = releases_json else {
            panic!("expected array");
        };
        let stats = compute_download_stats(&items, DEFAULT_REPO);
        assert_eq!(stats.get_u64("total_apk_downloads"), Some(17));
        assert_eq!(stats.get_u64("stable_releases_counted"), Some(2));
        assert_eq!(stats.get_str("latest_stable_release"), Some("v1.1.0"));
    }

    #[test]
    fn builds_badge_and_updates_readme_markers_idempotently() {
        let badge = build_badge_payload(1234);
        assert_eq!(badge.get_str("label"), Some("APK downloads"));
        assert_eq!(badge.get_str("message"), Some("1,234"));
        assert_eq!(badge.get_str("color"), Some("B51F2C"));

        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        let dir = env::temp_dir().join(format!("readme-stats-{nanos}"));
        fs::create_dir_all(&dir).unwrap();
        let readme = dir.join("README.md");
        fs::write(
            &readme,
            "Intro\n<!-- DOWNLOAD_STATS_START -->\nold\n<!-- DOWNLOAD_STATS_END -->\nOutro\n",
        )
        .unwrap();

        assert!(update_readme_markers(&readme, 3, 1).unwrap());
        let txt = fs::read_to_string(&readme).unwrap();
        assert!(txt.contains("**3 APK downloads** across 1 stable release"));
        assert!(!update_readme_markers(&readme, 3, 1).unwrap());

        let _ = fs::remove_dir_all(&dir);
    }
}
