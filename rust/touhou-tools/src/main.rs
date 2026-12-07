//! Pure-`std` Rust build, codegen, APK verification, signing, and CI tool for TH Android Launcher.
//!
//! Replaces all former Python (`.py`) and Bash (`.sh`) scripts:
//! - `gen-cp932-inc <output.inc>` -> replaces `gen_cp932.py`
//! - `gen-th06-embeds <th06_src_dir> <output_header>` -> replaces `scripts/gen-th06-embeds.py`
//! - `fetch-eagler-upstream [--repo-root <dir>]` -> replaces `scripts/fetch-eagler-upstream.sh`
//! - `build-android-rust [--abis ...] [--min-sdk ...] [--profile ...] [--jni-libs-dir ...] [--ndk-dir ...]`
//!   -> replaces `scripts/build-th08-android.py` (builds both `libtouhou_rust.so` and `libth08.so`)
//! - `check-apk <path-to-apk> [abi ...]` -> replaces `scripts/check-apk.sh`
//! - `load-signing-keystore` -> replaces `scripts/load-signing-keystore.py`
//! - `write-release-manifest --apk <path> --assets-json <path> --notes <path> --sums-out <path> --manifest-out <path> --version-name <str> --version-code <int> --release-tag <str> --repository <str>`
//!   -> replaces the inline Python step in `.github/workflows/android-release.yml`
//! - `update-download-stats [--owner ...] [--repo ...] [--ledger ...] [--badge ...] [--markdown ...]`
//!   -> replaces `scripts/update-download-stats.py`

pub mod apk_check;
pub mod download_stats;
pub mod signing;
pub mod th06_embeds;
pub mod upstream;

use std::env;
use std::path::{Path, PathBuf};
use std::process;
use std::time::{SystemTime, UNIX_EPOCH};

fn default_repo_root() -> PathBuf {
    if let Ok(manifest_dir) = env::var("CARGO_MANIFEST_DIR") {
        let p = Path::new(&manifest_dir);
        if let Some(root) = p.parent().and_then(|r| r.parent()) {
            return root.to_path_buf();
        }
    }
    env::current_dir().unwrap_or_else(|_| PathBuf::from("."))
}

