//! The Linux clipboard. Two ways in, because Wayland hides it from background programs:
//! - desktops with the "data control" protocol (KDE, Sway, COSMIC and others) are asked directly;
//! - everything else goes through X11, which GNOME mirrors its clipboard to, even on Wayland.

use super::x11::Board;
use super::{Content, Copied, PRIVATE, QUIET, Signal, Wanted, is_picture, load_picture};
use std::io::{Cursor, Read};
use std::path::PathBuf;
use std::sync::{Arc, Mutex};
use std::thread;
use tauri::Url;
use wl_clipboard_rs::{copy, paste, watch};

/// Marks what we put there, so we don't send it straight back.
const OURS: &str = "application/x-myfileshare";
const TEXTS: [&str; 4] = ["text/plain;charset=utf-8", "UTF8_STRING", "text/plain", "STRING"];
const FILES: &str = "text/uri-list";
const FILES_GNOME: &str = "x-special/gnome-copied-files";
const PICTURE: &str = "image/png";

#[derive(Clone)]
pub struct Clipboard(Way);

#[derive(Clone)]
enum Way {
    DataControl,
    X11(Arc<Board>, Arc<Mutex<Option<Content>>>),
    None,
}

impl Clipboard {
    pub fn start(wanted: Arc<Wanted>, on: impl Fn(Signal) + Send + 'static) -> Clipboard {
        let way = if let Ok(watcher) = watch::Watcher::new(watch::ClipboardType::Regular, paste::Seat::Unspecified) {
            thread::spawn(move || watch_data_control(watcher, &wanted, on));
            Way::DataControl
        } else {
            match Board::connect() {
                Ok(board) => {
                    let (board, next) = (Arc::new(board), Arc::new(Mutex::new(None)));
                    let (theirs, content) = (board.clone(), next.clone());
                    thread::spawn(move || {
                        let on_change = |board: &Board| {
                            let Some(images) = wanted.now() else { return };
                            thread::sleep(QUIET);
                            let copied = read(&board.formats(), images, false, |format| board.fetch(format));
                            copied.into_iter().for_each(|copied| on(Signal::Copied(copied)));
                        };
                        let next = || content.lock().unwrap().take().map(offers).unwrap_or_default();
                        if let Err(error) = theirs.run(on_change, next) {
                            crate::log(&format!("the clipboard connection ended: {error}"));
                        }
                    });
                    Way::X11(board, next)
                }
                Err(error) => {
                    crate::log(&format!("no clipboard on this desktop: {error}"));
                    Way::None
                }
            }
        };
        Clipboard(way)
    }

    /// Replaces what is on the clipboard.
    pub fn put(&self, content: Content) {
        match &self.0 {
            Way::DataControl => {
                thread::spawn(move || {
                    // shortcut: this route can't make the picture on demand, so a photo is converted right away (about a second).
                    let bytes = |offer: Offer| Some(copy::MimeSource { source: copy::Source::Bytes(offer.what.bytes()?.into()), mime_type: copy::MimeType::Specific(offer.format.into()) });
                    let sources = offers(content).into_iter().filter_map(bytes).collect();
                    if let Err(error) = copy::Options::new().copy_multi(sources) {
                        crate::log(&format!("could not set the clipboard: {error}"));
                    }
                });
            }
            Way::X11(board, next) => {
                *next.lock().unwrap() = Some(content);
                board.wake();
            }
            Way::None => {}
        }
    }

    /// For the paste button: whatever is there, the user asked for it.
    pub fn read(&self) -> Option<Copied> {
        match &self.0 {
            Way::DataControl => {
                let formats: Vec<_> = paste::get_mime_types(paste::ClipboardType::Regular, paste::Seat::Unspecified).ok()?.into_iter().collect();
                read(&formats, true, true, |format| {
                    let (mut pipe, _) = paste::get_contents(paste::ClipboardType::Regular, paste::Seat::Unspecified, paste::MimeType::Specific(format)).ok()?;
                    let mut bytes = Vec::new();
                    pipe.read_to_end(&mut bytes).ok()?;
                    Some(bytes)
                })
            }
            Way::X11(..) => {
                let board = Board::connect().ok()?; // the other connection belongs to its thread
                read(&board.formats(), true, true, |format| board.fetch(format))
            }
            Way::None => None,
        }
    }
}

