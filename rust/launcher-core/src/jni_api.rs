//! Zero-dependency raw JNI C ABI (`JNIEnv`, `JNINativeInterface_`) bindings for `org.touhou.android.RustCore`.
//!
//! Uses only standard C ABI function pointers from the Android NDK / OpenJDK `jni.h` table layout
//! (indices are frozen across every JVM and Android ART release since Java 1.2), so `launcher-core`
//! builds cleanly offline with pure `std` Rust.

#![allow(non_snake_case, non_camel_case_types, clippy::missing_safety_doc)]

use std::collections::HashSet;
use std::ffi::{c_char, c_void, CStr, CString};
use std::path::{Path, PathBuf};
use std::ptr;

use crate::archives::{
    is_valid_bgm_file, is_valid_content_file, is_valid_font_file, is_valid_pbg4_header,
    is_valid_th07_bgm_header, is_valid_th12_executable_file, looks_like_font, pbg3_entry_names_file,
    pbg3_has_version_entry_file,
};
use crate::diagnostics::{
    compute_poster_sample_size, consume_last_error, crash_note_consume, crash_note_describe,
    crash_note_session_was_starting, generic_error_headline, looks_like_error_notice,
    optional_files_summary, report_compose, report_last, report_logs_for, report_store,
    report_summary, report_tail_of, required_archive_summary, stage_summary, th08_error_headline,
};
use crate::importer::{
    font_install_label, font_names_for, font_scan_message, font_setup_offer, font_setup_screen,
    font_stored_name, has_english_patch, has_game_font, import_steps_launch_problem,
    import_steps_slot_for, inspect_installed_dir, is_game_imported, plan_folder,
    th06_describe_problem, th06_is_music_file, th06_is_music_loop, th06_is_music_track,
    th06_matching_archive_name, th06_missing_roles, th06_required_archive_set, th06_role_of,
    th06_safe_name, transactional_install, transactional_recover, unreadable_reason, Candidate,
    PlanStep,
};
use crate::patches_and_netplay::{
    convert_music_cmt_json_to_txt, encode_masked_ws_frame, is_valid_room_code,
    netplay_encode_create, netplay_encode_hash, netplay_encode_input, netplay_encode_join,
    netplay_encode_leave, netplay_encode_ready, netplay_encode_result, netplay_parse_incoming,
    normalize_relay_uri, normalize_room_code, patch_installable_files, patch_installed_name_for,
    patch_overlay_relative_path, patch_role_of_archive, patch_supported_for, websocket_accept,
    NetplayIncoming, ThcrapPatch,
};
use crate::touch::{
    button_at, cluster_box, control_rect, direction_of, full_throw_of, hit_test, in_dead_zone,
    is_action_button_key, is_left_handed_pref, pref_value_for, reanchor, steers_at, vector_of,
    Handedness,
};
use crate::updater::{
    compute_file_sha256, format_bytes_human, is_trusted_https_url, parse_manifest_json,
    parse_sha256_sums, verify_downloaded_apk_metadata, SemVer,
};
use touhou_cp932::crypto::{constant_time_sha256_hex_eq, is_valid_sha256_hex, sha256_hex};
use touhou_cp932::json::{JsonNumber, JsonValue};

pub type jboolean = u8;
pub type jbyte = i8;
pub type jint = i32;
pub type jlong = i64;
pub type jfloat = f32;
pub type jsize = i32;
pub type jobject = *mut c_void;
pub type jclass = jobject;
pub type jstring = jobject;
pub type jarray = jobject;
pub type jbyteArray = jarray;
pub type jfloatArray = jarray;
pub type jobjectArray = jarray;

pub const JNI_FALSE: jboolean = 0;
pub const JNI_TRUE: jboolean = 1;

pub type JNIEnv = *const *const *const c_void;

// Standard `JNINativeInterface_` function table slot indices (`jni.h` ABI):
const IDX_FIND_CLASS: usize = 6;
const IDX_NEW_STRING_UTF: usize = 167;
const IDX_GET_STRING_UTF_CHARS: usize = 169;
const IDX_RELEASE_STRING_UTF_CHARS: usize = 170;
const IDX_GET_ARRAY_LENGTH: usize = 171;
const IDX_NEW_OBJECT_ARRAY: usize = 172;
const IDX_GET_OBJECT_ARRAY_ELEMENT: usize = 173;
const IDX_SET_OBJECT_ARRAY_ELEMENT: usize = 174;
const IDX_NEW_BYTE_ARRAY: usize = 176;
const IDX_NEW_FLOAT_ARRAY: usize = 181;
const IDX_GET_BYTE_ARRAY_ELEMENTS: usize = 184;
const IDX_RELEASE_BYTE_ARRAY_ELEMENTS: usize = 192;
const IDX_SET_BYTE_ARRAY_REGION: usize = 208;
const IDX_SET_FLOAT_ARRAY_REGION: usize = 213;

const JNI_ABORT: jint = 2;

unsafe fn vtable_fn(env: JNIEnv, idx: usize) -> *const c_void {
    let table = *env;
    *table.add(idx)
}

unsafe fn jstr_to_rust(env: JNIEnv, s: jstring) -> Option<String> {
    if s.is_null() {
        return None;
    }
    type GetUtf = unsafe extern "C" fn(JNIEnv, jstring, *mut jboolean) -> *const c_char;
    type RelUtf = unsafe extern "C" fn(JNIEnv, jstring, *const c_char);
    let get: GetUtf = std::mem::transmute(vtable_fn(env, IDX_GET_STRING_UTF_CHARS));
    let rel: RelUtf = std::mem::transmute(vtable_fn(env, IDX_RELEASE_STRING_UTF_CHARS));
    let ptr = get(env, s, ptr::null_mut());
    if ptr.is_null() {
        return None;
    }
    let out = CStr::from_ptr(ptr).to_string_lossy().into_owned();
    rel(env, s, ptr);
    Some(out)
}

unsafe fn rust_to_jstr(env: JNIEnv, s: &str) -> jstring {
    type NewUtf = unsafe extern "C" fn(JNIEnv, *const c_char) -> jstring;
    let new_utf: NewUtf = std::mem::transmute(vtable_fn(env, IDX_NEW_STRING_UTF));
    // Sanitize interior NUL bytes so CString always succeeds cleanly.
    let clean: String = s.chars().filter(|&c| c != '\0').collect();
    match CString::new(clean) {
        Ok(cs) => new_utf(env, cs.as_ptr()),
        Err(_) => ptr::null_mut(),
    }
}

