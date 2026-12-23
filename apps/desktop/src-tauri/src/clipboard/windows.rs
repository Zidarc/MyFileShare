//! A hidden window that Windows tells about every clipboard change, so nothing polls. It also hears when the computer wakes up.
//!
//! A received photo goes on the clipboard as a file and as a picture. The picture is only a promise: it is decoded when
//! something really pastes it, so a photo nobody pastes costs nothing.

use super::{Content, Copied, PRIVATE, QUIET, Signal, Wanted, decode, is_picture, load_picture};
use image::DynamicImage;
use std::cell::RefCell;
use std::io::Cursor;
use std::os::windows::ffi::{OsStrExt, OsStringExt};
use std::path::PathBuf;
use std::sync::{Arc, Mutex, mpsc};
use std::time::{Duration, Instant};
use std::{ffi::OsString, mem::zeroed, ptr::null, ptr::null_mut, slice, thread};
use windows_sys::Win32::Foundation::{GlobalFree, HWND, LPARAM, LRESULT, WPARAM};
use windows_sys::Win32::System::DataExchange::*;
use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
use windows_sys::Win32::System::Memory::{GMEM_MOVEABLE, GlobalAlloc, GlobalLock, GlobalSize, GlobalUnlock};
use windows_sys::Win32::System::Ole::{CF_DIB, CF_HDROP, CF_UNICODETEXT};
use windows_sys::Win32::UI::Shell::DROPFILES;
use windows_sys::Win32::UI::WindowsAndMessaging::*;

const TEXT: u32 = CF_UNICODETEXT as u32;
const FILES: u32 = CF_HDROP as u32;
const PICTURE: u32 = CF_DIB as u32;
const PUT: u32 = WM_APP;

#[derive(Clone)]
pub struct Clipboard {
    window: usize,
    next: Arc<Mutex<Option<Content>>>,
}

struct Watcher {
    on: Box<dyn Fn(Signal)>,
    next: Arc<Mutex<Option<Content>>>,
    wanted: Arc<Wanted>,
    last: Option<(String, Instant)>,
}

thread_local! {
    static WATCHER: RefCell<Option<Watcher>> = const { RefCell::new(None) };
    /// The photo we promised to decode when somebody pastes it.
    static PROMISED: RefCell<Option<PathBuf>> = const { RefCell::new(None) };
}

impl Clipboard {
    pub fn start(wanted: Arc<Wanted>, on: impl Fn(Signal) + Send + 'static) -> Clipboard {
        let next = Arc::new(Mutex::new(None));
        let (tx, rx) = mpsc::channel();
        let their_next = next.clone();
        thread::Builder::new()
            .name("clipboard".into())
            .spawn(move || unsafe {
                WATCHER.set(Some(Watcher { on: Box::new(on), next: their_next, wanted, last: None }));
                let name = wide("MyFileShareClipboard");
                let instance = GetModuleHandleW(null());
                RegisterClassW(&WNDCLASSW { lpfnWndProc: Some(on_message), hInstance: instance, lpszClassName: name.as_ptr(), ..zeroed() });
                // Not a "message-only" window: those don't hear about sleep and wake-up.
                let window = CreateWindowExW(0, name.as_ptr(), name.as_ptr(), 0, 0, 0, 0, 0, null_mut(), null_mut(), instance, null());
                assert!(!window.is_null(), "no clipboard window: {}", std::io::Error::last_os_error());
                AddClipboardFormatListener(window);
                let _ = tx.send(window as usize);
                let mut message = zeroed();
                while GetMessageW(&mut message, null_mut(), 0, 0) > 0 {
                    DispatchMessageW(&message);
                }
            })
            .expect("a thread");
        Clipboard { window: rx.recv().expect("the clipboard window"), next }
    }

    /// Replaces what is on the clipboard.
    pub fn put(&self, content: Content) {
        *self.next.lock().unwrap() = Some(content);
        unsafe { PostMessageW(self.window as HWND, PUT, 0, 0) };
    }

    /// For the paste button: whatever is there, the user asked for it.
    pub fn read(&self) -> Option<Copied> {
        unsafe { open(null_mut()).and_then(|_open| read(true)) }
    }
}

