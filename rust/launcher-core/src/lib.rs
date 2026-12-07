//! `libtouhou_rust.so` — Pure-`std` Rust core library for TH Android Launcher.
//!
//! Houses all non-UI launcher logic, archive/PE/font validators (`TH06`–`TH20`), folder import
//! planning, crash/launch diagnostics, in-app GitHub Releases updater & SHA-256 verification,
//! Touhou Patch Center (`thcrap`) translation planning, TH09 netplay protocol & RFC 6455 codec,
//! CP932 lookup tables, and touch-controller geometry/state.

pub mod archives;
pub mod diagnostics;
pub mod importer;
pub mod jni_api;
pub mod patches_and_netplay;
pub mod touch;
pub mod updater;
