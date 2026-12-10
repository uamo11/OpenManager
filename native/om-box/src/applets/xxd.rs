use crate::util;
use std::ffi::OsString;
use std::io::{Read, Seek, SeekFrom, Write};

/// xxd [-c COLS] [-g BYTES] [-l LEN] [-s OFFSET] [-p] [-u] [-r] [FILE]
pub fn main(args: &[OsString]) -> i32 {
    let p = match util::parse(&args[1..], &["c", "g", "l", "s"]) {
        Ok(p) => p,
        Err(e) => {
            eprintln!("xxd: {e}");
            return 2;
        }
    };
    let file = p.operands.first().cloned().unwrap_or_else(|| OsString::from("-"));
    let plain = p.has_any(&["p", "ps", "plain"]);
    let mut out = util::stdout();
    if p.has_any(&["r", "revert"]) {
        let mut text = Vec::new();
        if let Err(e) = util::open_input(&file).and_then(|mut i| i.read_to_end(&mut text)) {
            eprintln!("xxd: {}: {}", file.to_string_lossy(), util::io_err(&e));
            return 1;
        }
        let _ = out.write_all(&revert(&text, plain));
        return util::finish(out);
    }
    let cols: usize = p.value("c").and_then(|v| v.parse().ok()).filter(|&c| c > 0).unwrap_or(if plain { 30 } else { 16 });
    let group: usize = p.value("g").and_then(|v| v.parse().ok()).unwrap_or(2);
    let limit = p.value("l").and_then(util::parse_size);
    let seek = p.value("s").and_then(|v| parse_offset(v)).unwrap_or(0);
    let upper = p.has("u");
    let mut input: Box<dyn Read> = if file == "-" {
        Box::new(std::io::stdin())
    } else {
        match std::fs::File::open(&file) {
            Ok(mut f) => {
                if seek > 0 {
                    let _ = f.seek(SeekFrom::Start(seek));
                }
                Box::new(f)
            }
            Err(e) => {
                eprintln!("xxd: {}: {}", file.to_string_lossy(), util::io_err(&e));
                return 1;
            }
        }
    };
    if file == "-" && seek > 0 {
        let _ = std::io::copy(&mut (&mut input).take(seek), &mut std::io::sink());
    }
    let mut input: Box<dyn Read> = match limit {
        Some(l) => Box::new(input.take(l)),
        None => input,
    };
    let mut offset = seek;
    let mut line = vec![0u8; cols];
    loop {
        let mut filled = 0;
        while filled < cols {
            match input.read(&mut line[filled..]) {
                Ok(0) => break,
                Ok(n) => filled += n,
                Err(e) => {
                    eprintln!("xxd: {}", util::io_err(&e));
                    return 1;
                }
            }
        }
        if filled == 0 {
            break;
        }
        let text = format_line(offset, &line[..filled], cols, group, plain, upper);
        if out.write_all(text.as_bytes()).is_err() {
            break;
        }
        offset += filled as u64;
        if filled < cols {
            break;
        }
    }
    util::finish(out)
}

fn parse_offset(v: &str) -> Option<u64> {
    if let Some(hex) = v.strip_prefix("0x").or(v.strip_prefix("0X")) {
        u64::from_str_radix(hex, 16).ok()
    } else {
        util::parse_size(v)
    }
}

pub fn format_line(offset: u64, bytes: &[u8], cols: usize, group: usize, plain: bool, upper: bool) -> String {
    let hex = |b: u8| if upper { format!("{b:02X}") } else { format!("{b:02x}") };
    if plain {
        let mut s: String = bytes.iter().map(|&b| hex(b)).collect();
        s.push('\n');
        return s;
    }
    let mut s = format!("{offset:08x}: ");
    let mut hex_part = String::new();
    for (i, &b) in bytes.iter().enumerate() {
        hex_part.push_str(&hex(b));
        if group > 0 && (i + 1) % group == 0 {
            hex_part.push(' ');
        }
    }
    // Pad to the width of a full line so the text column lines up.
    let full_width = cols * 2 + if group > 0 { cols / group } else { 0 };
    s.push_str(&format!("{hex_part:<full_width$}"));
    s.push(' ');
    s.extend(bytes.iter().map(|&b| if (0x20..0x7f).contains(&b) { b as char } else { '.' }));
    s.push('\n');
    s
}

/// -r: hex dump back to bytes (normal dumps: the hex between "offset:" and the text column).
pub fn revert(text: &[u8], plain: bool) -> Vec<u8> {
    let mut out = Vec::new();
    let text = String::from_utf8_lossy(text);
    for line in text.lines() {
        let hex_part = if plain {
            line
        } else {
            let after = line.split_once(':').map(|(_, r)| r).unwrap_or(line);
            after.trim_start_matches(' ').split("  ").next().unwrap_or("")
        };
        let digits: Vec<u8> = hex_part.bytes().filter(|b| b.is_ascii_hexdigit()).collect();
        for pair in digits.chunks(2) {
            if pair.len() == 2 {
                let s = std::str::from_utf8(pair).unwrap();
                out.push(u8::from_str_radix(s, 16).unwrap());
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn dump_and_revert() {
        let line = format_line(0, &b"Hello, OpenManager!"[..16], 16, 2, false, false);
        assert_eq!(line, "00000000: 4865 6c6c 6f2c 204f 7065 6e4d 616e 6167  Hello, OpenManag\n");
        let short = format_line(16, b"er!", 16, 2, false, false);
        assert_eq!(short, "00000010: 6572 21                                  er!\n");
        assert_eq!(revert(format!("{line}{short}").as_bytes(), false), b"Hello, OpenManager!");
        assert_eq!(revert(b"48656c6c6f\n", true), b"Hello");
    }
}
