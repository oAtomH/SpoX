//! Where SpoX lives on this PC. Installing is the setup wizard's job (SpoX-Setup-x.y.z.exe).
//! Up to 0.15.5 SpoX.exe could also install itself; `SpoX.exe --uninstall` still removes those copies.

use std::path::{Path, PathBuf};

/// Where people get the setup wizard.
pub const DOWNLOAD_PAGE: &str = "https://github.com/oAtomH/SpoX/releases/latest";

/// %LOCALAPPDATA%\Programs\SpoX
pub fn install_dir() -> PathBuf {
    dirs::data_local_dir().unwrap_or_else(|| PathBuf::from(".")).join("Programs").join("SpoX")
}

pub fn same(a: &Path, b: &Path) -> bool {
    let n = |p: &Path| p.canonicalize().unwrap_or_else(|_| p.to_path_buf()).to_string_lossy().to_lowercase();
    n(a) == n(b)
}

/// Running from the install folder, or from where the setup wizard put it.
pub fn is_installed() -> bool {
    if same(&crate::config::exe_dir(), &install_dir()) {
        return true;
    }
    // the setup wizard leaves its uninstaller next to the exe
    crate::config::exe_dir().join("unins000.exe").exists()
}

/// Worth mentioning the setup wizard? (not installed, not portable, not run from a build folder)
pub fn should_offer() -> bool {
    if is_installed() || crate::config::portable() {
        return false;
    }
    // your own build folder (Cargo.toml next to the exe): never nag the developer
    if crate::config::exe_dir().join("Cargo.toml").exists() {
        return false;
    }
    let d = crate::config::exe_dir().to_string_lossy().to_lowercase();
    !(d.contains("\\target\\") || d.ends_with("\\target\\release") || d.ends_with("\\target\\debug"))
}

/// `SpoX.exe --uninstall`, for copies that installed themselves (0.15.5 and older): asks, then
/// removes the shortcuts, SpoX's own registry entries and, if wanted, the settings.
pub fn uninstall() {
    #[cfg(windows)]
    {
        use crate::win;
        if !win::ask("Remove SpoX from this PC?", "Uninstall SpoX") {
            return;
        }
        let wipe_data = win::ask(
            "Also delete your SpoX settings, Spotify sign-in and the downloaded Soloist?\n\n(No = keep them, in case you reinstall later)",
            "Uninstall SpoX",
        );
        crate::soloist::stop_soloist();
        let start_menu = dirs::config_dir().map(|d| d.join(r"Microsoft\Windows\Start Menu\Programs\SpoX.lnk"));
        let desktop = dirs::desktop_dir().map(|d| d.join("SpoX.lnk"));
        for l in [start_menu, desktop].into_iter().flatten() {
            let _ = std::fs::remove_file(l);
        }
        win::reg_delete_key(r"Software\Microsoft\Windows\CurrentVersion\Uninstall\SpoX");
        win::reg_delete_value(win::RUN_KEY, "SpoX");
        if wipe_data {
            let _ = std::fs::remove_dir_all(crate::config::config_dir());
            let _ = std::fs::remove_dir_all(crate::config::cache_dir());
            if let Some(d) = crate::config::soloist_dir().parent() {
                let _ = std::fs::remove_dir_all(d);
            }
        }
        // a running program can't delete itself, so the last file is left to you
        let dir = crate::config::exe_dir();
        if same(&dir, &install_dir()) {
            win::tell("SpoX is removed. Only its program folder is left: it opens now, and you can delete it.", "Uninstall SpoX");
            win::open(&dir);
        }
    }
}
