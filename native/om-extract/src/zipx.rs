//! Parallel ZIP: one pass over the central directory, folders made up front, then a bounded
//! pool where each worker owns a clone of the archive reading through pread (no shared offset,
//! no lock).

use crate::safe::{self, DirCache};
use crate::{read_error, run_workers, write_error, Ctx, ExtractError, Progress, BUF_SIZE};
use std::collections::HashMap;
use std::fs::File;
use std::io::{self, Read, Seek, SeekFrom};
use std::os::unix::fs::FileExt;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Arc;
use std::time::{Duration, SystemTime, UNIX_EPOCH};
use zip::result::ZipError;
use zip::{CompressionMethod, ZipArchive};

/// A file handle that reads with pread: clones share the descriptor but each keeps its own
/// position, so workers never contend for a seek + read.
#[derive(Clone)]
pub struct PreadFile {
    file: Arc<File>,
    pos: u64,
    len: u64,
}

impl PreadFile {
    pub fn new(file: File) -> io::Result<Self> {
        let len = file.metadata()?.len();
        Ok(PreadFile { file: Arc::new(file), pos: 0, len })
    }
}

impl Read for PreadFile {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if self.pos >= self.len {
            return Ok(0);
        }
        let n = self.file.read_at(buf, self.pos)?;
        self.pos += n as u64;
        Ok(n)
    }
}

impl Seek for PreadFile {
    fn seek(&mut self, to: SeekFrom) -> io::Result<u64> {
        let next = match to {
            SeekFrom::Start(p) => p as i128,
            SeekFrom::End(d) => self.len as i128 + d as i128,
            SeekFrom::Current(d) => self.pos as i128 + d as i128,
        };
        if next < 0 {
            return Err(io::Error::new(io::ErrorKind::InvalidInput, "seek before start"));
        }
        self.pos = next as u64;
        Ok(self.pos)
    }
}

struct Job {
    index: usize,
    rel: PathBuf,
    size: u64,
    mode: Option<u32>,
    mtime: Option<SystemTime>,
}

fn open_error(e: ZipError) -> ExtractError {
    match e {
        ZipError::Io(e) => read_error(e),
        ZipError::InvalidPassword => ExtractError::WrongPassword,
        ZipError::UnsupportedArchive(m) if m == ZipError::PASSWORD_REQUIRED => ExtractError::PasswordRequired,
        ZipError::UnsupportedArchive(m) => ExtractError::Unsupported(m.to_string()),
        ZipError::CompressionMethodNotSupported(_) => ExtractError::Unsupported("compression method".into()),
        other => ExtractError::Corrupt(other.to_string()),
    }
}

/// MS-DOS local time to an instant, as other unzip tools do (the phone's time zone).
fn dos_time(dt: zip::DateTime) -> Option<SystemTime> {
    let mut tm: libc::tm = unsafe { std::mem::zeroed() };
    tm.tm_year = dt.year() as i32 - 1900;
    tm.tm_mon = dt.month() as i32 - 1;
    tm.tm_mday = dt.day() as i32;
    tm.tm_hour = dt.hour() as i32;
    tm.tm_min = dt.minute() as i32;
    tm.tm_sec = dt.second() as i32;
    tm.tm_isdst = -1;
    let t = unsafe { libc::mktime(&mut tm) };
    if t < 0 {
        return None;
    }
    Some(UNIX_EPOCH + Duration::from_secs(t as u64))
}

#[allow(deprecated)]
fn method_supported(m: CompressionMethod) -> bool {
    !matches!(m, CompressionMethod::Unsupported(_))
}