fn watch_data_control(mut watcher: watch::Watcher, wanted: &Wanted, on: impl Fn(Signal)) {
    let mut first = true; // it starts by telling what is there already, which nobody just copied
    loop {
        match watcher.next_event() {
            Ok(Some(watch::ClipboardEvent::Changed { mime_types, mut offer, .. })) => {
                let Some(images) = wanted.now().filter(|_| !first) else {
                    first = false;
                    continue;
                };
                let copied = read(&mime_types, images, false, |format| {
                    let mut bytes = Vec::new();
                    offer.receive(format).ok()?.read_to_end(&mut bytes).ok()?;
                    Some(bytes)
                });
                copied.into_iter().for_each(|copied| on(Signal::Copied(copied)));
            }
            Ok(Some(watch::ClipboardEvent::Cleared { .. })) => first = false,
            Ok(None) => return,
            Err(error) => return crate::log(&format!("the clipboard connection ended: {error}")),
        }
    }
}

/// Picks the best format. `asked`: the user pressed paste, so private and our own content are fine too.
fn read(formats: &[String], images: bool, asked: bool, mut fetch: impl FnMut(&str) -> Option<Vec<u8>>) -> Option<Copied> {
    let has = |format: &str| formats.iter().any(|f| f == format);
    if !asked && (has(OURS) || PRIVATE.iter().any(|p| has(p))) {
        return None;
    }
    if has(FILES) {
        let list = String::from_utf8_lossy(&fetch(FILES)?).into_owned();
        let files: Vec<PathBuf> = list.lines().filter_map(|line| Url::parse(line.trim()).ok()?.to_file_path().ok()).collect();
        if !files.is_empty() {
            return Some(Copied::Files(files)); // before text: file managers also offer the paths as text
        }
    }
    if let Some(format) = TEXTS.into_iter().find(|t| has(t)) {
        let text = String::from_utf8_lossy(&fetch(format)?).replace("\r\n", "\n");
        if !text.trim().is_empty() {
            return Some(Copied::Text(text));
        }
    }
    (images && has(PICTURE)).then(|| fetch(PICTURE)).flatten().map(Copied::Image)
}

/// One format we can provide.
pub struct Offer {
    pub format: &'static str,
    pub what: What,
}

pub enum What {
    Bytes(Vec<u8>),
    /// Made when somebody pastes it.
    Picture(PathBuf),
}

impl What {
    pub fn bytes(&self) -> Option<Vec<u8>> {
        match self {
            What::Bytes(bytes) => Some(bytes.clone()),
            What::Picture(path) if path.extension().is_some_and(|e| e.eq_ignore_ascii_case("png")) => std::fs::read(path).ok(),
            What::Picture(path) => {
                let mut png = Vec::new();
                load_picture(path).ok()?.write_to(&mut Cursor::new(&mut png), image::ImageFormat::Png).ok()?;
                Some(png)
            }
        }
    }
}

fn offers(content: Content) -> Vec<Offer> {
    let bytes = |format, text: String| Offer { format, what: What::Bytes(text.into_bytes()) };
    let mut offers = vec![bytes(OURS, "1".into())];
    match content {
        Content::Text(text) => offers.extend(TEXTS.map(|format| bytes(format, text.clone()))),
        Content::Files(paths) => {
            let links: Vec<String> = paths.iter().filter_map(|p| Url::from_file_path(p).ok()).map(String::from).collect();
            offers.push(bytes(FILES, links.join("\r\n") + "\r\n"));
            offers.push(bytes(FILES_GNOME, format!("copy\n{}", links.join("\n"))));
            if let [path] = paths.as_slice()
                && is_picture(path)
            {
                offers.push(Offer { format: PICTURE, what: What::Picture(path.clone()) });
            }
        }
    }
    offers
}

#[cfg(test)]
mod tests {
    use super::*;

    fn copied(formats: &[(&str, &str)], asked: bool) -> Option<Copied> {
        let names: Vec<_> = formats.iter().map(|f| f.0.to_owned()).collect();
        read(&names, false, asked, |wanted| formats.iter().find(|f| f.0 == wanted).map(|f| f.1.into()))
    }

    #[test]
    fn passwords_and_our_own_content_are_not_sent() {
        let text = ("text/plain;charset=utf-8", "hunter2");
        assert!(matches!(copied(&[text], false), Some(Copied::Text(t)) if t == "hunter2"));
        assert!(copied(&[text, ("x-kde-passwordManagerHint", "secret")], false).is_none());
        assert!(copied(&[text, (OURS, "1")], false).is_none());
        assert!(copied(&[text, (OURS, "1")], true).is_some(), "but pasting it into the window is fine");
    }

    #[test]
    fn files_win_over_their_paths_as_text() {
        let formats = [("text/plain", "/tmp/a b.txt"), (FILES, "file:///tmp/a%20b.txt\r\n")];
        assert!(matches!(copied(&formats, false), Some(Copied::Files(f)) if f == [PathBuf::from("/tmp/a b.txt")]));
        let web = [("text/plain", "https://a.b"), (FILES, "https://a.b\r\n")];
        assert!(matches!(copied(&web, false), Some(Copied::Text(_))));
    }
}
