//! Unified Rust implementation of folder-import planning (`TH06`–`TH20`), install directory
//! validation, `GameRegistry` readiness checks, `FontInstallRules`, `FontSetupState`, and
//! `TransactionalInstallSwap`.

use crate::archives::{
    is_valid_content_file, is_valid_font_file, is_valid_pbg4_header, is_valid_th12_executable_file,
    looks_like_font,
};
use std::collections::HashSet;
use std::fs::{self, File};
use std::io::Read;
use std::path::{Path, PathBuf};
use touhou_cp932::json::JsonValue;

pub const FONT_FILE_NAME: &str = "msgothic.ttc";
pub const MINCHO_FONT_FILE_NAME: &str = "msmincho.ttc";
pub const ROLE_MUSIC: &str = "music";
pub const ROLE_FONT: &str = "font";
pub const ROLE_GAME: &str = "game";
pub const ROLE_EXECUTABLE: &str = "executable";
pub const ROLE_SAVE: &str = "save";
pub const ROLE_SCORE: &str = "score";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Candidate {
    pub name: String,
    pub directory: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PlanStep {
    pub role: String,
    pub source_name: String,
    pub target_name: String,
    pub required: bool,
    pub directory: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PlanOutcome {
    Ready(Vec<PlanStep>),
    Rejection(String),
}

impl PlanOutcome {
    pub fn to_json(&self) -> JsonValue {
        match self {
            PlanOutcome::Ready(steps) => {
                let arr = steps
                    .iter()
                    .map(|s| {
                        JsonValue::Object(vec![
                            ("role".to_string(), JsonValue::Str(s.role.clone())),
                            (
                                "sourceName".to_string(),
                                JsonValue::Str(s.source_name.clone()),
                            ),
                            (
                                "targetName".to_string(),
                                JsonValue::Str(s.target_name.clone()),
                            ),
                            ("required".to_string(), JsonValue::Bool(s.required)),
                            ("directory".to_string(), JsonValue::Str(s.directory.clone())),
                        ])
                    })
                    .collect();
                JsonValue::Object(vec![
                    ("ok".to_string(), JsonValue::Bool(true)),
                    ("plan".to_string(), JsonValue::Array(arr)),
                ])
            }
            PlanOutcome::Rejection(reason) => JsonValue::Object(vec![
                ("ok".to_string(), JsonValue::Bool(false)),
                ("reason".to_string(), JsonValue::Str(reason.clone())),
            ]),
        }
    }
}

pub fn parse_game_number(game_id: &str) -> Option<i32> {
    let lower = game_id.trim().to_ascii_lowercase();
    let num = lower.strip_prefix("th")?.parse::<i32>().ok()?;
    if (6..=20).contains(&num) && num != 5 {
        Some(num)
    } else {
        None
    }
}

// --- Font rules & setup state ---

pub fn font_names_for(game_id: &str) -> Vec<&'static str> {
    if game_id.eq_ignore_ascii_case("th06") {
        vec![FONT_FILE_NAME, "NotoSansJP-Regular.ttf"]
    } else {
        vec![FONT_FILE_NAME]
    }
}

pub fn font_stored_name(chosen_name: &str, header: &[u8]) -> Option<&'static str> {
    if chosen_name.trim().is_empty() {
        return None;
    }
    if looks_like_font(header) {
        Some(FONT_FILE_NAME)
    } else {
        None
    }
}

pub fn font_setup_screen(font_installed: bool, permanently_dismissed: bool) -> &'static str {
    if permanently_dismissed || font_installed {
        "NOT_NEEDED"
    } else {
        "ASK"
    }
}

pub fn font_setup_offer(font_works: bool, bundled_available: bool) -> &'static str {
    if font_works {
        "OPTIONAL"
    } else if bundled_available {
        "NONE"
    } else {
        "REQUIRED"
    }
}

pub fn font_scan_message(
    search_finished: bool,
    found: bool,
    searched_shared_storage: bool,
) -> &'static str {
    if !search_finished {
        "NOT_LOOKED"
    } else if found {
        "FOUND_ON_DEVICE"
    } else if searched_shared_storage {
        "NOT_FOUND"
    } else {
        "NOT_FOUND_LOOKED_PARTIALLY"
    }
}

pub fn font_install_label(scan_message: &str) -> String {
    if scan_message == "FOUND_ON_DEVICE" {
        "Install the copy found on this device".to_string()
    } else {
        format!("Choose {FONT_FILE_NAME}")
    }
}

// --- TH06 specific rules ---

const TH06_ROLE_NAMES: [&str; 6] = ["CM", "ED", "IN", "MD", "ST", "TL"];
const TH06_ROLE_PRIMARY_SUFFIX: [&str; 6] =
    ["CM.dat", "ED.DAT", "IN.dat", "MD.dat", "ST.dat", "TL.dat"];

fn ends_with_ci(s: &str, suffix: &str) -> bool {
    s.len() >= suffix.len() && s[s.len() - suffix.len()..].eq_ignore_ascii_case(suffix)
}

pub fn th06_safe_name(name: &str) -> Result<&str, &'static str> {
    if name.trim().is_empty()
        || name == "."
        || name == ".."
        || name.contains('/')
        || name.contains('\\')
        || name.contains(':')
        || name.chars().any(|c| (c as u32) < 0x20)
    {
        return Err("Unsafe filename in selected folder");
    }
    Ok(name)
}

