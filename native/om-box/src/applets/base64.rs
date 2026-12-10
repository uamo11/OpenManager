use crate::util;
use std::ffi::OsString;
use std::io::{Read, Write};

const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";

pub fn encode(data: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(data.len().div_ceil(3) * 4);
    for chunk in data.chunks(3) {
        let b = [chunk[0], *chunk.get(1).unwrap_or(&0), *chunk.get(2).unwrap_or(&0)];
        let n = (b[0] as u32) << 16 | (b[1] as u32) << 8 | b[2] as u32;
        out.push(ALPHABET[(n >> 18) as usize & 63]);
        out.push(ALPHABET[(n >> 12) as usize & 63]);
        out.push(if chunk.len() > 1 { ALPHABET[(n >> 6) as usize & 63] } else { b'=' });
        out.push(if chunk.len() > 2 { ALPHABET[n as usize & 63] } else { b'=' });
    }
    out
}

/// Decodes, skipping line breaks (and, with `ignore_garbage`, anything outside the alphabet).
pub fn decode(text: &[u8], ignore_garbage: bool) -> Result<Vec<u8>, String> {
    let mut out = Vec::with_capacity(text.len() / 4 * 3);
    let mut acc = 0u32;
    let mut bits = 0;
    let mut padding = 0;
    for &c in text {
        let v = match c {
            b'A'..=b'Z' => c - b'A',
            b'a'..=b'z' => c - b'a' + 26,
            b'0'..=b'9' => c - b'0' + 52,
            b'+' | b'-' => 62,
            b'/' | b'_' => 63,
            b'=' => {
                padding += 1;
                continue;
            }
            b'\n' | b'\r' | b' ' | b'\t' => continue,
            _ if ignore_garbage => continue,
            _ => return Err("invalid input".into()),
        };
        if padding > 0 {
            return Err("invalid input".into());
        }
        acc = acc << 6 | v as u32;
        bits += 6;
        if bits >= 8 {
            bits -= 8;
            out.push((acc >> bits) as u8);
            acc &= (1 << bits) - 1;
        }
    }
    Ok(out)
}

/// base64 [-d] [-i] [-w COLS] [FILE]
pub fn main(args: &[OsString]) -> i32 {
    let p = match util::parse(&args[1..], &["w", "wrap"]) {
        Ok(p) => p,
        Err(e) => {
            eprintln!("base64: {e}");
            return 2;
        }
    };
    let file = p.operands.first().cloned().unwrap_or_else(|| OsString::from("-"));
    let mut data = Vec::new();
    if let Err(e) = util::open_input(&file).and_then(|mut i| i.read_to_end(&mut data)) {
        eprintln!("base64: {}: {}", file.to_string_lossy(), util::io_err(&e));
        return 1;
    }
    let mut out = util::stdout();
    if p.has_any(&["d", "decode", "D"]) {
        match decode(&data, p.has_any(&["i", "ignore-garbage"])) {
            Ok(bytes) => {
                let _ = out.write_all(&bytes);
            }
            Err(e) => {
                eprintln!("base64: {e}");
                return 1;
            }
        }
    } else {
        let wrap: usize = p.value("w").or(p.value("wrap")).and_then(|v| v.parse().ok()).unwrap_or(76);
        let encoded = encode(&data);
        if wrap == 0 {
            let _ = out.write_all(&encoded).and_then(|_| out.write_all(b"\n"));
        } else {
            for line in encoded.chunks(wrap) {
                if out.write_all(line).and_then(|_| out.write_all(b"\n")).is_err() {
                    break;
                }
            }
        }
    }
    util::finish(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trip() {
        assert_eq!(encode(b"OpenManager"), b"T3Blbk1hbmFnZXI=");
        assert_eq!(encode(b"ab"), b"YWI=");
        assert_eq!(decode(b"T3Blbk1h\nbmFnZXI=\n", false).unwrap(), b"OpenManager");
        assert!(decode(b"T3B*", false).is_err());
        assert_eq!(decode(b"T3B*lbk1h", true).unwrap(), decode(b"T3Blbk1h", false).unwrap());
        for len in 0..50 {
            let data: Vec<u8> = (0..len).map(|i| (i * 37 % 256) as u8).collect();
            assert_eq!(decode(&encode(&data), false).unwrap(), data);
        }
    }
}
