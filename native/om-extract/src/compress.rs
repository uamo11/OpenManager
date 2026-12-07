//! Parallel ZIP creation (3.1.0): "Create archive" for .zip without a password.
//!
//! libarchive deflates one file after another on one core. Here the files are split between
//! min(cores, 4) workers by size (largest first, each to the least loaded worker); every worker
//! writes its own part (a complete ZIP next to the destination) with zlib-rs, and the parts are
//! then joined into the destination with `merge_archive`, which copies the compressed bytes
//! without inflating them again. Folders and links are written by the joining step. Progress is
//! reported on the calling thread every [`crate::TICK_MS`] ms; cancelling or any error removes
//! the destination and the parts.

use crate::{ExtractError, Progress, TICK_MS};
use std::fs::{self, File};
use std::io::{self, BufWriter, Read, Write};
use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{mpsc, Mutex};
use std::time::{Duration, Instant};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, DateTime, ZipArchive, ZipWriter};

const COPY_BUFFER: usize = 256 * 1024;
const LARGE_FILE: u64 = 0xFFFF_FFFF;

#[derive(Debug, Clone, Copy)]
pub struct CompressOptions {
    /// Workers; 0 means min(cores, 4).
    pub threads: usize,
    /// -1: the deflate default (6); 0: stored; 1–9: deflate level.
    pub level: i32,
}

#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct CompressReport {
    pub files: u64,
    pub dirs: u64,
    pub symlinks: u64,
    pub bytes_in: u64,
    pub bytes_out: u64,
    pub parts: u64,
}

enum Item {
    Dir { name: String, mode: u32, mtime: i64 },
    File { path: PathBuf, name: String, size: u64, mode: u32, mtime: i64 },
    Link { name: String, target: String, mode: u32 },
}

fn zip_err(e: zip::result::ZipError) -> ExtractError {
    match e {
        zip::result::ZipError::Io(e) => ExtractError::Io(e),
        other => ExtractError::Internal(other.to_string()),
    }
}

fn dos_time(secs: i64) -> Option<DateTime> {
    let t = secs as libc::time_t;
    let mut tm: libc::tm = unsafe { std::mem::zeroed() };
    if unsafe { libc::localtime_r(&t, &mut tm) }.is_null() {
        return None;
    }
    DateTime::from_date_and_time(
        (tm.tm_year + 1900).clamp(1980, 2107) as u16,
        (tm.tm_mon + 1) as u8,
        tm.tm_mday as u8,
        tm.tm_hour as u8,
        tm.tm_min as u8,
        tm.tm_sec.min(59) as u8,
    )
    .ok()
}

fn options(level: i32, mode: u32, mtime: i64, size: u64) -> SimpleFileOptions {
    let mut o = SimpleFileOptions::default()
        .unix_permissions(mode & 0o7777)
        .large_file(size >= LARGE_FILE);
    o = if level == 0 {
        o.compression_method(CompressionMethod::Stored)
    } else {
        o.compression_method(CompressionMethod::Deflated)
            .compression_level(if level < 0 { None } else { Some(level.min(9) as i64) })
    };
    if let Some(t) = dos_time(mtime) {
        o = o.last_modified_time(t);
    }
    o
}

/// Every entry under `sources` (each one by its own name, folders recursively), links as links.
fn collect(sources: &[PathBuf], cancel: &AtomicBool) -> Result<Vec<Item>, ExtractError> {
    let mut items = Vec::new();
    let mut stack: Vec<(PathBuf, String)> = Vec::new();
    for src in sources.iter().rev() {
        let name = src
            .file_name()
            .and_then(|n| n.to_str())
            .ok_or_else(|| ExtractError::Unsupported(format!("name of {}", src.display())))?;
        stack.push((src.clone(), name.to_string()));
    }
    while let Some((path, name)) = stack.pop() {
        if cancel.load(Ordering::Relaxed) {
            return Err(ExtractError::Cancelled);
        }
        let meta = fs::symlink_metadata(&path)?;
        let ft = meta.file_type();
        if ft.is_symlink() {
            let target = fs::read_link(&path)?;
            let target = target
                .to_str()
                .ok_or_else(|| ExtractError::Unsupported("link target name".into()))?
                .to_string();
            items.push(Item::Link { name, target, mode: meta.mode() });
        } else if ft.is_dir() {
            items.push(Item::Dir { name: format!("{name}/"), mode: meta.mode(), mtime: meta.mtime() });
            let mut children: Vec<(PathBuf, String)> = Vec::new();
            for entry in fs::read_dir(&path)? {
                let entry = entry?;
                let child = entry
                    .file_name()
                    .to_str()
                    .ok_or_else(|| ExtractError::Unsupported("file name not UTF-8".into()))?
                    .to_string();
                children.push((entry.path(), format!("{name}/{child}")));
            }
            children.sort_by(|a, b| b.1.cmp(&a.1));
            stack.extend(children);
        } else if ft.is_file() {
            items.push(Item::File { path, name, size: meta.len(), mode: meta.mode(), mtime: meta.mtime() });
        }
        // Sockets, pipes and devices are not archived (libarchive skips them too).
    }
    Ok(items)
}