pub fn th06_is_music_track(name: &str) -> bool {
    if ends_with_ci(name, "thbgm.dat") || ends_with_ci(name, "thbgm.fmt") {
        return false;
    }
    has_two_digit_music_suffix(name, ".wav")
}

pub fn th06_is_music_loop(name: &str) -> bool {
    has_two_digit_music_suffix(name, ".pos")
}

pub fn th06_is_music_file(name: &str) -> bool {
    th06_is_music_track(name) || th06_is_music_loop(name)
}

fn has_two_digit_music_suffix(name: &str, ext: &str) -> bool {
    if name.len() < 7 || !ends_with_ci(name, ext) {
        return false;
    }
    let stem = &name[..name.len() - ext.len()];
    let bytes = stem.as_bytes();
    let n = bytes.len();
    n >= 3
        && bytes[n - 3] == b'_'
        && bytes[n - 2].is_ascii_digit()
        && bytes[n - 1].is_ascii_digit()
}

fn th06_is_fallback_archive(name: &str) -> bool {
    let base = name.rsplit(['/', '\\']).next().unwrap_or(name);
    let lower = base.to_ascii_lowercase();
    lower.starts_with("tolol") || lower.starts_with("totol")
}

pub fn th06_role_of(name: &str) -> Option<&'static str> {
    for (idx, &role) in TH06_ROLE_NAMES.iter().enumerate() {
        let suffix = format!("{role}.dat");
        if ends_with_ci(name, &suffix) {
            return Some(TH06_ROLE_NAMES[idx]);
        }
    }
    None
}

fn th06_matches_for_role(names: &[String], role_idx: usize) -> Vec<String> {
    let suffix = format!("{}.dat", TH06_ROLE_NAMES[role_idx]);
    let matched: Vec<String> = names
        .iter()
        .filter(|c| ends_with_ci(c, &suffix))
        .cloned()
        .collect();
    if matched.len() <= 1 {
        return matched;
    }
    let primary: Vec<String> = matched
        .iter()
        .filter(|c| !th06_is_fallback_archive(c))
        .cloned()
        .collect();
    if primary.len() == 1 {
        primary
    } else {
        matched
    }
}

pub fn th06_required_archive_set(names: &[String]) -> Option<Vec<String>> {
    let mut resolved = Vec::with_capacity(6);
    for idx in 0..6 {
        let m = th06_matches_for_role(names, idx);
        if m.len() != 1 {
            return None;
        }
        resolved.push(m.into_iter().next().unwrap());
    }
    Some(resolved)
}

pub fn th06_matching_archive_name(names: &[String], expected: &str) -> Option<String> {
    for idx in 0..6 {
        let suffix = format!("{}.dat", TH06_ROLE_NAMES[idx]);
        if ends_with_ci(expected, &suffix) {
            let m = th06_matches_for_role(names, idx);
            return if m.len() == 1 { m.into_iter().next() } else { None };
        }
    }
    names.iter().find(|n| n.as_str() == expected).cloned()
}

pub fn th06_describe_problem(names: &[String]) -> String {
    for idx in 0..6 {
        let m = th06_matches_for_role(names, idx);
        if m.is_empty() {
            return format!(
                "No *{} archive found for the {} role.",
                TH06_ROLE_PRIMARY_SUFFIX[idx], TH06_ROLE_NAMES[idx]
            );
        }
        if m.len() > 1 {
            return format!(
                "Ambiguous {} role: {}.",
                TH06_ROLE_NAMES[idx],
                m.join(", ")
            );
        }
    }
    "The selected folder does not contain a complete TH06 1.02 archive set.".to_string()
}

pub fn th06_missing_roles(names: &[String]) -> Vec<&'static str> {
    (0..6)
        .filter(|&idx| th06_matches_for_role(names, idx).len() != 1)
        .map(|idx| TH06_ROLE_NAMES[idx])
        .collect()
}

pub fn import_steps_launch_problem(game_id: &str, installed: &[String]) -> Option<String> {
    match game_id {
        "th06" => {
            let missing = th06_missing_roles(installed);
            if missing.is_empty() {
                None
            } else {
                let formatted: Vec<String> =
                    missing.into_iter().map(|r| format!("{r} archive")).collect();
                Some(format!("Still needed: {}.", formatted.join(", ")))
            }
        }
        "th07" => {
            let count = installed
                .iter()
                .filter(|n| n.eq_ignore_ascii_case("th07.dat"))
                .count();
            if count == 1 {
                None
            } else {
                Some("Still needed: th07.dat.".to_string())
            }
        }
        _ => None,
    }
}

pub fn import_steps_slot_for(game_id: &str, name: &str) -> Option<&'static str> {
    let music = if game_id == "th06" {
        th06_is_music_file(name)
    } else {
        name.eq_ignore_ascii_case("thbgm.dat") || name.eq_ignore_ascii_case("thbgm.fmt")
    };
    if music {
        return Some(ROLE_MUSIC);
    }
    if game_id == "th06" {
        return th06_role_of(name);
    }
    if name.eq_ignore_ascii_case("th07.dat") {
        Some(ROLE_GAME)
    } else if name.eq_ignore_ascii_case(FONT_FILE_NAME) {
        Some(ROLE_FONT)
    } else {
        None
    }
}

// --- Unified FolderImport planner (TH06..TH20) ---

