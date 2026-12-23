//! File names that came from somewhere else, and files of our own that must not get lost.

use std::fs::{self, File, OpenOptions};
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::time::Duration;

const MAX_NAME: usize = 200; // bytes; file systems stop at 255 and we add " (2)" and ".part"
const MAX_EXTENSION: usize = 20;

/// Turns a name from the other device into one that is safe to create here. The rule is `names` in docs/protocol-vectors.json.
pub fn safe_name(name: &str) -> String {
    let last = name.rsplit(['/', '\\']).next().unwrap_or("");
    let mut clean: String = last
        .chars()
        .filter(|c| !matches!(c, '\u{200b}'..='\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2060}'..='\u{2069}' | '\u{feff}'))
        .map(|c| if c.is_control() || "<>:\"|?*".contains(c) { '_' } else { c })
        .collect();
    clean = clean.trim_start().trim_end_matches([' ', '.']).to_owned();
    if let Some(rest) = clean.strip_prefix('.') {
        clean = format!("_{rest}");
    }
    let stem = clean.split('.').next().unwrap_or("").to_ascii_uppercase();
    let numbered = |prefix: &str| stem.strip_prefix(prefix).is_some_and(|n| n.len() == 1 && n.as_bytes()[0].is_ascii_digit());
    if ["CON", "PRN", "AUX", "NUL"].contains(&stem.as_str()) || numbered("COM") || numbered("LPT") {
        clean.insert(0, '_');
    }
    if clean.is_empty() {
        return "file".into();
    }
    let (stem, extension) = split_extension(&clean);
    let mut keep = stem.len().min(MAX_NAME - extension.len());
    while !stem.is_char_boundary(keep) {
        keep -= 1;
    }
    format!("{}{extension}", &stem[..keep])
}

/// `("photo", ".jpg")`. A very long "extension" is just part of the name.
fn split_extension(name: &str) -> (&str, &str) {
    match name.rfind('.') {
        Some(dot) if dot > 0 && name.len() - dot <= MAX_EXTENSION => name.split_at(dot),
        _ => (name, ""),
    }
}

/// `photo.jpg`, or `photo (2).jpg` if that exists, and so on.
pub fn unique_path(dir: &Path, name: &str) -> PathBuf {
    let (stem, extension) = split_extension(name);
    std::iter::once(dir.join(name))
        .chain((2..).map(|n| dir.join(format!("{stem} ({n}){extension}"))))
        .find(|path| !path.exists())
        .expect("the numbers don't run out")
}

/// Reads a file of ours. Another program, such as a virus scanner, may have it open for a moment.
pub fn read_saved(file: &Path) -> io::Result<Vec<u8>> {
    for _ in 0..20 {
        match fs::read(file) {
            Err(error) if error.kind() != io::ErrorKind::NotFound => std::thread::sleep(Duration::from_millis(200)),
            result => return result,
        }
    }
    fs::read(file)
}

/// Replaces a file of ours: all or nothing, even if the power goes out.
pub fn save(file: &Path, content: &[u8]) -> io::Result<()> {
    file.parent().map_or(Ok(()), fs::create_dir_all)?;
    let temporary = file.with_extension("new");
    let mut options = OpenOptions::new();
    options.write(true).create(true).truncate(true);
    #[cfg(unix)]
    std::os::unix::fs::OpenOptionsExt::mode(&mut options, 0o600); // it may hold the pairing key
    let mut new = options.open(&temporary)?;
    new.write_all(content)?;
    new.sync_all()?;
    drop(new);
    fs::rename(&temporary, file)
}

/// Fails now, not after an hour, if a file of this size won't fit. The file stays empty.
pub fn reserve(file: &File, size: u64) -> io::Result<()> {
    #[cfg(windows)]
    file.set_len(size)?; // NTFS really sets the space aside
    #[cfg(target_os = "linux")]
    if size > 0 && unsafe { libc::fallocate(std::os::fd::AsRawFd::as_raw_fd(file), 0, 0, size as libc::off_t) } != 0 {
        let error = io::Error::last_os_error();
        if error.kind() == io::ErrorKind::StorageFull {
            return Err(error);
        } // otherwise the file system just can't do this
    }
    file.set_len(0)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_match_the_vectors() {
        let v: serde_json::Value = serde_json::from_str(include_str!("../../../../../docs/protocol-vectors.json")).unwrap();
        for pair in v["names"].as_array().unwrap() {
            let (from, to) = (pair[0].as_str().unwrap(), pair[1].as_str().unwrap());
            assert_eq!(safe_name(from), to, "for {from:?}");
        }
    }

    #[test]
    fn existing_files_are_kept() {
        let dir = std::env::temp_dir().join(format!("mfs-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir(&dir).unwrap();
        std::fs::write(dir.join("a.txt"), "1").unwrap();
        assert_eq!(unique_path(&dir, "a.txt"), dir.join("a (2).txt"));
        std::fs::write(dir.join("a (2).txt"), "2").unwrap();
        assert_eq!(unique_path(&dir, "a.txt"), dir.join("a (3).txt"));
        assert_eq!(unique_path(&dir, "b.txt"), dir.join("b.txt"));
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn a_file_that_cannot_fit_is_refused_at_once() {
        let path = std::env::temp_dir().join(format!("mfs-{}", uuid::Uuid::new_v4()));
        let file = File::create(&path).unwrap();
        reserve(&file, 1000).unwrap();
        assert_eq!(file.metadata().unwrap().len(), 0);
        assert_eq!(reserve(&file, 1 << 43).map_err(|e| e.kind()), Err(io::ErrorKind::StorageFull));
        std::fs::remove_file(path).unwrap();
    }
}
