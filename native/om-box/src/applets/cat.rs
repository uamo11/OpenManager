use crate::util;
use std::ffi::OsString;
use std::io::{BufRead, BufReader, Read, Write};

/// cat [-n] [-b] [FILE...]
pub fn main(args: &[OsString]) -> i32 {
    let p = match util::parse(&args[1..], &[]) {
        Ok(p) => p,
        Err(e) => {
            eprintln!("cat: {e}");
            return 2;
        }
    };
    let number = p.has("n") || p.has("number");
    let number_nonblank = p.has("b") || p.has("number-nonblank");
    let mut files = p.operands.clone();
    if files.is_empty() {
        files.push(OsString::from("-"));
    }
    let mut out = util::stdout();
    let mut status = 0;
    let mut line_no = 0u64;
    for file in &files {
        let input = match util::open_input(file) {
            Ok(i) => i,
            Err(e) => {
                eprintln!("cat: {}: {}", file.to_string_lossy(), util::io_err(&e));
                status = 1;
                continue;
            }
        };
        let result = if number || number_nonblank {
            let mut reader = BufReader::new(input);
            let mut line = Vec::new();
            loop {
                line.clear();
                match reader.read_until(b'\n', &mut line) {
                    Ok(0) => break Ok(()),
                    Ok(_) => {
                        let blank = line == b"\n";
                        if number_nonblank && blank {
                            if out.write_all(&line).is_err() {
                                break Ok(());
                            }
                            continue;
                        }
                        line_no += 1;
                        if write!(out, "{line_no:6}\t").and_then(|_| out.write_all(&line)).is_err() {
                            break Ok(());
                        }
                    }
                    Err(e) => break Err(e),
                }
            }
        } else {
            copy(input, &mut out)
        };
        if let Err(e) = result {
            eprintln!("cat: {}: {}", file.to_string_lossy(), util::io_err(&e));
            status = 1;
        }
    }
    status.max(util::finish(out))
}

fn copy(mut input: Box<dyn Read>, out: &mut impl Write) -> std::io::Result<()> {
    let mut buf = vec![0u8; 64 * 1024];
    loop {
        let n = input.read(&mut buf)?;
        if n == 0 {
            return Ok(());
        }
        out.write_all(&buf[..n])?;
    }
}
