//! Pure-`std` Rust implementations of:
//! - `ThcrapPatch` (`patch.js` & `files.js` parsing, comment/trailing-comma tolerant)
//! - `PatchInstallPlan` (overlay path validation, TH06 `.dat` role replacement, `musiccmt.js` -> `musiccmt.txt`)
//! - `Th09NetplayProtocol` (room code validation, URI normalization, JSON message encode/decode,
//!   RFC 6455 `Sec-WebSocket-Accept` SHA-1 + Base64, and RFC 6455 client/server frame codec)

use std::fmt::Write as _;
use touhou_cp932::crypto::{base64_encode, sha1};
use touhou_cp932::json::{escape_json_str, JsonValue};

// ============================================================================
// ThcrapPatch & PatchInstallPlan
// ============================================================================

const SUPPORTED_GAMES: &[&str] = &[
    "th06", "th07", "th08", "th09", "th10", "th11", "th12", "th13", "th14", "th15", "th16",
    "th17", "th18", "th19", "th20",
];

const TH06_ROLES: &[&str] = &["CM", "ED", "IN", "MD", "ST", "TL"];

const OVERLAY_EXTENSIONS: &[&str] = &[
    ".png", ".jpg", ".jpeg", ".bmp", ".jdiff", ".js", ".txt", ".anm", ".msg", ".end", ".ecl",
];

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ThcrapPatch {
    pub id: String,
    pub repository: String,
    pub title: String,
    pub games: Vec<String>,
    pub dependencies: Vec<String>,
    pub files: Option<Vec<String>>,
}

impl ThcrapPatch {
    pub fn supports(&self, game_id: &str) -> bool {
        self.games.is_empty() || self.games.iter().any(|g| g.eq_ignore_ascii_case(game_id))
    }

    pub fn parse_file_list(text: &str) -> Option<Vec<String>> {
        let val = JsonValue::parse(text).ok()?;
        let entries = val.as_object()?;
        let mut names = Vec::new();
        for (k, v) in entries {
            if k.trim().is_empty() {
                continue;
            }
            let skipped = match v {
                JsonValue::Null => true,
                JsonValue::Str(s) if s.is_empty() => true,
                _ => false,
            };
            if !skipped {
                names.push(k.clone());
            }
        }
        Some(names)
    }

    pub fn parse_manifest(repo_id: &str, fallback_id: &str, text: &str) -> Option<Self> {
        let val = JsonValue::parse(text).ok()?;
        if val.as_object().is_none() {
            return None;
        }
        let stringify_scalar = |v: &JsonValue| -> Option<String> {
            match v {
                JsonValue::Str(s) if !s.trim().is_empty() => Some(s.clone()),
                JsonValue::Number(n) => Some(format!("{n:?}")),
                _ => None,
            }
        };
        let id = val
            .get_str("id")
            .filter(|s| !s.trim().is_empty())
            .unwrap_or(fallback_id)
            .to_string();
        let title = val
            .get_str("title")
            .filter(|s| !s.trim().is_empty())
            .unwrap_or(&id)
            .to_string();

        let mut games = Vec::new();
        if let Some(arr) = val.get_array("games") {
            for item in arr {
                if let Some(s) = item.as_str().filter(|s| !s.trim().is_empty()) {
                    let low = s.to_ascii_lowercase();
                    if !games.contains(&low) {
                        games.push(low);
                    }
                }
            }
        }

        let mut dependencies = Vec::new();
        if let Some(arr) = val.get_array("dependencies") {
            for item in arr {
                if let Some(s) = item
                    .as_str()
                    .filter(|s| !s.trim().is_empty())
                    .map(|s| s.to_string())
                    .or_else(|| stringify_scalar(item))
                {
                    dependencies.push(s);
                }
            }
        }

        let files = val.get_array("files").map(|arr| {
            arr.iter()
                .filter_map(|x| x.as_str().filter(|s| !s.trim().is_empty()).map(String::from))
                .collect()
        });

        Some(Self {
            id,
            repository: repo_id.to_string(),
            title,
            games,
            dependencies,
            files,
        })
    }

