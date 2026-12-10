use crate::util;
use std::ffi::OsString;
use std::io::{BufRead, BufReader, Read, Write};

/// `-5` is the old way of writing `-n 5`.
pub fn legacy_count(args: &[OsString]) -> Vec<OsString> {
    args.iter()
        .map(|a| {
            let s = a.to_string_lossy();
            if s.len() > 1 && s.starts_with('-') && s[1..].chars().all(|c| c.is_ascii_digit()) {
                OsString::from(format!("-n{}", &s[1..]))
            } else {
                a.clone()
            }
        })
        .collect()
}

/// head [-n LINES] [-c BYTES] [-q|-v] [FILE...]
pub fn main(args: &[OsString]) -> i32 {
    let args = legacy_count(&args[1..]);
    let p = match util::parse(&args, &["n", "c", "lines", "bytes"]) {
        Ok(p) => p,
        Err(e) => {
            eprintln!("head: {e}");
            return 2;
        }
    };
    let bytes = p.value("c").or(p.value("bytes")).map(|v| util::parse_size(v));
    let lines = p.value("n").or(p.value("lines")).map(|v| v.parse::<u64>().ok());
    if matches!(bytes, Some(None)) || matches!(lines, Some(None)) {
        eprintln!("head: invalid number");
        return 2;
    }
    let mut files = p.operands.clone();
    if files.is_empty() {
        files.push(OsString::from("-"));
    }
    let headers = (files.len() > 1 && !p.has("q")) || p.has("v");
    let mut out = util::stdout();
    let mut status = 0;
    for (i, file) in files.iter().enumerate() {
        let input = match util::open_input(file) {
            Ok(i) => i,
            Err(e) => {
                eprintln!("head: {}: {}", file.to_string_lossy(), util::io_err(&e));
                status = 1;
                continue;
            }
        };
        if headers {
            let _ = writeln!(out, "{}==> {} <==", if i > 0 { "\n" } else { "" }, file.to_string_lossy());
        }
        let result = match bytes {
            Some(Some(n)) => std::io::copy(&mut input.take(n), &mut out).map(|_| ()),
            _ => {
                let max = lines.flatten().unwrap_or(10);
                let mut reader = BufReader::new(input);
                let mut line = Vec::new();
                let mut count = 0;
                let mut r = Ok(());
                while count < max {
                    line.clear();
                    match reader.read_until(b'\n', &mut line) {
                        Ok(0) => break,
                        Ok(_) => {
                            if out.write_all(&line).is_err() {
                                break;
                            }
                            count += 1;
                        }
                        Err(e) => {
                            r = Err(e);
                            break;
                        }
                    }
                }
                r
            }
        };
        if let Err(e) = result {
            eprintln!("head: {}: {}", file.to_string_lossy(), util::io_err(&e));
            status = 1;
        }
    }
    status.max(util::finish(out))
}