/// Files split into `n` groups of similar total size (largest file first, to the lightest group).
fn split(files: &[usize], sizes: &[u64], n: usize) -> Vec<Vec<usize>> {
    let mut order = files.to_vec();
    order.sort_by(|a, b| sizes[*b].cmp(&sizes[*a]));
    let mut groups = vec![Vec::new(); n];
    let mut load = vec![0u64; n];
    for i in order {
        let g = (0..n).min_by_key(|g| load[*g]).unwrap_or(0);
        load[g] += sizes[i].max(1);
        groups[g].push(i);
    }
    for g in &mut groups {
        g.sort_unstable();
    }
    groups
}

fn write_file<W: Write + io::Seek>(
    zip: &mut ZipWriter<W>,
    item: &Item,
    level: i32,
    progress: &Progress,
    cancel: &AtomicBool,
    buf: &mut [u8],
) -> Result<(), ExtractError> {
    if let Item::File { path, name, size, mode, mtime } = item {
        zip.start_file(name.as_str(), options(level, *mode, *mtime, *size)).map_err(zip_err)?;
        let mut input = File::open(path)?;
        loop {
            if cancel.load(Ordering::Relaxed) {
                return Err(ExtractError::Cancelled);
            }
            let n = input.read(buf)?;
            if n == 0 {
                break;
            }
            zip.write_all(&buf[..n])?;
            progress.bytes_done.fetch_add(n as u64, Ordering::Relaxed);
        }
        progress.files_done.fetch_add(1, Ordering::Relaxed);
    }
    Ok(())
}

fn cores() -> usize {
    std::thread::available_parallelism().map(|n| n.get()).unwrap_or(1)
}

/// Writes a ZIP of `sources` at `dest` (which must not exist). `on_tick` runs on the calling
/// thread every ~80 ms; returning false cancels.
pub fn compress_zip(
    sources: &[PathBuf],
    dest: &Path,
    opts: &CompressOptions,
    progress: &Progress,
    cancel: &AtomicBool,
    on_tick: &mut dyn FnMut(&Progress) -> bool,
) -> Result<CompressReport, ExtractError> {
    if dest.exists() {
        return Err(ExtractError::DestExists);
    }
    let parent = dest.parent().map(Path::to_path_buf).unwrap_or_else(|| PathBuf::from("."));
    let base = dest
        .file_name()
        .and_then(|n| n.to_str())
        .unwrap_or("archive.zip")
        .to_string();
    let mut parts: Vec<PathBuf> = Vec::new();
    let result = run(sources, dest, &parent, &base, opts, progress, cancel, on_tick, &mut parts);
    for p in &parts {
        let _ = fs::remove_file(p);
    }
    // A destination that appeared meanwhile is someone else's file: left alone.
    if result.is_err() && !matches!(result, Err(ExtractError::DestExists)) {
        let _ = fs::remove_file(dest);
    }
    result
}