    pub fn to_json(&self) -> JsonValue {
        JsonValue::Object(vec![
            ("id".to_string(), JsonValue::Str(self.id.clone())),
            (
                "repository".to_string(),
                JsonValue::Str(self.repository.clone()),
            ),
            ("title".to_string(), JsonValue::Str(self.title.clone())),
            (
                "games".to_string(),
                JsonValue::Array(self.games.iter().cloned().map(JsonValue::Str).collect()),
            ),
            (
                "dependencies".to_string(),
                JsonValue::Array(
                    self.dependencies
                        .iter()
                        .cloned()
                        .map(JsonValue::Str)
                        .collect(),
                ),
            ),
            (
                "files".to_string(),
                match &self.files {
                    Some(f) => JsonValue::Array(f.iter().cloned().map(JsonValue::Str).collect()),
                    None => JsonValue::Null,
                },
            ),
        ])
    }
}

pub fn patch_supported_for(game_id: &str) -> bool {
    let low = game_id.to_ascii_lowercase();
    SUPPORTED_GAMES.contains(&low.as_str())
}

pub fn patch_role_of_archive(name: &str) -> Option<&'static str> {
    let base = name.rsplit('/').next().unwrap_or(name);
    for &role in TH06_ROLES {
        let exact = format!("{role}.dat");
        if base.ends_with(&exact) {
            return Some(role);
        }
    }
    for &role in TH06_ROLES {
        let suffix = format!("{role}.dat");
        if base.len() >= suffix.len()
            && base[base.len() - suffix.len()..].eq_ignore_ascii_case(&suffix)
        {
            return Some(role);
        }
    }
    None
}

fn normalize_safe_relative(raw: &str) -> Option<String> {
    if raw.is_empty() || raw.contains('\\') || raw.starts_with('/') {
        return None;
    }
    let segments: Vec<&str> = raw.split('/').collect();
    if segments.iter().any(|s| {
        s.is_empty() || *s == "." || *s == ".." || s.chars().any(|c| (c as u32) < 0x20)
    }) {
        return None;
    }
    Some(segments.join("/"))
}

pub fn patch_overlay_relative_path(game_id: &str, patch_file_path: &str) -> Option<String> {
    let id = game_id.to_ascii_lowercase();
    if !patch_supported_for(&id) {
        return None;
    }
    let normalized = normalize_safe_relative(patch_file_path)?;
    if normalized == "stringdefs.js" {
        return Some(normalized);
    }
    let prefix = format!("{id}/");
    let inner = normalized.strip_prefix(&prefix)?;
    if inner.is_empty() {
        return None;
    }
    let lower = inner.to_ascii_lowercase();
    if OVERLAY_EXTENSIONS.iter().any(|ext| lower.ends_with(ext)) {
        Some(inner.to_string())
    } else {
        None
    }
}

pub fn patch_installable_files(game_id: &str, files: &[String]) -> Vec<String> {
    let id = game_id.to_ascii_lowercase();
    if !patch_supported_for(&id) {
        return Vec::new();
    }
    files
        .iter()
        .filter(|path| {
            (id == "th06" && patch_role_of_archive(path).is_some())
                || patch_overlay_relative_path(&id, path).is_some()
        })
        .cloned()
        .collect()
}

pub fn patch_installed_name_for(
    game_id: &str,
    patch_file_path: &str,
    existing_names: &[String],
) -> Option<String> {
    if !game_id.eq_ignore_ascii_case("th06") {
        return None;
    }
    let base = patch_file_path.rsplit('/').next().unwrap_or(patch_file_path);
    let role = patch_role_of_archive(base)?;
    if let Some(existing) = existing_names
        .iter()
        .find(|n| patch_role_of_archive(n) == Some(role))
    {
        return Some(existing.clone());
    }
    Some(base.to_string())
}

