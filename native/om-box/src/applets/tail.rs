use crate::util;
use std::collections::VecDeque;
use std::ffi::OsString;
use std::fs::File;
use std::io::{BufRead, BufReader, Read, Seek, SeekFrom, Write};
use std::time::Duration;

/// tail [-n [+]LINES] [-c [+]BYTES] [-f] [-q|-v] [FILE...]
pub fn main(args: &[OsString]) -> i32 {
    let args = super::head::legacy_count(&args[1..]);
    let p = match util::parse(&args, &["n", "c", "lines", "bytes", "s"]) {
        Ok(p) => p,
        Err(e) => {
            eprintln!("tail: {e}");
            return 2;
        }
    };
    let follow = p.has("f") || p.has("F") || p.has("follow");
    let (from_start, count, by_bytes) = match p.value("c").or(p.value("bytes")) {
        Some(v) => match parse_count(v) {
            Some((s, n)) => (s, n, true),
            None => {
                eprintln!("tail: invalid number of bytes: '{v}'");
                return 2;
            }
        },
        None => match p.value("n").or(p.value("lines")).map(parse_count).unwrap_or(Some((false, 10))) {
            Some((s, n)) => (s, n, false),
            None => {
                eprintln!("tail: invalid number of lines");
                return 2;
            }
        },
    };
    let mut files = p.operands.clone();
    if files.is_empty() {
        files.push(OsString::from("-"));
    }
    let headers = (files.len() > 1 && !p.has("q")) || p.has("v");
    let mut out = util::stdout();
    let mut status = 0;
    for (i, file) in files.iter().enumerate() {
        if headers {
            let _ = writeln!(out, "{}==> {} <==", if i > 0 { "\n" } else { "" }, file.to_string_lossy());
        }
        let result = if file == "-" {
            tail_stream(Box::new(std::io::stdin()), from_start, count, by_bytes, &mut out)
        } else {
            match File::open(file) {
                Ok(f) => tail_file(f, from_start, count, by_bytes, &mut out),
                Err(e) => Err(e),
            }
        };
        if let Err(e) = result {
            eprintln!("tail: {}: {}", file.to_string_lossy(), util::io_err(&e));
            status = 1;
        }
    }
    if follow && files.len() == 1 && files[0] != "-" {
        let _ = out.flush();
        return follow_file(&files[0], &mut out);
    }
    status.max(util::finish(out))
}

/// "+5" counts from the start, "5" from the end.
fn parse_count(v: &str) -> Option<(bool, u64)> {
    let (from_start, digits) = match v.strip_prefix('+') {
        Some(rest) => (true, rest),
        None => (false, v.strip_prefix('-').unwrap_or(v)),
    };
    util::parse_size(digits).map(|n| (from_start, n))
}

fn tail_stream(input: Box<dyn Read>, from_start: bool, count: u64, by_bytes: bool, out: &mut impl Write) -> std::io::Result<()> {
    let mut reader = BufReader::new(input);
    if by_bytes {
        let mut data = Vec::new();
        reader.read_to_end(&mut data)?;
        let start = if from_start {
            (count.saturating_sub(1) as usize).min(data.len())
        } else {
            data.len().saturating_sub(count as usize)
        };
        return out.write_all(&data[start..]);
    }
    let mut ring: VecDeque<Vec<u8>> = VecDeque::new();
    let mut line_no = 0u64;
    loop {
        let mut line = Vec::new();
        if reader.read_until(b'\n', &mut line)? == 0 {
            break;
        }
        line_no += 1;
        if from_start {
            if line_no >= count.max(1) {
                out.write_all(&line)?;
            }
        } else {
            ring.push_back(line);
            if ring.len() as u64 > count {
                ring.pop_front();
            }
        }
    }
    for line in ring {
        out.write_all(&line)?;
    }
    Ok(())
}

/// Regular files: read backwards from the end, so a huge log costs only its last lines.
fn tail_file(mut file: File, from_start: bool, count: u64, by_bytes: bool, out: &mut impl Write) -> std::io::Result<()> {
    let len = file.metadata()?.len();
    if from_start || !file.metadata()?.is_file() {
        return tail_stream(Box::new(file), from_start, count, by_bytes, out);
    }
    if by_bytes {
        file.seek(SeekFrom::Start(len.saturating_sub(count)))?;
        std::io::copy(&mut file, out)?;
        return Ok(());
    }
    if count == 0 {
        return Ok(());
    }
    const CHUNK: u64 = 64 * 1024;
    let mut pos = len;
    let mut newlines = 0u64;
    let mut buf = vec![0u8; CHUNK as usize];
    let mut start = 0u64;
    // A last line without '\n' still counts as a line.
    let mut skip_last = true;
    'outer: while pos > 0 {
        let size = CHUNK.min(pos);
        pos -= size;
        file.seek(SeekFrom::Start(pos))?;
        file.read_exact(&mut buf[..size as usize])?;
        for i in (0..size as usize).rev() {
            if buf[i] == b'\n' {
                if skip_last && pos + i as u64 == len - 1 {
                    skip_last = false;
                    continue;
                }
                skip_last = false;
                newlines += 1;
                if newlines == count {
                    start = pos + i as u64 + 1;
                    break 'outer;
                }
            } else {
                skip_last = false;
            }
        }
    }
    file.seek(SeekFrom::Start(start))?;
    std::io::copy(&mut file, out)?;
    Ok(())
}

/// -f: prints what is appended, polling twice a second (also after the file is truncated).
fn follow_file(path: &OsString, out: &mut impl Write) -> i32 {
    let mut file = match File::open(path) {
        Ok(f) => f,
        Err(e) => {
            eprintln!("tail: {}: {}", path.to_string_lossy(), util::io_err(&e));
            return 1;
        }
    };
    let mut pos = file.seek(SeekFrom::End(0)).unwrap_or(0);
    let mut buf = vec![0u8; 64 * 1024];
    loop {
        std::thread::sleep(Duration::from_millis(500));
        let len = match std::fs::metadata(path) {
            Ok(m) => m.len(),
            Err(_) => continue,
        };
        if len < pos {
            eprintln!("tail: {}: file truncated", path.to_string_lossy());
            pos = 0;
            let _ = file.seek(SeekFrom::Start(0));
        }
        loop {
            match file.read(&mut buf) {
                Ok(0) => break,
                Ok(n) => {
                    pos += n as u64;
                    if out.write_all(&buf[..n]).and_then(|_| out.flush()).is_err() {
                        return 0;
                    }
                }
                Err(_) => break,
            }
        }
    }
}
