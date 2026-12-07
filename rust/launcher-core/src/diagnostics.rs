//! Pure-`std` Rust implementations of:
//! - `LaunchCrashNote` (session marker + crash note consumption & user hint formatting)
//! - `LaunchReport` (full diagnostic report formatting, UTF-8 safe log tailing, atomic storage, summary)
//! - `Th08LaunchConfig` / `Th09..Th20LaunchConfig` (`last_error.txt` consumption & headline extraction)
//! - `LauncherUiLogic` (featured title selection, stage summary, error-notice classification)
//! - `PosterDecodeMath` (power-of-two `inSampleSize` calculation)

use std::fmt::Write as _;
use std::fs;
use std::path::{Path, PathBuf};

pub const CRASH_FILE: &str = "launch.crash.txt";
pub const SESSION_FILE: &str = "launch.in-progress";
pub const REPORT_FILE: &str = "launch-report.txt";
pub const LAST_ERROR_FILE: &str = "last_error.txt";

const MAX_LOG_CHARS: usize = 40_000;
const MAX_LOG_LINES: usize = 300;

// --- LaunchCrashNote ---

pub fn crash_note_session_was_starting(save_root: &Path) -> bool {
    save_root.join(SESSION_FILE).is_file()
}

pub fn crash_note_consume(save_root: &Path) -> Option<String> {
    let crash = save_root.join(CRASH_FILE);
    let session = save_root.join(SESSION_FILE);
    if !crash.is_file() {
        return None;
    }
    let text = fs::read_to_string(&crash)
        .ok()
        .map(|s| s.trim().to_string())
        .unwrap_or_default();
    let _ = fs::remove_file(&crash);
    let _ = fs::remove_file(&session);
    if text.is_empty() {
        None
    } else {
        Some(text)
    }
}

pub fn crash_note_describe(note: &str) -> String {
    let hint = if note.ends_with(" at 0x0") || note.contains("at null") {
        " That usually means a game file did not load. Re-import the game folder, and install the font if you have not already."
    } else {
        " The details above are what the engine was doing when it stopped."
    };
    format!("The game stopped unexpectedly. {note}{hint}")
}

// --- LaunchConfig (`last_error.txt` for TH08..TH20) ---

pub fn consume_last_error(save_dir: &Path) -> Option<String> {
    let file = save_dir.join(LAST_ERROR_FILE);
    if !file.is_file() {
        return None;
    }
    let text = fs::read_to_string(&file).ok().map(|s| s.trim().to_string());
    let _ = fs::remove_file(&file);
    text.filter(|s| !s.is_empty())
}

pub fn th08_error_headline(error_text: &str) -> String {
    let lines: Vec<&str> = error_text
        .lines()
        .map(|l| l.trim())
        .filter(|l| !l.is_empty())
        .collect();
    let first = lines
        .iter()
        .copied()
        .find(|l| !l.starts_with("th08 ") && !l.starts_with("backtrace"))
        .or_else(|| lines.first().copied())
        .unwrap_or("The TH08 engine stopped unexpectedly.");
    let char_count = first.chars().count();
    if char_count <= 220 {
        first.to_string()
    } else {
        let prefix: String = first.chars().take(217).collect();
        format!("{prefix}...")
    }
}

pub fn generic_error_headline(game_label: &str, error_text: &str) -> String {
    match error_text
        .lines()
        .map(|l| l.trim())
        .find(|l| !l.is_empty())
    {
        Some(line) => line.chars().take(220).collect(),
        None => format!("{game_label} stopped unexpectedly."),
    }
}

// --- LaunchReport ---

pub fn report_tail_of(file: &Path) -> String {
    if !file.is_file() {
        return format!("(missing: {})", file.display());
    }
    let text = match fs::read_to_string(file) {
        Ok(t) => t,
        Err(_) => return "(could not be read: IOException)".to_string(),
    };
    if text.trim().is_empty() {
        return "(empty)".to_string();
    }

    // Match Kotlin's `String.lines()` behavior (splits on `\r\n`, `\n`, `\r`, preserving trailing empty line if ends with `\n`)
    let lines: Vec<&str> = split_kotlin_lines(&text);
    let kept = if lines.len() > MAX_LOG_LINES {
        &lines[lines.len() - MAX_LOG_LINES..]
    } else {
        &lines[..]
    };
    let dropped_lines = lines.len() - kept.len();

    let mut body = kept.join("\n");
    let body_chars: Vec<char> = body.chars().collect();
    let mut dropped_chars = 0usize;
    if body_chars.len() > MAX_LOG_CHARS {
        dropped_chars = body_chars.len() - MAX_LOG_CHARS;
        body = body_chars[dropped_chars..].iter().collect();
    }

    let mut out = String::new();
    if dropped_lines > 0 || dropped_chars > 0 {
        out.push_str("(trimmed: ");
        if dropped_lines > 0 {
            let _ = write!(out, "{dropped_lines} earlier line(s)");
        }
        if dropped_lines > 0 && dropped_chars > 0 {
            out.push_str(", ");
        }
        if dropped_chars > 0 {
            let _ = write!(out, "{dropped_chars} earlier character(s)");
        }
        out.push_str(")\n");
    }
    out.push_str(&body);
    out
}

