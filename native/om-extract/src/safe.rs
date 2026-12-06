//! Path safety: anti Zip Slip names, symlink containment, a cache of the directories already
//! made (no repeated stat/mkdir), and files opened without following symlinks.

use std::collections::HashSet;
use std::ffi::OsStr;
use std::fs::{self, File, OpenOptions};
use std::io;
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::OpenOptionsExt;
use std::path::{Component, Path, PathBuf};

/// The relative path an archive entry may be written to, or None when the name is unsafe:
/// absolute ("/etc/x", "C:\x"), with a ".." component, or with a NUL byte. Backslashes count
/// as separators (archives made on Windows), so "..\..\evil" is refused too. "" and "." parts
/// are dropped; an empty result means the destination itself.
pub fn sanitize(name: &[u8]) -> Option<PathBuf> {
    if name.contains(&0) {
        return None;
    }
    if name.first() == Some(&b'/') || name.first() == Some(&b'\\') {
        return None;
    }
    if name.len() >= 2 && name[1] == b':' && name[0].is_ascii_alphabetic() {
        return None;
    }
    let mut out = PathBuf::new();
    for part in name.split(|&b| b == b'/' || b == b'\\') {
        match part {
            b"" | b"." => continue,
            b".." => return None,
            _ => out.push(OsStr::from_bytes(part)),
        }
    }
    Some(out)
}

/// Whether a symlink at `link` (relative to the destination) pointing at `target` stays inside
/// the destination when read lexically: no absolute target, and ".." never climbs above it.
/// Links through other links are checked again on the real files after extraction
/// ([`escapes_after_creation`]).
pub fn link_target_is_contained(link: &Path, target: &[u8]) -> bool {
    if target.is_empty() || target.contains(&0) || target[0] == b'/' {
        return false;
    }
    let mut depth: Vec<&OsStr> = link
        .parent()
        .map(|p| p.components().filter_map(|c| match c {
            Component::Normal(s) => Some(s),
            _ => None,
        }).collect())
        .unwrap_or_default();
    for part in target.split(|&b| b == b'/') {
        match part {
            b"" | b"." => {}
            b".." => {
                if depth.pop().is_none() {
                    return false;
                }
            }
            p => depth.push(OsStr::from_bytes(p)),
        }
    }
    true
}

/// After all links exist: a link whose real target resolves outside `root` (a chain such as
/// a -> b/.. where b is itself a link) escapes. Dangling links are judged lexically only.
pub fn escapes_after_creation(root_canonical: &Path, link: &Path) -> bool {
    match fs::canonicalize(link) {
        Ok(real) => !real.starts_with(root_canonical),
        Err(_) => false,
    }
}

/// Directories already made or found, relative to the destination root, so each one costs a
/// single mkdir (and a stat only when it already existed).
pub struct DirCache {
    root: PathBuf,
    made: HashSet<PathBuf>,
    pub created: u64,
}

impl DirCache {
    pub fn new(root: &Path) -> Self {
        let mut made = HashSet::new();
        made.insert(PathBuf::new());
        DirCache { root: root.to_path_buf(), made, created: 0 }
    }

    pub fn root(&self) -> &Path {
        &self.root
    }

    /// Makes `rel` and its parents. Ok(false) when a part of the path is a symlink or a file
    /// (writing through it could leave the destination): the entry must be skipped.
    pub fn ensure(&mut self, rel: &Path) -> io::Result<bool> {
        if self.made.contains(rel) {
            return Ok(true);
        }
        if let Some(parent) = rel.parent() {
            if !self.ensure(parent)? {
                return Ok(false);
            }
        }
        let full = self.root.join(rel);
        match fs::create_dir(&full) {
            Ok(()) => {
                self.created += 1;
            }
            Err(e) if e.kind() == io::ErrorKind::AlreadyExists => {
                let meta = fs::symlink_metadata(&full)?;
                if !meta.file_type().is_dir() {
                    return Ok(false);
                }
            }
            Err(e) => return Err(e),
        }
        self.made.insert(rel.to_path_buf());
        Ok(true)
    }

    pub fn ensure_parent(&mut self, rel: &Path) -> io::Result<bool> {
        match rel.parent() {
            Some(p) => self.ensure(p),
            None => Ok(true),
        }
    }

    pub fn contains(&self, rel: &Path) -> bool {
        self.made.contains(rel)
    }
}

/// Creates (or truncates) a regular file without following a symlink in its last component
/// (a link planted by the archive or already there fails with ELOOP instead of being written
/// through).
pub fn create_file(path: &Path) -> io::Result<File> {
    OpenOptions::new()
        .write(true)
        .create(true)
        .truncate(true)
        .custom_flags(libc::O_NOFOLLOW | libc::O_CLOEXEC)
        .mode(0o666)
        .open(path)
}

/// Free bytes for an unprivileged writer on the filesystem holding `path` (or its nearest
/// existing parent).
pub fn free_space(path: &Path) -> io::Result<u64> {
    let mut p = path.to_path_buf();
    while !p.exists() {
        if !p.pop() {
            break;
        }
    }
    let c = std::ffi::CString::new(p.as_os_str().as_bytes())
        .map_err(|_| io::Error::new(io::ErrorKind::InvalidInput, "nul in path"))?;
    let mut st: libc::statvfs = unsafe { std::mem::zeroed() };
    if unsafe { libc::statvfs(c.as_ptr(), &mut st) } != 0 {
        return Err(io::Error::last_os_error());
    }
    Ok(st.f_bavail as u64 * st.f_frsize as u64)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names() {
        assert_eq!(sanitize(b"a/b.txt"), Some(PathBuf::from("a/b.txt")));
        assert_eq!(sanitize(b"./a//b/"), Some(PathBuf::from("a/b")));
        assert_eq!(sanitize(b"dir\\file"), Some(PathBuf::from("dir/file")));
        assert_eq!(sanitize(b""), Some(PathBuf::new()));
        assert_eq!(sanitize(b"../../evil"), None);
        assert_eq!(sanitize(b"a/../../evil"), None);
        assert_eq!(sanitize(b"..\\..\\evil"), None);
        assert_eq!(sanitize(b"/etc/passwd"), None);
        assert_eq!(sanitize(b"C:\\Windows"), None);
        assert_eq!(sanitize(b"a\0b"), None);
        assert_eq!(sanitize(b"a..b/c.."), Some(PathBuf::from("a..b/c..")));
    }

    #[test]
    fn links() {
        assert!(link_target_is_contained(Path::new("a/b/l"), b"../c"));
        assert!(link_target_is_contained(Path::new("a/l"), b"../x"));
        assert!(!link_target_is_contained(Path::new("a/l"), b"../../x"));
        assert!(!link_target_is_contained(Path::new("l"), b".."));
        assert!(!link_target_is_contained(Path::new("l"), b"/etc"));
        assert!(!link_target_is_contained(Path::new("l"), b""));
        assert!(link_target_is_contained(Path::new("l"), b"sub/./file"));
    }
}
