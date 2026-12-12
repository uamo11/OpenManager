//! .om4 round trips, random-range reads, tampering, truncation, wrong keys, other vaults,
//! renaming and password changes.

use omvault::{is_om4, KdfParams, Session, VaultError, CHUNK};
use std::fs;
use std::path::PathBuf;
use std::sync::atomic::AtomicBool;

// Light Argon2 for tests (the app uses the 64 MiB default).
const FAST: KdfParams = KdfParams { m_kib: 64, t: 1, p: 1 };

fn dir(name: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("om-vault-test-{name}-{}", std::process::id()));
    let _ = fs::remove_dir_all(&d);
    fs::create_dir_all(&d).unwrap();
    d
}

fn noise(n: usize, seed: u64) -> Vec<u8> {
    let mut x = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
    (0..n)
        .map(|_| {
            x ^= x << 13;
            x ^= x >> 7;
            x ^= x << 17;
            x as u8
        })
        .collect()
}

fn no_progress(_: u64, _: u64) -> bool {
    true
}

#[test]
fn round_trip_and_random_ranges() {
    let d = dir("rt");
    let cfg = d.join("vault.cfg");
    let s = Session::create(&cfg, b"correct horse", FAST).unwrap();
    for (i, size) in [0usize, 1, CHUNK - 1, CHUNK, CHUNK + 1, 3 * CHUNK + 12345].into_iter().enumerate() {
        let data = noise(size, i as u64);
        let src = d.join(format!("v{i}.mp4"));
        fs::write(&src, &data).unwrap();
        let dst = d.join(format!("x{i}.om4"));
        let thumb = if i % 2 == 0 { Some(&b"JPEGDATA"[..]) } else { None };
        s.encrypt_file(&src, &dst, r#"{"name":"v.mp4"}"#, thumb, &AtomicBool::new(false), &mut no_progress).unwrap();
        assert!(is_om4(&dst));
        // No plain bytes of a big file in the output.
        if size > 1000 {
            let enc = fs::read(&dst).unwrap();
            assert!(!enc.windows(64).any(|w| w == &data[500..564]));
        }
        let f = s.open_file(&dst).unwrap();
        assert_eq!(f.size(), size as u64);
        assert_eq!(f.meta(), r#"{"name":"v.mp4"}"#);
        assert_eq!(f.thumbnail().unwrap().map(|t| t.to_vec()), thumb.map(|t| t.to_vec()));
        // Whole file in odd pieces, then random seeks.
        let mut back = Vec::new();
        let mut buf = vec![0u8; 7777];
        loop {
            let n = f.read_at(back.len() as u64, &mut buf).unwrap();
            if n == 0 {
                break;
            }
            back.extend_from_slice(&buf[..n]);
        }
        assert_eq!(back, data, "size {size}");
        for k in 0..50u64 {
            if size == 0 {
                break;
            }
            let off = (k * 7919 * 13) % size as u64;
            let mut b = vec![0u8; 100_000];
            let n = f.read_at(off, &mut b).unwrap();
            assert_eq!(&b[..n], &data[off as usize..off as usize + n]);
        }
        // Export.
        let out = d.join(format!("e{i}.mp4"));
        f.export(&out, &AtomicBool::new(false), &mut no_progress).unwrap();
        assert_eq!(fs::read(&out).unwrap(), data);
    }
}

#[test]
fn tampering_truncation_and_keys() {
    let d = dir("tamper");
    let cfg = d.join("vault.cfg");
    let s = Session::create(&cfg, b"1234", FAST).unwrap();
    let data = noise(5 * CHUNK + 99, 9);
    fs::write(d.join("a.mp4"), &data).unwrap();
    let om4 = d.join("a.om4");
    s.encrypt_file(&d.join("a.mp4"), &om4, "{}", None, &AtomicBool::new(false), &mut no_progress).unwrap();
    let good = fs::read(&om4).unwrap();

    // A flipped bit in chunk 2 fails that chunk only.
    let mut bad = good.clone();
    let at = good.len() - (CHUNK + 16) * 3 - 99 - 16 + 10;
    bad[at] ^= 1;
    fs::write(&om4, &bad).unwrap();
    let f = s.open_file(&om4).unwrap();
    let mut b = vec![0u8; 10];
    assert!(f.read_at(0, &mut b).is_ok());
    assert!(matches!(f.read_at(2 * CHUNK as u64 + 5, &mut b), Err(VaultError::Corrupt(_))));
    drop(f);

    // Header changes (the size) and truncation are refused at open.
    let mut bad = good.clone();
    bad[76] ^= 1;
    fs::write(&om4, &bad).unwrap();
    assert!(s.open_file(&om4).is_err());
    fs::write(&om4, &good[..good.len() - 16]).unwrap();
    assert!(matches!(s.open_file(&om4), Err(VaultError::Corrupt(_))));
    fs::write(&om4, &good).unwrap();

    // Wrong password, right password, password change.
    assert!(matches!(Session::unlock(&cfg, b"0000"), Err(VaultError::WrongSecret)));
    let s2 = Session::unlock(&cfg, b"1234").unwrap();
    s2.open_file(&om4).unwrap();
    s2.change_secret(&cfg, b"new pin").unwrap();
    assert!(Session::unlock(&cfg, b"1234").is_err());
    let s3 = Session::unlock(&cfg, b"new pin").unwrap();
    assert_eq!(s3.open_file(&om4).unwrap().size(), data.len() as u64);

    // Fingerprint path: the right master key works, any other is refused.
    let mk = *s3.master_key();
    Session::from_master_key(&cfg, &mk).unwrap().open_file(&om4).unwrap();
    let mut wrong = mk;
    wrong[0] ^= 1;
    assert!(matches!(Session::from_master_key(&cfg, &wrong), Err(VaultError::WrongSecret)));

    // A file of another vault.
    let other = Session::create(&d.join("other.cfg"), b"1234", FAST).unwrap();
    assert!(matches!(other.open_file(&om4), Err(VaultError::OtherVault)));
}

#[test]
fn rename_cancel_and_existing() {
    let d = dir("rename");
    let s = Session::create(&d.join("vault.cfg"), b"pw", FAST).unwrap();
    let data = noise(200_000, 3);
    fs::write(d.join("a.mp4"), &data).unwrap();
    let om4 = d.join("a.om4");
    s.encrypt_file(&d.join("a.mp4"), &om4, r#"{"name":"old.mp4"}"#, Some(b"t"), &AtomicBool::new(false), &mut no_progress).unwrap();
    s.rewrite_meta(&om4, r#"{"name":"nuevo nombre 名字.mp4"}"#).unwrap();
    let f = s.open_file(&om4).unwrap();
    assert_eq!(f.meta(), r#"{"name":"nuevo nombre 名字.mp4"}"#);
    assert_eq!(f.thumbnail().unwrap().unwrap().as_slice(), b"t");
    // A new thumbnail goes in the old one's place, padded; the video still reads back.
    drop(f);
    let old_thumb = vec![7u8; 500];
    let om4b = d.join("t.om4");
    s.encrypt_file(&d.join("a.mp4"), &om4b, "{}", Some(&old_thumb), &AtomicBool::new(false), &mut no_progress).unwrap();
    assert_eq!(s.thumb_room(&om4b).unwrap(), 500);
    // Bigger than the room: kept next to it in .thumbs/, read first, the video untouched.
    let big = vec![9u8; 40_000];
    s.rewrite_thumb(&om4b, &big).unwrap();
    let side = omvault::thumb_sidecar(&om4b);
    assert!(side.ends_with(".thumbs/t.om4"));
    assert!(side.exists());
    assert_eq!(s.open_file(&om4b).unwrap().thumbnail().unwrap().unwrap().as_slice(), &big[..]);
    // It opens only with its own file: copied next to another one, that file's own is read.
    fs::copy(&side, omvault::thumb_sidecar(&om4)).unwrap();
    assert_eq!(s.open_file(&om4).unwrap().thumbnail().unwrap().unwrap().as_slice(), b"t");
    fs::remove_file(omvault::thumb_sidecar(&om4)).unwrap();
    // Tampered: the one inside is read.
    let mut bad = fs::read(&side).unwrap();
    let last = bad.len() - 1;
    bad[last] ^= 1;
    fs::write(&side, &bad).unwrap();
    assert_eq!(s.open_file(&om4b).unwrap().thumbnail().unwrap().unwrap().as_slice(), &old_thumb[..]);
    // One that fits goes back inside and the one next to it is removed.
    s.rewrite_thumb(&om4b, b"new jpeg").unwrap();
    assert!(!side.exists());
    let fb = s.open_file(&om4b).unwrap();
    let t = fb.thumbnail().unwrap().unwrap();
    assert_eq!(t.len(), 500);
    assert_eq!(&t[..8], b"new jpeg");
    assert!(t[8..].iter().all(|&b| b == 0));
    let mut back = vec![0u8; data.len()];
    assert_eq!(fb.read_at(0, &mut back).unwrap(), data.len());
    assert_eq!(back, data);
    assert_eq!(s.thumb_room(&om4).unwrap(), 1);
    let f = s.open_file(&om4).unwrap();
    let mut all = vec![0u8; data.len()];
    assert_eq!(f.read_at(0, &mut all).unwrap(), data.len());
    assert_eq!(all, data);
    // Existing destination, cancelled encryption: nothing left behind.
    assert!(matches!(
        s.encrypt_file(&d.join("a.mp4"), &om4, "{}", None, &AtomicBool::new(false), &mut no_progress),
        Err(VaultError::Exists)
    ));
    let big = noise(40 * CHUNK, 4);
    fs::write(d.join("b.mp4"), &big).unwrap();
    let r = s.encrypt_file(&d.join("b.mp4"), &d.join("b.om4"), "{}", None, &AtomicBool::new(false), &mut |_, _| false);
    assert!(matches!(r, Err(VaultError::Cancelled)));
    assert!(!d.join("b.om4").exists() && !d.join("b.om4.part").exists());
    assert!(Session::create(&d.join("vault.cfg"), b"x", FAST).is_err());
}
