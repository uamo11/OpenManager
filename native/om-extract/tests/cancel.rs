// Its own test binary: it counts this process's open descriptors.
mod common;

use common::*;
use omextract::{extract, ExtractError, Options, Progress};
use std::fs;
use std::sync::atomic::AtomicBool;

fn open_fds() -> usize {
    fs::read_dir("/proc/self/fd").unwrap().count()
}

#[test]
fn cancel_mid_extraction_leaves_no_files_and_no_descriptors() {
    let dir = tmp("cancel");
    let src = dir.join("big.zip");
    let mut spec = ZipSpec::new();
    let names: Vec<String> = (0..40).map(|i| format!("part{i}.bin")).collect();
    for (i, n) in names.iter().enumerate() {
        spec.files.push((n.as_str(), noise(3_000_000, i as u64)));
    }
    make_zip(&src, &spec);

    for threads in [1, 4] {
        let before = open_fds();
        let out = dir.join(format!("out{threads}"));
        let progress = Progress::default();
        let cancel = AtomicBool::new(false);
        let mut ticks = 0;
        let r = extract(&src, &out, &Options { threads, ..Default::default() }, &progress, &cancel, &mut |p| {
            ticks += 1;
            // Cancel as soon as something was written.
            p.snapshot()[2] == 0
        });
        assert!(matches!(r, Err(ExtractError::Cancelled)), "{r:?}");
        assert!(ticks >= 1);
        assert!(!out.exists(), "a cancelled extraction removes what it made");
        assert_eq!(open_fds(), before, "descriptors left open after cancelling with {threads} threads");
    }

    // The same archive still extracts fully afterwards.
    let out = dir.join("full");
    let r = run(&src, &out, &Options::default()).unwrap();
    assert_eq!(r.files, 40);
}
