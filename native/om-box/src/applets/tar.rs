use crate::applets::zstd::{compress_stream, ZstdReader};
use crate::util;
use std::ffi::OsString;
use std::fs::File;
use std::io::{self, BufReader, BufWriter, Read, Write};
use std::os::unix::fs::PermissionsExt;
use std::path::{Component, Path, PathBuf};

#[derive(Clone, Copy, PartialEq, Debug)]
enum Codec {
    None,
    Gzip,
    Zstd,
}

#[derive(Clone, Copy, PartialEq)]
enum Mode {
    Create,
    Extract,
    List,
}

/// With --symlink-hard-links, a hard link is unpacked as a symbolic one: Android refuses hard links to
/// apps, and a copy of each of the 110 names of Ubuntu's coreutils would take more than 1 GB.
/// tar -c|-x|-t [-v] [-f ARCHIVE] [-z|--gzip] [--zstd] [-C DIR] [FILE...]; also the old "czf out.tgz dir".
pub fn main(args: &[OsString]) -> i32 {
    let mut args: Vec<OsString> = args[1..].to_vec();
    // Old style: the first word is a bundle of letters without a dash ("xzvf file").
    if let Some(first) = args.first().map(|a| a.to_string_lossy().into_owned()) {
        if !first.starts_with('-') && !first.is_empty() && first.chars().all(|c| "cxtvzfCpjJ".contains(c)) && first.chars().any(|c| "cxt".contains(c)) {
            args[0] = OsString::from(format!("-{first}"));
        }
    }
    let p = match util::parse(&args, &["f", "file", "C", "directory", "exclude"]) {
        Ok(p) => p,
        Err(e) => {
            eprintln!("tar: {e}");
            return 2;
        }
    };
    let mode = if p.has_any(&["c", "create"]) {
        Mode::Create
    } else if p.has_any(&["x", "extract", "get"]) {
        Mode::Extract
    } else if p.has_any(&["t", "list"]) {
        Mode::List
    } else {
        eprintln!("tar: give one of -c, -x or -t");
        return 2;
    };
    if p.has_any(&["j", "J"]) {
        eprintln!("tar: bzip2/xz are not built in; use -z or --zstd");
        return 2;
    }
    let archive = p.value("f").or(p.value("file")).unwrap_or("-").to_string();
    let codec = if p.has_any(&["z", "gzip"]) {
        Codec::Gzip
    } else if p.has("zstd") {
        Codec::Zstd
    } else {
        codec_for_name(&archive)
    };
    let dir = p.value("C").or(p.value("directory")).map(PathBuf::from);
    let verbose = p.has_any(&["v", "verbose"]);
    let excludes = p.values("exclude");
    let result = match mode {
        Mode::Create => create(&archive, codec, dir.as_deref(), &p.operands, verbose, &excludes),
        Mode::Extract | Mode::List => read_archive(&archive, codec, dir.as_deref(), mode == Mode::List, verbose, p.has("symlink-hard-links"), &p.operands),
    };
    match result {
        Ok(status) => status,
        Err(e) if e.kind() == io::ErrorKind::BrokenPipe => 0,
        Err(e) => {
            eprintln!("tar: {}", util::io_err(&e));
            2
        }
    }
}

fn codec_for_name(name: &str) -> Codec {
    let lower = name.to_ascii_lowercase();
    if lower.ends_with(".tgz") || lower.ends_with(".gz") {
        Codec::Gzip
    } else if lower.ends_with(".zst") || lower.ends_with(".tzst") || lower.ends_with(".zstd") {
        Codec::Zstd
    } else {
        Codec::None
    }
}

/// The codec of data that was read: magic bytes win over the name (a .tar that is really gzip).
fn sniff(head: &[u8], fallback: Codec) -> Codec {
    if head.starts_with(&[0x1f, 0x8b]) {
        Codec::Gzip
    } else if head.starts_with(&[0x28, 0xb5, 0x2f, 0xfd]) {
        Codec::Zstd
    } else if head.len() >= 262 && &head[257..262] == b"ustar" {
        Codec::None
    } else {
        fallback
    }
}