pub fn plan_folder(game_id: &str, candidates: &[Candidate]) -> PlanOutcome {
    match game_id {
        "th06" => plan_th06(candidates),
        "th07" => plan_th07(candidates),
        "th08" => plan_th08(candidates),
        "th09" => plan_th09(candidates),
        "th10" => plan_tha1_single(candidates, 10, true, false),
        "th11" => plan_tha1_single(candidates, 11, true, true),
        "th12" => plan_th12(candidates),
        "th13" | "th14" | "th15" | "th16" | "th17" | "th18" | "th19" | "th20" => {
            let num = parse_game_number(game_id).unwrap();
            plan_tha1_single(candidates, num, false, false)
        }
        other => PlanOutcome::Rejection(format!("{other} is not an importable title.")),
    }
}

fn plan_th06(candidates: &[Candidate]) -> PlanOutcome {
    let top_names: Vec<String> = candidates
        .iter()
        .filter(|c| c.directory == ".")
        .map(|c| c.name.clone())
        .collect();
    let resolved = match th06_required_archive_set(&top_names) {
        Some(r) => r,
        None => {
            return PlanOutcome::Rejection(format!(
                "{} Pick the folder that holds your TH06 install.",
                th06_describe_problem(&top_names)
            ))
        }
    };

    let mut steps: Vec<PlanStep> = resolved
        .into_iter()
        .map(|name| PlanStep {
            role: th06_role_of(&name).unwrap_or("").to_string(),
            source_name: name.clone(),
            target_name: name,
            required: true,
            directory: ".".to_string(),
        })
        .collect();

    let mut sorted_top = top_names.clone();
    sorted_top.sort();
    if let Some(font) = sorted_top.iter().find(|n| {
        n.eq_ignore_ascii_case("msgothic.ttc") || n.eq_ignore_ascii_case("NotoSansJP-Regular.ttf")
    }) {
        steps.push(PlanStep {
            role: ROLE_FONT.to_string(),
            source_name: font.clone(),
            target_name: font.clone(),
            required: false,
            directory: ".".to_string(),
        });
    }
    if let Some(score) = sorted_top
        .iter()
        .find(|n| n.eq_ignore_ascii_case("score.dat"))
    {
        steps.push(PlanStep {
            role: ROLE_SCORE.to_string(),
            source_name: score.clone(),
            target_name: score.clone(),
            required: false,
            directory: ".".to_string(),
        });
    }

    let mut music_cands: Vec<&Candidate> = candidates
        .iter()
        .filter(|c| th06_is_music_file(&c.name))
        .collect();
    music_cands.sort_by(|a, b| {
        (a.directory != ".")
            .cmp(&(b.directory != "."))
            .then_with(|| a.name.cmp(&b.name))
    });
    let mut seen = HashSet::new();
    for c in music_cands {
        if seen.insert(c.name.clone()) {
            steps.push(PlanStep {
                role: ROLE_MUSIC.to_string(),
                source_name: c.name.clone(),
                target_name: c.name.clone(),
                required: false,
                directory: c.directory.clone(),
            });
        }
    }

    PlanOutcome::Ready(steps)
}

fn plan_th07(candidates: &[Candidate]) -> PlanOutcome {
    let top_names: Vec<String> = candidates
        .iter()
        .filter(|c| c.directory == ".")
        .map(|c| c.name.clone())
        .collect();
    let game = match top_names.iter().find(|n| n.eq_ignore_ascii_case("th07.dat")) {
        Some(g) => g.clone(),
        None => {
            return PlanOutcome::Rejection(
                "This folder has no th07.dat. Pick the folder that contains your TH07 game files."
                    .to_string(),
            )
        }
    };
    let mut steps = vec![PlanStep {
        role: ROLE_GAME.to_string(),
        source_name: game.clone(),
        target_name: game,
        required: true,
        directory: ".".to_string(),
    }];
    if let Some(font) = top_names
        .iter()
        .find(|n| n.eq_ignore_ascii_case(FONT_FILE_NAME))
    {
        steps.push(PlanStep {
            role: ROLE_FONT.to_string(),
            source_name: font.clone(),
            target_name: font.clone(),
            required: false,
            directory: ".".to_string(),
        });
    }

    let has_loose_table = candidates
        .iter()
        .any(|c| c.name.eq_ignore_ascii_case("thbgm.fmt"));
    let has_archive = candidates
        .iter()
        .any(|c| c.name.eq_ignore_ascii_case("thbgm.dat"));
    if !(has_archive && !has_loose_table) {
        let mut chosen: Vec<&Candidate> = candidates
            .iter()
            .filter(|c| {
                c.name.eq_ignore_ascii_case("thbgm.dat")
                    || c.name.eq_ignore_ascii_case("thbgm.fmt")
            })
            .collect();
        chosen.sort_by(|a, b| {
            (a.directory != ".")
                .cmp(&(b.directory != "."))
                .then_with(|| a.name.cmp(&b.name))
        });
        let mut seen = HashSet::new();
        for c in chosen {
            if seen.insert(c.name.clone()) {
                steps.push(PlanStep {
                    role: ROLE_MUSIC.to_string(),
                    source_name: c.name.clone(),
                    target_name: c.name.clone(),
                    required: false,
                    directory: c.directory.clone(),
                });
            }
        }
    }

    PlanOutcome::Ready(steps)
}

fn is_gothic_font_name(name: &str) -> bool {
    name.eq_ignore_ascii_case("msgothic.ttc") || name.eq_ignore_ascii_case("msgothic.ttf")
}

