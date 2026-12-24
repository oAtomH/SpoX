//! Updates from GitHub releases. SpoX looks once at start (and every 6 hours) and only tells you
//! that there's a new version. When you press "Update", it downloads that version's setup wizard
//! to your Downloads folder, checks it's the exact file GitHub lists, and opens it like you would.

use crate::config::exe_dir;
use crate::state::Ev;
use std::path::{Path, PathBuf};
use std::sync::mpsc::Sender;
use std::time::Duration;

const API: &str = "https://api.github.com/repos/oAtomH/SpoX/releases/latest";

fn ver(s: &str) -> Vec<u32> {
    s.trim_start_matches('v').split(['.', '-']).map(|p| p.parse().unwrap_or(0)).collect()
}

/// A newer version's setup wizard.
#[derive(Clone, Debug, PartialEq)]
struct New {
    version: String,
    name: String,
    url: String,
    sha256: String,
}

/// The newer version in GitHub's answer, if there is one.
fn newer(j: &serde_json::Value, mine: &str) -> Option<New> {
    let tag = j["tag_name"].as_str()?;
    if ver(tag) <= ver(mine) {
        return None;
    }
    let a = j["assets"].as_array()?.iter().find(|a| {
        let n = a["name"].as_str().unwrap_or("");
        n.starts_with("SpoX-Setup-") && n.ends_with(".exe") && !n.contains(['/', '\\'])
    })?;
    Some(New {
        version: tag.trim_start_matches('v').into(),
        name: a["name"].as_str()?.into(),
        url: a["browser_download_url"].as_str()?.into(),
        sha256: a["digest"].as_str()?.strip_prefix("sha256:")?.to_lowercase(),
    })
}

static FOUND: std::sync::Mutex<Option<New>> = std::sync::Mutex::new(None);
static STATUS: std::sync::Mutex<String> = std::sync::Mutex::new(String::new());

/// Files that updates left next to SpoX.exe (0.15.5 and older).
fn cleanup() {
    let _ = std::fs::remove_file(exe_dir().join("SpoX.exe.old"));
    let _ = std::fs::remove_file(exe_dir().join("SpoX.exe.new"));
}

/// Our own build folder (Cargo.toml next to the exe) doesn't look for updates.
fn allowed() -> bool {
    !exe_dir().join("Cargo.toml").exists()
}

/// Ok(None) = this is the newest version.
fn check_once(ev: &Sender<Ev>) -> Result<Option<String>, String> {
    let r = crate::net::agent().get(API).set("Accept", "application/vnd.github+json").call().map_err(|e| e.to_string())?;
    let j: serde_json::Value = r.into_json().map_err(|e| e.to_string())?;
    let Some(n) = newer(&j, env!("CARGO_PKG_VERSION")) else { return Ok(None) };
    let v = n.version.clone();
    *FOUND.lock().unwrap() = Some(n);
    let _ = ev.send(Ev::UpdateFound(v.clone()));
    Ok(Some(v))
}

/// "check now" result for Settings.
pub fn status() -> String {
    STATUS.lock().unwrap().clone()
}

/// Settings > Check for updates: look right now.
pub fn check_now(ev: Sender<Ev>, ctx: eframe::egui::Context) {
    if !allowed() {
        *STATUS.lock().unwrap() = "not in the build folder".into();
        return;
    }
    *STATUS.lock().unwrap() = "checking...".into();
    std::thread::spawn(move || {
        let s = match check_once(&ev) {
            Ok(Some(v)) => format!("v{}: menu > Update", v),
            Ok(None) => "up to date".into(),
            Err(_) => "couldn't check, try later".into(),
        };
        *STATUS.lock().unwrap() = s;
        ctx.request_repaint();
    });
}

pub fn start(cfg: crate::config::Shared, ev: Sender<Ev>, ctx: eframe::egui::Context) {
    cleanup();
    if !allowed() {
        return;
    }
    std::thread::Builder::new()
        .name("update".into())
        .spawn(move || {
            std::thread::sleep(Duration::from_secs(8));
            loop {
                if cfg.lock().unwrap().auto_update && matches!(check_once(&ev), Ok(Some(_))) {
                    ctx.request_repaint();
                    return; // told once per run
                }
                std::thread::sleep(Duration::from_secs(6 * 3600));
            }
        })
        .ok();
}

fn download(n: &New, dir: &Path) -> Result<PathBuf, String> {
    use sha2::Digest;
    let resp = crate::net::agent().get(&n.url).timeout(Duration::from_secs(180)).call().map_err(|e| e.to_string())?;
    let mut bytes = Vec::new();
    std::io::Read::read_to_end(&mut std::io::Read::take(resp.into_reader(), 64 << 20), &mut bytes).map_err(|e| e.to_string())?;
    let got: String = sha2::Sha256::digest(&bytes).iter().map(|b| format!("{:02x}", b)).collect();
    if got != n.sha256 {
        return Err("not the file GitHub lists".into());
    }
    let to = dir.join(&n.name);
    std::fs::write(&to, &bytes).map_err(|e| e.to_string())?;
    Ok(to)
}

/// Menu > Update: get the setup wizard, then the app opens it and closes itself.
pub fn get(ev: Sender<Ev>, ctx: eframe::egui::Context) {
    let Some(n) = FOUND.lock().unwrap().clone() else { return };
    std::thread::spawn(move || {
        let dir = dirs::download_dir().unwrap_or_else(std::env::temp_dir);
        let _ = ev.send(Ev::UpdateSetup(download(&n, &dir)));
        ctx.request_repaint();
    });
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn rel(tag: &str, digest: serde_json::Value) -> serde_json::Value {
        json!({"tag_name": tag, "assets": [
            {"name": "SpoX.exe", "browser_download_url": "https://x/SpoX.exe", "digest": "sha256:11"},
            {"name": "SpoX-Setup-9.0.0.0.exe", "browser_download_url": "https://x/setup", "digest": digest}
        ]})
    }

    #[test]
    fn finds_the_setup_of_a_newer_version_only() {
        let n = newer(&rel("v9.0.0", json!("sha256:AB12")), "0.15.5").unwrap();
        assert_eq!((n.version.as_str(), n.name.as_str(), n.url.as_str(), n.sha256.as_str()), ("9.0.0", "SpoX-Setup-9.0.0.0.exe", "https://x/setup", "ab12"));
        assert!(newer(&rel("v0.15.5", json!("sha256:ab")), "0.15.5").is_none());
        assert!(newer(&rel("v0.9.9", json!("sha256:ab")), "0.15.5").is_none());
        assert!(newer(&rel("v9.0.0", json!(null)), "0.15.5").is_none(), "a file without a checksum is never used");
    }
}