fn create(archive: &str, codec: Codec, dir: Option<&Path>, files: &[OsString], verbose: bool, excludes: &[String]) -> io::Result<i32> {
    if files.is_empty() {
        return Err(io::Error::new(io::ErrorKind::InvalidInput, "refusing to create an empty archive"));
    }
    let sink: Box<dyn Write> = if archive == "-" {
        Box::new(io::stdout().lock())
    } else {
        Box::new(File::create(archive)?)
    };
    let sink = BufWriter::with_capacity(256 * 1024, sink);
    let archive_abs = if archive == "-" { None } else { std::fs::canonicalize(archive).ok() };
    match codec {
        Codec::None => {
            let (mut w, status) = write_entries(sink, dir, files, verbose, excludes, archive_abs.as_deref())?;
            w.flush()?;
            Ok(status)
        }
        Codec::Gzip => {
            let gz = flate2::write::GzEncoder::new(sink, flate2::Compression::fast());
            let (gz, status) = write_entries(gz, dir, files, verbose, excludes, archive_abs.as_deref())?;
            gz.finish()?.flush()?;
            Ok(status)
        }
        Codec::Zstd => {
            // The compressor pulls from a reader: tar is written by a thread into a pipe.
            let (reader, writer) = std::io::pipe()?;
            let files = files.to_vec();
            let dir = dir.map(Path::to_path_buf);
            let excludes = excludes.to_vec();
            let producer = std::thread::spawn(move || -> io::Result<i32> {
                let w = BufWriter::with_capacity(256 * 1024, writer);
                let (mut w, status) = write_entries(w, dir.as_deref(), &files, verbose, &excludes, archive_abs.as_deref())?;
                w.flush()?;
                Ok(status)
            });
            let compressed = compress_stream(reader, sink);
            let status = producer.join().map_err(|_| io::Error::other("tar writer crashed"))??;
            compressed.map(|_| status)
        }
    }
}

fn write_entries<W: Write>(sink: W, dir: Option<&Path>, files: &[OsString], verbose: bool, excludes: &[String], skip: Option<&Path>) -> io::Result<(W, i32)> {
    let mut builder = tar::Builder::new(sink);
    builder.follow_symlinks(false);
    builder.mode(tar::HeaderMode::Complete);
    let mut status = 0;
    let base = dir.map(Path::to_path_buf).unwrap_or_else(|| PathBuf::from("."));
    for f in files {
        let rel = PathBuf::from(f);
        let mut stack = vec![rel];
        while let Some(rel) = stack.pop() {
            let disk = if rel.is_absolute() { rel.clone() } else { base.join(&rel) };
            // Names in the archive never start with '/' (GNU tar strips it too).
            let name: PathBuf = rel.components().filter(|c| matches!(c, Component::Normal(_) | Component::CurDir)).collect();
            let file_name = rel.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default();
            if excludes.iter().any(|g| util::glob_match(g.as_bytes(), file_name.as_bytes(), false)) {
                continue;
            }
            if skip.is_some_and(|s| std::fs::canonicalize(&disk).ok().as_deref() == Some(s)) {
                continue;
            }
            let meta = match std::fs::symlink_metadata(&disk) {
                Ok(m) => m,
                Err(e) => {
                    eprintln!("tar: {}: {}", disk.display(), util::io_err(&e));
                    status = 2;
                    continue;
                }
            };
            if name.as_os_str().is_empty() || name == Path::new(".") {
                // "tar c ." : only the children go in.
            } else if verbose {
                eprintln!("{}{}", name.display(), if meta.is_dir() { "/" } else { "" });
            }
            if meta.is_dir() {
                if !(name.as_os_str().is_empty() || name == Path::new(".")) {
                    builder.append_dir(&name, &disk)?;
                }
                let mut children: Vec<_> = match std::fs::read_dir(&disk) {
                    Ok(r) => r.flatten().map(|e| e.file_name()).collect(),
                    Err(e) => {
                        eprintln!("tar: {}: {}", disk.display(), util::io_err(&e));
                        status = 2;
                        continue;
                    }
                };
                children.sort();
                for c in children.into_iter().rev() {
                    stack.push(rel.join(c));
                }
            } else if meta.file_type().is_symlink() {
                let target = std::fs::read_link(&disk)?;
                let mut header = tar::Header::new_gnu();
                header.set_metadata_in_mode(&meta, tar::HeaderMode::Complete);
                header.set_entry_type(tar::EntryType::Symlink);
                header.set_size(0);
                builder.append_link(&mut header, &name, &target)?;
            } else if meta.is_file() {
                match File::open(&disk) {
                    Ok(mut file) => builder.append_file(&name, &mut file)?,
                    Err(e) => {
                        eprintln!("tar: {}: {}", disk.display(), util::io_err(&e));
                        status = 2;
                    }
                }
            } else {
                eprintln!("tar: {}: special file skipped", disk.display());
            }
        }
    }
    Ok((builder.into_inner()?, status))
}

