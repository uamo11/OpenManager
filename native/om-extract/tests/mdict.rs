//! MDict (.mdx/.mdd): dictionaries made by the reference writemdict.py (versions 1.2 and 2.0,
//! UTF-8, UTF-16, GBK, encrypted keyword index) unpack exactly, and what `pack` writes unpacks
//! back to the same entries and files.
mod common;

use common::*;
use omextract::mdict::{pack, Dict, Kind};
use omextract::{detect, ExtractError, Format, Options};
use std::fs;
use std::path::{Path, PathBuf};
use std::sync::atomic::AtomicBool;

fn fixture(name: &str) -> PathBuf {
    Path::new(env!("CARGO_MANIFEST_DIR")).join("tests/data/mdict").join(name)
}

/// (keyword, definition) pairs of an unpacked .txt, in file order.
fn entries(txt: &Path) -> Vec<(String, String)> {
    let text = fs::read_to_string(txt).unwrap();
    let mut out = Vec::new();
    for chunk in text.split("\r\n</>\r\n").filter(|c| !c.is_empty()) {
        let (k, v) = chunk.split_once("\r\n").unwrap();
        out.push((k.to_string(), v.to_string()));
    }
    out
}

fn expected() -> Vec<(String, String)> {
    let mut v = vec![
        ("apple".to_string(), "<b>apple</b> 中文".to_string()),
        ("中文".to_string(), "漢字 释义".to_string()),
        ("@link".to_string(), "@@@LINK=apple".to_string()),
    ];
    for i in 0..300 {
        v.push((format!("word{i:03}"), format!("definition {i} ").repeat(5) + "词"));
    }
    v.sort();
    v
}

#[test]
fn reference_dictionaries_unpack_exactly() {
    for (name, title) in [
        ("v2.0-utf8.mdx", "Fixture <utf8>"),
        ("v1.2-gbk.mdx", "Fixture <gbk>"),
        ("v2.0-utf16-enc.mdx", "Fixture <utf16>"),
        ("v2.0-gbk-enc.mdx", "Fixture <gbk>"),
    ] {
        let src = fixture(name);
        assert_eq!(detect(&src).unwrap(), Some(Format::Mdx), "{name}");
        let dir = tmp(&format!("mdx-{name}"));
        let dest = dir.join("out");
        let r = run(&src, &dest, &Options::default()).unwrap_or_else(|e| panic!("{name}: {e:?}"));
        assert_eq!(r.format, Some(Format::Mdx));
        assert_eq!(r.files, 1);
        let stem = name.trim_end_matches(".mdx");
        let mut got = entries(&dest.join(format!("{stem}.txt")));
        got.sort();
        assert_eq!(got, expected(), "{name}");
        assert_eq!(fs::read_to_string(dest.join(format!("{stem}.title.html"))).unwrap(), title);
        assert!(fs::read_to_string(dest.join(format!("{stem}.description.html"))).unwrap().starts_with("d & "));
    }
}

#[test]
fn resources_unpack_and_unsafe_keys_are_skipped() {
    for name in ["v1.2.mdd", "v2.0.mdd"] {
        let src = fixture(name);
        assert_eq!(detect(&src).unwrap(), Some(Format::Mdd));
        let dir = tmp(&format!("mdd-{name}"));
        let dest = dir.join("out");
        let r = run(&src, &dest, &Options::default()).unwrap();
        assert_eq!(r.files, 3, "{name}");
        assert_eq!(r.unsafe_skipped, 1, "\\..\\..\\evil.txt must not be written");
        assert_eq!(fs::read(dest.join("img/a.png")).unwrap(), (0..=255u8).collect::<Vec<_>>().repeat(20));
        assert_eq!(fs::read(dest.join("css/s.css")).unwrap(), b"body{color:red}");
        assert_eq!(fs::read(dest.join("b.txt")).unwrap(), b"hi");
        assert!(!dir.join("evil.txt").exists() && !dest.parent().unwrap().parent().unwrap().join("evil.txt").exists());
    }
}