fn split_kotlin_lines(s: &str) -> Vec<&str> {
    let mut out = Vec::new();
    let bytes = s.as_bytes();
    let mut start = 0usize;
    let mut i = 0usize;
    while i < bytes.len() {
        if bytes[i] == b'\r' {
            out.push(&s[start..i]);
            if i + 1 < bytes.len() && bytes[i + 1] == b'\n' {
                i += 2;
            } else {
                i += 1;
            }
            start = i;
        } else if bytes[i] == b'\n' {
            out.push(&s[start..i]);
            i += 1;
            start = i;
        } else {
            i += 1;
        }
    }
    out.push(&s[start..]);
    out
}

fn describe_directory(dir: Option<&Path>) -> String {
    let d = match dir {
        Some(d) => d,
        None => return "(unknown)".to_string(),
    };
    if !d.is_dir() {
        return format!("{} (missing)", d.display());
    }
    let mut count = 0usize;
    let mut bytes = 0u64;
    if let Ok(rd) = fs::read_dir(d) {
        for entry in rd.flatten() {
            if let Ok(meta) = entry.metadata() {
                if meta.is_file() {
                    count += 1;
                    bytes += meta.len();
                }
            }
        }
    }
    format!("{} ({} files, {} KiB)", d.display(), count, bytes / 1024)
}

pub fn report_logs_for(save_dir: Option<&Path>, extra: Option<&Path>) -> Vec<PathBuf> {
    let mut found: Vec<PathBuf> = Vec::new();
    let push_unique = |list: &mut Vec<PathBuf>, p: PathBuf| {
        let canon = fs::canonicalize(&p).unwrap_or_else(|_| p.clone());
        if !list
            .iter()
            .any(|x| fs::canonicalize(x).unwrap_or_else(|_| x.clone()) == canon)
        {
            list.push(p);
        }
    };

    if let Some(ex) = extra {
        if ex.is_file() {
            push_unique(&mut found, ex.to_path_buf());
        }
    }
    let dir = match save_dir {
        Some(d) if d.is_dir() => d,
        _ => return found,
    };
    let primary = dir.join("log.txt");
    if primary.is_file() {
        push_unique(&mut found, primary);
    }
    if let Ok(rd) = fs::read_dir(dir) {
        let mut others: Vec<PathBuf> = rd
            .flatten()
            .map(|e| e.path())
            .filter(|p| {
                p.is_file()
                    && p.extension()
                        .and_then(|s| s.to_str())
                        .map(|ext| ext.eq_ignore_ascii_case("log") || ext.eq_ignore_ascii_case("txt"))
                        .unwrap_or(false)
            })
            .collect();
        others.sort_by(|a, b| a.file_name().cmp(&b.file_name()));
        for p in others {
            push_unique(&mut found, p);
        }
    }
    found
}

pub fn report_compose(
    title: &str,
    reason: &str,
    crash_note: Option<&str>,
    app_version: &str,
    platform: &str,
    data_dir: Option<&Path>,
    save_dir: Option<&Path>,
    logs: &[PathBuf],
) -> String {
    let mut out = String::new();
    let heading = format!("{title} could not start");
    let _ = writeln!(out, "{heading}");
    let _ = writeln!(out, "{}", "=".repeat(heading.chars().count()));
    out.push('\n');
    if !app_version.trim().is_empty() {
        let _ = writeln!(out, "App:      {app_version}");
    }
    if !platform.trim().is_empty() {
        let _ = writeln!(out, "Device:   {platform}");
    }
    out.push('\n');

    out.push_str("Reason\n------\n");
    let trimmed_reason = reason.trim();
    let _ = writeln!(
        out,
        "{}",
        if trimmed_reason.is_empty() {
            "(none recorded)"
        } else {
            trimmed_reason
        }
    );
    out.push('\n');

    if let Some(note) = crash_note.map(|s| s.trim()).filter(|s| !s.is_empty()) {
        out.push_str("Crash record\n------------\n");
        let _ = writeln!(out, "{note}");
        out.push('\n');
    }

    out.push_str("Files\n-----\n");
    let _ = writeln!(out, "Game data: {}", describe_directory(data_dir));
    let _ = writeln!(out, "Saves:     {}", describe_directory(save_dir));
    out.push('\n');

    if logs.is_empty() {
        out.push_str("Engine log\n----------\n");
        out.push_str("(no log file found; the engine stopped before writing one)\n");
    }
    for log in logs {
        let name = log
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .unwrap_or_default();
        let lhead = format!("Engine log: {name}");
        let _ = writeln!(out, "{lhead}");
        let _ = writeln!(out, "{}", "-".repeat(lhead.chars().count()));
        let _ = writeln!(out, "{}", report_tail_of(log));
    }
    out
}