fn read_archive(archive: &str, codec: Codec, dir: Option<&Path>, list: bool, verbose: bool, symlink_hard_links: bool, only: &[OsString]) -> io::Result<i32> {
    let raw: Box<dyn Read> = if archive == "-" { Box::new(io::stdin().lock()) } else { Box::new(File::open(archive)?) };
    let mut buffered = BufReader::with_capacity(256 * 1024, raw);
    let head = io::BufRead::fill_buf(&mut buffered)?.to_vec();
    let codec = sniff(&head, codec);
    let input: Box<dyn Read> = match codec {
        Codec::None => Box::new(buffered),
        Codec::Gzip => Box::new(flate2::read::MultiGzDecoder::new(buffered)),
        Codec::Zstd => Box::new(ZstdReader::new(buffered)),
    };
    let mut ar = tar::Archive::new(input);
    let dest = dir.map(Path::to_path_buf).unwrap_or_else(|| PathBuf::from("."));
    let mut out = util::stdout();
    let mut status = 0;
    let mut dirs_to_fix: Vec<(PathBuf, u32, u64)> = Vec::new();
    for entry in ar.entries()? {
        let mut entry = entry?;
        let path = entry.path()?.into_owned();
        if !only.is_empty() && !only.iter().any(|o| path.starts_with(o) || path == Path::new(o)) {
            continue;
        }
        let header = entry.header();
        let kind = header.entry_type();
        if list {
            if verbose {
                let mode = header.mode().unwrap_or(0) | type_bits(kind);
                let size = header.size().unwrap_or(0);
                let mut line = format!(
                    "{} {}/{} {:>9} {} {}",
                    util::mode_string(mode),
                    header.username().ok().flatten().filter(|n| !n.is_empty()).map(str::to_string).unwrap_or_else(|| header.uid().unwrap_or(0).to_string()),
                    header.groupname().ok().flatten().filter(|n| !n.is_empty()).map(str::to_string).unwrap_or_else(|| header.gid().unwrap_or(0).to_string()),
                    size,
                    util::short_time(header.mtime().unwrap_or(0) as i64),
                    path.display()
                );
                if let Ok(Some(target)) = entry.link_name() {
                    line.push_str(&format!(" -> {}", target.display()));
                }
                writeln!(out, "{line}")?;
            } else {
                writeln!(out, "{}", path.display())?;
            }
            continue;
        }
        // "tar c ." begins with "./": the destination itself, which is already there.
        if path.components().all(|c| c == Component::CurDir) {
            continue;
        }
        let Some(target) = safe_join(&dest, &path) else {
            eprintln!("tar: {}: unsafe path skipped", path.display());
            status = 2;
            continue;
        };
        if verbose {
            writeln!(out, "{}", path.display())?;
        }
        let mode = header.mode().unwrap_or(0o644);
        let mtime = header.mtime().unwrap_or(0);
        let result = match kind {
            tar::EntryType::Directory => {
                let r = std::fs::create_dir_all(&target);
                dirs_to_fix.push((target.clone(), mode, mtime));
                r
            }
            tar::EntryType::Symlink => {
                let link = entry.link_name()?.map(|l| l.into_owned()).unwrap_or_default();
                make_parent(&target).and_then(|_| {
                    let _ = std::fs::remove_file(&target);
                    std::os::unix::fs::symlink(&link, &target)
                })
            }
            tar::EntryType::Link => {
                let link = entry.link_name()?.map(|l| l.into_owned()).unwrap_or_default();
                match safe_join(&dest, &link) {
                    Some(src) if src == target => Ok(()),
                    Some(src) => make_parent(&target).and_then(|_| {
                        std::fs::symlink_metadata(&src)?;
                        let _ = std::fs::remove_file(&target);
                        if symlink_hard_links {
                            return std::os::unix::fs::symlink(relative(&dest, &target, &src), &target);
                        }
                        std::fs::hard_link(&src, &target).or_else(|_| std::fs::copy(&src, &target).map(|_| ()))
                    }),
                    None => Err(io::Error::new(io::ErrorKind::InvalidData, "unsafe hard link")),
                }
            }
            tar::EntryType::Regular | tar::EntryType::Continuous | tar::EntryType::GNUSparse => make_parent(&target).and_then(|_| {
                if std::fs::symlink_metadata(&target).is_ok_and(|m| m.file_type().is_symlink()) {
                    std::fs::remove_file(&target)?;
                }
                let mut file = File::create(&target)?;
                io::copy(&mut entry, &mut file)?;
                drop(file);
                // Permissions and times are best effort: FUSE storage refuses them.
                let _ = std::fs::set_permissions(&target, std::fs::Permissions::from_mode(mode & 0o7777));
                set_mtime(&target, mtime);
                Ok(())
            }),
            tar::EntryType::XGlobalHeader | tar::EntryType::XHeader | tar::EntryType::GNULongName | tar::EntryType::GNULongLink => Ok(()),
            _ => {
                eprintln!("tar: {}: special entry skipped", path.display());
                Ok(())
            }
        };
        if let Err(e) = result {
            eprintln!("tar: {}: {}", path.display(), util::io_err(&e));
            status = 2;
        }
    }
    // Folders last: writing into them changed their time, and a read-only one would block its files.
    for (dir, mode, mtime) in dirs_to_fix.into_iter().rev() {
        let _ = std::fs::set_permissions(&dir, std::fs::Permissions::from_mode(mode & 0o7777 | 0o700));
        set_mtime(&dir, mtime);
    }
    Ok(status.max(util::finish(out)))
}