#[test]
fn packed_dictionaries_unpack_to_the_same_entries() {
    let dir = tmp("mdict-pack");
    // Source text: CRLF and LF lines, a BOM, blank lines between entries, a multi-line entry.
    let mut src = String::from("\u{feff}");
    let mut want = Vec::new();
    for i in 0..5000 {
        let def = format!("<p>{i}</p>") + &"定义 ".repeat(i % 40);
        src.push_str(&format!("key{i}\r\n{def}\r\n</>\r\n"));
        want.push((format!("key{i}"), def));
    }
    src.push_str("\nmulti\n<div>\nline two\n</div>\n</>\n");
    want.push(("multi".into(), "<div>\nline two\n</div>".into()));
    fs::write(dir.join("dict.txt"), &src).unwrap();
    fs::write(dir.join("dict.title.html"), "My \"Dict\" & co").unwrap();
    let cancel = AtomicBool::new(false);
    let mdx = dir.join("dict.mdx");
    let r = pack(&[dir.join("dict.txt")], &mdx, &cancel, &mut |_, _| true).unwrap();
    assert_eq!(r.entries, 5001);
    let d = Dict::open(&mdx).unwrap();
    assert_eq!(d.kind(), Kind::Mdx);
    assert_eq!(d.header.get("Title"), Some("My \"Dict\" & co"));
    let out = dir.join("unpacked");
    run(&mdx, &out, &Options::default()).unwrap();
    let mut got = entries(&out.join("dict.txt"));
    got.sort();
    want.sort();
    assert_eq!(got, want);
    // Existing destination: refused, nothing overwritten.
    assert!(matches!(pack(&[dir.join("dict.txt")], &mdx, &cancel, &mut |_, _| true), Err(ExtractError::DestExists)));

    // .mdd from files and folders, with a resource far larger than a block.
    let res = dir.join("res");
    fs::create_dir_all(res.join("img/deep")).unwrap();
    fs::write(res.join("img/deep/big.bin"), noise(3_000_000, 7)).unwrap();
    fs::write(res.join("style.css"), "p{}").unwrap();
    for i in 0..200 {
        fs::write(res.join(format!("img/s{i}.png")), noise(700 + i, i as u64)).unwrap();
    }
    let mdd = dir.join("dict.mdd");
    let sources = vec![res.join("img"), res.join("style.css")];
    let r = pack(&sources, &mdd, &cancel, &mut |_, _| true).unwrap();
    assert_eq!(r.entries, 202);
    let out = dir.join("unpacked-mdd");
    let rep = run(&mdd, &out, &Options::default()).unwrap();
    assert_eq!(rep.files, 202);
    assert_eq!(fs::read(out.join("img/deep/big.bin")).unwrap(), noise(3_000_000, 7));
    assert_eq!(fs::read(out.join("img/s7.png")).unwrap(), noise(707, 7));
    assert_eq!(fs::read(out.join("style.css")).unwrap(), b"p{}");
}

#[test]
fn packing_cancelled_or_from_bad_sources_leaves_nothing() {
    let dir = tmp("mdict-cancel");
    fs::create_dir_all(dir.join("res")).unwrap();
    for i in 0..50 {
        fs::write(dir.join(format!("res/f{i}.bin")), noise(200_000, i)).unwrap();
    }
    let cancel = AtomicBool::new(true);
    let mdd = dir.join("x.mdd");
    assert!(matches!(pack(&[dir.join("res")], &mdd, &cancel, &mut |_, _| true), Err(ExtractError::Cancelled)));
    let left: Vec<_> = fs::read_dir(&dir).unwrap().map(|e| e.unwrap().file_name()).collect();
    assert_eq!(left, vec![std::ffi::OsString::from("res")], "no partial dictionary or temp file");
    let cancel = AtomicBool::new(false);
    fs::write(dir.join("empty.txt"), "no entries here").unwrap();
    assert!(pack(&[dir.join("empty.txt")], &dir.join("e.mdx"), &cancel, &mut |_, _| true).is_err());
    assert!(pack(&[dir.join("res")], &dir.join("x.zip"), &cancel, &mut |_, _| true).is_err());
    assert!(!dir.join("e.mdx").exists());
}

#[test]
fn damaged_dictionaries_fail_without_panicking() {
    let src = fs::read(fixture("v2.0-utf8.mdx")).unwrap();
    let dir = tmp("mdict-bad");
    for cut in [40usize, 400, 1500, src.len() - 10] {
        let p = dir.join(format!("cut{cut}.mdx"));
        fs::write(&p, &src[..cut]).unwrap();
        let r = run(&p, &dir.join(format!("out{cut}")), &Options::default());
        assert!(matches!(r, Err(ExtractError::Corrupt(_)) | Err(ExtractError::Unsupported(_))), "{cut}: {r:?}");
    }
    let mut flipped = src.clone();
    let n = flipped.len();
    flipped[n - 200] ^= 0x55;
    let p = dir.join("flipped.mdx");
    fs::write(&p, &flipped).unwrap();
    assert!(run(&p, &dir.join("out-flipped"), &Options::default()).is_err());
}
