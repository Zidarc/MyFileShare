//! Small things every system does its own way.

use std::path::Path;

pub const APP_ID: &str = "com.zidarc.myfileshare";

/// Files that can't run anything when opened. All others are only shown in their folder, because a received file may come from a
/// stranger who sent it to the phone.
const PASSIVE: [&str; 38] = [
    "avif", "bmp", "gif", "heic", "heif", "jpeg", "jpg", "png", "tif", "tiff", "webp", // pictures
    "3gp", "avi", "m4v", "mkv", "mov", "mp4", "webm", // videos
    "aac", "amr", "flac", "m4a", "mp3", "ogg", "opus", "wav", // sound
    "docx", "epub", "log", "md", "odp", "ods", "odt", "pdf", "pptx", "txt", "xlsx", "zip", // documents, none with macros
];

pub fn open_file(path: &Path) {
    if is_passive(path) {
        let _ = open::that_detached(path);
    } else {
        reveal(path);
    }
}

fn is_passive(path: &Path) -> bool {
    path.extension().is_some_and(|e| PASSIVE.contains(&e.to_string_lossy().to_lowercase().as_str()))
}

pub fn is_link(text: &str) -> bool {
    let text = text.trim();
    (text.starts_with("https://") || text.starts_with("http://")) && !text.contains(char::is_whitespace)
}

pub fn open_link(text: &str) {
    if is_link(text) {
        let _ = open::that_detached(text.trim());
    }
}

pub use platform::*;

#[cfg(windows)]
mod platform {
    use super::*;
    use std::os::windows::process::CommandExt;
    use std::{process::Command, ptr::null, ptr::null_mut, slice};
    use tauri_winrt_notification::Toast;
    use windows_registry::CURRENT_USER;
    use windows_sys::Win32::Foundation::{HANDLE, LocalFree};
    use windows_sys::Win32::NetworkManagement::IpHelper::{MIB_NOTIFICATION_TYPE, MIB_UNICASTIPADDRESS_ROW, NotifyUnicastIpAddressChange};
    use windows_sys::Win32::Networking::WinSock::AF_INET;
    use windows_sys::Win32::Security::Cryptography::{CRYPT_INTEGER_BLOB, CRYPTPROTECT_UI_FORBIDDEN, CryptProtectData, CryptUnprotectData};
    use windows_sys::Win32::UI::Shell::SetCurrentProcessExplicitAppUserModelID;

    /// Lets Windows connect our notifications with the shortcut the installer made. ("Send to" is made by the installer too.)
    pub fn introduce() {
        let id: Vec<u16> = APP_ID.encode_utf16().chain([0]).collect();
        unsafe { SetCurrentProcessExplicitAppUserModelID(id.as_ptr()) };
    }

    /// Shows the file in Explorer.
    pub fn reveal(path: &Path) {
        // A file name can't contain a quote on Windows, so this can't be broken out of.
        let _ = Command::new("explorer").raw_arg(format!("/select,\"{}\"", path.display())).spawn();
    }

    /// Whether there is an entry that starts us with the computer, or the user switched it off in the Task Manager. Windows notes that
    /// next to the entry, so it is still there when an update has removed the entry.
    pub fn in_autostart(app: &tauri::AppHandle) -> bool {
        let value = |key: &str| CURRENT_USER.open(format!(r"Software\Microsoft\Windows\CurrentVersion\{key}")).and_then(|k| k.get_value(&app.package_info().name));
        value("Run").is_ok() || value(r"Explorer\StartupApproved\Run").is_ok_and(|note| note.first().is_some_and(|flags| flags % 2 == 1))
    }

    /// Windows refuses the whole notification because of one control character. A line break from Word is one.
    fn printable(text: &str) -> String {
        text.replace(|c: char| c.is_control() || matches!(c, '\u{fffe}' | '\u{ffff}'), " ")
    }