/// The way from the folder of `link` to `target`, both inside `root`: it still works after moving `root`.
fn relative(root: &Path, link: &Path, target: &Path) -> PathBuf {
    let from: Vec<Component> = link.strip_prefix(root).unwrap_or(link).parent().map(|p| p.components().collect()).unwrap_or_default();
    let to: Vec<Component> = target.strip_prefix(root).unwrap_or(target).components().collect();
    let common = from.iter().zip(&to).take_while(|(a, b)| a == b).count();
    let mut out: PathBuf = std::iter::repeat_n("..", from.len() - common).collect();
    out.extend(&to[common..]);
    out
}

fn type_bits(kind: tar::EntryType) -> u32 {
    match kind {
        tar::EntryType::Directory => 0o040000,
        tar::EntryType::Symlink => 0o120000,
        tar::EntryType::Char => 0o020000,
        tar::EntryType::Block => 0o060000,
        tar::EntryType::Fifo => 0o010000,
        _ => 0o100000,
    }
}

fn make_parent(path: &Path) -> io::Result<()> {
    match path.parent() {
        Some(p) if !p.as_os_str().is_empty() => std::fs::create_dir_all(p),
        _ => Ok(()),
    }
}

/// Joins an archive name under `dest`, refusing '..' and absolute names (no writing outside), and
/// refusing to go through a symlink that an earlier entry planted inside `dest`.
pub fn safe_join(dest: &Path, name: &Path) -> Option<PathBuf> {
    let mut out = dest.to_path_buf();
    let mut any = false;
    for c in name.components() {
        match c {
            Component::Normal(part) => {
                if std::fs::symlink_metadata(&out).is_ok_and(|m| m.file_type().is_symlink()) && out != dest {
                    return None;
                }
                out.push(part);
                any = true;
            }
            Component::CurDir => {}
            Component::RootDir | Component::Prefix(_) => {}
            Component::ParentDir => return None,
        }
    }
    any.then_some(out)
}

