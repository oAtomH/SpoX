//! The few things SpoX asks of Windows itself: registry values for the current user, opening a
//! link or folder, a question box, and stopping its own Soloist. All of it goes straight to the
//! Windows API; SpoX starts no command-line tools for them.

use std::path::Path;

/// Windows' list of apps that start with you (HKEY_CURRENT_USER).
pub const RUN_KEY: &str = r"Software\Microsoft\Windows\CurrentVersion\Run";

#[cfg(windows)]
fn wide(s: impl AsRef<std::ffi::OsStr>) -> Vec<u16> {
    use std::os::windows::ffi::OsStrExt;
    s.as_ref().encode_wide().chain(std::iter::once(0)).collect()
}

/// Writes a text value under HKEY_CURRENT_USER (`name` "" = the key's default value).
#[cfg(windows)]
pub fn reg_set(key: &str, name: &str, value: &str) -> bool {
    use windows_sys::Win32::System::Registry::{RegSetKeyValueW, HKEY_CURRENT_USER, REG_SZ};
    let v = wide(value);
    unsafe { RegSetKeyValueW(HKEY_CURRENT_USER, wide(key).as_ptr(), wide(name).as_ptr(), REG_SZ, v.as_ptr() as _, (v.len() * 2) as u32) == 0 }
}

/// Reads a text value from HKEY_CURRENT_USER.
#[cfg(windows)]
pub fn reg_get(key: &str, name: &str) -> Option<String> {
    use windows_sys::Win32::System::Registry::{RegGetValueW, HKEY_CURRENT_USER, RRF_RT_REG_SZ};
    let (k, n) = (wide(key), wide(name));
    unsafe {
        let mut len = 0u32;
        if RegGetValueW(HKEY_CURRENT_USER, k.as_ptr(), n.as_ptr(), RRF_RT_REG_SZ, std::ptr::null_mut(), std::ptr::null_mut(), &mut len) != 0 {
            return None;
        }
        let mut buf = vec![0u16; len as usize / 2 + 1];
        len = (buf.len() * 2) as u32;
        if RegGetValueW(HKEY_CURRENT_USER, k.as_ptr(), n.as_ptr(), RRF_RT_REG_SZ, std::ptr::null_mut(), buf.as_mut_ptr() as _, &mut len) != 0 {
            return None;
        }
        let end = buf.iter().position(|c| *c == 0).unwrap_or(buf.len());
        Some(String::from_utf16_lossy(&buf[..end]))
    }
}

/// Removes one value.
#[cfg(windows)]
pub fn reg_delete_value(key: &str, name: &str) -> bool {
    use windows_sys::Win32::System::Registry::{RegDeleteKeyValueW, HKEY_CURRENT_USER};
    unsafe { RegDeleteKeyValueW(HKEY_CURRENT_USER, wide(key).as_ptr(), wide(name).as_ptr()) == 0 }
}

/// Removes a key and what's in it.
#[cfg(windows)]
pub fn reg_delete_key(key: &str) -> bool {
    use windows_sys::Win32::System::Registry::{RegDeleteTreeW, HKEY_CURRENT_USER};
    unsafe { RegDeleteTreeW(HKEY_CURRENT_USER, wide(key).as_ptr()) == 0 }
}

/// Is SpoX in Windows' list of startup apps right now? (Windows' own list is the truth: the
/// setup wizard, an uninstall or Windows Security can change it without SpoX knowing.)
pub fn starts_with_windows() -> bool {
    #[cfg(windows)]
    return reg_get(RUN_KEY, "SpoX").is_some();
    #[cfg(not(windows))]
    false
}

/// Settings > Start with Windows. Only ever changed by that switch.
pub fn set_start_with_windows(on: bool) {
    #[cfg(windows)]
    {
        if on {
            if let Ok(exe) = std::env::current_exe() {
                reg_set(RUN_KEY, "SpoX", &format!("\"{}\" --tray", exe.display()));
            }
        } else {
            reg_delete_value(RUN_KEY, "SpoX");
        }
    }
    #[cfg(not(windows))]
    let _ = on;
}

/// Opens a link, folder or program the way a double-click does.
pub fn open(target: impl AsRef<std::ffi::OsStr>) -> bool {
    #[cfg(windows)]
    unsafe {
        use windows_sys::Win32::UI::{Shell::ShellExecuteW, WindowsAndMessaging::SW_SHOWNORMAL};
        let r = ShellExecuteW(std::ptr::null_mut(), std::ptr::null(), wide(target).as_ptr(), std::ptr::null(), std::ptr::null(), SW_SHOWNORMAL);
        r as usize > 32
    }
    #[cfg(not(windows))]
    std::process::Command::new("xdg-open").arg(target).spawn().is_ok()
}

