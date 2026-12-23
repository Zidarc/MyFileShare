//! The system clipboard: tells us when the user copies something, and holds what the phone sent.

use image::{DynamicImage, ImageDecoder, ImageFormat, ImageReader};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering::Relaxed};
use std::time::Duration;

#[cfg(windows)]
mod windows;
#[cfg(target_os = "linux")]
mod linux;
#[cfg(target_os = "linux")]
mod x11;

#[cfg(target_os = "linux")]
pub use linux::Clipboard;
#[cfg(windows)]
pub use windows::Clipboard;

/// What the user copied.
pub enum Copied {
    Text(String),
    /// PNG bytes.
    Image(Vec<u8>),
    Files(Vec<PathBuf>),
}

/// What we put there for the user.
pub enum Content {
    Text(String),
    Files(Vec<PathBuf>),
}

pub enum Signal {
    Copied(Copied),
    /// The computer woke up from sleep.
    #[cfg_attr(target_os = "linux", expect(dead_code))]
    Woke,
}

/// What is worth reading when the user copies something. If it is nothing, we leave the clipboard alone.
#[derive(Default)]
pub struct Wanted {
    /// The user's setting.
    pub share: AtomicBool,
    pub paired: AtomicBool,
    /// Images are only sent over Wi-Fi.
    pub images: AtomicBool,
}

impl Wanted {
    /// `None`: nothing. Otherwise whether images are wanted too.
    fn now(&self) -> Option<bool> {
        (self.share.load(Relaxed) && self.paired.load(Relaxed)).then(|| self.images.load(Relaxed))
    }
}

/// Programs often copy in two steps. Reading in between makes their second step fail, so wait until it has been quiet for a bit.
const QUIET: Duration = Duration::from_millis(100);

/// Formats that password managers and similar programs add to say "this is not for others".
const PRIVATE: [&str; 3] = ["ExcludeClipboardContentFromMonitorProcessing", "Clipboard Viewer Ignore", "x-kde-passwordManagerHint"];

/// The picture as a person would see it: phones store photos sideways and note which way is up.
fn load_picture(path: &Path) -> image::ImageResult<DynamicImage> {
    let mut decoder = ImageReader::open(path)?.with_guessed_format()?.into_decoder()?;
    let orientation = decoder.orientation()?;
    let mut picture = DynamicImage::from_decoder(decoder)?;
    picture.apply_orientation(orientation);
    Ok(picture)
}

fn is_picture(path: &Path) -> bool {
    matches!(ImageFormat::from_path(path), Ok(ImageFormat::Png | ImageFormat::Jpeg | ImageFormat::WebP | ImageFormat::Bmp))
}