pub fn convert_music_cmt_json_to_txt(json_text: &str) -> Option<String> {
    let obj = JsonValue::parse(json_text).ok()?;
    let entries = obj.as_object()?;
    let mut tracks: Vec<(i32, &[JsonValue])> = entries
        .iter()
        .filter_map(|(k, v)| {
            let num = k.parse::<i32>().ok()?;
            let arr = v.as_array()?;
            Some((num, arr))
        })
        .collect();
    tracks.sort_by_key(|(num, _)| *num);
    if tracks.is_empty() {
        return None;
    }
    let mut out = String::new();
    for (_, arr) in tracks {
        for line in arr {
            let s = line.as_str().unwrap_or("");
            out.push_str(s);
            out.push_str("\r\n");
        }
    }
    if out.trim().is_empty() {
        None
    } else {
        Some(out)
    }
}

// ============================================================================
// Th09NetplayProtocol & RFC 6455 WebSocket helpers
// ============================================================================

#[derive(Debug, Clone, PartialEq)]
pub enum NetplayIncoming {
    Room {
        code: String,
        side: i32,
    },
    Prepare {
        seed: i32,
        unlocked: i32,
        difficulty: i32,
        focus: i32,
    },
    Start,
    Input {
        frame: i32,
        keys: i32,
        moving: i32,
        x: f32,
        y: f32,
    },
    Error {
        message: String,
    },
    Ended,
}

pub fn normalize_room_code(raw: &str) -> String {
    raw.trim().to_ascii_uppercase()
}

pub fn is_valid_room_code(code: &str) -> bool {
    let norm = normalize_room_code(code);
    norm.len() == 12 && norm.bytes().all(|b| matches!(b, b'0'..=b'9' | b'A'..=b'F'))
}

fn format_kotlin_float(v: f32) -> String {
    let sv = if v.is_finite() { v } else { 0.0 };
    let mut s = format!("{sv}");
    if !s.contains('.') && !s.contains('e') && !s.contains('E') {
        s.push_str(".0");
    }
    s
}

pub fn netplay_encode_create(build: &str, unlocked: i32, difficulty: i32, focus: i32) -> String {
    let b_esc = escape_json_str(build);
    let f = if focus != 0 { 1 } else { 0 };
    format!(
        "{{\"type\":\"create\",\"code\":\"\",\"build\":{b_esc},\"unlocked\":{unlocked},\"difficulty\":{difficulty},\"focus\":{f}}}"
    )
}

pub fn netplay_encode_join(
    code: &str,
    build: &str,
    unlocked: i32,
    difficulty: i32,
    focus: i32,
) -> String {
    let c_esc = escape_json_str(&normalize_room_code(code));
    let b_esc = escape_json_str(build);
    let f = if focus != 0 { 1 } else { 0 };
    format!(
        "{{\"type\":\"join\",\"code\":{c_esc},\"build\":{b_esc},\"unlocked\":{unlocked},\"difficulty\":{difficulty},\"focus\":{f}}}"
    )
}

pub fn netplay_encode_ready() -> &'static str {
    "{\"type\":\"ready\"}"
}

pub fn netplay_encode_input(frame: i32, keys: i32, moving: i32, x: f32, y: f32) -> String {
    let m = if moving != 0 { 1 } else { 0 };
    let sx = format_kotlin_float(x);
    let sy = format_kotlin_float(y);
    format!(
        "{{\"type\":\"input\",\"frame\":{frame},\"keys\":{keys},\"moving\":{m},\"x\":{sx},\"y\":{sy}}}"
    )
}

pub fn netplay_encode_hash(frame: i32, hash_unsigned: i64) -> String {
    let h = (hash_unsigned as u64) & 0xFFFF_FFFF;
    format!("{{\"type\":\"hash\",\"frame\":{frame},\"hash\":{h}}}")
}

pub fn netplay_encode_result() -> &'static str {
    "{\"type\":\"result\"}"
}

pub fn netplay_encode_leave() -> &'static str {
    "{\"type\":\"leave\"}"
}

fn as_strict_i32(val: Option<&JsonValue>) -> Option<i32> {
    let v = val?;
    match v {
        JsonValue::Number(n) => {
            let i = n.as_i64()?;
            i32::try_from(i).ok()
        }
        JsonValue::Str(s) => s.parse::<i32>().ok(),
        _ => None,
    }
}