fn run() -> Result<(), String> {
    let args: Vec<String> = env::args().skip(1).collect();
    let subcmd = args.first().map(|s| s.as_str()).unwrap_or("--help");
    let rest = if args.len() > 1 { &args[1..] } else { &[] };

    match subcmd {
        "gen-cp932-inc" | "gen-cp932" => {
            let out = rest
                .first()
                .ok_or_else(|| "Usage: touhou-tools gen-cp932 <output.inc>".to_string())?;
            touhou_cp932::write_cpp_inc(Path::new(out))
                .map_err(|e| format!("Failed writing {out}: {e}"))?;
            Ok(())
        }
        "gen-th06-embeds" => {
            if rest.len() != 2 {
                return Err(
                    "Usage: touhou-tools gen-th06-embeds <th06_src_dir> <output_header>"
                        .to_string(),
                );
            }
            th06_embeds::run(Path::new(&rest[0]), Path::new(&rest[1]))
        }
        "fetch-eagler-upstream" => {
            let mut repo_root = default_repo_root();
            let mut target_dir: Option<PathBuf> = None;
            let mut i = 0;
            while i < rest.len() {
                match rest[i].as_str() {
                    "--repo-root" => {
                        i += 1;
                        repo_root = PathBuf::from(
                            rest.get(i).ok_or("--repo-root requires a directory path")?,
                        );
                    }
                    arg if !arg.starts_with('-') && target_dir.is_none() => {
                        target_dir = Some(PathBuf::from(arg));
                    }
                    other => return Err(format!("Unknown fetch-eagler-upstream flag: {other}")),
                }
                i += 1;
            }
            upstream::fetch_eagler_upstream(&repo_root, target_dir.as_deref())
        }
        "build-android-rust" | "build-th08" => {
            let mut repo_root = default_repo_root();
            let mut filtered = Vec::new();
            let mut i = 0;
            while i < rest.len() {
                if rest[i] == "--repo-root" {
                    i += 1;
                    repo_root =
                        PathBuf::from(rest.get(i).ok_or("--repo-root requires a directory path")?);
                } else {
                    filtered.push(rest[i].clone());
                }
                i += 1;
            }
            upstream::build_android_rust(&repo_root, &filtered)
        }
        "check-apk" => apk_check::run_cli(rest),
        "load-signing-keystore" => signing::run_load_signing_keystore_cli(rest),
        "write-release-manifest" => {
            let mut apk: Option<PathBuf> = None;
            let mut assets_json: Option<PathBuf> = None;
            let mut notes: Option<PathBuf> = None;
            let mut sums_out: Option<PathBuf> = None;
            let mut manifest_out: Option<PathBuf> = None;
            let mut version_name: Option<String> = None;
            let mut version_code: Option<i64> = None;
            let mut release_tag: Option<String> = None;
            let mut repository: Option<String> = None;

            let mut i = 0;
            while i < rest.len() {
                let flag = rest[i].as_str();
                i += 1;
                let val = rest
                    .get(i)
                    .ok_or_else(|| format!("{flag} requires a value"))?;
                match flag {
                    "--apk" => apk = Some(PathBuf::from(val)),
                    "--assets-json" => assets_json = Some(PathBuf::from(val)),
                    "--notes" => notes = Some(PathBuf::from(val)),
                    "--sums-out" => sums_out = Some(PathBuf::from(val)),
                    "--manifest-out" => manifest_out = Some(PathBuf::from(val)),
                    "--version-name" => version_name = Some(val.clone()),
                    "--version-code" => {
                        version_code = Some(
                            val.parse::<i64>()
                                .map_err(|_| format!("Invalid --version-code: {val}"))?,
                        )
                    }
                    "--release-tag" => release_tag = Some(val.clone()),
                    "--repository" => repository = Some(val.clone()),
                    _ => return Err(format!("Unknown write-release-manifest flag: {flag}")),
                }
                i += 1;
            }

            let epoch = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .map(|d| d.as_secs())
                .unwrap_or(0);
            let published_at = signing::format_utc_iso8601(epoch);
            signing::write_release_manifest(
                &apk.ok_or("Missing --apk")?,
                &assets_json.ok_or("Missing --assets-json")?,
                &notes.ok_or("Missing --notes")?,
                &sums_out.ok_or("Missing --sums-out")?,
                &manifest_out.ok_or("Missing --manifest-out")?,
                &version_name.ok_or("Missing --version-name")?,
                version_code.ok_or("Missing --version-code")?,
                &release_tag.ok_or("Missing --release-tag")?,
                &repository.ok_or("Missing --repository")?,
                &published_at,
            )
        }
        "update-download-stats" => download_stats::run_cli(rest),
        "-h" | "--help" | "help" => {
            println!(
                "touhou-tools subcommands:\n  \
                 gen-cp932 <output.inc>\n  \
                 gen-th06-embeds <th06_src_dir> <output_header>\n  \
                 fetch-eagler-upstream [--repo-root <dir>] [target_eagler_dir]\n  \
                 build-android-rust [--src <dir>] [--stage-dir <dir>] [--target-dir <dir>] [--out-dir <dir>] [--ndk <dir>] [--min-sdk <n>] [--profile <p>] [--stage-only]\n  \
                 check-apk <apk> [abi ...]\n  \
                 load-signing-keystore (--required | --optional) [--output-dir <dir>]\n  \
                 write-release-manifest ...\n  \
                 update-download-stats [--repo <owner/repo>] [--stats-file <path>] [--badge-file <path>] [--readme <path>]"
            );
            Ok(())
        }
        other => Err(format!("Unknown subcommand '{other}'. Run with --help for usage.")),
    }
}

fn main() {
    if let Err(err) = run() {
        eprintln!("ERROR: {err}");
        process::exit(1);
    }
}