    pub fn notify(title: String, body: String, on_click: impl Fn() + Send + 'static) {
        // Without an installer there is no shortcut with our id, and Windows shows nothing for unknown ids.
        let id = if cfg!(debug_assertions) { Toast::POWERSHELL_APP_ID } else { APP_ID };
        let toast = Toast::new(id).title(&printable(&title)).text1(&printable(&body)).sound(None).on_activated(move |_| {
            on_click();
            Ok(())
        });
        if let Err(error) = toast.show() {
            crate::log(&format!("no notification: {error}"));
        }
    }

    /// Calls back whenever this computer gets or loses an address: another Wi-Fi, a cable, waking up.
    pub fn on_network_change(callback: impl Fn() + Send + Sync + 'static) {
        type Callback = Box<dyn Fn() + Send + Sync>;
        unsafe extern "system" fn changed(context: *const core::ffi::c_void, _: *const MIB_UNICASTIPADDRESS_ROW, _: MIB_NOTIFICATION_TYPE) {
            unsafe { (*(context as *const Callback))() }
        }
        let callback: Callback = Box::new(callback);
        let context: &'static Callback = Box::leak(Box::new(callback)); // needed until the program ends
        let mut handle: HANDLE = null_mut();
        unsafe { NotifyUnicastIpAddressChange(AF_INET, Some(changed), &raw const *context as _, false, &mut handle) };
    }

    /// Encrypts with a key only this Windows account has, so the file is useless on another computer.
    pub fn protect(secret: &[u8]) -> Vec<u8> {
        crypt(secret, true).expect("Windows can always encrypt for its own user")
    }

    pub fn unprotect(secret: &[u8]) -> Option<Vec<u8>> {
        crypt(secret, false)
    }

    fn crypt(data: &[u8], encrypt: bool) -> Option<Vec<u8>> {
        let input = CRYPT_INTEGER_BLOB { cbData: data.len() as u32, pbData: data.as_ptr() as *mut u8 };
        let mut output = CRYPT_INTEGER_BLOB { cbData: 0, pbData: null_mut() };
        unsafe {
            let worked = if encrypt {
                CryptProtectData(&input, null(), null(), null(), null(), CRYPTPROTECT_UI_FORBIDDEN, &mut output)
            } else {
                CryptUnprotectData(&input, null_mut(), null(), null(), null(), CRYPTPROTECT_UI_FORBIDDEN, &mut output)
            };
            if worked == 0 {
                return None;
            }
            let result = slice::from_raw_parts(output.pbData, output.cbData as usize).to_vec();
            LocalFree(output.pbData.cast());
            Some(result)
        }
    }

    #[cfg(test)]
    #[test]
    fn notifications_get_only_what_windows_accepts() {
        assert_eq!(printable("two\u{b}lines\0 \u{ffff}سلام 👋 <b>&amp;"), "two lines   سلام 👋 <b>&amp;");
    }

    #[cfg(test)]
    #[test]
    fn secrets_come_back_and_damaged_ones_do_not() {
        let mut hidden = protect(b"a key");
        assert_ne!(hidden, b"a key");
        assert_eq!(unprotect(&hidden).as_deref(), Some(&b"a key"[..]));
        let last = hidden.len() - 1;
        hidden[last] ^= 1;
        assert_eq!(unprotect(&hidden), None);
    }
}

#[cfg(target_os = "linux")]
mod platform {
    use super::*;
    use std::os::unix::fs::PermissionsExt;
    use std::path::PathBuf;
    use std::{env, fs, io, thread};

