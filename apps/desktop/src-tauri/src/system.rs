//! Small things every system does its own way.

use std::path::Path;

pub const APP_ID: &str = "com.zidarc.myfileshare";

/// Files that would run something when opened. We show those in their folder instead.
const RUNS: [&str; 20] = [
    "appimage", "bat", "cmd", "com", "cpl", "desktop", "exe", "hta", "jar", "js", "jse", "lnk", "msi", "ps1", "reg", "scr", "sh", "url", "vbs", "wsf",
];

pub fn open_file(path: &Path) {
    let extension = path.extension().unwrap_or_default().to_string_lossy().to_lowercase();
    if RUNS.contains(&extension.as_str()) {
        reveal(path);
    } else {
        let _ = open::that_detached(path);
    }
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
    use windows_sys::Win32::Foundation::{HANDLE, LocalFree};
    use windows_sys::Win32::NetworkManagement::IpHelper::{MIB_NOTIFICATION_TYPE, MIB_UNICASTIPADDRESS_ROW, NotifyUnicastIpAddressChange};
    use windows_sys::Win32::Networking::WinSock::AF_INET;
    use windows_sys::Win32::Security::Cryptography::{CRYPT_INTEGER_BLOB, CRYPTPROTECT_UI_FORBIDDEN, CryptProtectData, CryptUnprotectData};
    use windows_sys::Win32::UI::Shell::SetCurrentProcessExplicitAppUserModelID;

    /// Lets Windows connect our notifications with the shortcut the installer made.
    pub fn introduce() {
        let id: Vec<u16> = APP_ID.encode_utf16().chain([0]).collect();
        unsafe { SetCurrentProcessExplicitAppUserModelID(id.as_ptr()) };
    }

    /// Shows the file in Explorer.
    pub fn reveal(path: &Path) {
        // A file name can't contain a quote on Windows, so this can't be broken out of.
        let _ = Command::new("explorer").raw_arg(format!("/select,\"{}\"", path.display())).spawn();
    }

    pub fn notify(title: String, body: String, on_click: impl Fn() + Send + 'static) {
        // Without an installer there is no shortcut with our id, and Windows shows nothing for unknown ids.
        let id = if cfg!(debug_assertions) { Toast::POWERSHELL_APP_ID } else { APP_ID };
        let toast = Toast::new(id).title(&title).text1(&body).sound(None).on_activated(move |_| {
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
    use std::thread;

    pub fn introduce() {}

    pub fn reveal(path: &Path) {
        if let Some(folder) = path.parent() {
            let _ = open::that_detached(folder);
        }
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
    fn only_whole_web_addresses_are_links() {
        assert!(is_link("https://example.com/a?b=c"));
        assert!(is_link(" http://example.com\n"));
        for text in ["see https://example.com", "file:///etc/passwd", "javascript:alert(1)", "https://a.com https://b.com", ""] {
            assert!(!is_link(text), "{text}");
        }
    }
}