pub fn extract(src: &Path, ctx: &Ctx, on_tick: &mut dyn FnMut(&Progress) -> bool) -> Result<(), ExtractError> {
    let file = File::open(src).map_err(ExtractError::Io)?;
    let archive = ZipArchive::new(PreadFile::new(file).map_err(ExtractError::Io)?).map_err(open_error)?;

    // Plan from the central directory only (no local header reads).
    let mut dirs_planned: Vec<PathBuf> = Vec::new();
    let mut links: Vec<(usize, PathBuf)> = Vec::new();
    let mut files: Vec<Job> = Vec::new();
    let mut by_path: HashMap<PathBuf, usize> = HashMap::new();
    for index in 0..archive.len() {
        let entry = archive.by_index_data(index).map_err(open_error)?;
        let name = entry.name().map_err(open_error)?;
        let rel = match safe::sanitize(name.as_bytes()) {
            Some(r) => r,
            None => {
                ctx.skip_unsafe();
                continue;
            }
        };
        if rel.as_os_str().is_empty() {
            continue;
        }
        if entry.is_dir() {
            dirs_planned.push(rel);
            continue;
        }
        if !method_supported(entry.compression()) {
            return Err(ExtractError::Unsupported(format!("compression {:?}", entry.compression())));
        }
        if entry.encrypted() && ctx.opts.password.is_none() {
            return Err(ExtractError::PasswordRequired);
        }
        if entry.is_symlink() {
            links.push((index, rel));
            continue;
        }
        let job = Job {
            index,
            size: entry.size(),
            mode: entry.unix_mode(),
            mtime: entry.last_modified().and_then(dos_time),
            rel: rel.clone(),
        };
        // The same name twice: the last one wins (as unzip -o), never two writers on one file.
        match by_path.get(&rel) {
            Some(&i) => {
                files[i] = job;
                ctx.skip_conflict();
            }
            None => {
                by_path.insert(rel, files.len());
                files.push(job);
            }
        }
    }

    let total: u64 = files.iter().map(|j| j.size).sum();
    ctx.progress.total_files.store(files.len() as u64, Ordering::Relaxed);
    ctx.progress.total_bytes.store(total, Ordering::Relaxed);
    // Each file takes at least one 4 KB block.
    ctx.check_space(total + files.len() as u64 * 4096)?;
    ctx.make_dest()?;

    // Folders first, single-threaded, each made once: the workers never mkdir or stat.
    let mut dirs = DirCache::new(ctx.dest);
    for d in &dirs_planned {
        if !dirs.ensure(d).map_err(write_error)? {
            ctx.skip_unsafe();
        }
    }
    let mut runnable: Vec<Job> = Vec::with_capacity(files.len());
    for job in files {
        if dirs.contains(&job.rel) {
            ctx.skip_conflict();
            continue;
        }
        if !dirs.ensure_parent(&job.rel).map_err(write_error)? {
            ctx.skip_unsafe();
            continue;
        }
        runnable.push(job);
    }
    ctx.counts.dirs.store(dirs.created, Ordering::Relaxed);
    // Biggest first: the pool ends together instead of waiting on one large file at the end.
    runnable.sort_by(|a, b| b.size.cmp(&a.size));

    let next = AtomicUsize::new(0);
    let workers = ctx.opts.worker_count().min(runnable.len()).max(1);
    let password = ctx.opts.password.as_deref().map(str::as_bytes);
    run_workers(
        workers,
        ctx,
        |_| {
            let mut archive = archive.clone();
            let mut buf = vec![0u8; BUF_SIZE];
            loop {
                if ctx.stopped() {
                    return Err(ctx.stop_error());
                }
                let i = next.fetch_add(1, Ordering::Relaxed);
                let Some(job) = runnable.get(i) else { return Ok(()) };
                let mut zf = match password {
                    Some(p) => archive.by_index_decrypt(job.index, p),
                    None => archive.by_index(job.index),
                }
                .map_err(open_error)?;
                let encrypted = zf.encrypted();
                let path = ctx.dest.join(&job.rel);
                let mut out = match safe::create_file(&path) {
                    Ok(f) => f,
                    Err(e) if e.raw_os_error() == Some(libc::ELOOP) => {
                        ctx.skip_unsafe();
                        continue;
                    }
                    Err(e) if e.raw_os_error() == Some(libc::EISDIR) => {
                        ctx.skip_conflict();
                        continue;
                    }
                    Err(e) => return Err(write_error(e)),
                };
                match ctx.copy(&mut zf, &mut out, &mut buf, true) {
                    Ok(_) => ctx.finish_file(&out, job.mode, job.mtime),
                    Err(e) => {
                        drop(out);
                        let _ = std::fs::remove_file(&path);
                        // ZipCrypto lets 1 in 256 wrong passwords through the header check;
                        // the CRC then fails.
                        return Err(match e {
                            ExtractError::Corrupt(_) if encrypted => ExtractError::WrongPassword,
                            e => e,
                        });
                    }
                }
            }
        },
        on_tick,
    );
    if ctx.stopped() {
        return Ok(());
    }

    let mut targets = Vec::with_capacity(links.len());
    let mut archive = archive;
    for (index, rel) in links {
        let mut zf = match password {
            Some(p) => archive.by_index_decrypt(index, p),
            None => archive.by_index(index),
        }
        .map_err(open_error)?;
        let mut target = Vec::new();
        (&mut zf).take(4096).read_to_end(&mut target).map_err(read_error)?;
        targets.push((rel, target));
    }
    ctx.make_links(&mut dirs, targets)
}
