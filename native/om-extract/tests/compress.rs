mod common;

use common::*;
use omextract::compress::{compress_zip, CompressOptions};
use omextract::{ExtractError, Progress};
use std::fs;
use std::io::Read;
use std::sync::atomic::AtomicBool;

fn text(len: usize, seed: u64) -> Vec<u8> {
    let words = ["open", "manager", "zip", "level", "deflate", "rust", "panel", "archive"];
    let n = noise(len / 4, seed);
    let mut out = Vec::with_capacity(len + 16);
    let mut i = 0;
    while out.len() < len {
        out.extend_from_slice(words[(n[i % n.len()] % 8) as usize].as_bytes());
        out.push(if i % 11 == 0 { b'\n' } else { b' ' });
        i += 1;
    }
    out
}

fn tree(name: &str) -> std::path::PathBuf {
    let dir = tmp(name);
    let src = dir.join("src");
    fs::create_dir_all(src.join("nested/deeper")).unwrap();
    fs::create_dir_all(src.join("empty")).unwrap();
    for i in 0..6 {
        fs::write(src.join(format!("text{i}.txt")), text(1_500_000 + i * 1000, i as u64)).unwrap();
    }
    fs::write(src.join("nested/rand.bin"), noise(700_000, 9)).unwrap();
    for i in 0..40 {
        fs::write(src.join(format!("nested/deeper/small{i}.txt")), format!("file {i}\n")).unwrap();
    }
    dir
}

fn contents(zip: &std::path::Path) -> Vec<(String, bool, Vec<u8>, zip::CompressionMethod)> {
    let mut a = zip::ZipArchive::new(fs::File::open(zip).unwrap()).unwrap();
    let mut out = Vec::new();
    for i in 0..a.len() {
        let mut f = a.by_index(i).unwrap();
        let mut data = Vec::new();
        f.read_to_end(&mut data).unwrap();
        out.push((f.name().unwrap().to_string(), f.is_dir(), data, f.compression()));
    }
    out.sort_by(|x, y| x.0.cmp(&y.0));
    out
}

fn make(src: &std::path::Path, dest: &std::path::Path, threads: usize, level: i32) -> omextract::compress::CompressReport {
    let progress = Progress::default();
    let cancel = AtomicBool::new(false);
    compress_zip(&[src.to_path_buf()], dest, &CompressOptions { threads, level }, &progress, &cancel, &mut |_| true).unwrap()
}

#[test]
fn parallel_zip_has_the_same_entries_as_a_single_thread_one() {
    let dir = tree("zip_par");
    let src = dir.join("src");
    let one = dir.join("one.zip");
    let four = dir.join("four.zip");
    let r1 = make(&src, &one, 1, -1);
    let r4 = make(&src, &four, 4, -1);
    assert_eq!(r1.files, 47);
    assert_eq!(r4.parts, 4, "used four parts: {r4:?}");
    assert_eq!(contents(&one), contents(&four));
    let entries = contents(&four);
    let text0 = entries.iter().find(|e| e.0 == "src/text0.txt").unwrap();
    assert_eq!(text0.2, fs::read(src.join("text0.txt")).unwrap());
    assert!(entries.iter().any(|e| e.0 == "src/empty/" && e.1));
    // No part file is left behind.
    let left: Vec<_> = fs::read_dir(&dir).unwrap().filter_map(|e| e.ok()).map(|e| e.file_name()).collect();
    assert!(left.iter().all(|n| !n.to_string_lossy().ends_with(".omtmp")), "{left:?}");
    assert!(r4.bytes_out < r4.bytes_in / 2, "text compresses: {r4:?}");
}

#[test]
fn level_zero_stores_and_level_nine_is_smallest() {
    let dir = tree("zip_levels");
    let src = dir.join("src");
    let stored = make(&src, &dir.join("l0.zip"), 4, 0);
    let fast = make(&src, &dir.join("l1.zip"), 4, 1);
    let best = make(&src, &dir.join("l9.zip"), 4, 9);
    assert!(stored.bytes_out > stored.bytes_in, "{stored:?}");
    assert!(fast.bytes_out > best.bytes_out, "{fast:?} {best:?}");
    let e = contents(&dir.join("l0.zip"));
    assert!(e.iter().filter(|x| !x.1).all(|x| x.3 == zip::CompressionMethod::Stored));
}

#[test]
fn cancel_removes_the_archive_and_the_parts() {
    let dir = tree("zip_cancel");
    let src = dir.join("src");
    let dest = dir.join("c.zip");
    let progress = Progress::default();
    let cancel = AtomicBool::new(false);
    let mut ticks = 0;
    let r = compress_zip(&[src], &dest, &CompressOptions { threads: 4, level: 9 }, &progress, &cancel, &mut |_| {
        ticks += 1;
        false
    });
    assert!(matches!(r, Err(ExtractError::Cancelled)), "{r:?}");
    assert!(!dest.exists());
    let left: Vec<_> = fs::read_dir(&dir).unwrap().filter_map(|e| e.ok()).map(|e| e.file_name()).collect();
    assert!(left.iter().all(|n| !n.to_string_lossy().contains("omtmp") && n != "c.zip"), "{left:?}");
}

#[test]
fn an_existing_destination_is_refused() {
    let dir = tree("zip_exists");
    let dest = dir.join("x.zip");
    fs::write(&dest, b"keep").unwrap();
    let progress = Progress::default();
    let cancel = AtomicBool::new(false);
    let r = compress_zip(&[dir.join("src")], &dest, &CompressOptions { threads: 2, level: -1 }, &progress, &cancel, &mut |_| true);
    assert!(matches!(r, Err(ExtractError::DestExists)));
    assert_eq!(fs::read(&dest).unwrap(), b"keep");
}
