//! 7z, streamed block by block (solid blocks must be decoded in order).

use crate::safe::{self, DirCache};
use crate::{read_error, run_workers, write_error, Ctx, ExtractError, Progress, BUF_SIZE, STREAM_BUF_SIZE};
use sevenz_rust2::{ArchiveReader, EntryDecision, Error as SzError, Password};
use std::fs::{self, File};
use std::io::{BufReader, Read};
use std::path::{Path, PathBuf};
use std::sync::atomic::Ordering;
use std::sync::Mutex;
use std::time::SystemTime;

const FILE_ATTRIBUTE_UNIX_EXTENSION: u32 = 0x8000;

fn map_error(e: SzError) -> ExtractError {
    match e {
        SzError::PasswordRequired => ExtractError::PasswordRequired,
        SzError::MaybeBadPassword(_) => ExtractError::WrongPassword,
        SzError::UnsupportedCompressionMethod(m) => ExtractError::Unsupported(format!("7z method {m}")),
        SzError::Unsupported(m) => ExtractError::Unsupported(m.into_owned()),
        SzError::ExternalUnsupported => ExtractError::Unsupported("7z external".into()),
        SzError::Io(e, _) | SzError::FileOpen(e, _) => read_error(e),
        other => ExtractError::Corrupt(other.to_string()),
    }
}

pub fn extract(src: &Path, ctx: &Ctx, on_tick: &mut dyn FnMut(&Progress) -> bool) -> Result<(), ExtractError> {
    let file = File::open(src).map_err(ExtractError::Io)?;
    let password = match &ctx.opts.password {
        Some(p) => Password::from(p.as_str()),
        None => Password::empty(),
    };
    let reader = ArchiveReader::new(BufReader::with_capacity(STREAM_BUF_SIZE, file), password).map_err(map_error)?;
    let (files, total) = reader
        .archive()
        .files
        .iter()
        .filter(|e| !e.is_directory && !e.is_anti_item)
        .fold((0u64, 0u64), |(n, s), e| (n + 1, s + e.size));
    ctx.progress.total_files.store(files, Ordering::Relaxed);
    ctx.progress.total_bytes.store(total, Ordering::Relaxed);
    ctx.check_space(total + files * 4096)?;
    ctx.make_dest()?;

    let reader = Mutex::new(reader);
    run_workers(
        1,
        ctx,
        |_| {
            let mut reader = reader.lock().unwrap_or_else(|p| p.into_inner());
            unpack(&mut reader, ctx)
        },
        on_tick,
    );
    Ok(())
}

fn unpack<R: Read + std::io::Seek>(reader: &mut ArchiveReader<R>, ctx: &Ctx) -> Result<(), ExtractError> {
    let mut dirs = DirCache::new(ctx.dest);
    let mut links: Vec<(PathBuf, Vec<u8>)> = Vec::new();
    let mut buf = vec![0u8; BUF_SIZE];
    // Our own error, carried out of the decoder's callback.
    let mut ours: Option<ExtractError> = None;
    let result = reader.for_each_entries_with_decision(|entry, data| {
        if ctx.stopped() {
            ours = Some(ctx.stop_error());
            return Ok(EntryDecision::Stop);
        }
        if entry.is_anti_item {
            return Ok(EntryDecision::Continue);
        }
        let rel = match safe::sanitize(entry.name.as_bytes()) {
            Some(r) if !r.as_os_str().is_empty() => r,
            Some(_) => return Ok(EntryDecision::Continue),
            None => {
                ctx.skip_unsafe();
                return Ok(EntryDecision::Continue);
            }
        };
        let step = (|| -> Result<(), ExtractError> {
            if entry.is_directory {
                if !dirs.ensure(&rel).map_err(write_error)? {
                    ctx.skip_unsafe();
                }
                return Ok(());
            }
            let unix_mode = if entry.has_windows_attributes && entry.windows_attributes & FILE_ATTRIBUTE_UNIX_EXTENSION != 0 {
                Some(entry.windows_attributes >> 16)
            } else {
                None
            };
            if let Some(m) = unix_mode {
                if m & libc::S_IFMT as u32 == libc::S_IFLNK as u32 {
                    let mut target = Vec::new();
                    data.take(4096).read_to_end(&mut target).map_err(read_error)?;
                    links.push((rel.clone(), target));
                    return Ok(());
                }
            }
            if !dirs.ensure_parent(&rel).map_err(write_error)? {
                ctx.skip_unsafe();
                return Ok(());
            }
            if dirs.contains(&rel) {
                ctx.skip_conflict();
                return Ok(());
            }
            let path = ctx.dest.join(&rel);
            let mut out = match safe::create_file(&path) {
                Ok(f) => f,
                Err(e) if e.raw_os_error() == Some(libc::ELOOP) => {
                    ctx.skip_unsafe();
                    return Ok(());
                }
                Err(e) if e.raw_os_error() == Some(libc::EISDIR) => {
                    ctx.skip_conflict();
                    return Ok(());
                }
                Err(e) => return Err(write_error(e)),
            };
            if let Err(e) = ctx.copy(data, &mut out, &mut buf, true) {
                drop(out);
                let _ = fs::remove_file(&path);
                return Err(e);
            }
            let mtime = if entry.has_last_modified_date {
                Some(SystemTime::from(entry.last_modified_date))
            } else {
                None
            };
            ctx.finish_file(&out, unix_mode, mtime);
            Ok(())
        })();
        match step {
            Ok(()) => Ok(EntryDecision::Continue),
            Err(e) => {
                ours = Some(e);
                Ok(EntryDecision::Stop)
            }
        }
    });
    if let Some(e) = ours {
        return Err(e);
    }
    result.map_err(map_error)?;
    ctx.counts.dirs.store(dirs.created, Ordering::Relaxed);
    ctx.make_links(&mut dirs, links)
}
