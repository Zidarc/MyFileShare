//! The system clipboard: tells us when the user copies something, and holds what the phone sent.

use image::error::{LimitError, LimitErrorKind};
use image::{DynamicImage, ImageDecoder, ImageError, ImageFormat, ImageReader, ImageResult};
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
fn load_picture(path: &Path) -> ImageResult<DynamicImage> {
    let mut decoder = ImageReader::open(path)?.with_guessed_format()?.into_decoder()?;
    let orientation = decoder.orientation()?;
    let mut picture = decode(decoder)?;
    picture.apply_orientation(orientation);
    Ok(picture)
}

/// A tiny file can claim to be a gigantic picture and use up all memory.
fn decode(decoder: impl ImageDecoder) -> ImageResult<DynamicImage> {
    let (width, height) = decoder.dimensions();
    if width as u64 * height as u64 > 100_000_000 {
        return Err(ImageError::Limits(LimitError::from_kind(LimitErrorKind::DimensionError)));
    }
    DynamicImage::from_decoder(decoder)
}

fn is_picture(path: &Path) -> bool {
    matches!(ImageFormat::from_path(path), Ok(ImageFormat::Png | ImageFormat::Jpeg | ImageFormat::WebP | ImageFormat::Bmp))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_picture_that_would_fill_the_memory_is_refused() {
        // A bitmap header that claims 60,000 x 60,000 pixels, and nothing else.
        let mut dib = [40u32, 60_000, 60_000].iter().flat_map(|n| n.to_le_bytes()).collect::<Vec<u8>>();
        dib.extend([1, 0, 24, 0]);
        dib.extend([0; 24]);
        let decoder = image::codecs::bmp::BmpDecoder::new_without_file_header(std::io::Cursor::new(dib)).unwrap();
        assert!(matches!(decode(decoder), Err(ImageError::Limits(_))));
    }
}