unsafe fn opt_to_jstr(env: JNIEnv, opt: Option<String>) -> jstring {
    match opt {
        Some(s) => rust_to_jstr(env, &s),
        None => ptr::null_mut(),
    }
}

unsafe fn jbytes_to_rust(env: JNIEnv, arr: jbyteArray) -> Vec<u8> {
    if arr.is_null() {
        return Vec::new();
    }
    type GetLen = unsafe extern "C" fn(JNIEnv, jarray) -> jsize;
    type GetBytes = unsafe extern "C" fn(JNIEnv, jbyteArray, *mut jboolean) -> *mut jbyte;
    type RelBytes = unsafe extern "C" fn(JNIEnv, jbyteArray, *mut jbyte, jint);
    let get_len: GetLen = std::mem::transmute(vtable_fn(env, IDX_GET_ARRAY_LENGTH));
    let get_bytes: GetBytes = std::mem::transmute(vtable_fn(env, IDX_GET_BYTE_ARRAY_ELEMENTS));
    let rel_bytes: RelBytes = std::mem::transmute(vtable_fn(env, IDX_RELEASE_BYTE_ARRAY_ELEMENTS));

    let len = get_len(env, arr);
    if len <= 0 {
        return Vec::new();
    }
    let ptr = get_bytes(env, arr, ptr::null_mut());
    if ptr.is_null() {
        return Vec::new();
    }
    let slice = std::slice::from_raw_parts(ptr as *const u8, len as usize);
    let vec = slice.to_vec();
    rel_bytes(env, arr, ptr, JNI_ABORT);
    vec
}

unsafe fn rust_to_jbytes(env: JNIEnv, bytes: &[u8]) -> jbyteArray {
    type NewArr = unsafe extern "C" fn(JNIEnv, jsize) -> jbyteArray;
    type SetReg = unsafe extern "C" fn(JNIEnv, jbyteArray, jsize, jsize, *const jbyte);
    let new_arr: NewArr = std::mem::transmute(vtable_fn(env, IDX_NEW_BYTE_ARRAY));
    let set_reg: SetReg = std::mem::transmute(vtable_fn(env, IDX_SET_BYTE_ARRAY_REGION));
    let arr = new_arr(env, bytes.len() as jsize);
    if !arr.is_null() && !bytes.is_empty() {
        set_reg(env, arr, 0, bytes.len() as jsize, bytes.as_ptr() as *const jbyte);
    }
    arr
}

unsafe fn rust_to_jfloats(env: JNIEnv, vals: &[f32]) -> jfloatArray {
    type NewArr = unsafe extern "C" fn(JNIEnv, jsize) -> jfloatArray;
    type SetReg = unsafe extern "C" fn(JNIEnv, jfloatArray, jsize, jsize, *const jfloat);
    let new_arr: NewArr = std::mem::transmute(vtable_fn(env, IDX_NEW_FLOAT_ARRAY));
    let set_reg: SetReg = std::mem::transmute(vtable_fn(env, IDX_SET_FLOAT_ARRAY_REGION));
    let arr = new_arr(env, vals.len() as jsize);
    if !arr.is_null() && !vals.is_empty() {
        set_reg(env, arr, 0, vals.len() as jsize, vals.as_ptr());
    }
    arr
}

unsafe fn jstring_array_to_rust(env: JNIEnv, arr: jobjectArray) -> Vec<String> {
    if arr.is_null() {
        return Vec::new();
    }
    type GetLen = unsafe extern "C" fn(JNIEnv, jarray) -> jsize;
    type GetElem = unsafe extern "C" fn(JNIEnv, jobjectArray, jsize) -> jobject;
    let get_len: GetLen = std::mem::transmute(vtable_fn(env, IDX_GET_ARRAY_LENGTH));
    let get_elem: GetElem = std::mem::transmute(vtable_fn(env, IDX_GET_OBJECT_ARRAY_ELEMENT));
    let n = get_len(env, arr);
    if n <= 0 {
        return Vec::new();
    }
    let mut out = Vec::with_capacity(n as usize);
    for i in 0..n {
        let elem = get_elem(env, arr, i);
        if let Some(s) = jstr_to_rust(env, elem) {
            out.push(s);
        }
    }
    out
}

unsafe fn rust_to_jstring_array(env: JNIEnv, items: &[String]) -> jobjectArray {
    type FindCls = unsafe extern "C" fn(JNIEnv, *const c_char) -> jclass;
    type NewObjArr = unsafe extern "C" fn(JNIEnv, jsize, jclass, jobject) -> jobjectArray;
    type SetElem = unsafe extern "C" fn(JNIEnv, jobjectArray, jsize, jobject);
    let find_cls: FindCls = std::mem::transmute(vtable_fn(env, IDX_FIND_CLASS));
    let new_arr: NewObjArr = std::mem::transmute(vtable_fn(env, IDX_NEW_OBJECT_ARRAY));
    let set_elem: SetElem = std::mem::transmute(vtable_fn(env, IDX_SET_OBJECT_ARRAY_ELEMENT));

    let str_cls = find_cls(env, b"java/lang/String\0".as_ptr() as *const c_char);
    if str_cls.is_null() {
        return ptr::null_mut();
    }
    let arr = new_arr(env, items.len() as jsize, str_cls, ptr::null_mut());
    if arr.is_null() {
        return ptr::null_mut();
    }
    for (idx, item) in items.iter().enumerate() {
        let js = rust_to_jstr(env, item);
        set_elem(env, arr, idx as jsize, js);
    }
    arr
}

fn to_jbool(b: bool) -> jboolean {
    if b {
        JNI_TRUE
    } else {
        JNI_FALSE
    }
}