fn as_f32_or_zero(val: Option<&JsonValue>) -> f32 {
    match val {
        Some(JsonValue::Number(n)) => n.as_f64() as f32,
        Some(JsonValue::Str(s)) => s.parse::<f32>().unwrap_or(0.0),
        _ => 0.0,
    }
}

pub fn netplay_parse_incoming(json: &str) -> Option<NetplayIncoming> {
    let obj = JsonValue::parse(json).ok()?;
    if obj.as_object().is_none() {
        return None;
    }
    match obj.get_str("type")? {
        "room" => {
            let code = obj.get_str("code")?.to_string();
            let side = as_strict_i32(obj.get("side"))?;
            if !(0..=1).contains(&side) {
                return None;
            }
            Some(NetplayIncoming::Room { code, side })
        }
        "prepare" => {
            let seed = as_strict_i32(obj.get("seed"))?;
            let unlocked = as_strict_i32(obj.get("unlocked"))?;
            let difficulty = as_strict_i32(obj.get("difficulty"))?;
            let focus = as_strict_i32(obj.get("focus"))?;
            Some(NetplayIncoming::Prepare {
                seed,
                unlocked,
                difficulty,
                focus,
            })
        }
        "start" => Some(NetplayIncoming::Start),
        "input" => {
            let frame = as_strict_i32(obj.get("frame"))?;
            let keys = as_strict_i32(obj.get("keys"))?;
            let moving = match obj.get("moving") {
                None => 0,
                some => as_strict_i32(some)?,
            };
            let x = as_f32_or_zero(obj.get("x"));
            let y = as_f32_or_zero(obj.get("y"));
            if !(0..=65535).contains(&keys)
                || !(0..=1).contains(&moving)
                || !x.is_finite()
                || !y.is_finite()
            {
                return None;
            }
            Some(NetplayIncoming::Input {
                frame,
                keys,
                moving,
                x,
                y,
            })
        }
        "error" => {
            let msg = obj.get_str("message").unwrap_or("").to_string();
            Some(NetplayIncoming::Error { message: msg })
        }
        "ended" => Some(NetplayIncoming::Ended),
        _ => None,
    }
}

pub fn websocket_accept(client_key: &str) -> String {
    let mut magic = client_key.trim().to_string();
    magic.push_str("258EAFA5-E914-47DA-95CA-C5AB0DC85B11");
    let digest = sha1(magic.as_bytes());
    base64_encode(&digest)
}

pub fn normalize_relay_uri(raw: &str) -> Option<String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.bytes().any(|b| b.is_ascii_whitespace() || b < 0x21) {
        return None;
    }
    let (scheme, rest) = if trimmed.len() >= 5 && trimmed[..5].eq_ignore_ascii_case("ws://") {
        ("ws", &trimmed[5..])
    } else if trimmed.len() >= 6 && trimmed[..6].eq_ignore_ascii_case("wss://") {
        ("wss", &trimmed[6..])
    } else if trimmed.len() >= 7 && trimmed[..7].eq_ignore_ascii_case("http://") {
        ("ws", &trimmed[7..])
    } else if trimmed.len() >= 8 && trimmed[..8].eq_ignore_ascii_case("https://") {
        ("wss", &trimmed[8..])
    } else if trimmed.contains("://") {
        return None;
    } else {
        ("wss", trimmed)
    };

    // Strip fragment `#...`
    let no_frag = match rest.find('#') {
        Some(idx) => &rest[..idx],
        None => rest,
    };
    let (authority_and_path, query_opt) = match no_frag.split_once('?') {
        Some((ap, q)) => (ap, Some(q)),
        None => (no_frag, None),
    };
    let (authority, raw_path) = match authority_and_path.find('/') {
        Some(idx) => (&authority_and_path[..idx], &authority_and_path[idx..]),
        None => (authority_and_path, ""),
    };
    if authority.is_empty() {
        return None;
    }
    let host_port = match authority.rsplit_once('@') {
        Some((_, hp)) => hp,
        None => authority,
    };
    // Validate host[:port]
    let host = if host_port.starts_with('[') {
        let end = host_port.find(']')?;
        let after = &host_port[end + 1..];
        if let Some(port) = after.strip_prefix(':') {
            if port.is_empty() || !port.bytes().all(|b| b.is_ascii_digit()) {
                return None;
            }
        } else if !after.is_empty() {
            return None;
        }
        &host_port[..=end]
    } else if let Some((h, port)) = host_port.split_once(':') {
        if h.is_empty() || port.is_empty() || !port.bytes().all(|b| b.is_ascii_digit()) {
            return None;
        }
        h
    } else {
        host_port
    };
    if host.is_empty() {
        return None;
    }

    let path = if raw_path.is_empty() || raw_path == "/" {
        "/netplay"
    } else {
        raw_path
    };
    let mut out = String::new();
    let _ = write!(out, "{scheme}://{authority}{path}");
    if let Some(q) = query_opt {
        let _ = write!(out, "?{q}");
    }
    Some(out)
}