fn is_mincho_font_name(name: &str) -> bool {
    name.eq_ignore_ascii_case("msmincho.ttc") || name.eq_ignore_ascii_case("msmincho.ttf")
}

fn plan_th08(candidates: &[Candidate]) -> PlanOutcome {
    if candidates.is_empty() {
        return PlanOutcome::Rejection(
            "That folder is empty or cannot be read. Pick the folder that holds th08.dat (or th08.pak)."
                .to_string(),
        );
    }
    let top: Vec<&Candidate> = candidates.iter().filter(|c| c.directory == ".").collect();
    let content = top
        .iter()
        .copied()
        .find(|c| c.name.eq_ignore_ascii_case("th08.pak"))
        .or_else(|| {
            top.iter()
                .copied()
                .find(|c| c.name.eq_ignore_ascii_case("th08.dat"))
        });
    let content = match content {
        Some(c) => c,
        None => {
            return PlanOutcome::Rejection(
                "That folder is missing th08.dat (or th08.pak). Pick the folder containing your Touhou 8 game files."
                    .to_string(),
            )
        }
    };

    let target_content = if content.name.eq_ignore_ascii_case("th08.pak") {
        "th08.pak"
    } else {
        "th08.dat"
    };
    let mut steps = vec![PlanStep {
        role: ROLE_GAME.to_string(),
        source_name: content.name.clone(),
        target_name: target_content.to_string(),
        required: true,
        directory: content.directory.clone(),
    }];

    let bgm = top
        .iter()
        .copied()
        .find(|c| c.name.eq_ignore_ascii_case("thbgm.pak"))
        .or_else(|| {
            top.iter()
                .copied()
                .find(|c| c.name.eq_ignore_ascii_case("thbgm.dat"))
        });
    if let Some(b) = bgm {
        let target_bgm = if b.name.eq_ignore_ascii_case("thbgm.pak") {
            "thbgm.pak"
        } else {
            "thbgm.dat"
        };
        steps.push(PlanStep {
            role: ROLE_MUSIC.to_string(),
            source_name: b.name.clone(),
            target_name: target_bgm.to_string(),
            required: false,
            directory: b.directory.clone(),
        });
    }
    if let Some(f) = top.iter().copied().find(|c| is_gothic_font_name(&c.name)) {
        steps.push(PlanStep {
            role: ROLE_FONT.to_string(),
            source_name: f.name.clone(),
            target_name: FONT_FILE_NAME.to_string(),
            required: false,
            directory: f.directory.clone(),
        });
    }
    if let Some(s) = top
        .iter()
        .copied()
        .find(|c| c.name.eq_ignore_ascii_case("score.dat"))
    {
        steps.push(PlanStep {
            role: ROLE_SAVE.to_string(),
            source_name: s.name.clone(),
            target_name: "score.dat".to_string(),
            required: false,
            directory: s.directory.clone(),
        });
    }
    if let Some(cfg) = top
        .iter()
        .copied()
        .find(|c| c.name.eq_ignore_ascii_case("th08.cfg"))
    {
        steps.push(PlanStep {
            role: ROLE_SAVE.to_string(),
            source_name: cfg.name.clone(),
            target_name: "th08.cfg".to_string(),
            required: false,
            directory: cfg.directory.clone(),
        });
    }
    PlanOutcome::Ready(steps)
}

fn pick_bgm_root_first<'a>(candidates: &'a [Candidate]) -> Option<&'a Candidate> {
    candidates
        .iter()
        .find(|c| c.directory == "." && c.name.eq_ignore_ascii_case("thbgm.dat"))
        .or_else(|| {
            candidates
                .iter()
                .find(|c| c.directory != "." && c.name.eq_ignore_ascii_case("thbgm.dat"))
        })
}

fn plan_th09(candidates: &[Candidate]) -> PlanOutcome {
    if candidates.is_empty() {
        return PlanOutcome::Rejection(
            "That folder is empty or cannot be read. Pick the folder that holds th09.dat."
                .to_string(),
        );
    }
    let top: Vec<&Candidate> = candidates.iter().filter(|c| c.directory == ".").collect();
    let content = match top
        .iter()
        .copied()
        .find(|c| c.name.eq_ignore_ascii_case("th09.dat"))
    {
        Some(c) => c,
        None => {
            return PlanOutcome::Rejection(
                "That folder is missing th09.dat. Pick the folder containing your Touhou 9 game files."
                    .to_string(),
            )
        }
    };
    let mut steps = vec![PlanStep {
        role: ROLE_GAME.to_string(),
        source_name: content.name.clone(),
        target_name: "th09.dat".to_string(),
        required: true,
        directory: content.directory.clone(),
    }];
    if let Some(bgm) = pick_bgm_root_first(candidates) {
        steps.push(PlanStep {
            role: ROLE_MUSIC.to_string(),
            source_name: bgm.name.clone(),
            target_name: "thbgm.dat".to_string(),
            required: false,
            directory: bgm.directory.clone(),
        });
    }
    if let Some(f) = top.iter().copied().find(|c| is_gothic_font_name(&c.name)) {
        steps.push(PlanStep {
            role: ROLE_FONT.to_string(),
            source_name: f.name.clone(),
            target_name: FONT_FILE_NAME.to_string(),
            required: false,
            directory: f.directory.clone(),
        });
    }
    if let Some(s) = top
        .iter()
        .copied()
        .find(|c| c.name.eq_ignore_ascii_case("score.dat"))
    {
        steps.push(PlanStep {
            role: ROLE_SAVE.to_string(),
            source_name: s.name.clone(),
            target_name: "score.dat".to_string(),
            required: false,
            directory: s.directory.clone(),
        });
    }
    if let Some(cfg) = top
        .iter()
        .copied()
        .find(|c| c.name.eq_ignore_ascii_case("th09.cfg"))
    {
        steps.push(PlanStep {
            role: ROLE_SAVE.to_string(),
            source_name: cfg.name.clone(),
            target_name: "th09.cfg".to_string(),
            required: false,
            directory: cfg.directory.clone(),
        });
    }
    PlanOutcome::Ready(steps)
}

