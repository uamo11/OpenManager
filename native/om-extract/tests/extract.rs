mod common;

use common::*;
use omextract::{ExtractError, Format, Options};
use std::fs;
use std::io::Write;

#[test]
fn zip_round_trip_parallel_and_single_thread() {
    let dir = tmp("zip-rt");
    let src = dir.join("a.zip");
    let mut spec = ZipSpec::new();
    let names: Vec<String> = (0..300).map(|i| format!("d{}/sub{}/f{i}.bin", i % 7, i % 3)).collect();
    for (i, n) in names.iter().enumerate() {
        spec.files.push((n.as_str(), noise(i * 97 % 20_000, i as u64)));
    }
    spec.files.push(("big.bin", noise(3_000_000, 9)));
    spec.dirs.push("empty/");
    make_zip(&src, &spec);
    for threads in [1, 4] {
        let out = dir.join(format!("out{threads}"));
        let r = run(&src, &out, &Options { threads, ..Default::default() }).unwrap();
        assert_eq!(r.format, Some(Format::Zip));
        assert_eq!(r.files, 301);
        assert_eq!(r.unsafe_skipped, 0);
        for (n, data) in &spec.files {
            assert_eq!(&fs::read(out.join(n)).unwrap(), data, "{n} with {threads} threads");
        }
        assert!(out.join("empty").is_dir());
    }
}

#[test]
fn zip_slip_names_are_never_written() {
    let dir = tmp("zip-slip");
    let src = dir.join("evil.zip");
    let mut spec = ZipSpec::new();
    spec.files = vec![
        ("../../evil.txt", b"x".to_vec()),
        ("/abs.txt", b"x".to_vec()),
        ("ok/../../../up.txt", b"x".to_vec()),
        ("..\\..\\win.txt", b"x".to_vec()),
        ("good/file.txt", b"good".to_vec()),
    ];
    make_zip(&src, &spec);
    let out = dir.join("deep/a/b/out");
    let r = run(&src, &out, &Options::default()).unwrap();
    assert_eq!(r.unsafe_skipped, 4);
    assert_eq!(tree(&out), vec!["good/file.txt"]);
    // Nothing landed next to or above the destination.
    assert_eq!(tree(&dir), vec!["deep/a/b/out/good/file.txt", "evil.zip"]);
}

#[test]
fn symlinks_leaving_the_destination_are_refused() {
    let dir = tmp("zip-links");
    let src = dir.join("links.zip");
    let mut spec = ZipSpec::new();
    spec.files = vec![("sub/f.txt", b"inside".to_vec()), ("escape/pwn.txt", b"p".to_vec())];
    spec.links = vec![
        ("escape", "../../outside"),   // lexical escape (and its name is a folder already)
        ("abs", "/etc/passwd"),        // absolute
        ("ok", "sub/f.txt"),           // fine
        ("s1", "sub"),                 // fine
        ("sub/s2", ".."),              // fine: points at the destination itself
        ("chain", "s1/s2/../.."),      // lexically fine, really the parent of the destination
    ];
    make_zip(&src, &spec);
    let out = dir.join("out");
    let r = run(&src, &out, &Options::default()).unwrap();
    assert_eq!(fs::read(out.join("ok")).unwrap(), b"inside");
    assert!(fs::symlink_metadata(out.join("abs")).is_err());
    assert!(fs::symlink_metadata(out.join("chain")).is_err(), "a link resolving outside must be removed");
    assert_eq!(fs::read(out.join("escape/pwn.txt")).unwrap(), b"p");
    assert_eq!(r.symlinks, 3); // ok, s1, sub/s2
    assert_eq!(r.unsafe_skipped, 3); // escape, abs, chain
    assert!(!dir.join("outside").exists());
}

#[test]
fn tar_formats_round_trip_and_refuse_slip() {
    let dir = tmp("tars");
    let big = noise(1_500_000, 3);
    let raw = tar_bytes(
        &[("a/one.txt", b"one"), ("a/b/two.bin", &big), ("../../evil", b"e"), ("/abs", b"e")],
        &[("a/l", "one.txt"), ("bad", "../../../etc")],
    );
    let gz = {
        let mut e = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::fast());
        e.write_all(&raw).unwrap();
        e.finish().unwrap()
    };
    let bz = {
        let mut e = bzip2::write::BzEncoder::new(Vec::new(), bzip2::Compression::fast());
        e.write_all(&raw).unwrap();
        e.finish().unwrap()
    };
    let xz = {
        let mut w = lzma_rust2::XzWriter::new(Vec::new(), lzma_rust2::XzOptions::with_preset(1)).unwrap();
        w.write_all(&raw).unwrap();
        w.finish().unwrap()
    };
    let zst = ruzstd::encoding::compress_to_vec(&raw[..], ruzstd::encoding::CompressionLevel::Fastest);
    for (name, bytes, format) in [
        ("t.tar", raw.clone(), Format::Tar),
        ("t.tgz", gz, Format::TarGz),
        ("t.tbz2", bz, Format::TarBz2),
        ("t.txz", xz, Format::TarXz),
        ("t.tzst", zst, Format::TarZst),
    ] {
        let src = dir.join(name);
        fs::write(&src, &bytes).unwrap();
        let out = dir.join(format!("out-{name}"));
        let r = run(&src, &out, &Options::default()).unwrap_or_else(|e| panic!("{name}: {e:?}"));
        assert_eq!(r.format, Some(format), "{name}");
        assert_eq!(fs::read(out.join("a/one.txt")).unwrap(), b"one");
        assert_eq!(fs::read(out.join("a/b/two.bin")).unwrap(), big);
        assert_eq!(fs::read(out.join("a/l")).unwrap(), b"one", "{name}: inner link");
        assert_eq!(r.unsafe_skipped, 3, "{name}");
        assert_eq!(tree(&out), vec!["a/b/two.bin", "a/l@", "a/one.txt"], "{name}");
    }
    assert!(!dir.parent().unwrap().join("evil").exists());
}