pub fn report_store(files_dir: &Path, report: &str) {
    let _ = fs::create_dir_all(files_dir);
    let target = files_dir.join(REPORT_FILE);
    let incoming = files_dir.join(format!(".incoming-{REPORT_FILE}"));
    if fs::write(&incoming, report).is_ok() {
        let _ = fs::remove_file(&target);
        if fs::rename(&incoming, &target).is_err() {
            let _ = fs::remove_file(&incoming);
        }
    }
}

pub fn report_last(files_dir: &Path) -> Option<String> {
    let file = files_dir.join(REPORT_FILE);
    if !file.is_file() {
        return None;
    }
    fs::read_to_string(&file)
        .ok()
        .filter(|s| !s.trim().is_empty())
}

fn is_rule_or_heading(line: &str) -> bool {
    line == "Reason" || (!line.is_empty() && line.chars().all(|c| c == '-' || c == '='))
}

pub fn report_summary(report: &str) -> String {
    let lines = split_kotlin_lines(report);
    let reason_at = lines.iter().position(|l| l.trim() == "Reason");
    let reason = reason_at.and_then(|idx| {
        lines[idx + 1..]
            .iter()
            .map(|l| l.trim())
            .find(|l| !l.is_empty() && !is_rule_or_heading(l))
    });
    let title = lines
        .iter()
        .map(|l| l.trim())
        .find(|l| !l.is_empty() && !is_rule_or_heading(l))
        .unwrap_or("");

    match (title.is_empty(), reason) {
        (true, None) => "Something stopped. Tap Copy error log to get the details.".to_string(),
        (false, None) => title.to_string(),
        (true, Some(r)) => r.to_string(),
        (false, Some(r)) => format!("{title}. {r}"),
    }
}

// --- LauncherUiLogic & PosterDecodeMath ---

pub fn stage_summary(installed: bool, font_installed: bool, patched: bool) -> String {
    if !installed {
        return "Import game files to play".to_string();
    }
    let mut parts = Vec::with_capacity(3);
    if patched {
        parts.push("English patch");
    }
    parts.push(if font_installed {
        "Japanese font ready"
    } else {
        "Bundled M+ 1p font"
    });
    parts.push("Touch & gamepad");
    parts.join(" · ")
}

pub fn required_archive_summary(game_id: &str) -> &'static str {
    match game_id {
        "th06" => "TH06 game files",
        "th07" => "TH07 game files",
        "th08" => "TH08 game files",
        "th09" => "TH09 game files",
        "th10" => "TH10 game files",
        "th11" => "TH11 game files",
        "th12" => "TH12 game files (v1.00b)",
        "th13" => "TH13 game files (v1.00c)",
        "th14" => "TH14 game files (v1.00b)",
        "th15" => "TH15 game files (v1.00b)",
        "th16" => "TH16 game files (v1.00a)",
        "th17" => "TH17 game files (v1.00b)",
        "th18" => "TH18 game files",
        "th19" => "TH19 game files",
        "th20" => "TH20 game files (v1.00a)",
        _ => "game files",
    }
}

pub fn optional_files_summary(game_id: &str) -> &'static str {
    match game_id {
        "th06" | "th07" | "th08" | "th09" | "th10" | "th11" | "th12" | "th13" | "th14"
        | "th15" | "th16" | "th17" | "th18" | "th19" | "th20" => {
            "Background music, custom Japanese fonts, and existing saves are imported automatically when present."
        }
        _ => "Background music, fonts, and saves are imported automatically when present.",
    }
}

pub fn looks_like_error_notice(message: &str) -> bool {
    let text = message.to_lowercase();
    text.contains("could not")
        || text.contains("failed")
        || text.contains("missing")
        || text.contains("not a valid")
        || text.contains("cannot ")
        || text.contains("empty")
        || text.contains("stopped")
        || text.contains("unable")
}

pub fn compute_poster_sample_size(
    src_width: i32,
    src_height: i32,
    req_width: i32,
    req_height: i32,
) -> i32 {
    if src_width <= 0 || src_height <= 0 || req_width <= 0 || req_height <= 0 {
        return 1;
    }
    let mut sample = 1;
    let half_w = src_width / 2;
    let half_h = src_height / 2;
    while half_w / sample >= req_width && half_h / sample >= req_height {
        sample *= 2;
    }
    sample
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn crash_note_and_report_summary_match_expected_text() {
        assert!(crash_note_describe("SIGSEGV at 0x0").contains("Re-import the game folder"));
        assert!(crash_note_describe("SIGABRT at 0x1234").contains("details above"));

        let report = "TH06 could not start\n====================\n\nReason\n------\nMissing archive.\n";
        assert_eq!(report_summary(report), "TH06 could not start. Missing archive.");
        assert_eq!(compute_poster_sample_size(2048, 2048, 640, 640), 2);
        assert_eq!(compute_poster_sample_size(2048, 2048, 128, 128), 16);
        assert_eq!(compute_poster_sample_size(2048, 2048, 129, 129), 8);
    }
}