unsafe extern "system" fn on_message(window: HWND, message: u32, wparam: WPARAM, lparam: LPARAM) -> LRESULT {
    unsafe {
        match message {
            WM_CLIPBOARDUPDATE => {
                SetTimer(window, 1, QUIET.as_millis() as u32, None); // starts over if it is already running
            }
            WM_TIMER => {
                KillTimer(window, 1);
                on_change(window);
            }
            WM_POWERBROADCAST if wparam == PBT_APMRESUMEAUTOMATIC as usize => {
                WATCHER.with_borrow(|w| w.iter().for_each(|w| (w.on)(Signal::Woke)));
            }
            PUT => {
                let content = WATCHER.with_borrow(|w| w.as_ref().and_then(|w| w.next.lock().unwrap().take()));
                if let Some(content) = content {
                    put(window, content);
                }
            }
            WM_RENDERFORMAT => render(wparam as u32),
            WM_DESTROYCLIPBOARD => drop(PROMISED.take()),
            _ => return DefWindowProcW(window, message, wparam, lparam),
        }
    }
    0
}

unsafe fn on_change(window: HWND) {
    let Some(images) = WATCHER.with_borrow(|w| w.as_ref().and_then(|w| w.wanted.now())) else { return };
    unsafe {
        let copied = {
            let Some(_open) = open(window) else { return };
            // Our own content, or something private: not for the phone.
            if has(format("MyFileShare")) || PRIVATE.iter().any(|name| has(format(name))) || forbidden("CanUploadToCloudClipboard") {
                return;
            }
            read(images)
        };
        let Some(copied) = copied else { return };
        WATCHER.with_borrow_mut(|w| {
            let Some(w) = w else { return };
            if let Copied::Text(text) = &copied {
                // Office programs announce the same copy several times.
                if w.last.as_ref().is_some_and(|(last, at)| last == text && at.elapsed() < Duration::from_secs(1)) {
                    return;
                }
                w.last = Some((text.clone(), Instant::now()));
            }
            (w.on)(Signal::Copied(copied));
        });
    }
}

struct Open;
impl Drop for Open {
    fn drop(&mut self) {
        unsafe { CloseClipboard() };
    }
}

/// Only one program can have the clipboard open, so be patient for a moment.
unsafe fn open(window: HWND) -> Option<Open> {
    [0, 5, 10, 20, 50, 100, 200].into_iter().find_map(|wait| {
        thread::sleep(Duration::from_millis(wait));
        (unsafe { OpenClipboard(window) } != 0).then_some(Open)
    })
}

/// Call with the clipboard open.
unsafe fn read(images: bool) -> Option<Copied> {
    unsafe {
        if let Some(bytes) = get(TEXT) {
            let units: Vec<u16> = bytes.chunks_exact(2).map(|b| u16::from_le_bytes([b[0], b[1]])).take_while(|c| *c != 0).collect();
            let text = String::from_utf16_lossy(&units).replace("\r\n", "\n");
            if !text.trim().is_empty() {
                return Some(Copied::Text(text));
            }
        }
        if let Some(bytes) = get(FILES).filter(|b| b.len() > size_of::<DROPFILES>()) {
            let units: Vec<u16> = bytes[size_of::<DROPFILES>()..].chunks_exact(2).map(|b| u16::from_le_bytes([b[0], b[1]])).collect();
            let paths = units.split(|c| *c == 0).take_while(|p| !p.is_empty()).map(|p| PathBuf::from(OsString::from_wide(p)));
            return Some(Copied::Files(paths.collect()));
        }
        if !images {
            return None;
        }
        if let Some(png) = get(format("PNG")) {
            return Some(Copied::Image(png));
        }
        let picture = image::codecs::bmp::BmpDecoder::new_without_file_header(Cursor::new(get(PICTURE)?)).ok()?;
        let mut png = Vec::new();
        decode(picture).ok()?.write_to(&mut Cursor::new(&mut png), image::ImageFormat::Png).ok()?;
        Some(Copied::Image(png))
    }
}

unsafe fn put(window: HWND, content: Content) {
    unsafe {
        let Some(_open) = open(window) else { return };
        EmptyClipboard(); // makes us the owner, and tells the old owner (maybe us) to forget its promises
        match content {
            Content::Text(text) => {
                let lines = text.replace("\r\n", "\n").replace('\n', "\r\n");
                set(TEXT, wide(&lines).iter().flat_map(|c| c.to_le_bytes()).collect());
            }
            Content::Files(paths) => {
                let header = DROPFILES { pFiles: size_of::<DROPFILES>() as u32, fWide: 1, ..zeroed() };
                let mut bytes = slice::from_raw_parts(&raw const header as *const u8, size_of::<DROPFILES>()).to_vec();
                for path in &paths {
                    bytes.extend(path.as_os_str().encode_wide().chain([0]).flat_map(u16::to_le_bytes));
                }
                bytes.extend([0, 0]);
                set(FILES, bytes);
                if let [path] = paths.as_slice()
                    && is_picture(path)
                {
                    PROMISED.set(Some(path.clone()));
                    SetClipboardData(PICTURE, null_mut()); // null means: ask me when you need it
                }
            }
        }
        set(format("MyFileShare"), vec![1]);
    }
}