#[allow(clippy::too_many_arguments)]
fn run(
    sources: &[PathBuf],
    dest: &Path,
    parent: &Path,
    base: &str,
    opts: &CompressOptions,
    progress: &Progress,
    cancel: &AtomicBool,
    on_tick: &mut dyn FnMut(&Progress) -> bool,
    parts: &mut Vec<PathBuf>,
) -> Result<CompressReport, ExtractError> {
    let items = collect(sources, cancel)?;
    let files: Vec<usize> = (0..items.len()).filter(|i| matches!(items[*i], Item::File { .. })).collect();
    let sizes: Vec<u64> = items
        .iter()
        .map(|it| if let Item::File { size, .. } = it { *size } else { 0 })
        .collect();
    let total: u64 = sizes.iter().sum();
    progress.total_files.store(files.len() as u64, Ordering::Relaxed);
    progress.total_bytes.store(total, Ordering::Relaxed);

    let wanted = if opts.threads == 0 { cores().min(4) } else { opts.threads };
    // Small jobs are not worth a second pass over the data.
    let n = if total < 4 * 1024 * 1024 { 1 } else { wanted.max(1).min(files.len().max(1)) };
    let level = opts.level;
    let mut report = CompressReport {
        files: files.len() as u64,
        bytes_in: total,
        ..Default::default()
    };

    let out = File::options().write(true).create_new(true).open(dest).map_err(|e| {
        if e.kind() == io::ErrorKind::AlreadyExists { ExtractError::DestExists } else { ExtractError::Io(e) }
    })?;
    let mut zip = ZipWriter::new(BufWriter::with_capacity(COPY_BUFFER, out));
    for item in &items {
        match item {
            Item::Dir { name, mode, mtime } => {
                zip.add_directory(name.as_str(), options(level, *mode, *mtime, 0)).map_err(zip_err)?;
                report.dirs += 1;
            }
            Item::Link { name, target, mode } => {
                zip.add_symlink(name.as_str(), target.as_str(), options(level, *mode, 0, 0)).map_err(zip_err)?;
                report.symlinks += 1;
            }
            Item::File { .. } => {}
        }
    }

    if n == 1 {
        let mut buf = vec![0u8; COPY_BUFFER];
        let mut last = Instant::now();
        for &i in &files {
            write_file(&mut zip, &items[i], level, progress, cancel, &mut buf)?;
            if last.elapsed() >= Duration::from_millis(TICK_MS) {
                last = Instant::now();
                if !on_tick(progress) {
                    cancel.store(true, Ordering::SeqCst);
                    return Err(ExtractError::Cancelled);
                }
            }
        }
    } else {
        let groups = split(&files, &sizes, n);
        for w in 0..n {
            parts.push(parent.join(format!(".{base}.part{w}.omtmp")));
        }
        let failure: Mutex<Option<ExtractError>> = Mutex::new(None);
        std::thread::scope(|s| {
            let (tx, rx) = mpsc::channel::<()>();
            for (w, group) in groups.iter().enumerate() {
                let tx = tx.clone();
                let part = &parts[w];
                let items = &items;
                let failure = &failure;
                std::thread::Builder::new()
                    .name(format!("om-zip-{w}"))
                    .spawn_scoped(s, move || {
                        let r = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| -> Result<(), ExtractError> {
                            let f = File::options().write(true).create_new(true).open(part)?;
                            let mut z = ZipWriter::new(BufWriter::with_capacity(COPY_BUFFER, f));
                            let mut buf = vec![0u8; COPY_BUFFER];
                            for &i in group {
                                write_file(&mut z, &items[i], level, progress, cancel, &mut buf)?;
                            }
                            z.finish().map_err(zip_err)?.flush()?;
                            Ok(())
                        }));
                        let e = match r {
                            Ok(Ok(())) => None,
                            Ok(Err(e)) => Some(e),
                            Err(_) => Some(ExtractError::Internal("zip worker panicked".into())),
                        };
                        if let Some(e) = e {
                            cancel.store(true, Ordering::SeqCst);
                            let mut slot = failure.lock().unwrap();
                            if slot.is_none() || matches!(*slot, Some(ExtractError::Cancelled)) {
                                *slot = Some(e);
                            }
                        }
                        let _ = tx.send(());
                    })
                    .expect("spawn zip worker");
            }
            drop(tx);
            let tick = Duration::from_millis(TICK_MS);
            let mut last = Instant::now();
            let mut done = 0;
            while done < n {
                match rx.recv_timeout(tick) {
                    Ok(()) => done += 1,
                    Err(mpsc::RecvTimeoutError::Timeout) => {}
                    Err(mpsc::RecvTimeoutError::Disconnected) => break,
                }
                if last.elapsed() >= tick {
                    last = Instant::now();
                    if !on_tick(progress) {
                        cancel.store(true, Ordering::SeqCst);
                    }
                }
            }
        });
        if let Some(e) = failure.into_inner().unwrap() {
            return Err(e);
        }
        if cancel.load(Ordering::Relaxed) {
            return Err(ExtractError::Cancelled);
        }
        for part in parts.iter() {
            let archive = ZipArchive::new(File::open(part)?).map_err(zip_err)?;
            zip.merge_archive(archive).map_err(zip_err)?;
            let _ = fs::remove_file(part);
        }
        report.parts = n as u64;
    }
    let mut w = zip.finish().map_err(zip_err)?;
    w.flush()?;
    drop(w);
    on_tick(progress);
    report.bytes_out = fs::metadata(dest)?.len();
    Ok(report)
}