// ============================================================================
// Exported `Java_org_touhou_android_RustCore_*` JNI entrypoints
// ============================================================================

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_validateArchive(
    env: JNIEnv,
    _cls: jclass,
    game_number: jint,
    path: jstring,
    header_fallback: jboolean,
) -> jboolean {
    let Some(p) = jstr_to_rust(env, path) else {
        return JNI_FALSE;
    };
    to_jbool(is_valid_content_file(
        Path::new(&p),
        game_number,
        header_fallback != 0,
    ))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_validateBgm(
    env: JNIEnv,
    _cls: jclass,
    game_number: jint,
    path: jstring,
) -> jboolean {
    let Some(p) = jstr_to_rust(env, path) else {
        return JNI_FALSE;
    };
    to_jbool(is_valid_bgm_file(Path::new(&p), game_number))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_validateTh12Exe(
    env: JNIEnv,
    _cls: jclass,
    path: jstring,
) -> jboolean {
    let Some(p) = jstr_to_rust(env, path) else {
        return JNI_FALSE;
    };
    to_jbool(is_valid_th12_executable_file(Path::new(&p)))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_pbg3HasVersionEntry(
    env: JNIEnv,
    _cls: jclass,
    path: jstring,
    version_entry: jstring,
) -> jboolean {
    let (Some(p), Some(ve)) = (jstr_to_rust(env, path), jstr_to_rust(env, version_entry)) else {
        return JNI_FALSE;
    };
    to_jbool(pbg3_has_version_entry_file(Path::new(&p), &ve))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_pbg3IndexEntryNames(
    env: JNIEnv,
    _cls: jclass,
    path: jstring,
) -> jobjectArray {
    let names = jstr_to_rust(env, path)
        .map(|p| pbg3_entry_names_file(Path::new(&p)))
        .unwrap_or_default();
    rust_to_jstring_array(env, &names)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_looksLikeFont(
    env: JNIEnv,
    _cls: jclass,
    header: jbyteArray,
) -> jboolean {
    let bytes = jbytes_to_rust(env, header);
    to_jbool(looks_like_font(&bytes))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_isValidFontFile(
    env: JNIEnv,
    _cls: jclass,
    path: jstring,
) -> jboolean {
    let Some(p) = jstr_to_rust(env, path) else {
        return JNI_FALSE;
    };
    to_jbool(is_valid_font_file(Path::new(&p)))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_hasTh07BgmHeader(
    env: JNIEnv,
    _cls: jclass,
    header: jbyteArray,
) -> jboolean {
    let bytes = jbytes_to_rust(env, header);
    to_jbool(is_valid_th07_bgm_header(&bytes))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_hasValidPbg4Header(
    env: JNIEnv,
    _cls: jclass,
    header: jbyteArray,
    file_len: jlong,
) -> jboolean {
    let bytes = jbytes_to_rust(env, header);
    to_jbool(file_len > 0 && is_valid_pbg4_header(&bytes, file_len as u64))
}

// --- FolderImport, Th06ImportRules, FontInstallRules, FontSetupState, GameRegistry, Swap ---

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_planFolderJson(
    env: JNIEnv,
    _cls: jclass,
    game_id: jstring,
    candidates_json: jstring,
) -> jstring {
    let gid = jstr_to_rust(env, game_id).unwrap_or_default();
    let cjson = jstr_to_rust(env, candidates_json).unwrap_or_default();
    let parsed = JsonValue::parse(&cjson).ok();
    let mut candidates = Vec::new();
    if let Some(arr) = parsed.as_ref().and_then(|v| v.as_array()) {
        for item in arr {
            if let Some(name) = item.get_str("name") {
                let dir = item.get_str("directory").unwrap_or(".");
                candidates.push(Candidate {
                    name: name.to_string(),
                    directory: dir.to_string(),
                });
            }
        }
    }
    let outcome = plan_folder(&gid, &candidates);
    rust_to_jstr(env, &outcome.to_json().to_string_compact())
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_unreadableReason(
    env: JNIEnv,
    _cls: jclass,
    plan_json: jstring,
    unreadable_names: jobjectArray,
) -> jstring {
    let pjson = jstr_to_rust(env, plan_json).unwrap_or_default();
    let bad_set: HashSet<String> = jstring_array_to_rust(env, unreadable_names)
        .into_iter()
        .collect();
    let mut steps = Vec::new();
    if let Ok(val) = JsonValue::parse(&pjson) {
        if let Some(arr) = val.as_array() {
            for item in arr {
                steps.push(PlanStep {
                    role: item.get_str("role").unwrap_or("").to_string(),
                    source_name: item.get_str("sourceName").unwrap_or("").to_string(),
                    target_name: item.get_str("targetName").unwrap_or("").to_string(),
                    required: item.get_bool("required").unwrap_or(true),
                    directory: item.get_str("directory").unwrap_or(".").to_string(),
                });
            }
        }
    }
    opt_to_jstr(env, unreadable_reason(&steps, &bad_set))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_th06IsMusicTrack(
    env: JNIEnv,
    _cls: jclass,
    name: jstring,
) -> jboolean {
    to_jbool(jstr_to_rust(env, name).map(|n| th06_is_music_track(&n)).unwrap_or(false))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_th06IsMusicLoop(
    env: JNIEnv,
    _cls: jclass,
    name: jstring,
) -> jboolean {
    to_jbool(jstr_to_rust(env, name).map(|n| th06_is_music_loop(&n)).unwrap_or(false))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_th06IsMusicFile(
    env: JNIEnv,
    _cls: jclass,
    name: jstring,
) -> jboolean {
    to_jbool(jstr_to_rust(env, name).map(|n| th06_is_music_file(&n)).unwrap_or(false))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_th06IsSafeName(
    env: JNIEnv,
    _cls: jclass,
    name: jstring,
) -> jboolean {
    to_jbool(jstr_to_rust(env, name).map(|n| th06_safe_name(&n).is_ok()).unwrap_or(false))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_th06RequiredArchiveSet(
    env: JNIEnv,
    _cls: jclass,
    names: jobjectArray,
) -> jobjectArray {
    let list = jstring_array_to_rust(env, names);
    match th06_required_archive_set(&list) {
        Some(set) => rust_to_jstring_array(env, &set),
        None => ptr::null_mut(),
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_th06MatchingArchiveName(
    env: JNIEnv,
    _cls: jclass,
    names: jobjectArray,
    expected: jstring,
) -> jstring {
    let list = jstring_array_to_rust(env, names);
    let exp = jstr_to_rust(env, expected).unwrap_or_default();
    opt_to_jstr(env, th06_matching_archive_name(&list, &exp))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_th06DescribeProblem(
    env: JNIEnv,
    _cls: jclass,
    names: jobjectArray,
) -> jstring {
    let list = jstring_array_to_rust(env, names);
    rust_to_jstr(env, &th06_describe_problem(&list))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_th06MissingRoles(
    env: JNIEnv,
    _cls: jclass,
    names: jobjectArray,
) -> jobjectArray {
    let list = jstring_array_to_rust(env, names);
    let roles: Vec<String> = th06_missing_roles(&list)
        .into_iter()
        .map(String::from)
        .collect();
    rust_to_jstring_array(env, &roles)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_th06RoleOf(
    env: JNIEnv,
    _cls: jclass,
    name: jstring,
) -> jstring {
    let opt = jstr_to_rust(env, name).and_then(|n| th06_role_of(&n).map(String::from));
    opt_to_jstr(env, opt)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_importStepsLaunchProblem(
    env: JNIEnv,
    _cls: jclass,
    game_id: jstring,
    installed: jobjectArray,
) -> jstring {
    let gid = jstr_to_rust(env, game_id).unwrap_or_default();
    let list = jstring_array_to_rust(env, installed);
    opt_to_jstr(env, import_steps_launch_problem(&gid, &list))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_importStepsSlotFor(
    env: JNIEnv,
    _cls: jclass,
    game_id: jstring,
    name: jstring,
) -> jstring {
    let gid = jstr_to_rust(env, game_id).unwrap_or_default();
    let nm = jstr_to_rust(env, name).unwrap_or_default();
    opt_to_jstr(env, import_steps_slot_for(&gid, &nm).map(String::from))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_fontNamesFor(
    env: JNIEnv,
    _cls: jclass,
    game_id: jstring,
) -> jobjectArray {
    let gid = jstr_to_rust(env, game_id).unwrap_or_default();
    let names: Vec<String> = font_names_for(&gid).into_iter().map(String::from).collect();
    rust_to_jstring_array(env, &names)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_fontStoredName(
    env: JNIEnv,
    _cls: jclass,
    chosen_name: jstring,
    header: jbyteArray,
) -> jstring {
    let cname = jstr_to_rust(env, chosen_name).unwrap_or_default();
    let bytes = jbytes_to_rust(env, header);
    opt_to_jstr(env, font_stored_name(&cname, &bytes).map(String::from))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_fontSetupScreen(
    env: JNIEnv,
    _cls: jclass,
    font_installed: jboolean,
    permanently_dismissed: jboolean,
) -> jstring {
    rust_to_jstr(
        env,
        font_setup_screen(font_installed != 0, permanently_dismissed != 0),
    )
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_fontSetupOffer(
    env: JNIEnv,
    _cls: jclass,
    font_works: jboolean,
    bundled_available: jboolean,
) -> jstring {
    rust_to_jstr(env, font_setup_offer(font_works != 0, bundled_available != 0))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_fontScanMessage(
    env: JNIEnv,
    _cls: jclass,
    search_finished: jboolean,
    found: jboolean,
    searched_shared_storage: jboolean,
) -> jstring {
    rust_to_jstr(
        env,
        font_scan_message(
            search_finished != 0,
            found != 0,
            searched_shared_storage != 0,
        ),
    )
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_fontInstallLabel(
    env: JNIEnv,
    _cls: jclass,
    scan_message: jstring,
) -> jstring {
    let msg = jstr_to_rust(env, scan_message).unwrap_or_default();
    rust_to_jstr(env, &font_install_label(&msg))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_isGameImported(
    env: JNIEnv,
    _cls: jclass,
    games_root: jstring,
    game_id: jstring,
) -> jboolean {
    let (Some(root), Some(gid)) = (jstr_to_rust(env, games_root), jstr_to_rust(env, game_id))
    else {
        return JNI_FALSE;
    };
    to_jbool(is_game_imported(Path::new(&root), &gid))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_hasGameFont(
    env: JNIEnv,
    _cls: jclass,
    games_root: jstring,
    game_id: jstring,
) -> jboolean {
    let (Some(root), Some(gid)) = (jstr_to_rust(env, games_root), jstr_to_rust(env, game_id))
    else {
        return JNI_FALSE;
    };
    to_jbool(has_game_font(Path::new(&root), &gid))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_hasEnglishPatch(
    env: JNIEnv,
    _cls: jclass,
    files_dir: jstring,
    game_id: jstring,
) -> jboolean {
    let (Some(fdir), Some(gid)) = (jstr_to_rust(env, files_dir), jstr_to_rust(env, game_id))
    else {
        return JNI_FALSE;
    };
    to_jbool(has_english_patch(Path::new(&fdir), &gid))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_inspectInstalledDir(
    env: JNIEnv,
    _cls: jclass,
    game_id: jstring,
    dir_path: jstring,
) -> jstring {
    let gid = jstr_to_rust(env, game_id).unwrap_or_default();
    let dir = jstr_to_rust(env, dir_path).unwrap_or_default();
    match inspect_installed_dir(&gid, Path::new(&dir)) {
        Ok(()) => ptr::null_mut(),
        Err(reason) => rust_to_jstr(env, &reason),
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_transactionalRecover(
    env: JNIEnv,
    _cls: jclass,
    target_path: jstring,
    backup_path: jstring,
) -> jstring {
    let t = jstr_to_rust(env, target_path).unwrap_or_default();
    let b = jstr_to_rust(env, backup_path).unwrap_or_default();
    opt_to_jstr(env, transactional_recover(Path::new(&t), Path::new(&b)).err())
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_transactionalInstall(
    env: JNIEnv,
    _cls: jclass,
    staging_path: jstring,
    target_path: jstring,
    backup_path: jstring,
) -> jstring {
    let s = jstr_to_rust(env, staging_path).unwrap_or_default();
    let t = jstr_to_rust(env, target_path).unwrap_or_default();
    let b = jstr_to_rust(env, backup_path).unwrap_or_default();
    opt_to_jstr(
        env,
        transactional_install(Path::new(&s), Path::new(&t), Path::new(&b)).err(),
    )
}

// --- CP932 table ---

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_cp932GenerateBytes(
    env: JNIEnv,
    _cls: jclass,
) -> jbyteArray {
    let bytes = touhou_cp932::generate_bin_bytes();
    rust_to_jbytes(env, &bytes)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_cp932EnsureGenerated(
    env: JNIEnv,
    _cls: jclass,
    game_dir: jstring,
) -> jboolean {
    let Some(dir) = jstr_to_rust(env, game_dir) else {
        return JNI_FALSE;
    };
    to_jbool(touhou_cp932::ensure_bin_generated(Path::new(&dir)))
}

// --- Diagnostics, CrashNote, LaunchReport, LauncherUiLogic, PosterDecodeMath ---

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_crashNoteSessionWasStarting(
    env: JNIEnv,
    _cls: jclass,
    save_root: jstring,
) -> jboolean {
    to_jbool(
        jstr_to_rust(env, save_root)
            .map(|p| crash_note_session_was_starting(Path::new(&p)))
            .unwrap_or(false),
    )
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_crashNoteConsume(
    env: JNIEnv,
    _cls: jclass,
    save_root: jstring,
) -> jstring {
    let opt = jstr_to_rust(env, save_root).and_then(|p| crash_note_consume(Path::new(&p)));
    opt_to_jstr(env, opt)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_crashNoteDescribe(
    env: JNIEnv,
    _cls: jclass,
    note: jstring,
) -> jstring {
    let n = jstr_to_rust(env, note).unwrap_or_default();
    rust_to_jstr(env, &crash_note_describe(&n))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_consumeLastError(
    env: JNIEnv,
    _cls: jclass,
    save_dir: jstring,
) -> jstring {
    let opt = jstr_to_rust(env, save_dir).and_then(|p| consume_last_error(Path::new(&p)));
    opt_to_jstr(env, opt)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_th08ErrorHeadline(
    env: JNIEnv,
    _cls: jclass,
    error_text: jstring,
) -> jstring {
    let txt = jstr_to_rust(env, error_text).unwrap_or_default();
    rust_to_jstr(env, &th08_error_headline(&txt))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_genericErrorHeadline(
    env: JNIEnv,
    _cls: jclass,
    game_label: jstring,
    error_text: jstring,
) -> jstring {
    let lbl = jstr_to_rust(env, game_label).unwrap_or_default();
    let txt = jstr_to_rust(env, error_text).unwrap_or_default();
    rust_to_jstr(env, &generic_error_headline(&lbl, &txt))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_reportTailOf(
    env: JNIEnv,
    _cls: jclass,
    file_path: jstring,
) -> jstring {
    let p = jstr_to_rust(env, file_path).unwrap_or_default();
    rust_to_jstr(env, &report_tail_of(Path::new(&p)))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_reportLogsFor(
    env: JNIEnv,
    _cls: jclass,
    save_dir: jstring,
    extra_file: jstring,
) -> jobjectArray {
    let sd = jstr_to_rust(env, save_dir);
    let ef = jstr_to_rust(env, extra_file);
    let paths = report_logs_for(
        sd.as_deref().map(Path::new),
        ef.as_deref().map(Path::new),
    );
    let strs: Vec<String> = paths
        .into_iter()
        .map(|p| p.to_string_lossy().into_owned())
        .collect();
    rust_to_jstring_array(env, &strs)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_reportCompose(
    env: JNIEnv,
    _cls: jclass,
    title: jstring,
    reason: jstring,
    crash_note: jstring,
    app_version: jstring,
    platform: jstring,
    data_dir: jstring,
    save_dir: jstring,
    log_paths: jobjectArray,
) -> jstring {
    let t = jstr_to_rust(env, title).unwrap_or_default();
    let r = jstr_to_rust(env, reason).unwrap_or_default();
    let cn = jstr_to_rust(env, crash_note);
    let av = jstr_to_rust(env, app_version).unwrap_or_default();
    let pl = jstr_to_rust(env, platform).unwrap_or_default();
    let dd = jstr_to_rust(env, data_dir);
    let sd = jstr_to_rust(env, save_dir);
    let logs: Vec<PathBuf> = jstring_array_to_rust(env, log_paths)
        .into_iter()
        .map(PathBuf::from)
        .collect();

    let composed = report_compose(
        &t,
        &r,
        cn.as_deref(),
        &av,
        &pl,
        dd.as_deref().map(Path::new),
        sd.as_deref().map(Path::new),
        &logs,
    );
    rust_to_jstr(env, &composed)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_reportStore(
    env: JNIEnv,
    _cls: jclass,
    files_dir: jstring,
    report: jstring,
) {
    if let (Some(fd), Some(rep)) = (jstr_to_rust(env, files_dir), jstr_to_rust(env, report)) {
        report_store(Path::new(&fd), &rep);
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_reportLast(
    env: JNIEnv,
    _cls: jclass,
    files_dir: jstring,
) -> jstring {
    let opt = jstr_to_rust(env, files_dir).and_then(|p| report_last(Path::new(&p)));
    opt_to_jstr(env, opt)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_reportSummary(
    env: JNIEnv,
    _cls: jclass,
    report: jstring,
) -> jstring {
    let r = jstr_to_rust(env, report).unwrap_or_default();
    rust_to_jstr(env, &report_summary(&r))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_stageSummary(
    env: JNIEnv,
    _cls: jclass,
    installed: jboolean,
    font_installed: jboolean,
    patched: jboolean,
) -> jstring {
    rust_to_jstr(
        env,
        &stage_summary(installed != 0, font_installed != 0, patched != 0),
    )
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_requiredArchiveSummary(
    env: JNIEnv,
    _cls: jclass,
    game_id: jstring,
) -> jstring {
    let gid = jstr_to_rust(env, game_id).unwrap_or_default();
    rust_to_jstr(env, required_archive_summary(&gid))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_optionalFilesSummary(
    env: JNIEnv,
    _cls: jclass,
    game_id: jstring,
) -> jstring {
    let gid = jstr_to_rust(env, game_id).unwrap_or_default();
    rust_to_jstr(env, optional_files_summary(&gid))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_looksLikeErrorNotice(
    env: JNIEnv,
    _cls: jclass,
    message: jstring,
) -> jboolean {
    to_jbool(
        jstr_to_rust(env, message)
            .map(|m| looks_like_error_notice(&m))
            .unwrap_or(false),
    )
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_computePosterSampleSize(
    _env: JNIEnv,
    _cls: jclass,
    src_w: jint,
    src_h: jint,
    req_w: jint,
    req_h: jint,
) -> jint {
    compute_poster_sample_size(src_w, src_h, req_w, req_h)
}

// --- AppUpdater ---

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_semverParseStable(
    env: JNIEnv,
    _cls: jclass,
    raw: jstring,
) -> jlong {
    // Encodes (major, minor, patch) into 3x20-bit fields, or -1 if invalid
    let Some(s) = jstr_to_rust(env, raw) else {
        return -1;
    };
    let Some(v) = SemVer::parse_stable(&s) else {
        return -1;
    };
    if v.major < 0 || v.major > 0xFFFFF || v.minor > 0xFFFFF || v.patch > 0xFFFFF {
        return -1;
    }
    ((v.major as i64) << 40) | ((v.minor as i64) << 20) | (v.patch as i64)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_semverParseInstalled(
    env: JNIEnv,
    _cls: jclass,
    raw: jstring,
) -> jlong {
    let Some(s) = jstr_to_rust(env, raw) else {
        return -1;
    };
    let Some(v) = SemVer::parse_installed(&s) else {
        return -1;
    };
    if v.major < 0 || v.major > 0xFFFFF || v.minor > 0xFFFFF || v.patch > 0xFFFFF {
        return -1;
    }
    ((v.major as i64) << 40) | ((v.minor as i64) << 20) | (v.patch as i64)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_isTrustedHttpsUrl(
    env: JNIEnv,
    _cls: jclass,
    raw_url: jstring,
) -> jboolean {
    to_jbool(
        jstr_to_rust(env, raw_url)
            .map(|u| is_trusted_https_url(&u))
            .unwrap_or(false),
    )
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_isValidSha256Hex(
    env: JNIEnv,
    _cls: jclass,
    raw: jstring,
) -> jboolean {
    to_jbool(
        jstr_to_rust(env, raw)
            .map(|s| is_valid_sha256_hex(&s))
            .unwrap_or(false),
    )
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_constantTimeSha256Eq(
    env: JNIEnv,
    _cls: jclass,
    a: jstring,
    b: jstring,
) -> jboolean {
    let (Some(sa), Some(sb)) = (jstr_to_rust(env, a), jstr_to_rust(env, b)) else {
        return JNI_FALSE;
    };
    to_jbool(constant_time_sha256_hex_eq(&sa, &sb))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_sha256BytesHex(
    env: JNIEnv,
    _cls: jclass,
    data: jbyteArray,
) -> jstring {
    let bytes = jbytes_to_rust(env, data);
    rust_to_jstr(env, &sha256_hex(&bytes))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_computeFileSha256(
    env: JNIEnv,
    _cls: jclass,
    path: jstring,
) -> jstring {
    let opt = jstr_to_rust(env, path).and_then(|p| compute_file_sha256(Path::new(&p)).ok());
    opt_to_jstr(env, opt)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_parseSha256SumsJson(
    env: JNIEnv,
    _cls: jclass,
    content: jstring,
) -> jstring {
    let raw = jstr_to_rust(env, content).unwrap_or_default();
    let pairs = parse_sha256_sums(&raw);
    let obj = JsonValue::Object(
        pairs
            .into_iter()
            .map(|(k, v)| (k, JsonValue::Str(v)))
            .collect(),
    );
    rust_to_jstr(env, &obj.to_string_compact())
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_parseManifestJson(
    env: JNIEnv,
    _cls: jclass,
    manifest_json: jstring,
    fallback_notes: jstring,
    fallback_html_url: jstring,
) -> jstring {
    let mj = jstr_to_rust(env, manifest_json).unwrap_or_default();
    let fn_ = jstr_to_rust(env, fallback_notes).unwrap_or_default();
    let fh = jstr_to_rust(env, fallback_html_url).unwrap_or_default();
    opt_to_jstr(
        env,
        parse_manifest_json(&mj, &fn_, &fh).map(|r| r.to_json().to_string_compact()),
    )
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_verifyDownloadedApk(
    env: JNIEnv,
    _cls: jclass,
    apk_path: jstring,
    expected_sha256: jstring,
    installed_pkg: jstring,
    installed_vc: jlong,
    installed_certs: jobjectArray,
    archive_pkg: jstring,
    archive_vc: jlong,
    archive_certs: jobjectArray,
) -> jstring {
    let p = jstr_to_rust(env, apk_path).unwrap_or_default();
    let sha = jstr_to_rust(env, expected_sha256).unwrap_or_default();
    let ipkg = jstr_to_rust(env, installed_pkg);
    let icerts = jstring_array_to_rust(env, installed_certs);
    let apkg = jstr_to_rust(env, archive_pkg);
    let acerts = jstring_array_to_rust(env, archive_certs);

    opt_to_jstr(
        env,
        verify_downloaded_apk_metadata(
            Path::new(&p),
            &sha,
            ipkg.as_deref(),
            installed_vc,
            &icerts,
            apkg.as_deref(),
            archive_vc,
            &acerts,
        )
        .err(),
    )
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_formatBytesHuman(
    env: JNIEnv,
    _cls: jclass,
    bytes: jlong,
) -> jstring {
    rust_to_jstr(env, &format_bytes_human(bytes))
}

// --- ThcrapPatch, PatchInstallPlan, MusicCmt, Netplay ---

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_thcrapParseFileList(
    env: JNIEnv,
    _cls: jclass,
    text: jstring,
) -> jobjectArray {
    let raw = jstr_to_rust(env, text).unwrap_or_default();
    match ThcrapPatch::parse_file_list(&raw) {
        Some(list) => rust_to_jstring_array(env, &list),
        None => ptr::null_mut(),
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_thcrapParseManifestJson(
    env: JNIEnv,
    _cls: jclass,
    repo_id: jstring,
    fallback_id: jstring,
    text: jstring,
) -> jstring {
    let repo = jstr_to_rust(env, repo_id).unwrap_or_default();
    let fb = jstr_to_rust(env, fallback_id).unwrap_or_default();
    let raw = jstr_to_rust(env, text).unwrap_or_default();
    opt_to_jstr(
        env,
        ThcrapPatch::parse_manifest(&repo, &fb, &raw).map(|p| p.to_json().to_string_compact()),
    )
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_patchSupportedFor(
    env: JNIEnv,
    _cls: jclass,
    game_id: jstring,
) -> jboolean {
    to_jbool(
        jstr_to_rust(env, game_id)
            .map(|g| patch_supported_for(&g))
            .unwrap_or(false),
    )
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_patchRoleOfArchive(
    env: JNIEnv,
    _cls: jclass,
    name: jstring,
) -> jstring {
    opt_to_jstr(
        env,
        jstr_to_rust(env, name).and_then(|n| patch_role_of_archive(&n).map(String::from)),
    )
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_patchOverlayRelativePath(
    env: JNIEnv,
    _cls: jclass,
    game_id: jstring,
    patch_file_path: jstring,
) -> jstring {
    let gid = jstr_to_rust(env, game_id).unwrap_or_default();
    let pfp = jstr_to_rust(env, patch_file_path).unwrap_or_default();
    opt_to_jstr(env, patch_overlay_relative_path(&gid, &pfp))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_patchInstallableFiles(
    env: JNIEnv,
    _cls: jclass,
    game_id: jstring,
    files: jobjectArray,
) -> jobjectArray {
    let gid = jstr_to_rust(env, game_id).unwrap_or_default();
    let list = jstring_array_to_rust(env, files);
    let res = patch_installable_files(&gid, &list);
    rust_to_jstring_array(env, &res)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_patchInstalledNameFor(
    env: JNIEnv,
    _cls: jclass,
    game_id: jstring,
    patch_file_path: jstring,
    existing_names: jobjectArray,
) -> jstring {
    let gid = jstr_to_rust(env, game_id).unwrap_or_default();
    let pfp = jstr_to_rust(env, patch_file_path).unwrap_or_default();
    let existing = jstring_array_to_rust(env, existing_names);
    opt_to_jstr(env, patch_installed_name_for(&gid, &pfp, &existing))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_convertMusicCmtJsonToTxt(
    env: JNIEnv,
    _cls: jclass,
    json_text: jstring,
) -> jstring {
    let raw = jstr_to_rust(env, json_text).unwrap_or_default();
    opt_to_jstr(env, convert_music_cmt_json_to_txt(&raw))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_netplayNormalizeRoomCode(
    env: JNIEnv,
    _cls: jclass,
    raw: jstring,
) -> jstring {
    let s = jstr_to_rust(env, raw).unwrap_or_default();
    rust_to_jstr(env, &normalize_room_code(&s))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_netplayIsValidRoomCode(
    env: JNIEnv,
    _cls: jclass,
    code: jstring,
) -> jboolean {
    to_jbool(
        jstr_to_rust(env, code)
            .map(|c| is_valid_room_code(&c))
            .unwrap_or(false),
    )
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_netplayEncodeCreate(
    env: JNIEnv,
    _cls: jclass,
    build: jstring,
    unlocked: jint,
    difficulty: jint,
    focus: jint,
) -> jstring {
    let b = jstr_to_rust(env, build).unwrap_or_default();
    rust_to_jstr(env, &netplay_encode_create(&b, unlocked, difficulty, focus))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_netplayEncodeJoin(
    env: JNIEnv,
    _cls: jclass,
    code: jstring,
    build: jstring,
    unlocked: jint,
    difficulty: jint,
    focus: jint,
) -> jstring {
    let c = jstr_to_rust(env, code).unwrap_or_default();
    let b = jstr_to_rust(env, build).unwrap_or_default();
    rust_to_jstr(
        env,
        &netplay_encode_join(&c, &b, unlocked, difficulty, focus),
    )
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_netplayEncodeReady(
    env: JNIEnv,
    _cls: jclass,
) -> jstring {
    rust_to_jstr(env, netplay_encode_ready())
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_netplayEncodeInput(
    env: JNIEnv,
    _cls: jclass,
    frame: jint,
    keys: jint,
    moving: jint,
    x: jfloat,
    y: jfloat,
) -> jstring {
    rust_to_jstr(env, &netplay_encode_input(frame, keys, moving, x, y))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_netplayEncodeHash(
    env: JNIEnv,
    _cls: jclass,
    frame: jint,
    hash_unsigned: jlong,
) -> jstring {
    rust_to_jstr(env, &netplay_encode_hash(frame, hash_unsigned))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_netplayEncodeResult(
    env: JNIEnv,
    _cls: jclass,
) -> jstring {
    rust_to_jstr(env, netplay_encode_result())
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_netplayEncodeLeave(
    env: JNIEnv,
    _cls: jclass,
) -> jstring {
    rust_to_jstr(env, netplay_encode_leave())
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_netplayParseIncomingJson(
    env: JNIEnv,
    _cls: jclass,
    json: jstring,
) -> jstring {
    let raw = jstr_to_rust(env, json).unwrap_or_default();
    let parsed = netplay_parse_incoming(&raw).map(|inc| match inc {
        NetplayIncoming::Room { code, side } => JsonValue::Object(vec![
            ("kind".to_string(), JsonValue::Str("room".to_string())),
            ("code".to_string(), JsonValue::Str(code)),
            (
                "side".to_string(),
                JsonValue::Number(JsonNumber::Int(side as i64)),
            ),
        ]),
        NetplayIncoming::Prepare {
            seed,
            unlocked,
            difficulty,
            focus,
        } => JsonValue::Object(vec![
            ("kind".to_string(), JsonValue::Str("prepare".to_string())),
            (
                "seed".to_string(),
                JsonValue::Number(JsonNumber::Int(seed as i64)),
            ),
            (
                "unlocked".to_string(),
                JsonValue::Number(JsonNumber::Int(unlocked as i64)),
            ),
            (
                "difficulty".to_string(),
                JsonValue::Number(JsonNumber::Int(difficulty as i64)),
            ),
            (
                "focus".to_string(),
                JsonValue::Number(JsonNumber::Int(focus as i64)),
            ),
        ]),
        NetplayIncoming::Start => JsonValue::Object(vec![(
            "kind".to_string(),
            JsonValue::Str("start".to_string()),
        )]),
        NetplayIncoming::Input {
            frame,
            keys,
            moving,
            x,
            y,
        } => JsonValue::Object(vec![
            ("kind".to_string(), JsonValue::Str("input".to_string())),
            (
                "frame".to_string(),
                JsonValue::Number(JsonNumber::Int(frame as i64)),
            ),
            (
                "keys".to_string(),
                JsonValue::Number(JsonNumber::Int(keys as i64)),
            ),
            (
                "moving".to_string(),
                JsonValue::Number(JsonNumber::Int(moving as i64)),
            ),
            (
                "x".to_string(),
                JsonValue::Number(JsonNumber::Float(x as f64)),
            ),
            (
                "y".to_string(),
                JsonValue::Number(JsonNumber::Float(y as f64)),
            ),
        ]),
        NetplayIncoming::Error { message } => JsonValue::Object(vec![
            ("kind".to_string(), JsonValue::Str("error".to_string())),
            ("message".to_string(), JsonValue::Str(message)),
        ]),
        NetplayIncoming::Ended => JsonValue::Object(vec![(
            "kind".to_string(),
            JsonValue::Str("ended".to_string()),
        )]),
    });
    opt_to_jstr(env, parsed.map(|v| v.to_string_compact()))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_netplayWebSocketAccept(
    env: JNIEnv,
    _cls: jclass,
    client_key: jstring,
) -> jstring {
    let ck = jstr_to_rust(env, client_key).unwrap_or_default();
    rust_to_jstr(env, &websocket_accept(&ck))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_netplayNormalizeRelayUri(
    env: JNIEnv,
    _cls: jclass,
    raw: jstring,
) -> jstring {
    let r = jstr_to_rust(env, raw).unwrap_or_default();
    opt_to_jstr(env, normalize_relay_uri(&r))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_netplayEncodeMaskedFrame(
    env: JNIEnv,
    _cls: jclass,
    opcode: jint,
    payload: jbyteArray,
    mask_key: jbyteArray,
) -> jbyteArray {
    let p = jbytes_to_rust(env, payload);
    let m = jbytes_to_rust(env, mask_key);
    let key = [
        m.first().copied().unwrap_or(0),
        m.get(1).copied().unwrap_or(0),
        m.get(2).copied().unwrap_or(0),
        m.get(3).copied().unwrap_or(0),
    ];
    let frame = encode_masked_ws_frame(opcode as u8, &p, key);
    rust_to_jbytes(env, &frame)
}

// --- TouchBoard & TouchPreferences ---

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_touchIsLeftHanded(
    env: JNIEnv,
    _cls: jclass,
    stored_value: jstring,
) -> jboolean {
    let sv = jstr_to_rust(env, stored_value);
    to_jbool(is_left_handed_pref(sv.as_deref()))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_touchValueFor(
    env: JNIEnv,
    _cls: jclass,
    left_handed: jboolean,
) -> jstring {
    rust_to_jstr(env, pref_value_for(left_handed != 0))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_touchCluster(
    env: JNIEnv,
    _cls: jclass,
    width: jfloat,
    height: jfloat,
    handedness: jint,
) -> jfloatArray {
    let r = cluster_box(width, height, Handedness::from_i32(handedness));
    rust_to_jfloats(env, &r)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_touchRect(
    env: JNIEnv,
    _cls: jclass,
    control_idx: jint,
    width: jfloat,
    height: jfloat,
    handedness: jint,
) -> jfloatArray {
    let r = control_rect(
        control_idx.max(0) as usize,
        width,
        height,
        Handedness::from_i32(handedness),
    );
    rust_to_jfloats(env, &r)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_touchHitTest(
    _env: JNIEnv,
    _cls: jclass,
    control_idx: jint,
    x: jfloat,
    y: jfloat,
    width: jfloat,
    height: jfloat,
    handedness: jint,
) -> jboolean {
    to_jbool(hit_test(
        control_idx.max(0) as usize,
        x,
        y,
        width,
        height,
        Handedness::from_i32(handedness),
    ))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_touchButtonAt(
    _env: JNIEnv,
    _cls: jclass,
    x: jfloat,
    y: jfloat,
    width: jfloat,
    height: jfloat,
    handedness: jint,
    include_auto: jboolean,
) -> jint {
    match button_at(
        x,
        y,
        width,
        height,
        Handedness::from_i32(handedness),
        include_auto != 0,
    ) {
        Some(idx) => idx as jint,
        None => -1,
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_touchInDeadZone(
    _env: JNIEnv,
    _cls: jclass,
    x: jfloat,
    y: jfloat,
    width: jfloat,
    height: jfloat,
    handedness: jint,
) -> jboolean {
    to_jbool(in_dead_zone(
        x,
        y,
        width,
        height,
        Handedness::from_i32(handedness),
    ))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_touchSteersAt(
    _env: JNIEnv,
    _cls: jclass,
    x: jfloat,
    y: jfloat,
    width: jfloat,
    height: jfloat,
    handedness: jint,
    already_steering: jboolean,
    include_auto: jboolean,
) -> jboolean {
    to_jbool(steers_at(
        x,
        y,
        width,
        height,
        Handedness::from_i32(handedness),
        already_steering != 0,
        include_auto != 0,
    ))
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_touchFullThrowOf(
    _env: JNIEnv,
    _cls: jclass,
    height: jfloat,
) -> jfloat {
    full_throw_of(height)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_touchVectorOf(
    env: JNIEnv,
    _cls: jclass,
    origin_x: jfloat,
    origin_y: jfloat,
    x: jfloat,
    y: jfloat,
    height: jfloat,
) -> jfloatArray {
    let v = vector_of(origin_x, origin_y, x, y, height);
    rust_to_jfloats(env, &v)
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_touchReanchor(
    env: JNIEnv,
    _cls: jclass,
    origin_x: jfloat,
    origin_y: jfloat,
    x: jfloat,
    y: jfloat,
    height: jfloat,
) -> jfloatArray {
    match reanchor(origin_x, origin_y, x, y, height) {
        Some(v) => rust_to_jfloats(env, &v),
        None => ptr::null_mut(),
    }
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_touchDirectionOf(
    _env: JNIEnv,
    _cls: jclass,
    origin_x: jfloat,
    origin_y: jfloat,
    x: jfloat,
    y: jfloat,
    screen_width: jfloat,
) -> jint {
    direction_of(origin_x, origin_y, x, y, screen_width) as jint
}

#[no_mangle]
pub unsafe extern "C" fn Java_org_touhou_android_RustCore_touchIsActionButtonKey(
    _env: JNIEnv,
    _cls: jclass,
    keycode: jint,
) -> jboolean {
    to_jbool(is_action_button_key(keycode))
}