/// Somebody is pasting the photo as a picture. The clipboard is already open for us here.
unsafe fn render(wanted: u32) {
    let Some(path) = PROMISED.with_borrow(|p| p.clone()).filter(|_| wanted == PICTURE) else { return };
    let Ok(picture) = load_picture(&path) else { return };
    unsafe { set(PICTURE, to_dib(picture)) };
}

/// Windows' own picture format: a header, then blue-green-red rows from the bottom up.
fn to_dib(picture: DynamicImage) -> Vec<u8> {
    let picture = on_white(picture);
    let (width, height) = picture.dimensions();
    let row = (width as usize * 3).next_multiple_of(4);
    let mut out = Vec::with_capacity(40 + row * height as usize);
    out.extend(40u32.to_le_bytes());
    out.extend(width.to_le_bytes());
    out.extend(height.to_le_bytes());
    out.extend(1u16.to_le_bytes()); // planes
    out.extend(24u16.to_le_bytes()); // bits per pixel
    out.extend([0; 24]); // not compressed, defaults for the rest
    for pixels in picture.rows().rev() {
        let start = out.len();
        for image::Rgb([r, g, b]) in pixels {
            out.extend([b, g, r]);
        }
        out.resize(start + row, 0);
    }
    out
}

/// This format has no transparency.
fn on_white(picture: DynamicImage) -> image::RgbImage {
    if !picture.color().has_alpha() {
        return picture.into_rgb8(); // photos: no second copy in memory
    }
    let picture = picture.into_rgba8();
    image::RgbImage::from_fn(picture.width(), picture.height(), |x, y| {
        let image::Rgba([r, g, b, a]) = *picture.get_pixel(x, y);
        image::Rgb([r, g, b].map(|c| ((c as u32 * a as u32 + 255 * (255 - a as u32)) / 255) as u8))
    })
}

fn wide(text: &str) -> Vec<u16> {
    text.encode_utf16().chain([0]).collect()
}

fn format(name: &str) -> u32 {
    unsafe { RegisterClipboardFormatW(wide(name).as_ptr()) }
}

fn has(format: u32) -> bool {
    unsafe { IsClipboardFormatAvailable(format) != 0 }
}

/// Some programs say "don't put this in the cloud" with a number: 0 means no.
unsafe fn forbidden(name: &str) -> bool {
    let id = format(name);
    has(id) && unsafe { get(id) }.is_some_and(|bytes| bytes.iter().take(4).all(|b| *b == 0))
}

unsafe fn get(format: u32) -> Option<Vec<u8>> {
    if !has(format) {
        return None;
    }
    unsafe {
        let handle = GetClipboardData(format);
        let pointer = GlobalLock(handle);
        if pointer.is_null() {
            return None;
        }
        let bytes = slice::from_raw_parts(pointer as *const u8, GlobalSize(handle)).to_vec();
        GlobalUnlock(handle);
        Some(bytes)
    }
}

unsafe fn set(format: u32, bytes: Vec<u8>) {
    unsafe {
        let handle = GlobalAlloc(GMEM_MOVEABLE, bytes.len());
        let pointer = GlobalLock(handle);
        if pointer.is_null() {
            return;
        }
        pointer.cast::<u8>().copy_from_nonoverlapping(bytes.as_ptr(), bytes.len());
        GlobalUnlock(handle);
        if SetClipboardData(format, handle).is_null() {
            GlobalFree(handle); // on success the system owns it
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dib_rows_are_upside_down_blue_first_and_padded() {
        let mut picture = image::RgbaImage::new(1, 2);
        picture.put_pixel(0, 0, image::Rgba([1, 2, 3, 255]));
        picture.put_pixel(0, 1, image::Rgba([9, 9, 9, 0])); // fully transparent becomes white
        let dib = to_dib(picture.into());
        assert_eq!(dib.len(), 40 + 2 * 4);
        assert_eq!(dib[40..], [255, 255, 255, 0, 3, 2, 1, 0]);
    }
}