/// Encodes an RFC 6455 masked client frame (`opcode`: `0x1` text, `0x8` close, `0xA` pong).
pub fn encode_masked_ws_frame(opcode: u8, payload: &[u8], mask_key: [u8; 4]) -> Vec<u8> {
    let len = payload.len();
    let mut frame = Vec::with_capacity(14 + len);
    frame.push(0x80 | (opcode & 0x0F));
    if len <= 125 {
        frame.push(0x80 | (len as u8));
    } else if len <= 65_535 {
        frame.push(0x80 | 126);
        frame.extend_from_slice(&(len as u16).to_be_bytes());
    } else {
        frame.push(0x80 | 127);
        frame.extend_from_slice(&(len as u64).to_be_bytes());
    }
    frame.extend_from_slice(&mask_key);
    for (i, &b) in payload.iter().enumerate() {
        frame.push(b ^ mask_key[i & 3]);
    }
    frame
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn thcrap_patch_and_musiccmt_conversion_work_with_comments() {
        let patch_js = r#"{
            // Touhou Patch Center manifest
            "id": "lang_en",
            "title": "English language pack",
            "games": ["th06", "th07"],
        }"#;
        let p = ThcrapPatch::parse_manifest("", "lang_en", patch_js).unwrap();
        assert_eq!(p.id, "lang_en");
        assert!(p.supports("TH06"));
        assert!(!p.supports("th08"));

        let files_js = r#"{"th06/title02.png": 12345, "th06/deleted.png": null, "dir/": ""}"#;
        let files = ThcrapPatch::parse_file_list(files_js).unwrap();
        assert_eq!(files, vec!["th06/title02.png"]);

        let cmt = r#"{"2": ["@", "Track 2"], "1": ["@", "Track 1"]}"#;
        assert_eq!(
            convert_music_cmt_json_to_txt(cmt).as_deref(),
            Some("@\r\nTrack 1\r\n@\r\nTrack 2\r\n")
        );
    }

    #[test]
    fn netplay_protocol_roundtrips_and_validates_uris_and_room_codes() {
        assert!(is_valid_room_code("a1b2c3d4e5f6"));
        assert!(!is_valid_room_code("a1b2c3"));
        assert_eq!(
            normalize_relay_uri("example.com").as_deref(),
            Some("wss://example.com/netplay")
        );
        assert_eq!(
            normalize_relay_uri("http://127.0.0.1:8787/").as_deref(),
            Some("ws://127.0.0.1:8787/netplay")
        );
        assert_eq!(
            websocket_accept("dGhlIHNhbXBsZSBub25jZQ=="),
            "s3pPLMBiTxaQ9kYGzzhZRbK+xOo="
        );

        let inp = netplay_encode_input(42, 3, 1, 0.5, -0.25);
        assert_eq!(
            netplay_parse_incoming(&inp),
            Some(NetplayIncoming::Input {
                frame: 42,
                keys: 3,
                moving: 1,
                x: 0.5,
                y: -0.25
            })
        );
    }
}