fn plan_tha1_single(
    candidates: &[Candidate],
    num: i32,
    include_cfg: bool,
    include_mincho: bool,
) -> PlanOutcome {
    let content_file = format!("th{num}.dat");
    let alt_e = format!("th{num}e.dat");
    let alt_c = format!("th{num}c.dat");
    let score_file = format!("scoreth{num}.dat");
    let cfg_file = format!("th{num}.cfg");

    if candidates.is_empty() {
        return PlanOutcome::Rejection(format!(
            "That folder is empty or cannot be read. Pick the folder that holds {content_file}."
        ));
    }
    let top: Vec<&Candidate> = candidates.iter().filter(|c| c.directory == ".").collect();
    let content = top
        .iter()
        .copied()
        .find(|c| c.name.eq_ignore_ascii_case(&content_file))
        .or_else(|| {
            top.iter().copied().find(|c| {
                c.name.eq_ignore_ascii_case(&alt_e) || c.name.eq_ignore_ascii_case(&alt_c)
            })
        });
    let content = match content {
        Some(c) => c,
        None => {
            return PlanOutcome::Rejection(format!(
                "That folder is missing {content_file}. Pick the folder containing your Touhou {num} game files."
            ))
        }
    };

    let mut steps = vec![PlanStep {
        role: ROLE_GAME.to_string(),
        source_name: content.name.clone(),
        target_name: content_file,
        required: true,
        directory: content.directory.clone(),
    }];
    if let Some(bgm) = pick_bgm_root_first(candidates) {
        steps.push(PlanStep {
            role: ROLE_MUSIC.to_string(),
            source_name: bgm.name.clone(),
            target_name: "thbgm.dat".to_string(),
            required: false,
            directory: bgm.directory.clone(),
        });
    }
    if let Some(f) = top.iter().copied().find(|c| is_gothic_font_name(&c.name)) {
        steps.push(PlanStep {
            role: ROLE_FONT.to_string(),
            source_name: f.name.clone(),
            target_name: FONT_FILE_NAME.to_string(),
            required: false,
            directory: f.directory.clone(),
        });
    }
    if include_mincho {
        if let Some(mf) = top.iter().copied().find(|c| is_mincho_font_name(&c.name)) {
            steps.push(PlanStep {
                role: ROLE_FONT.to_string(),
                source_name: mf.name.clone(),
                target_name: MINCHO_FONT_FILE_NAME.to_string(),
                required: false,
                directory: mf.directory.clone(),
            });
        }
    }
    if let Some(s) = top
        .iter()
        .copied()
        .find(|c| c.name.eq_ignore_ascii_case(&score_file))
    {
        steps.push(PlanStep {
            role: ROLE_SAVE.to_string(),
            source_name: s.name.clone(),
            target_name: score_file,
            required: false,
            directory: s.directory.clone(),
        });
    }
    if include_cfg {
        if let Some(cfg) = top
            .iter()
            .copied()
            .find(|c| c.name.eq_ignore_ascii_case(&cfg_file))
        {
            steps.push(PlanStep {
                role: ROLE_SAVE.to_string(),
                source_name: cfg.name.clone(),
                target_name: cfg_file,
                required: false,
                directory: cfg.directory.clone(),
            });
        }
    }
    PlanOutcome::Ready(steps)
}

