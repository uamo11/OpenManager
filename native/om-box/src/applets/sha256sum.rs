use crate::util;
use sha2::{Digest, Sha256};
use std::ffi::OsString;
use std::io::{BufRead, BufReader, Read, Write};

pub fn hash_reader(mut input: impl Read) -> std::io::Result<String> {
    let mut hasher = Sha256::new();
    let mut buf = vec![0u8; 128 * 1024];
    loop {
        let n = input.read(&mut buf)?;
        if n == 0 {
            break;
        }
        hasher.update(&buf[..n]);
    }
    Ok(hasher.finalize().iter().map(|b| format!("{b:02x}")).collect())
}

/// sha256sum [-c] [-b] [--status] [-q] [FILE...]
pub fn main(args: &[OsString]) -> i32 {
    let p = match util::parse(&args[1..], &[]) {
        Ok(p) => p,
        Err(e) => {
            eprintln!("sha256sum: {e}");
            return 2;
        }
    };
    let mut files = p.operands.clone();
    if files.is_empty() {
        files.push(OsString::from("-"));
    }
    let mut out = util::stdout();
    let mut status = 0;
    if p.has_any(&["c", "check"]) {
        let quiet = p.has_any(&["q", "quiet"]);
        let silent = p.has("status");
        let mut failed = 0;
        for list in &files {
            let input = match util::open_input(list) {
                Ok(i) => i,
                Err(e) => {
                    eprintln!("sha256sum: {}: {}", list.to_string_lossy(), util::io_err(&e));
                    status = 1;
                    continue;
                }
            };
            for line in BufReader::new(input).lines().map_while(Result::ok) {
                let line = line.trim_end();
                if line.len() < 66 {
                    continue;
                }
                let (hash, rest) = line.split_at(64);
                let name = rest.trim_start_matches([' ', '*']);
                let ok = std::fs::File::open(name)
                    .and_then(hash_reader)
                    .map(|h| h.eq_ignore_ascii_case(hash))
                    .unwrap_or(false);
                if !ok {
                    failed += 1;
                }
                if !silent && (!ok || !quiet) {
                    let _ = writeln!(out, "{name}: {}", if ok { "OK" } else { "FAILED" });
                }
            }
        }
        if failed > 0 {
            let _ = out.flush();
            if !silent {
                eprintln!("sha256sum: WARNING: {failed} computed checksum{} did NOT match", if failed == 1 { "" } else { "s" });
            }
            status = 1;
        }
        return status.max(util::finish(out));
    }
    for file in &files {
        match util::open_input(file).and_then(hash_reader) {
            Ok(hash) => {
                let _ = writeln!(out, "{hash}  {}", file.to_string_lossy());
            }
            Err(e) => {
                eprintln!("sha256sum: {}: {}", file.to_string_lossy(), util::io_err(&e));
                status = 1;
            }
        }
    }
    status.max(util::finish(out))
}

#[cfg(test)]
mod tests {
    #[test]
    fn known_hash() {
        assert_eq!(
            super::hash_reader(&b"abc"[..]).unwrap(),
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
    }
}