fn set_mtime(path: &Path, mtime: u64) {
    let Ok(c) = std::ffi::CString::new(std::os::unix::ffi::OsStrExt::as_bytes(path.as_os_str())) else { return };
    let times = [
        libc::timespec { tv_sec: 0, tv_nsec: libc::UTIME_OMIT },
        libc::timespec { tv_sec: mtime as libc::time_t, tv_nsec: 0 },
    ];
    unsafe {
        libc::utimensat(libc::AT_FDCWD, c.as_ptr(), times.as_ptr(), libc::AT_SYMLINK_NOFOLLOW);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn safe_paths() {
        let d = Path::new("/tmp/x");
        assert_eq!(safe_join(d, Path::new("a/b")), Some(PathBuf::from("/tmp/x/a/b")));
        assert_eq!(safe_join(d, Path::new("/etc/passwd")), Some(PathBuf::from("/tmp/x/etc/passwd")));
        assert_eq!(safe_join(d, Path::new("a/../../b")), None);
        assert_eq!(safe_join(d, Path::new("./")), None);
    }

    #[test]
    fn an_archive_of_the_current_folder() {
        let root = std::env::temp_dir().join(format!("ombox_tar_dot_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        std::fs::create_dir_all(root.join("src")).unwrap();
        std::fs::write(root.join("src/a.txt"), b"alpha").unwrap();
        let archive = root.join("dot.tar");
        let mut builder = tar::Builder::new(File::create(&archive).unwrap());
        builder.append_dir_all("./", root.join("src")).unwrap();
        builder.finish().unwrap();
        let status = read_archive(archive.to_str().unwrap(), Codec::None, Some(&root.join("out")), false, false, false, &[]).unwrap();
        assert_eq!(status, 0);
        assert_eq!(std::fs::read(root.join("out/a.txt")).unwrap(), b"alpha");
        std::fs::remove_dir_all(&root).unwrap();
    }

    #[test]
    fn hard_links_can_become_symbolic() {
        let root = std::env::temp_dir().join(format!("ombox_tar_links_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        std::fs::create_dir_all(&root).unwrap();
        let archive = root.join("links.tar");
        let mut builder = tar::Builder::new(File::create(&archive).unwrap());
        let mut header = tar::Header::new_gnu();
        header.set_size(5);
        header.set_mode(0o755);
        builder.append_data(&mut header, "usr/bin/all", &b"alpha"[..]).unwrap();
        for name in ["usr/lib/many/ls", "usr/bin/cat"] {
            let mut header = tar::Header::new_gnu();
            header.set_entry_type(tar::EntryType::Link);
            header.set_size(0);
            builder.append_link(&mut header, name, "usr/bin/all").unwrap();
        }
        builder.finish().unwrap();
        for symbolic in [false, true] {
            let dest = root.join(format!("{symbolic}"));
            std::fs::create_dir_all(&dest).unwrap();
            let status = read_archive(archive.to_str().unwrap(), Codec::None, Some(&dest), false, false, symbolic, &[]).unwrap();
            assert_eq!(status, 0);
            for (name, target) in [("usr/lib/many/ls", "../../bin/all"), ("usr/bin/cat", "all")] {
                assert_eq!(std::fs::read(dest.join(name)).unwrap(), b"alpha");
                assert_eq!(std::fs::read_link(dest.join(name)).ok(), symbolic.then(|| PathBuf::from(target)));
            }
        }
        std::fs::remove_dir_all(&root).unwrap();
    }

    #[test]
    fn round_trip_every_codec() {
        let root = std::env::temp_dir().join(format!("ombox_tar_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        let src = root.join("src");
        std::fs::create_dir_all(src.join("sub")).unwrap();
        std::fs::write(src.join("a.txt"), b"alpha").unwrap();
        std::fs::write(src.join("sub/b.bin"), vec![7u8; 100_000]).unwrap();
        std::os::unix::fs::symlink("a.txt", src.join("link")).unwrap();
        for (ext, codec) in [("tar", Codec::None), ("tgz", Codec::Gzip), ("tar.zst", Codec::Zstd)] {
            let archive = root.join(format!("out.{ext}"));
            let status = create(archive.to_str().unwrap(), codec_for_name(archive.to_str().unwrap()), Some(&root), &[OsString::from("src")], false, &[]).unwrap();
            assert_eq!(status, 0, "{ext}");
            assert_eq!(codec_for_name(archive.to_str().unwrap()), codec);
            let dest = root.join(format!("dest_{ext}"));
            std::fs::create_dir_all(&dest).unwrap();
            // Codec::None on purpose: the magic bytes must be enough.
            let status = read_archive(archive.to_str().unwrap(), Codec::None, Some(&dest), false, false, false, &[]).unwrap();
            assert_eq!(status, 0, "{ext}");
            assert_eq!(std::fs::read(dest.join("src/a.txt")).unwrap(), b"alpha");
            assert_eq!(std::fs::read(dest.join("src/sub/b.bin")).unwrap().len(), 100_000);
            assert_eq!(std::fs::read_link(dest.join("src/link")).unwrap(), PathBuf::from("a.txt"));
        }
        std::fs::remove_dir_all(&root).unwrap();
    }
}
