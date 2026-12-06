#![allow(dead_code)]

use omextract::{extract, ExtractError, Options, Progress, Report};
use std::fs::{self, File};
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::atomic::AtomicBool;

pub fn tmp(name: &str) -> PathBuf {
    let dir = PathBuf::from(env!("CARGO_TARGET_TMPDIR")).join(format!("{name}-{}", std::process::id()));
    let _ = fs::remove_dir_all(&dir);
    fs::create_dir_all(&dir).unwrap();
    dir
}

pub fn run(src: &Path, dest: &Path, opts: &Options) -> Result<Report, ExtractError> {
    let progress = Progress::default();
    let cancel = AtomicBool::new(false);
    extract(src, dest, opts, &progress, &cancel, &mut |_| true)
}

/// Deterministic, poorly compressible bytes.
pub fn noise(len: usize, seed: u64) -> Vec<u8> {
    let mut x = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
    (0..len)
        .map(|_| {
            x ^= x << 13;
            x ^= x >> 7;
            x ^= x << 17;
            x as u8
        })
        .collect()
}

pub struct ZipSpec<'a> {
    pub files: Vec<(&'a str, Vec<u8>)>,
    pub dirs: Vec<&'a str>,
    pub links: Vec<(&'a str, &'a str)>,
    pub password: Option<&'a str>,
    pub stored: bool,
}

impl<'a> ZipSpec<'a> {
    pub fn new() -> Self {
        ZipSpec { files: vec![], dirs: vec![], links: vec![], password: None, stored: false }
    }
}

pub fn make_zip(path: &Path, spec: &ZipSpec) {
    use zip::write::SimpleFileOptions;
    let mut w = zip::ZipWriter::new(File::create(path).unwrap());
    let method = if spec.stored { zip::CompressionMethod::Stored } else { zip::CompressionMethod::Deflated };
    let mut opts = SimpleFileOptions::default().compression_method(method).unix_permissions(0o644);
    if let Some(p) = spec.password {
        opts = opts.with_aes_encryption(zip::AesMode::Aes256, p);
    }
    for d in &spec.dirs {
        w.add_directory(*d, SimpleFileOptions::default()).unwrap();
    }
    for (name, data) in &spec.files {
        w.start_file(*name, opts).unwrap();
        w.write_all(data).unwrap();
    }
    for (name, target) in &spec.links {
        w.add_symlink(*name, *target, SimpleFileOptions::default()).unwrap();
    }
    w.finish().unwrap();
}

/// Every regular file under `root`, relative, sorted.
pub fn tree(root: &Path) -> Vec<String> {
    let mut out = vec![];
    let mut stack = vec![root.to_path_buf()];
    while let Some(p) = stack.pop() {
        for e in fs::read_dir(&p).unwrap() {
            let e = e.unwrap();
            let ft = e.file_type().unwrap();
            let rel = e.path().strip_prefix(root).unwrap().to_string_lossy().into_owned();
            if ft.is_dir() {
                stack.push(e.path());
            } else if ft.is_symlink() {
                out.push(format!("{rel}@"));
            } else {
                out.push(rel);
            }
        }
    }
    out.sort();
    out
}

pub fn tar_bytes(entries: &[(&str, &[u8])], links: &[(&str, &str)]) -> Vec<u8> {
    let mut b = tar::Builder::new(Vec::new());
    for (name, data) in entries {
        let mut h = tar::Header::new_gnu();
        h.set_size(data.len() as u64);
        h.set_mode(0o644);
        h.set_mtime(1_700_000_000);
        h.set_entry_type(tar::EntryType::Regular);
        // set_path refuses "..": write the raw name like a hostile archive would.
        let raw = h.as_old_mut();
        raw.name[..name.len()].copy_from_slice(name.as_bytes());
        h.set_cksum();
        b.append(&h, *data).unwrap();
    }
    for (name, target) in links {
        let mut h = tar::Header::new_gnu();
        h.set_size(0);
        h.set_entry_type(tar::EntryType::Symlink);
        let raw = h.as_old_mut();
        raw.name[..name.len()].copy_from_slice(name.as_bytes());
        raw.linkname[..target.len()].copy_from_slice(target.as_bytes());
        h.set_cksum();
        b.append(&h, &[][..]).unwrap();
    }
    b.into_inner().unwrap()
}