/// A plain Yes / No box.
pub fn ask(text: &str, title: &str) -> bool {
    #[cfg(windows)]
    unsafe {
        use windows_sys::Win32::UI::WindowsAndMessaging::{MessageBoxW, IDYES, MB_ICONQUESTION, MB_SETFOREGROUND, MB_YESNO};
        MessageBoxW(std::ptr::null_mut(), wide(text).as_ptr(), wide(title).as_ptr(), MB_YESNO | MB_ICONQUESTION | MB_SETFOREGROUND) == IDYES
    }
    #[cfg(not(windows))]
    {
        let _ = (text, title);
        true
    }
}

/// A plain message box.
#[cfg(windows)]
pub fn tell(text: &str, title: &str) {
    use windows_sys::Win32::UI::WindowsAndMessaging::{MessageBoxW, MB_ICONINFORMATION, MB_OK, MB_SETFOREGROUND};
    unsafe {
        MessageBoxW(std::ptr::null_mut(), wide(text).as_ptr(), wide(title).as_ptr(), MB_OK | MB_ICONINFORMATION | MB_SETFOREGROUND);
    }
}

/// Stops process `pid`, but only if it really is the program at `exe`: Windows hands the number
/// of a closed program to a new one, and that one is none of our business.
pub fn stop_program(pid: u32, exe: &Path) -> bool {
    #[cfg(windows)]
    unsafe {
        use windows_sys::Win32::Foundation::CloseHandle;
        use windows_sys::Win32::System::Threading::*;
        const SYNCHRONIZE: u32 = 0x0010_0000;
        let h = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION | PROCESS_TERMINATE | SYNCHRONIZE, 0, pid);
        if h.is_null() {
            return false;
        }
        let mut buf = [0u16; 1024];
        let mut len = buf.len() as u32;
        let ours = QueryFullProcessImageNameW(h, PROCESS_NAME_WIN32, buf.as_mut_ptr(), &mut len) != 0
            && crate::install::same(Path::new(&String::from_utf16_lossy(&buf[..len as usize])), exe);
        let done = ours && TerminateProcess(h, 0) != 0;
        if done {
            WaitForSingleObject(h, 3000);
        }
        CloseHandle(h);
        done
    }
    #[cfg(not(windows))]
    {
        let _ = exe;
        std::process::Command::new("kill").arg(pid.to_string()).status().map(|s| s.success()).unwrap_or(false)
    }
}

#[cfg(all(test, windows))]
mod tests {
    use super::*;

    #[test]
    fn registry_round_trip() {
        let k = format!(r"Software\SpoX-test-{}", std::process::id());
        let sub = format!(r"{}\shell\open\command", k);
        let v = r#""C:\Users\Zoë Ç\SpoX.exe" --tray"#;
        assert!(reg_get(&k, "SpoX").is_none());
        assert!(reg_set(&k, "SpoX", v));
        assert!(reg_set(&k, "", "default"));
        assert!(reg_set(&k, "URL Protocol", ""));
        assert!(reg_set(&sub, "", v));
        assert_eq!(reg_get(&k, "SpoX").as_deref(), Some(v));
        assert_eq!(reg_get(&k, "").as_deref(), Some("default"));
        assert_eq!(reg_get(&k, "URL Protocol").as_deref(), Some(""));
        assert_eq!(reg_get(&sub, "").as_deref(), Some(v));
        assert!(reg_delete_value(&k, "SpoX"));
        assert!(!reg_delete_value(&k, "SpoX"));
        assert!(reg_get(&k, "SpoX").is_none());
        assert!(reg_delete_key(&k));
        assert!(reg_get(&sub, "").is_none());
    }

    #[test]
    fn start_with_windows_switch() {
        assert!(!starts_with_windows());
        set_start_with_windows(true);
        assert!(starts_with_windows());
        assert!(reg_get(RUN_KEY, "SpoX").unwrap().ends_with("\" --tray"));
        set_start_with_windows(false);
        assert!(!starts_with_windows());
    }

    #[test]
    fn stops_only_its_own_program() {
        // any program that keeps running for a while will do
        let sys = std::path::PathBuf::from(std::env::var("SystemRoot").unwrap()).join("System32");
        let mut c = std::process::Command::new(sys.join("PING.EXE")).args(["-n", "30", "127.0.0.1"]).stdout(std::process::Stdio::null()).spawn().unwrap();
        assert!(!stop_program(c.id(), &sys.join("notepad.exe")));
        assert!(c.try_wait().unwrap().is_none(), "someone else's program was stopped");
        assert!(stop_program(c.id(), &sys.join("ping.exe")));
        assert!(c.try_wait().unwrap().is_some());
    }
}