fn plan_th12(candidates: &[Candidate]) -> PlanOutcome {
    if candidates.is_empty() {
        return PlanOutcome::Rejection(
            "That folder is empty or cannot be read. Pick the folder containing your Touhou 12 game files."
                .to_string(),
        );
    }
    let top: Vec<&Candidate> = candidates.iter().filter(|c| c.directory == ".").collect();
    let content = top
        .iter()
        .copied()
        .find(|c| c.name.eq_ignore_ascii_case("th12.dat"))
        .or_else(|| {
            top.iter().copied().find(|c| {
                c.name.eq_ignore_ascii_case("th12e.dat")
                    || c.name.eq_ignore_ascii_case("th12c.dat")
            })
        });
    let exe = top
        .iter()
        .copied()
        .find(|c| c.name.eq_ignore_ascii_case("th12.exe"))
        .or_else(|| {
            top.iter().copied().find(|c| {
                c.name.eq_ignore_ascii_case("th12e.exe")
                    || c.name.eq_ignore_ascii_case("th12c.exe")
            })
        });

    match (content, exe) {
        (None, None) => {
            return PlanOutcome::Rejection(
                "That folder is missing th12.dat and th12.exe. Pick the folder containing your Touhou 12 (v1.00b) game files."
                    .to_string(),
            )
        }
        (None, Some(_)) => {
            return PlanOutcome::Rejection(
                "That folder is missing th12.dat. Pick the folder containing your Touhou 12 game files."
                    .to_string(),
            )
        }
        (Some(_), None) => {
            return PlanOutcome::Rejection(
                "That folder is missing th12.exe (v1.00b). Touhou 12 requires both th12.dat and th12.exe."
                    .to_string(),
            )
        }
        (Some(content), Some(exe)) => {
            let mut steps = vec![
                PlanStep {
                    role: ROLE_GAME.to_string(),
                    source_name: content.name.clone(),
                    target_name: "th12.dat".to_string(),
                    required: true,
                    directory: content.directory.clone(),
                },
                PlanStep {
                    role: ROLE_EXECUTABLE.to_string(),
                    source_name: exe.name.clone(),
                    target_name: "th12.exe".to_string(),
                    required: true,
                    directory: exe.directory.clone(),
                },
            ];
            if let Some(bgm) = pick_bgm_root_first(candidates) {
                steps.push(PlanStep {
                    role: ROLE_MUSIC.to_string(),
                    source_name: bgm.name.clone(),
                    target_name: "thbgm.dat".to_string(),
                    required: false,
                    directory: bgm.directory.clone(),
                });
            }
            if let Some(f) = top.iter().copied().find(|c| is_gothic_font_name(&c.name)) {
                steps.push(PlanStep {
                    role: ROLE_FONT.to_string(),
                    source_name: f.name.clone(),
                    target_name: FONT_FILE_NAME.to_string(),
                    required: false,
                    directory: f.directory.clone(),
                });
            }
            if let Some(mf) = top.iter().copied().find(|c| is_mincho_font_name(&c.name)) {
                steps.push(PlanStep {
                    role: ROLE_FONT.to_string(),
                    source_name: mf.name.clone(),
                    target_name: MINCHO_FONT_FILE_NAME.to_string(),
                    required: false,
                    directory: mf.directory.clone(),
                });
            }
            if let Some(s) = top
                .iter()
                .copied()
                .find(|c| c.name.eq_ignore_ascii_case("scoreth12.dat"))
            {
                steps.push(PlanStep {
                    role: ROLE_SAVE.to_string(),
                    source_name: s.name.clone(),
                    target_name: "scoreth12.dat".to_string(),
                    required: false,
                    directory: s.directory.clone(),
                });
            }
            if let Some(cfg) = top
                .iter()
                .copied()
                .find(|c| c.name.eq_ignore_ascii_case("th12.cfg"))
            {
                steps.push(PlanStep {
                    role: ROLE_SAVE.to_string(),
                    source_name: cfg.name.clone(),
                    target_name: "th12.cfg".to_string(),
                    required: false,
                    directory: cfg.directory.clone(),
                });
            }
            PlanOutcome::Ready(steps)
        }
    }
}

pub fn unreadable_reason(plan: &[PlanStep], unreadable: &HashSet<String>) -> Option<String> {
    let required: Vec<&PlanStep> = plan.iter().filter(|s| s.required).collect();
    let bad: Vec<&str> = required
        .iter()
        .filter(|s| unreadable.contains(&s.source_name))
        .map(|s| s.source_name.as_str())
        .collect();
    if bad.is_empty() || bad.len() < required.len() {
        return None;
    }
    Some(format!(
        "None of the archive files here can be read as TH06 archives ({}). Check that the copy is complete.",
        bad.join(", ")
    ))
}

// --- Installed GameRegistry & Directory Inspection ---

fn non_empty_files(dir: &Path) -> Vec<(String, PathBuf, u64)> {
    let mut out = Vec::new();
    if let Ok(rd) = fs::read_dir(dir) {
        for entry in rd.flatten() {
            let p = entry.path();
            if let Ok(meta) = entry.metadata() {
                if meta.is_file() {
                    out.push((
                        entry.file_name().to_string_lossy().into_owned(),
                        p,
                        meta.len(),
                    ));
                }
            }
        }
    }
    out
}

pub fn is_game_imported(games_root: &Path, game_id: &str) -> bool {
    let dir = games_root.join(game_id);
    if !dir.is_dir() {
        return false;
    }
    let files = non_empty_files(&dir);
    let non_empty_names: Vec<String> = files
        .iter()
        .filter(|(_, _, len)| *len > 0)
        .map(|(n, _, _)| n.clone())
        .collect();

    match game_id {
        "th06" => {
            if let Some(req) = th06_required_archive_set(&non_empty_names) {
                req.iter()
                    .all(|w| th06_matching_archive_name(&non_empty_names, w).is_some())
            } else {
                false
            }
        }
        "th07" => {
            let all_names: Vec<String> = files.iter().map(|(n, _, _)| n.clone()).collect();
            let matches: Vec<_> = all_names
                .iter()
                .filter(|n| n.eq_ignore_ascii_case("th07.dat"))
                .collect();
            if matches.len() != 1 {
                return false;
            }
            files
                .iter()
                .any(|(n, _, len)| n == matches[0] && *len > 0)
        }
        "th08" => non_empty_names
            .iter()
            .any(|n| n.eq_ignore_ascii_case("th08.pak") || n.eq_ignore_ascii_case("th08.dat")),
        "th12" => {
            non_empty_names
                .iter()
                .any(|n| n.eq_ignore_ascii_case("th12.dat"))
                && non_empty_names
                    .iter()
                    .any(|n| n.eq_ignore_ascii_case("th12.exe"))
        }
        "th09" | "th10" | "th11" | "th13" | "th14" | "th15" | "th16" | "th17" | "th18"
        | "th19" | "th20" => {
            let expected = format!("{game_id}.dat");
            non_empty_names
                .iter()
                .any(|n| n.eq_ignore_ascii_case(&expected))
        }
        _ => false,
    }
}

