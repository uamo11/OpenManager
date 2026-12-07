//! Duplicate files: the same three passes as before (size, then the first and last 16 KB, then
//! the whole file), but the folders are walked natively ([`crate::walk`]), the quick pass uses
//! XXH3 (no cryptography needed to tell files apart), the full pass BLAKE3 (several GB/s with
//! NEON, still a cryptographic hash, since its result decides what gets deleted), and files are
//! hashed on several threads.

use crate::walk::{self, Entry, Kind, WalkOptions, WalkStats};
use std::collections::HashMap;
use std::fs::File;
use std::io::{self, Read};
use std::os::unix::fs::FileExt;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

const EDGE: usize = 16 * 1024;
const READ_BUF: usize = 256 * 1024;

#[derive(Debug, Clone)]
pub struct DupOptions {
    pub recursive: bool,
    pub min_size: u64,
    /// Lower-case extensions without the dot; empty: every file.
    pub extensions: Vec<String>,
    /// Hashing threads; 0: min(cores, 4).
    pub threads: usize,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DupFile {
    pub path: PathBuf,
    pub mtime_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DupGroup {
    pub size: u64,
    pub files: Vec<DupFile>,
}

/// Progress: [phase (1 walk, 2 quick, 3 full), files scanned, items done in the phase, items in
/// the phase, duplicate files found so far].
pub type DupProgress = [u64; 5];

pub struct DupReport {
    pub scanned: u64,
    pub groups: Vec<DupGroup>,
}

fn extension_ok(name: &[u8], exts: &[String]) -> bool {
    if exts.is_empty() {
        return true;
    }
    let name = String::from_utf8_lossy(name);
    match name.rfind('.') {
        Some(i) if i + 1 < name.len() => {
            let e = name[i + 1..].to_lowercase();
            exts.iter().any(|x| *x == e)
        }
        _ => false,
    }
}

fn quick_hash(path: &Path, size: u64) -> io::Result<u64> {
    let f = File::open(path)?;
    let mut h = xxhash_rust::xxh3::Xxh3::new();
    let mut buf = vec![0u8; EDGE];
    let first = (size as usize).min(EDGE);
    f.read_exact_at(&mut buf[..first], 0)?;
    h.update(&buf[..first]);
    if size > (2 * EDGE) as u64 {
        f.read_exact_at(&mut buf, size - EDGE as u64)?;
        h.update(&buf);
    } else if size > EDGE as u64 {
        let rest = (size - EDGE as u64) as usize;
        f.read_exact_at(&mut buf[..rest], EDGE as u64)?;
        h.update(&buf[..rest]);
    }
    Ok(h.digest())
}

fn full_hash(path: &Path, cancel: &AtomicBool) -> io::Result<[u8; 32]> {
    let mut f = File::open(path)?;
    let mut h = blake3::Hasher::new();
    let mut buf = vec![0u8; READ_BUF];
    loop {
        if cancel.load(Ordering::Relaxed) {
            return Err(io::Error::new(io::ErrorKind::Interrupted, "cancelled"));
        }
        let n = match f.read(&mut buf) {
            Ok(0) => break,
            Ok(n) => n,
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(e) => return Err(e),
        };
        h.update(&buf[..n]);
    }
    Ok(*h.finalize().as_bytes())
}

/// Runs `work(i)` for i in 0..n on `threads` threads, ticking on the calling thread.
fn parallel<F>(n: usize, threads: usize, cancel: &AtomicBool, work: F, tick: &mut dyn FnMut(u64) -> bool)
where
    F: Fn(usize) + Sync,
{
    let next = AtomicUsize::new(0);
    let done = AtomicU64::new(0);
    let running = AtomicUsize::new(threads);
    std::thread::scope(|s| {
        for t in 0..threads {
            let (next, done, running, work) = (&next, &done, &running, &work);
            std::thread::Builder::new()
                .name(format!("om-dups-{t}"))
                .spawn_scoped(s, move || {
                    loop {
                        if cancel.load(Ordering::Relaxed) {
                            break;
                        }
                        let i = next.fetch_add(1, Ordering::Relaxed);
                        if i >= n {
                            break;
                        }
                        let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| work(i)));
                        done.fetch_add(1, Ordering::Relaxed);
                    }
                    running.fetch_sub(1, Ordering::SeqCst);
                })
                .expect("spawn dups worker");
        }
        let mut last = Instant::now();
        while running.load(Ordering::SeqCst) > 0 {
            std::thread::sleep(Duration::from_millis(15));
            if last.elapsed() >= Duration::from_millis(crate::TICK_MS) {
                last = Instant::now();
                if !tick(done.load(Ordering::Relaxed)) {
                    cancel.store(true, Ordering::SeqCst);
                }
            }
        }
    });
}