    /// Adds "Send to phone" to the file managers of GNOME and KDE.
    pub fn introduce() {
        let Some(home) = env::var_os("HOME").map(PathBuf::from) else { return };
        let Some(program) = env::var_os("APPIMAGE").map(PathBuf::from).or_else(|| env::current_exe().ok()) else { return };
        let (program, send, share) = (program.display(), crate::SEND, home.join(".local/share"));
        let script = format!("#!/bin/sh\n# Made by MyFileShare\nexec \"{program}\" {send} \"$@\"\n");
        let menu = format!(
            "[Desktop Entry]\nType=Service\nMimeType=application/octet-stream;\nActions=send\n\n\
             [Desktop Action send]\nName=Send to phone\nIcon=myfileshare\nExec=\"{program}\" {send} %F\n"
        );
        for (path, content) in [(share.join("nautilus/scripts/Send to phone"), script), (share.join("kio/servicemenus/myfileshare.desktop"), menu)] {
            if fs::read_to_string(&path).is_ok_and(|now| now == content) {
                continue;
            }
            let written: io::Result<()> = (|| {
                fs::create_dir_all(path.parent().expect("it has one"))?;
                fs::write(&path, content)?;
                fs::set_permissions(&path, fs::Permissions::from_mode(0o755))
            })();
            if let Err(error) = written {
                crate::log(&format!("can't add {}: {error}", path.display()));
            }
        }
    }

    pub fn reveal(path: &Path) {
        if let Some(folder) = path.parent() {
            let _ = open::that_detached(folder);
        }
    }

    pub fn in_autostart(app: &tauri::AppHandle) -> bool {
        tauri_plugin_autostart::ManagerExt::autolaunch(app).is_enabled().unwrap_or(true)
    }

    pub fn notify(title: String, body: String, on_click: impl Fn() + Send + 'static) {
        // Waiting for the click blocks, so each notification gets its own small thread until it is closed.
        thread::spawn(move || {
            let shown = notify_rust::Notification::new().appname("MyFileShare").icon("myfileshare").summary(&title).body(&body).action("default", "Open").show();
            match shown {
                Ok(notification) => notification.wait_for_action(|action| {
                    if action == "default" {
                        on_click();
                    }
                }),
                Err(error) => crate::log(&format!("no notification: {error}")),
            }
        });
    }

    /// Calls back whenever this computer gets or loses an address. The kernel announces it on a netlink socket.
    pub fn on_network_change(callback: impl Fn() + Send + Sync + 'static) {
        thread::spawn(move || unsafe {
            let socket = libc::socket(libc::AF_NETLINK, libc::SOCK_RAW | libc::SOCK_CLOEXEC, libc::NETLINK_ROUTE);
            let mut address: libc::sockaddr_nl = std::mem::zeroed();
            address.nl_family = libc::AF_NETLINK as u16;
            address.nl_groups = (libc::RTMGRP_IPV4_IFADDR | libc::RTMGRP_LINK) as u32;
            let size = size_of::<libc::sockaddr_nl>() as u32;
            if socket < 0 || libc::bind(socket, (&raw const address).cast(), size) != 0 {
                return crate::log(&format!("can't watch the network: {}", std::io::Error::last_os_error()));
            }
            let mut buffer = [0u8; 8192];
            while libc::recv(socket, buffer.as_mut_ptr().cast(), buffer.len(), 0) > 0 {
                callback();
            }
        });
    }

    /// The file that holds the key is readable for its owner only (see the engine), like SSH keys.
    pub fn protect(secret: &[u8]) -> Vec<u8> {
        secret.to_vec()
    }

    pub fn unprotect(secret: &[u8]) -> Option<Vec<u8>> {
        Some(secret.to_vec())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nothing_that_can_run_is_opened() {
        assert!(["a.jpg", "A.PDF", "b.tar.mp4"].iter().all(|f| is_passive(Path::new(f))));
        let risky = ["a.exe", "a.jpg.exe", "a.settingcontent-ms", "a.html", "a.svg", "a.docm", "a.iso", "a.library-ms", "a", ".jpg"];
        assert!(!risky.iter().any(|f| is_passive(Path::new(f))));
    }

    #[test]
    fn only_whole_web_addresses_are_links() {
        assert!(is_link("https://example.com/a?b=c"));
        assert!(is_link(" http://example.com\n"));
        for text in ["see https://example.com", "file:///etc/passwd", "javascript:alert(1)", "https://a.com https://b.com", ""] {
            assert!(!is_link(text), "{text}");
        }
    }
}