pub fn has_game_font(games_root: &Path, game_id: &str) -> bool {
    let dir = games_root.join(game_id);
    font_names_for(game_id).iter().any(|name| {
        fs::metadata(dir.join(name))
            .map(|m| m.is_file() && m.len() > 0)
            .unwrap_or(false)
    })
}

pub fn has_th08_english_pack(save_dir: &Path) -> bool {
    let packs_dir = save_dir.join("packs");
    if !packs_dir.is_dir() {
        return false;
    }
    if packs_dir.join("lang_en/pack.toml").is_file() {
        return true;
    }
    if let Ok(entries) = fs::read_dir(&packs_dir) {
        for entry in entries.flatten() {
            let path = entry.path();
            if path.is_dir() {
                let manifest = path.join("pack.toml");
                if let Ok(text) = fs::read_to_string(&manifest) {
                    if text.contains("language = \"en\"") {
                        return true;
                    }
                }
            }
        }
    }
    false
}

pub fn has_english_patch(files_dir: &Path, game_id: &str) -> bool {
    match game_id {
        "th08" => has_th08_english_pack(&files_dir.join("saves/th08")),
        "th06" | "th07" | "th09" | "th10" | "th11" | "th12" | "th13" | "th14" | "th15"
        | "th16" | "th17" | "th18" | "th19" | "th20" => files_dir
            .join("games")
            .join(game_id)
            .join("thpatch/.installed")
            .is_file(),
        _ => false,
    }
}

/// Validates an installed or staged game directory, returning `Ok(())` when Ready or `Err(reason)` when Rejected.
pub fn inspect_installed_dir(game_id: &str, dir: &Path) -> Result<(), String> {
    if game_id == "th07" {
        let files = non_empty_files(dir);
        if files.is_empty() {
            return Err(
                "The selected folder is empty. Choose the folder that contains your TH07 1.00b files."
                    .to_string(),
            );
        }
        let matches: Vec<_> = files
            .iter()
            .filter(|(n, _, _)| n.eq_ignore_ascii_case("th07.dat"))
            .collect();
        if matches.len() != 1 {
            return Err(
                "TH07 1.00b needs th07.dat in the folder you select. Choose the game's own folder, not a subfolder such as thbgm or a save-data folder."
                    .to_string(),
            );
        }
        let (actual_name, path, len) = matches[0];
        if *len == 0 {
            return Err(format!(
                "{actual_name} is empty (0 bytes). Copy your TH07 1.00b files again and retry."
            ));
        }
        let mut hdr = [0u8; 16];
        let ok = File::open(path)
            .and_then(|mut f| f.read_exact(&mut hdr))
            .is_ok()
            && is_valid_pbg4_header(&hdr, *len);
        if !ok {
            return Err(
                "th07.dat is not a TH07 1.00b data archive. Check that you selected the original game folder and not a demo, translation patch, or another Touhou game's folder."
                    .to_string(),
            );
        }
        let fonts: Vec<_> = files
            .iter()
            .filter(|(n, _, _)| n.eq_ignore_ascii_case(FONT_FILE_NAME))
            .collect();
        if fonts.len() == 1 && !is_valid_font_file(&fonts[0].1) {
            return Err(format!(
                "{FONT_FILE_NAME} is not a valid font file. Delete it from the folder, or replace it with the real one; do not rename another font to that name."
            ));
        }
        return Ok(());
    }

    let num = match parse_game_number(game_id) {
        Some(n) => n,
        None => return Err(format!("Unsupported game id: {game_id}")),
    };

    if !dir.is_dir() {
        return Err(match num {
            8 => "No TH08 game data is installed yet. Select th08.dat (or th08.pak) to import."
                .to_string(),
            12 => "No Touhou 12 game files are imported yet. Import your game files folder to play."
                .to_string(),
            _ => format!(
                "No TH{num:02} game data is installed yet. Pick the folder containing th{num:02}.dat to import."
            ),
        });
    }

    let files = non_empty_files(dir);
    let find_non_empty = |wanted: &str| -> Option<(String, PathBuf)> {
        files
            .iter()
            .find(|(n, _, len)| *len > 0 && n.eq_ignore_ascii_case(wanted))
            .map(|(n, p, _)| (n.clone(), p.clone()))
    };

    if num == 8 {
        let content = find_non_empty("th08.pak").or_else(|| find_non_empty("th08.dat"));
        let (cname, cpath) = match content {
            Some(c) => c,
            None => {
                return Err(
                    "Missing TH08 game archive (th08.dat or th08.pak). Select your Touhou 8 game files or folder."
                        .to_string(),
                )
            }
        };
        if !is_valid_content_file(&cpath, 8, true) {
            return Err(format!(
                "{cname} is not a valid Touhou 8 (v1.00d) archive. Check that you selected th08.dat (PBGZ) or th08.pak from Touhou 8: Imperishable Night."
            ));
        }
    } else if num == 12 {
        let (cname, cpath) = match find_non_empty("th12.dat") {
            Some(c) => c,
            None => {
                return Err(
                    "Missing th12.dat. Import the folder containing your Touhou 12 game files."
                        .to_string(),
                )
            }
        };
        if !is_valid_content_file(&cpath, 12, true) {
            return Err(format!(
                "{cname} is not a valid Touhou 12 (v1.00b) archive. Check that you selected your Touhou 12: Undefined Fantastic Object game files."
            ));
        }
        let (ename, epath) = match find_non_empty("th12.exe") {
            Some(e) => e,
            None => {
                return Err(
                    "Missing th12.exe (v1.00b). Touhou 12 requires both th12.dat and th12.exe."
                        .to_string(),
                )
            }
        };
        if !is_valid_th12_executable_file(&epath) {
            return Err(format!(
                "{ename} is not a valid Touhou 12 v1.00b executable. Update or select the original Touhou 12 v1.00b game files."
            ));
        }
    } else {
        let wanted = format!("th{num:02}.dat");
        let (cname, cpath) = match find_non_empty(&wanted) {
            Some(c) => c,
            None => {
                return Err(format!(
                    "Missing TH{num:02} game archive ({wanted}). Pick the folder containing your Touhou {num} game files."
                ))
            }
        };
        if !is_valid_content_file(&cpath, num, true) {
            return Err(format!(
                "{cname} is not a valid Touhou {num} archive. Check that you selected {wanted} from Touhou {num}."
            ));
        }
    }

    // Check optional fonts (reject corrupt font if present)
    let check_mincho = num == 11 || num == 12;
    for (fname, fpath, _) in &files {
        let is_font = fname.eq_ignore_ascii_case(FONT_FILE_NAME)
            || (check_mincho && is_mincho_font_name(fname))
            || (check_mincho && is_gothic_font_name(fname));
        if is_font && !is_valid_font_file(fpath) {
            return Err(format!(
                "{fname} is empty or not a valid TrueType/OpenType font file. Remove it or re-import a valid font."
            ));
        }
    }

    Ok(())
}