/// Groups of identical files under `root` (at least two per group, at least `min_size` bytes),
/// largest waste first. `on_tick` runs on the calling thread (false cancels).
pub fn find(
    root: &Path,
    opts: &DupOptions,
    cancel: &AtomicBool,
    on_tick: &mut dyn FnMut(DupProgress) -> bool,
) -> io::Result<DupReport> {
    let threads = if opts.threads == 0 {
        std::thread::available_parallelism().map(|n| n.get()).unwrap_or(2).min(4)
    } else {
        opts.threads
    };
    // 1. Walk: (size -> files).
    let by_size: Mutex<HashMap<u64, Vec<(PathBuf, i64)>>> = Mutex::new(HashMap::new());
    let scanned = AtomicU64::new(0);
    let stats = WalkStats::default();
    let wopts = WalkOptions { recursive: opts.recursive, stat_files: true, ..WalkOptions::default() };
    let visit = |e: &Entry| {
        if e.kind != Kind::File {
            return;
        }
        scanned.fetch_add(1, Ordering::Relaxed);
        if e.size >= opts.min_size.max(1) && extension_ok(e.name, &opts.extensions) {
            by_size.lock().unwrap_or_else(|p| p.into_inner()).entry(e.size).or_default().push((e.path(), e.mtime_ms));
        }
    };
    let mut tick = || on_tick([1, scanned.load(Ordering::Relaxed), 0, 0, 0]);
    walk::walk(root, &wopts, cancel, &stats, &visit, Duration::from_millis(crate::TICK_MS), &mut tick)?;
    let scanned = scanned.load(Ordering::Relaxed);
    let stop = || -> io::Result<()> {
        if cancel.load(Ordering::Relaxed) {
            Err(io::Error::new(io::ErrorKind::Interrupted, "cancelled"))
        } else {
            Ok(())
        }
    };
    stop()?;
    let candidates: Vec<(u64, PathBuf, i64)> = by_size
        .into_inner()
        .unwrap_or_else(|p| p.into_inner())
        .into_iter()
        .filter(|(_, v)| v.len() >= 2)
        .flat_map(|(size, v)| v.into_iter().map(move |(p, t)| (size, p, t)))
        .collect();

    // 2. Quick hash of the edges.
    let quick: Vec<Mutex<Option<u64>>> = (0..candidates.len()).map(|_| Mutex::new(None)).collect();
    let total = candidates.len() as u64;
    parallel(
        candidates.len(),
        threads,
        cancel,
        |i| {
            let (size, p, _) = &candidates[i];
            *quick[i].lock().unwrap() = quick_hash(p, *size).ok();
        },
        &mut |d| on_tick([2, scanned, d, total, 0]),
    );
    stop()?;
    let mut by_quick: HashMap<(u64, u64), Vec<usize>> = HashMap::new();
    for (i, q) in quick.into_iter().enumerate() {
        if let Some(h) = q.into_inner().unwrap() {
            by_quick.entry((candidates[i].0, h)).or_default().push(i);
        }
    }
    let second: Vec<usize> = by_quick.into_values().filter(|v| v.len() >= 2).flatten().collect();

    // 3. Full hash. Files whose whole content fit in the quick pass are already compared.
    let full: Vec<Mutex<Option<[u8; 32]>>> = (0..second.len()).map(|_| Mutex::new(None)).collect();
    let total = second.len() as u64;
    parallel(
        second.len(),
        threads,
        cancel,
        |k| {
            let (_, p, _) = &candidates[second[k]];
            *full[k].lock().unwrap() = full_hash(p, cancel).ok();
        },
        &mut |d| on_tick([3, scanned, d, total, 0]),
    );
    stop()?;
    let mut by_full: HashMap<(u64, [u8; 32]), Vec<usize>> = HashMap::new();
    for (k, h) in full.into_iter().enumerate() {
        if let Some(h) = h.into_inner().unwrap() {
            let i = second[k];
            by_full.entry((candidates[i].0, h)).or_default().push(i);
        }
    }
    let mut groups: Vec<DupGroup> = by_full
        .into_iter()
        .filter(|(_, v)| v.len() >= 2)
        .map(|((size, _), v)| {
            let mut files: Vec<DupFile> =
                v.into_iter().map(|i| DupFile { path: candidates[i].1.clone(), mtime_ms: candidates[i].2 }).collect();
            files.sort_by(|a, b| a.mtime_ms.cmp(&b.mtime_ms).then_with(|| a.path.cmp(&b.path)));
            DupGroup { size, files }
        })
        .collect();
    groups.sort_by(|a, b| {
        let wa = a.size * (a.files.len() as u64 - 1);
        let wb = b.size * (b.files.len() as u64 - 1);
        wb.cmp(&wa).then_with(|| a.files[0].path.cmp(&b.files[0].path))
    });
    let dups: u64 = groups.iter().map(|g| g.files.len() as u64 - 1).sum();
    on_tick([3, scanned, total, total, dups]);
    Ok(DupReport { scanned, groups })
}