#[test]
fn seven_zip_round_trip() {
    let dir = tmp("7z");
    let srcdir = dir.join("src");
    fs::create_dir_all(srcdir.join("x/y")).unwrap();
    let big = noise(2_000_000, 5);
    fs::write(srcdir.join("x/y/big.bin"), &big).unwrap();
    fs::write(srcdir.join("x/small.txt"), b"hello").unwrap();
    let src = dir.join("a.7z");
    sevenz_rust2::compress_to_path(&srcdir, &src).unwrap();
    let out = dir.join("out");
    let r = run(&src, &out, &Options::default()).unwrap();
    assert_eq!(r.format, Some(Format::SevenZ));
    assert_eq!(fs::read(out.join("x/y/big.bin")).unwrap(), big);
    assert_eq!(fs::read(out.join("x/small.txt")).unwrap(), b"hello");
}

#[test]
fn passwords() {
    let dir = tmp("pw");
    let src = dir.join("p.zip");
    let mut spec = ZipSpec::new();
    spec.files = vec![("secret.txt", b"top secret".to_vec())];
    spec.password = Some("hunter2");
    make_zip(&src, &spec);
    let out = dir.join("out");
    assert!(matches!(run(&src, &out, &Options::default()), Err(ExtractError::PasswordRequired)));
    assert!(!out.exists(), "nothing is made when a password is missing");
    let wrong = Options { password: Some("nope".into()), ..Default::default() };
    assert!(matches!(run(&src, &out, &wrong), Err(ExtractError::WrongPassword)));
    assert!(!out.exists());
    let right = Options { password: Some("hunter2".into()), ..Default::default() };
    run(&src, &out, &right).unwrap();
    assert_eq!(fs::read(out.join("secret.txt")).unwrap(), b"top secret");
}

#[test]
fn corrupt_and_truncated_archives_fail_without_panicking() {
    let dir = tmp("corrupt");
    let src = dir.join("ok.zip");
    let mut spec = ZipSpec::new();
    spec.files = (0..20).map(|i| (Box::leak(format!("f{i}").into_boxed_str()) as &str, noise(50_000, i))).collect();
    spec.stored = true;
    make_zip(&src, &spec);
    let bytes = fs::read(&src).unwrap();

    // Cut in half: no central directory.
    let cut = dir.join("cut.zip");
    fs::write(&cut, &bytes[..bytes.len() / 2]).unwrap();
    let r = run(&cut, &dir.join("out-cut"), &Options::default());
    assert!(matches!(r, Err(ExtractError::Corrupt(_))), "{r:?}");

    // One flipped byte in a stored file: its CRC fails.
    let mut flipped = bytes.clone();
    flipped[200] ^= 0xFF;
    let bad = dir.join("crc.zip");
    fs::write(&bad, &flipped).unwrap();
    let r = run(&bad, &dir.join("out-crc"), &Options::default());
    assert!(matches!(r, Err(ExtractError::Corrupt(_))), "{r:?}");

    // A truncated tar.gz.
    let raw = tar_bytes(&[("x.bin", &noise(400_000, 1))], &[]);
    let mut e = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::fast());
    e.write_all(&raw).unwrap();
    let gz = e.finish().unwrap();
    let tgz = dir.join("cut.tgz");
    fs::write(&tgz, &gz[..gz.len() * 2 / 3]).unwrap();
    let r = run(&tgz, &dir.join("out-tgz"), &Options::default());
    assert!(matches!(r, Err(ExtractError::Corrupt(_))), "{r:?}");

    // Not an archive at all.
    let junk = dir.join("junk.zip");
    fs::write(&junk, noise(10_000, 2)).unwrap();
    assert!(matches!(run(&junk, &dir.join("out-junk"), &Options::default()), Err(ExtractError::Unsupported(_))));
}

#[test]
fn free_space_is_checked_before_writing() {
    let dir = tmp("space");
    let src = dir.join("huge.zip");
    let mut spec = ZipSpec::new();
    spec.files = (0..2000).map(|i| (Box::leak(format!("f{i}").into_boxed_str()) as &str, b"x".to_vec())).collect();
    spec.stored = true;
    make_zip(&src, &spec);
    // Make every central directory entry claim ~4 GB: 2000 of them ask for 8 TB.
    let mut bytes = fs::read(&src).unwrap();
    let mut i = 0;
    while i + 46 <= bytes.len() {
        if &bytes[i..i + 4] == b"PK\x01\x02" {
            bytes[i + 24..i + 28].copy_from_slice(&0xF000_0000u32.to_le_bytes());
            i += 46;
        } else {
            i += 1;
        }
    }
    fs::write(&src, &bytes).unwrap();
    let out = dir.join("out");
    match run(&src, &out, &Options::default()) {
        Err(ExtractError::NoSpace { need, free }) => assert!(need > free),
        other => panic!("{other:?}"),
    }
    assert!(!out.exists());
}

#[test]
fn an_existing_destination_with_files_is_refused() {
    let dir = tmp("exists");
    let src = dir.join("a.zip");
    let mut spec = ZipSpec::new();
    spec.files = vec![("a.txt", b"a".to_vec())];
    make_zip(&src, &spec);
    let out = dir.join("out");
    fs::create_dir_all(&out).unwrap();
    fs::write(out.join("mine.txt"), b"keep").unwrap();
    assert!(matches!(run(&src, &out, &Options::default()), Err(ExtractError::DestExists)));
    assert_eq!(fs::read(out.join("mine.txt")).unwrap(), b"keep");
}