// --- Transactional Install Swap ---

pub fn transactional_recover(target: &Path, backup: &Path) -> Result<(), String> {
    if !target.exists() && backup.exists() {
        fs::rename(backup, target)
            .map_err(|e| format!("Failed restoring backup {}: {e}", backup.display()))?;
    } else if target.exists() && backup.exists() {
        fs::remove_dir_all(backup)
            .map_err(|e| format!("Cannot remove temporary import data: {e}"))?;
    }
    Ok(())
}

pub fn transactional_install(staging: &Path, target: &Path, backup: &Path) -> Result<(), String> {
    if backup.exists() {
        fs::remove_dir_all(backup)
            .map_err(|e| format!("Cannot remove temporary import data: {e}"))?;
    }
    let had_target = target.exists();
    if had_target {
        fs::rename(target, backup)
            .map_err(|e| format!("Failed moving target to backup: {e}"))?;
    }
    if let Err(err) = fs::rename(staging, target) {
        if had_target && backup.exists() {
            let _ = fs::rename(backup, target);
        }
        return Err(format!("Failed moving staging to target: {e}", e = err));
    }
    if backup.exists() {
        fs::remove_dir_all(backup)
            .map_err(|e| format!("Cannot remove temporary import data: {e}"))?;
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn th06_resolves_japanese_english_and_tolol_fallback_sets() {
        let jp = vec![
            "紅魔郷CM.dat".to_string(),
            "紅魔郷ED.dat".to_string(),
            "紅魔郷IN.dat".to_string(),
            "紅魔郷MD.dat".to_string(),
            "紅魔郷ST.dat".to_string(),
            "紅魔郷TL.dat".to_string(),
            "TOLOL_CM.DAT".to_string(),
        ];
        let set = th06_required_archive_set(&jp).unwrap();
        assert_eq!(set[0], "紅魔郷CM.dat");
        assert_eq!(set.len(), 6);

        let cands: Vec<Candidate> = jp
            .into_iter()
            .map(|name| Candidate {
                name,
                directory: ".".to_string(),
            })
            .chain(vec![Candidate {
                name: "th06_01.wav".to_string(),
                directory: "BGM".to_string(),
            }])
            .collect();
        match plan_folder("th06", &cands) {
            PlanOutcome::Ready(steps) => {
                assert_eq!(steps.iter().filter(|s| s.required).count(), 6);
                assert!(steps.iter().any(|s| s.role == "music" && s.directory == "BGM"));
            }
            PlanOutcome::Rejection(r) => panic!("Unexpected rejection: {r}"),
        }
    }

    #[test]
    fn th12_requires_both_dat_and_exe_and_maps_patched_names() {
        let only_dat = vec![Candidate {
            name: "th12.dat".to_string(),
            directory: ".".to_string(),
        }];
        assert!(matches!(
            plan_folder("th12", &only_dat),
            PlanOutcome::Rejection(_)
        ));

        let both = vec![
            Candidate {
                name: "th12e.dat".to_string(),
                directory: ".".to_string(),
            },
            Candidate {
                name: "th12e.exe".to_string(),
                directory: ".".to_string(),
            },
            Candidate {
                name: "thbgm.dat".to_string(),
                directory: "BGM".to_string(),
            },
        ];
        match plan_folder("th12", &both) {
            PlanOutcome::Ready(steps) => {
                assert_eq!(steps[0].target_name, "th12.dat");
                assert_eq!(steps[1].target_name, "th12.exe");
                assert_eq!(steps[2].target_name, "thbgm.dat");
            }
            PlanOutcome::Rejection(r) => panic!("Unexpected: {r}"),
        }
    }
}
