//! MDict dictionaries (.mdx text, .mdd resources): unpacking and packing.
//!
//! Layout (versions 1.2 and 2.0; 3.0 is refused):
//! * header: u32 BE length, a UTF-16LE XML tag (`<Dictionary …/>` or `<Library_Data …/>`),
//!   then its Adler-32 (LE);
//! * keyword section: counts, the keyword block index (zlib, possibly "encrypted" with the
//!   RIPEMD-128 scheme of `Encrypted="2"`), then keyword blocks of `offset + key\0` entries;
//! * record section: counts, (compressed, decompressed) sizes per block, then the blocks. A
//!   record runs from its keyword's offset to the next one in the concatenated record stream.
//!
//! Blocks start with a little-endian type (0 none, 1 LZO, 2 zlib) and the big-endian Adler-32
//! of the decompressed data.
//!
//! Unpacked, an .mdx becomes `<name>.txt` in MdxBuilder's source format (keyword line, HTML,
//! `</>` line) plus `<name>.title.html` / `<name>.description.html`; an .mdd becomes its files
//! (keys like `\img\a.png`). [`pack`] turns those back into a dictionary (version 2.0, UTF-8
//! .mdx, UTF-16 .mdd, zlib blocks).

use crate::safe::{self, DirCache};
use crate::{read_error, run_workers, write_error, Ctx, ExtractError, Progress, TICK_MS};
use std::collections::HashSet;
use std::fs::{self, File};
use std::io::{self, BufReader, BufWriter, Read, Seek, SeekFrom, Write};
use std::os::unix::fs::FileExt;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Kind {
    Mdx,
    Mdd,
}

/// Largest block accepted (a corrupt size must not allocate gigabytes).
const MAX_BLOCK: u64 = 256 << 20;
/// Largest header and keyword index accepted.
const MAX_INDEX: u64 = 512 << 20;

fn utf16le(s: &str) -> Vec<u8> {
    s.encode_utf16().flat_map(|u| u.to_le_bytes()).collect()
}

/// Whether `head` (the first bytes of a file) starts an MDict dictionary, and which kind.
pub fn detect_kind(head: &[u8]) -> Option<Kind> {
    if head.len() < 4 + 26 {
        return None;
    }
    let len = u32::from_be_bytes([head[0], head[1], head[2], head[3]]) as u64;
    if !(20..=MAX_INDEX).contains(&len) {
        return None;
    }
    let body = &head[4..];
    if body.starts_with(&utf16le("<Dictionary")) {
        Some(Kind::Mdx)
    } else if body.starts_with(&utf16le("<Library_Data")) {
        Some(Kind::Mdd)
    } else {
        None
    }
}

// ---------------------------------------------------------------------------------------------
// Checksums and the keyword index cipher.

pub fn adler32(data: &[u8]) -> u32 {
    const MOD: u32 = 65521;
    let (mut a, mut b) = (1u32, 0u32);
    for chunk in data.chunks(5552) {
        for &x in chunk {
            a += x as u32;
            b += a;
        }
        a %= MOD;
        b %= MOD;
    }
    (b << 16) | a
}

/// RIPEMD-128 (used only to derive the keyword index key of `Encrypted="2"`).
pub fn ripemd128(msg: &[u8]) -> [u8; 16] {
    const R1: [usize; 64] = [
        0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 7, 4, 13, 1, 10, 6, 15, 3, 12, 0, 9, 5, 2, 14, 11, 8,
        3, 10, 14, 4, 9, 15, 8, 1, 2, 7, 0, 6, 13, 11, 5, 12, 1, 9, 11, 10, 0, 8, 12, 4, 13, 3, 7, 15, 14, 5, 6, 2,
    ];
    const R2: [usize; 64] = [
        5, 14, 7, 0, 9, 2, 11, 4, 13, 6, 15, 8, 1, 10, 3, 12, 6, 11, 3, 7, 0, 13, 5, 10, 14, 15, 8, 12, 4, 9, 1, 2,
        15, 5, 1, 3, 7, 14, 6, 9, 11, 8, 12, 2, 10, 0, 4, 13, 8, 6, 4, 1, 3, 11, 15, 0, 5, 12, 2, 13, 9, 7, 10, 14,
    ];
    const S1: [u32; 64] = [
        11, 14, 15, 12, 5, 8, 7, 9, 11, 13, 14, 15, 6, 7, 9, 8, 7, 6, 8, 13, 11, 9, 7, 15, 7, 12, 15, 9, 11, 7, 13, 12,
        11, 13, 6, 7, 14, 9, 13, 15, 14, 8, 13, 6, 5, 12, 7, 5, 11, 12, 14, 15, 14, 15, 9, 8, 9, 14, 5, 6, 8, 6, 5, 12,
    ];
    const S2: [u32; 64] = [
        8, 9, 9, 11, 13, 15, 15, 5, 7, 7, 8, 11, 14, 14, 12, 6, 9, 13, 15, 7, 12, 8, 9, 11, 7, 7, 12, 7, 6, 15, 13, 11,
        9, 7, 15, 11, 8, 6, 6, 14, 12, 13, 5, 14, 13, 13, 7, 5, 15, 5, 8, 11, 14, 14, 6, 14, 6, 9, 12, 9, 12, 5, 15, 8,
    ];
    const K1: [u32; 4] = [0, 0x5a827999, 0x6ed9eba1, 0x8f1bbcdc];
    const K2: [u32; 4] = [0x50a28be6, 0x5c4dd124, 0x6d703ef3, 0];
    fn f(j: usize, x: u32, y: u32, z: u32) -> u32 {
        match j / 16 {
            0 => x ^ y ^ z,
            1 => (x & y) | (!x & z),
            2 => (x | !y) ^ z,
            _ => (x & z) | (y & !z),
        }
    }
    let mut h: [u32; 4] = [0x67452301, 0xefcdab89, 0x98badcfe, 0x10325476];
    let mut data = msg.to_vec();
    let bits = (msg.len() as u64).wrapping_mul(8);
    data.push(0x80);
    while data.len() % 64 != 56 {
        data.push(0);
    }
    data.extend_from_slice(&bits.to_le_bytes());
    for block in data.chunks(64) {
        let mut x = [0u32; 16];
        for (i, w) in x.iter_mut().enumerate() {
            *w = u32::from_le_bytes([block[4 * i], block[4 * i + 1], block[4 * i + 2], block[4 * i + 3]]);
        }
        let (mut a1, mut b1, mut c1, mut d1) = (h[0], h[1], h[2], h[3]);
        let (mut a2, mut b2, mut c2, mut d2) = (h[0], h[1], h[2], h[3]);
        for j in 0..64 {
            let t = a1
                .wrapping_add(f(j, b1, c1, d1))
                .wrapping_add(x[R1[j]])
                .wrapping_add(K1[j / 16])
                .rotate_left(S1[j]);
            a1 = d1;
            d1 = c1;
            c1 = b1;
            b1 = t;
            let t = a2
                .wrapping_add(f(63 - j, b2, c2, d2))
                .wrapping_add(x[R2[j]])
                .wrapping_add(K2[j / 16])
                .rotate_left(S2[j]);
            a2 = d2;
            d2 = c2;
            c2 = b2;
            b2 = t;
        }
        let t = h[1].wrapping_add(c1).wrapping_add(d2);
        h[1] = h[2].wrapping_add(d1).wrapping_add(a2);
        h[2] = h[3].wrapping_add(a1).wrapping_add(b2);
        h[3] = h[0].wrapping_add(b1).wrapping_add(c2);
        h[0] = t;
    }
    let mut out = [0u8; 16];
    for (i, w) in h.iter().enumerate() {
        out[4 * i..4 * i + 4].copy_from_slice(&w.to_le_bytes());
    }
    out
}

/// Key of the keyword index cipher: RIPEMD-128 of the block's checksum bytes and 0x3695.
fn index_key(block: &[u8]) -> [u8; 16] {
    let mut seed = block[4..8].to_vec();
    seed.extend_from_slice(&0x3695u32.to_le_bytes());
    ripemd128(&seed)
}

fn fast_decrypt(data: &mut [u8], key: &[u8]) {
    let mut previous = 0x36u8;
    for (i, b) in data.iter_mut().enumerate() {
        let c = *b;
        let t = c.rotate_left(4) ^ previous ^ (i as u8) ^ key[i % key.len()];
        previous = c;
        *b = t;
    }
}

pub fn fast_encrypt(data: &mut [u8], key: &[u8]) {
    let mut previous = 0x36u8;
    for (i, b) in data.iter_mut().enumerate() {
        let t = (*b ^ previous ^ (i as u8) ^ key[i % key.len()]).rotate_left(4);
        previous = t;
        *b = t;
    }
}

// ---------------------------------------------------------------------------------------------
// Blocks.

fn corrupt(what: &str) -> ExtractError {
    ExtractError::Corrupt(format!("MDict: {what}"))
}

/// Decompresses one block (type, checksum, data) to exactly `expected` bytes.
fn decompress_block(block: &[u8], expected: u64) -> Result<Vec<u8>, ExtractError> {
    if block.len() < 8 {
        return Err(corrupt("short block"));
    }
    if expected > MAX_BLOCK {
        return Err(corrupt("block too large"));
    }
    let kind = u32::from_le_bytes([block[0], block[1], block[2], block[3]]);
    let sum = u32::from_be_bytes([block[4], block[5], block[6], block[7]]);
    let data = &block[8..];
    let out = match kind {
        0 => data.to_vec(),
        1 => lzokay_native::decompress_all(data, Some(expected as usize))
            .map_err(|e| corrupt(&format!("LZO block: {e:?}")))?,
        2 => {
            let mut out = Vec::with_capacity(expected as usize);
            flate2::read::ZlibDecoder::new(data)
                .take(expected + 1)
                .read_to_end(&mut out)
                .map_err(|e| corrupt(&format!("zlib block: {e}")))?;
            out
        }
        other => return Err(ExtractError::Unsupported(format!("MDict block type {other}"))),
    };
    if out.len() as u64 != expected {
        return Err(corrupt("block size"));
    }
    if adler32(&out) != sum {
        return Err(corrupt("block checksum"));
    }
    Ok(out)
}

fn compress_block(data: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(data.len() / 2 + 16);
    out.extend_from_slice(&2u32.to_le_bytes());
    out.extend_from_slice(&adler32(data).to_be_bytes());
    let mut z = flate2::write::ZlibEncoder::new(out, flate2::Compression::default());
    z.write_all(data).expect("in memory");
    z.finish().expect("in memory")
}

// ---------------------------------------------------------------------------------------------
// Reading.

#[derive(Debug, Clone, Copy)]
enum Enc {
    Utf8,
    Utf16,
    Other(&'static encoding_rs::Encoding),
}

impl Enc {
    fn unit(self) -> usize {
        if matches!(self, Enc::Utf16) { 2 } else { 1 }
    }

    fn decode(self, bytes: &[u8]) -> String {
        match self {
            Enc::Utf8 => String::from_utf8_lossy(bytes).into_owned(),
            Enc::Utf16 => {
                let units: Vec<u16> = bytes.chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect();
                String::from_utf16_lossy(&units)
            }
            Enc::Other(e) => e.decode_without_bom_handling(bytes).0.into_owned(),
        }
    }
}

/// The header's attributes, entities decoded.
pub struct Header {
    pub kind: Kind,
    pub xml: String,
    attrs: Vec<(String, String)>,
}

impl Header {
    pub fn get(&self, name: &str) -> Option<&str> {
        self.attrs.iter().find(|(k, _)| k.eq_ignore_ascii_case(name)).map(|(_, v)| v.as_str())
    }
}

fn unescape(s: &str) -> String {
    if !s.contains('&') {
        return s.to_string();
    }
    let mut out = String::with_capacity(s.len());
    let mut rest = s;
    while let Some(i) = rest.find('&') {
        out.push_str(&rest[..i]);
        rest = &rest[i..];
        let end = match rest.find(';') {
            Some(e) if e <= 10 => e,
            _ => {
                out.push('&');
                rest = &rest[1..];
                continue;
            }
        };
        let ent = &rest[1..end];
        let c = match ent {
            "lt" => Some('<'),
            "gt" => Some('>'),
            "amp" => Some('&'),
            "quot" => Some('"'),
            "apos" => Some('\''),
            _ if ent.starts_with("#x") || ent.starts_with("#X") => {
                u32::from_str_radix(&ent[2..], 16).ok().and_then(char::from_u32)
            }
            _ if ent.starts_with('#') => ent[1..].parse().ok().and_then(char::from_u32),
            _ => None,
        };
        match c {
            Some(c) => {
                out.push(c);
                rest = &rest[end + 1..];
            }
            None => {
                out.push('&');
                rest = &rest[1..];
            }
        }
    }
    out.push_str(rest);
    out
}

fn escape(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('"', "&quot;")
}

fn parse_attrs(xml: &str) -> Vec<(String, String)> {
    let mut out = Vec::new();
    let b = xml.as_bytes();
    let mut i = 0;
    while i < b.len() {
        // name="value"
        if b[i] == b'=' && i + 1 < b.len() && (b[i + 1] == b'"' || b[i + 1] == b'\'') {
            let q = b[i + 1];
            let mut s = i;
            while s > 0 && (b[s - 1].is_ascii_alphanumeric() || b[s - 1] == b'_' || b[s - 1] == b'-') {
                s -= 1;
            }
            let name = &xml[s..i];
            let vs = i + 2;
            let ve = match b[vs..].iter().position(|&c| c == q) {
                Some(p) => vs + p,
                None => break,
            };
            if !name.is_empty() {
                out.push((name.to_string(), unescape(&xml[vs..ve])));
            }
            i = ve + 1;
        } else {
            i += 1;
        }
    }
    out
}

fn read_exact_vec(r: &mut impl Read, n: u64, max: u64) -> Result<Vec<u8>, ExtractError> {
    if n > max {
        return Err(corrupt("size out of range"));
    }
    let mut v = Vec::new();
    r.take(n).read_to_end(&mut v).map_err(read_error)?;
    if v.len() as u64 != n {
        return Err(corrupt("truncated file"));
    }
    Ok(v)
}

fn be(b: &[u8]) -> u64 {
    b.iter().fold(0u64, |acc, &x| (acc << 8) | x as u64)
}

/// A cursor over an in-memory index.
struct Cur<'a> {
    b: &'a [u8],
    at: usize,
}

impl<'a> Cur<'a> {
    fn take(&mut self, n: usize) -> Result<&'a [u8], ExtractError> {
        if self.b.len() - self.at < n {
            return Err(corrupt("index runs past its end"));
        }
        let s = &self.b[self.at..self.at + n];
        self.at += n;
        Ok(s)
    }

    fn num(&mut self, width: usize) -> Result<u64, ExtractError> {
        Ok(be(self.take(width)?))
    }

    fn done(&self) -> bool {
        self.at >= self.b.len()
    }
}

/// An opened dictionary: header, keys (record offset, encoded key) and record blocks.
pub struct Dict {
    pub header: Header,
    enc: Enc,
    file: BufReader<File>,
    /// (offset in the record stream, key bytes without terminator), in file order.
    keys: Vec<(u64, Vec<u8>)>,
    /// (compressed, decompressed) size of each record block.
    blocks: Vec<(u64, u64)>,
    pub records_size: u64,
}

impl Dict {
    pub fn open(path: &Path) -> Result<Dict, ExtractError> {
        let mut r = BufReader::with_capacity(crate::STREAM_BUF_SIZE, File::open(path).map_err(ExtractError::Io)?);
        let mut n4 = [0u8; 4];
        r.read_exact(&mut n4).map_err(read_error)?;
        let hlen = u32::from_be_bytes(n4) as u64;
        let hbytes = read_exact_vec(&mut r, hlen, MAX_INDEX)?;
        r.read_exact(&mut n4).map_err(read_error)?;
        if u32::from_le_bytes(n4) != adler32(&hbytes) {
            return Err(corrupt("header checksum"));
        }
        let units: Vec<u16> = hbytes.chunks_exact(2).map(|c| u16::from_le_bytes([c[0], c[1]])).collect();
        let xml = String::from_utf16_lossy(&units).trim_end_matches(['\0', '\r', '\n', ' ']).to_string();
        let kind = if xml.starts_with("<Library_Data") {
            Kind::Mdd
        } else if xml.starts_with("<Dictionary") {
            Kind::Mdx
        } else {
            return Err(ExtractError::Unsupported("not an MDict file".into()));
        };
        let header = Header { kind, attrs: parse_attrs(&xml), xml };
        let version: f32 = header
            .get("GeneratedByEngineVersion")
            .and_then(|v| v.trim().parse().ok())
            .unwrap_or(2.0);
        if version >= 3.0 {
            return Err(ExtractError::Unsupported("MDict 3.0 format".into()));
        }
        let encrypted: u32 = match header.get("Encrypted").map(str::trim) {
            None | Some("") | Some("No") | Some("no") => 0,
            Some("Yes") | Some("yes") => 1,
            Some(v) => v.parse().unwrap_or(0),
        };
        if encrypted & 1 != 0 {
            return Err(ExtractError::Unsupported("MDict encrypted with a registration code".into()));
        }
        let enc = if kind == Kind::Mdd {
            Enc::Utf16
        } else {
            let label = header.get("Encoding").unwrap_or("").trim().to_ascii_uppercase();
            match label.as_str() {
                "" | "UTF-8" | "UTF8" => Enc::Utf8,
                "UTF-16" | "UTF16" | "UTF-16LE" => Enc::Utf16,
                "GBK" | "GB2312" | "GB18030" => Enc::Other(encoding_rs::GB18030),
                "BIG5" | "BIG-5" => Enc::Other(encoding_rs::BIG5),
                other => match encoding_rs::Encoding::for_label(other.as_bytes()) {
                    Some(e) if e == encoding_rs::UTF_8 => Enc::Utf8,
                    Some(e) if e == encoding_rs::UTF_16LE => Enc::Utf16,
                    Some(e) => Enc::Other(e),
                    None => Enc::Utf8,
                },
            }
        };
        let v2 = version >= 2.0;
        let w = if v2 { 8 } else { 4 };

        // Keyword section.
        let (n_blocks, n_entries, info_decomp, info_size, kb_size) = if v2 {
            let h = read_exact_vec(&mut r, 40, 40)?;
            let mut sum = [0u8; 4];
            r.read_exact(&mut sum).map_err(read_error)?;
            if u32::from_be_bytes(sum) != adler32(&h) {
                return Err(corrupt("keyword header checksum"));
            }
            (be(&h[0..8]), be(&h[8..16]), be(&h[16..24]), be(&h[24..32]), be(&h[32..40]))
        } else {
            let h = read_exact_vec(&mut r, 16, 16)?;
            (be(&h[0..4]), be(&h[4..8]), 0, be(&h[8..12]), be(&h[12..16]))
        };
        let mut info = read_exact_vec(&mut r, info_size, MAX_INDEX)?;
        let info = if v2 {
            if encrypted & 2 != 0 {
                if info.len() < 8 {
                    return Err(corrupt("short keyword index"));
                }
                let key = index_key(&info);
                fast_decrypt(&mut info[8..], &key);
            }
            decompress_block(&info, info_decomp)?
        } else {
            info
        };
        let unit = enc.unit();
        let term = if v2 { unit } else { 0 };
        let mut c = Cur { b: &info, at: 0 };
        let mut kblocks = Vec::new();
        for _ in 0..n_blocks {
            let _entries = c.num(w)?;
            for _ in 0..2 {
                let size = if v2 { c.num(2)? } else { c.num(1)? } as usize;
                c.take(size * unit + term)?;
            }
            let comp = c.num(w)?;
            let decomp = c.num(w)?;
            kblocks.push((comp, decomp));
        }
        let kb_total: u64 = kblocks.iter().map(|b| b.0).sum();
        if kb_total != kb_size {
            return Err(corrupt("keyword block sizes"));
        }
        let mut keys = Vec::with_capacity(n_entries.min(1 << 22) as usize);
        for &(comp, decomp) in &kblocks {
            let raw = read_exact_vec(&mut r, comp, MAX_BLOCK)?;
            let data = decompress_block(&raw, decomp)?;
            let mut c = Cur { b: &data, at: 0 };
            while !c.done() {
                let off = c.num(w)?;
                let rest = &data[c.at..];
                let end = if unit == 2 {
                    (0..rest.len() / 2).find(|&i| rest[2 * i] == 0 && rest[2 * i + 1] == 0).map(|i| 2 * i)
                } else {
                    rest.iter().position(|&b| b == 0)
                }
                .ok_or_else(|| corrupt("keyword without terminator"))?;
                keys.push((off, rest[..end].to_vec()));
                c.at += end + unit;
            }
        }
        if keys.len() as u64 != n_entries {
            return Err(corrupt("keyword count"));
        }

        // Record section.
        let h = read_exact_vec(&mut r, 4 * w as u64, 32)?;
        let nrb = be(&h[0..w]);
        let rbi_size = be(&h[2 * w..3 * w]);
        let rb_size = be(&h[3 * w..4 * w]);
        if rbi_size != nrb * 2 * w as u64 {
            return Err(corrupt("record index size"));
        }
        let rbi = read_exact_vec(&mut r, rbi_size, MAX_INDEX)?;
        let mut c = Cur { b: &rbi, at: 0 };
        let mut blocks = Vec::with_capacity(nrb as usize);
        for _ in 0..nrb {
            blocks.push((c.num(w)?, c.num(w)?));
        }
        if blocks.iter().map(|b| b.0).sum::<u64>() != rb_size {
            return Err(corrupt("record block sizes"));
        }
        let records_size = blocks.iter().map(|b| b.1).sum();
        Ok(Dict { header, enc, file: r, keys, blocks, records_size })
    }

    pub fn kind(&self) -> Kind {
        self.header.kind
    }

    pub fn entry_count(&self) -> usize {
        self.keys.len()
    }

    /// Records in stream order: (start, end, indexes of the keys sharing it).
    fn groups(&self) -> Vec<(u64, u64, Vec<usize>)> {
        let mut order: Vec<usize> = (0..self.keys.len()).collect();
        order.sort_by_key(|&i| self.keys[i].0);
        let mut groups: Vec<(u64, u64, Vec<usize>)> = Vec::new();
        for i in order {
            let off = self.keys[i].0;
            match groups.last_mut() {
                Some(g) if g.0 == off => g.2.push(i),
                _ => groups.push((off, 0, vec![i])),
            }
        }
        let n = groups.len();
        for g in 0..n {
            groups[g].1 = if g + 1 < n { groups[g + 1].0 } else { self.records_size };
        }
        groups
    }

    pub fn key_text(&self, i: usize) -> String {
        self.enc.decode(&self.keys[i].1)
    }

    /// Calls `sink(group, piece, last)` with the records' bytes in order, block by block.
    fn for_each_record(
        &mut self,
        groups: &[(u64, u64, Vec<usize>)],
        stopped: &dyn Fn() -> bool,
        progress: &dyn Fn(u64),
        sink: &mut dyn FnMut(usize, &[u8], bool) -> Result<(), ExtractError>,
    ) -> Result<(), ExtractError> {
        let mut pos = 0u64;
        let mut g = 0usize;
        let blocks = self.blocks.clone();
        for (comp, decomp) in blocks {
            if stopped() {
                return Err(ExtractError::Cancelled);
            }
            let raw = read_exact_vec(&mut self.file, comp, MAX_BLOCK)?;
            let data = decompress_block(&raw, decomp)?;
            let end = pos + decomp;
            while g < groups.len() {
                let (start, stop, _) = groups[g];
                if start >= end {
                    break;
                }
                let from = start.max(pos);
                let to = stop.min(end);
                if to < from {
                    return Err(corrupt("record offsets"));
                }
                let last = stop <= end;
                sink(g, &data[(from - pos) as usize..(to - pos) as usize], last)?;
                if last {
                    g += 1;
                } else {
                    break;
                }
            }
            pos = end;
            progress(decomp);
        }
        if g < groups.len() && !groups[g..].iter().all(|x| x.0 >= self.records_size) {
            return Err(corrupt("records missing"));
        }
        Ok(())
    }
}

/// The text of an .mdx record: decoded, trailing NULs and line breaks dropped.
fn record_text(enc: Enc, bytes: &[u8]) -> String {
    let mut b = bytes;
    let unit = enc.unit();
    while b.len() >= unit && b[b.len() - unit..].iter().all(|&x| x == 0) {
        b = &b[..b.len() - unit];
    }
    let s = enc.decode(b);
    s.trim_end_matches(['\r', '\n', '\0']).to_string()
}

pub(crate) fn extract(src: &Path, ctx: &Ctx, on_tick: &mut dyn FnMut(&Progress) -> bool) -> Result<(), ExtractError> {
    let dict = Dict::open(src)?;
    let groups = dict.groups();
    let kind = dict.kind();
    let files = if kind == Kind::Mdd { dict.entry_count() as u64 } else { 1 };
    ctx.progress.total_files.store(files, Ordering::Relaxed);
    ctx.progress.total_bytes.store(dict.records_size, Ordering::Relaxed);
    ctx.check_space(dict.records_size + files * 4096)?;
    ctx.make_dest()?;
    let stem = src
        .file_stem()
        .map(|s| s.to_string_lossy().into_owned())
        .filter(|s| !s.is_empty() && !s.starts_with('.'))
        .unwrap_or_else(|| "dictionary".into());
    let dict = std::sync::Mutex::new(dict);
    run_workers(
        1,
        ctx,
        |_| {
            let mut dict = dict.lock().unwrap_or_else(|p| p.into_inner());
            match kind {
                Kind::Mdx => unpack_mdx(&mut dict, &groups, &stem, ctx),
                Kind::Mdd => unpack_mdd(&mut dict, &groups, ctx),
            }
        },
        on_tick,
    );
    Ok(())
}

fn unpack_mdx(dict: &mut Dict, groups: &[(u64, u64, Vec<usize>)], stem: &str, ctx: &Ctx) -> Result<(), ExtractError> {
    let write_side = |name: String, text: &str| -> Result<(), ExtractError> {
        let mut f = safe::create_file(&ctx.dest.join(name)).map_err(write_error)?;
        f.write_all(text.as_bytes()).map_err(write_error)
    };
    for (attr, suffix) in [("Title", "title"), ("Description", "description")] {
        if let Some(v) = dict.header.get(attr) {
            let v = v.trim();
            if !v.is_empty() && v != "Title (No HTML code allowed)" && v != "Description (HTML code allowed)" {
                write_side(format!("{stem}.{suffix}.html"), v)?;
            }
        }
    }
    let path = ctx.dest.join(format!("{stem}.txt"));
    let file = safe::create_file(&path).map_err(write_error)?;
    let mut out = BufWriter::with_capacity(crate::BUF_SIZE, file);
    let enc = dict.enc;
    let keys: Vec<Vec<String>> = groups.iter().map(|g| g.2.iter().map(|&i| dict.key_text(i)).collect()).collect();
    let mut pending: Vec<u8> = Vec::new();
    dict.for_each_record(
        groups,
        &|| ctx.stopped(),
        &|n| {
            ctx.progress.bytes_done.fetch_add(n, Ordering::Relaxed);
        },
        &mut |g, piece, last| {
            pending.extend_from_slice(piece);
            if last {
                let text = record_text(enc, &pending);
                pending.clear();
                for key in &keys[g] {
                    let key = key.replace(['\r', '\n'], " ");
                    out.write_all(key.as_bytes()).map_err(write_error)?;
                    out.write_all(b"\r\n").map_err(write_error)?;
                    out.write_all(text.as_bytes()).map_err(write_error)?;
                    out.write_all(b"\r\n</>\r\n").map_err(write_error)?;
                    ctx.counts.bytes.fetch_add(text.len() as u64, Ordering::Relaxed);
                }
            }
            Ok(())
        },
    )?;
    let file = out.into_inner().map_err(|e| write_error(e.into_error()))?;
    ctx.finish_file(&file, None, None);
    Ok(())
}

/// The relative path of an .mdd key ("\img\a.png"), or None when unsafe.
fn resource_path(key: &str) -> Option<PathBuf> {
    let trimmed = key.trim_start_matches(['\\', '/']);
    safe::sanitize(trimmed.as_bytes()).filter(|p| !p.as_os_str().is_empty())
}

fn unpack_mdd(dict: &mut Dict, groups: &[(u64, u64, Vec<usize>)], ctx: &Ctx) -> Result<(), ExtractError> {
    let mut dirs = DirCache::new(ctx.dest);
    let paths: Vec<Vec<Option<PathBuf>>> = groups
        .iter()
        .map(|g| g.2.iter().map(|&i| resource_path(&dict.key_text(i))).collect())
        .collect();
    let mut seen: HashSet<PathBuf> = HashSet::new();
    // The files of the group being written (a record may span blocks).
    let mut open: Vec<File> = Vec::new();
    let mut open_group = usize::MAX;
    dict.for_each_record(
        groups,
        &|| ctx.stopped(),
        &|n| {
            ctx.progress.bytes_done.fetch_add(n, Ordering::Relaxed);
        },
        &mut |g, piece, last| {
            if open_group != g {
                open.clear();
                open_group = g;
                for p in &paths[g] {
                    let rel = match p {
                        Some(r) => r,
                        None => {
                            ctx.skip_unsafe();
                            continue;
                        }
                    };
                    let folded = PathBuf::from(rel.to_string_lossy().to_lowercase());
                    if !seen.insert(folded) {
                        ctx.skip_conflict();
                        continue;
                    }
                    if !dirs.ensure_parent(rel).map_err(write_error)? {
                        ctx.skip_unsafe();
                        continue;
                    }
                    match safe::create_file(&ctx.dest.join(rel)) {
                        Ok(f) => open.push(f),
                        Err(e) if e.raw_os_error() == Some(libc::ELOOP) || e.raw_os_error() == Some(libc::EISDIR) => {
                            ctx.skip_conflict()
                        }
                        Err(e) => return Err(write_error(e)),
                    }
                }
            }
            for f in open.iter_mut() {
                f.write_all(piece).map_err(write_error)?;
                ctx.counts.bytes.fetch_add(piece.len() as u64, Ordering::Relaxed);
            }
            if last {
                for f in open.drain(..) {
                    ctx.finish_file(&f, None, None);
                }
                open_group = usize::MAX;
            }
            Ok(())
        },
    )?;
    Ok(())
}

// ---------------------------------------------------------------------------------------------
// Packing.

#[derive(Debug, Default, Clone, PartialEq, Eq)]
pub struct PackReport {
    pub entries: u64,
    pub bytes_in: u64,
    pub bytes_out: u64,
}

/// Uncompressed size a block aims at (MdxBuilder and writemdict use 64 KB).
const BLOCK_TARGET: usize = 64 * 1024;

/// One entry to pack: its key and where its record comes from.
struct Item {
    key: String,
    sort: String,
    src: Src,
    len: u64,
}

enum Src {
    /// Bytes `[at, at+len)` of the source text (an .mdx definition, NUL added when packing).
    Text(u64),
    /// A whole file (an .mdd resource).
    File(PathBuf),
}

fn sort_key(key: &str, strip: bool) -> String {
    key.chars()
        .filter(|c| !strip || c.is_alphanumeric())
        .flat_map(char::to_lowercase)
        .collect()
}

/// Entries of an MdxBuilder source text: keyword line, definition lines, a `</>` line.
fn parse_source(path: &Path) -> Result<Vec<Item>, ExtractError> {
    let data = fs::read(path).map_err(ExtractError::Io)?;
    let mut items = Vec::new();
    let mut at = if data.starts_with(&[0xEF, 0xBB, 0xBF]) { 3 } else { 0 };
    let line_end = |from: usize| -> (usize, usize) {
        // (end of the text of the line, start of the next line)
        match data[from..].iter().position(|&b| b == b'\n') {
            Some(p) => {
                let e = from + p;
                (if e > from && data[e - 1] == b'\r' { e - 1 } else { e }, e + 1)
            }
            None => (data.len(), data.len()),
        }
    };
    while at < data.len() {
        let (ke, next) = line_end(at);
        let key = String::from_utf8_lossy(&data[at..ke]).trim().to_string();
        at = next;
        if key.is_empty() {
            continue;
        }
        let def_start = at;
        let mut def_end = at;
        let mut closed = false;
        while at < data.len() {
            let (e, next) = line_end(at);
            if data[at..e].trim_ascii() == b"</>" {
                closed = true;
                at = next;
                break;
            }
            def_end = e;
            at = next;
        }
        if !closed && def_end == def_start {
            break;
        }
        let len = (def_end.max(def_start) - def_start) as u64;
        items.push(Item { sort: sort_key(&key, true), key, src: Src::Text(def_start as u64), len });
    }
    if items.is_empty() {
        return Err(ExtractError::Unsupported("no entries (keyword line, definition, </> line)".into()));
    }
    Ok(items)
}

/// Every file under `sources`, keyed `\relative\path` from each source's parent.
fn collect_resources(sources: &[PathBuf]) -> Result<Vec<Item>, ExtractError> {
    let mut items = Vec::new();
    fn walk(path: &Path, rel: String, items: &mut Vec<Item>) -> Result<(), ExtractError> {
        let meta = fs::symlink_metadata(path).map_err(ExtractError::Io)?;
        if meta.is_dir() {
            let mut children: Vec<_> = fs::read_dir(path)
                .map_err(ExtractError::Io)?
                .filter_map(|e| e.ok())
                .collect();
            children.sort_by_key(|e| e.file_name());
            for e in children {
                let name = e.file_name().to_string_lossy().into_owned();
                walk(&e.path(), format!("{rel}\\{name}"), items)?;
            }
        } else if meta.is_file() {
            items.push(Item { sort: sort_key(&rel, false), key: rel, src: Src::File(path.to_path_buf()), len: meta.len() });
        }
        Ok(())
    }
    for s in sources {
        let name = s
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .ok_or_else(|| ExtractError::Unsupported("source without a name".into()))?;
        walk(s, format!("\\{name}"), &mut items)?;
    }
    if items.is_empty() {
        return Err(ExtractError::Unsupported("no files to pack".into()));
    }
    Ok(items)
}

fn header_xml(kind: Kind, title: &str, description: &str) -> String {
    let date = {
        let secs = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|d| d.as_secs() as i64)
            .unwrap_or(0);
        // Civil date from days since 1970-01-01 (Howard Hinnant's algorithm).
        let z = secs.div_euclid(86400) + 719468;
        let era = z.div_euclid(146097);
        let doe = z - era * 146097;
        let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
        let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
        let mp = (5 * doy + 2) / 153;
        let d = doy - (153 * mp + 2) / 5 + 1;
        let m = if mp < 10 { mp + 3 } else { mp - 9 };
        let y = yoe + era * 400 + if m <= 2 { 1 } else { 0 };
        format!("{y}-{m}-{d}")
    };
    let (tag, encoding, format, strip) = match kind {
        Kind::Mdx => ("Dictionary", "UTF-8", "Html", "Yes"),
        Kind::Mdd => ("Library_Data", "", "", "No"),
    };
    format!(
        "<{tag} GeneratedByEngineVersion=\"2.0\" RequiredEngineVersion=\"2.0\" Encrypted=\"0\" \
         Encoding=\"{encoding}\" Format=\"{format}\" Stripkey=\"{strip}\" CreationDate=\"{date}\" \
         Compact=\"No\" Compat=\"No\" KeyCaseSensitive=\"No\" Description=\"{}\" Title=\"{}\" \
         DataSourceFormat=\"106\" StyleSheet=\"\" RegisterBy=\"\" RegCode=\"\"/>\r\n",
        escape(description),
        escape(title)
    )
}

/// Packs `sources` into the dictionary `dest` (.mdx: one MdxBuilder text file; .mdd: files and
/// folders). `dest` must not exist; nothing is left behind on failure or cancel.
pub fn pack(
    sources: &[PathBuf],
    dest: &Path,
    cancel: &AtomicBool,
    on_tick: &mut dyn FnMut(u64, u64) -> bool,
) -> Result<PackReport, ExtractError> {
    let ext = dest.extension().map(|e| e.to_string_lossy().to_lowercase()).unwrap_or_default();
    let kind = match ext.as_str() {
        "mdx" => Kind::Mdx,
        "mdd" => Kind::Mdd,
        _ => return Err(ExtractError::Unsupported("the name must end in .mdx or .mdd".into())),
    };
    if fs::symlink_metadata(dest).is_ok() {
        return Err(ExtractError::DestExists);
    }
    let (mut items, title, description, text) = match kind {
        Kind::Mdx => {
            if sources.len() != 1 {
                return Err(ExtractError::Unsupported("an .mdx is made from one text file".into()));
            }
            let src = &sources[0];
            let items = parse_source(src)?;
            let side = |suffix: &str| -> Option<String> {
                let stem = src.file_stem()?.to_string_lossy().into_owned();
                let p = src.with_file_name(format!("{stem}.{suffix}.html"));
                fs::read_to_string(p).ok().map(|s| s.trim().to_string())
            };
            let stem = dest.file_stem().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
            let title = side("title").unwrap_or(stem);
            let description = side("description").unwrap_or_default();
            (items, title, description, Some(File::open(src).map_err(ExtractError::Io)?))
        }
        Kind::Mdd => {
            let stem = dest.file_stem().map(|s| s.to_string_lossy().into_owned()).unwrap_or_default();
            (collect_resources(sources)?, stem, String::new(), None)
        }
    };
    items.sort_by(|a, b| a.sort.cmp(&b.sort).then_with(|| a.key.cmp(&b.key)));
    let tmp = dest.with_file_name(format!(
        ".{}.omtmp",
        dest.file_name().map(|n| n.to_string_lossy().into_owned()).unwrap_or_default()
    ));
    let result = write_dict(kind, &items, &title, &description, text.as_ref(), &tmp, cancel, on_tick);
    match result {
        Ok(mut report) => {
            if fs::symlink_metadata(dest).is_ok() {
                let _ = fs::remove_file(&tmp);
                return Err(ExtractError::DestExists);
            }
            fs::rename(&tmp, dest).map_err(write_error)?;
            report.entries = items.len() as u64;
            Ok(report)
        }
        Err(e) => {
            let _ = fs::remove_file(&tmp);
            Err(e)
        }
    }
}

#[allow(clippy::too_many_arguments)]
fn write_dict(
    kind: Kind,
    items: &[Item],
    title: &str,
    description: &str,
    text: Option<&File>,
    out_path: &Path,
    cancel: &AtomicBool,
    on_tick: &mut dyn FnMut(u64, u64) -> bool,
) -> Result<PackReport, ExtractError> {
    let utf16 = kind == Kind::Mdd;
    let enc_key = |k: &str| -> Vec<u8> { if utf16 { utf16le(k) } else { k.as_bytes().to_vec() } };
    let unit = if utf16 { 2 } else { 1 };
    // Record lengths (.mdx definitions get their NUL) and offsets.
    let rec_len = |it: &Item| it.len + if kind == Kind::Mdx { 1 } else { 0 };
    let total_in: u64 = items.iter().map(rec_len).sum();

    let file = safe::create_file(out_path).map_err(write_error)?;
    let mut w = BufWriter::with_capacity(crate::BUF_SIZE, file);
    let mut written = 0u64;
    fn put(w: &mut BufWriter<File>, written: &mut u64, b: &[u8]) -> Result<(), ExtractError> {
        w.write_all(b).map_err(write_error)?;
        *written += b.len() as u64;
        Ok(())
    }

    // Header.
    let mut hb = utf16le(&header_xml(kind, title, description));
    hb.extend_from_slice(&[0, 0]);
    put(&mut w, &mut written, &(hb.len() as u32).to_be_bytes())?;
    put(&mut w, &mut written, &hb)?;
    put(&mut w, &mut written, &adler32(&hb).to_le_bytes())?;

    // Keyword blocks.
    let mut kblocks: Vec<(Vec<u8>, u64, &str, &str, usize)> = Vec::new(); // (block, decomp, first, last, n)
    let mut offset = 0u64;
    let mut cur: Vec<u8> = Vec::new();
    let mut first = 0usize;
    for (i, it) in items.iter().enumerate() {
        let k = enc_key(&it.key);
        if k.len() / unit > u16::MAX as usize - 1 {
            return Err(ExtractError::Unsupported("keyword too long".into()));
        }
        cur.extend_from_slice(&offset.to_be_bytes());
        cur.extend_from_slice(&k);
        cur.extend(std::iter::repeat(0).take(unit));
        offset += rec_len(it);
        if cur.len() >= BLOCK_TARGET / 2 || i + 1 == items.len() {
            kblocks.push((compress_block(&cur), cur.len() as u64, &items[first].key, &it.key, i + 1 - first));
            cur.clear();
            first = i + 1;
        }
    }
    let mut info = Vec::new();
    for (block, decomp, f, l, n) in &kblocks {
        info.extend_from_slice(&(*n as u64).to_be_bytes());
        for k in [f, l] {
            let kb = enc_key(k);
            info.extend_from_slice(&((kb.len() / unit) as u16).to_be_bytes());
            info.extend_from_slice(&kb);
            info.extend(std::iter::repeat(0).take(unit));
        }
        info.extend_from_slice(&(block.len() as u64).to_be_bytes());
        info.extend_from_slice(&decomp.to_be_bytes());
    }
    let info_block = compress_block(&info);
    let mut kh = Vec::with_capacity(40);
    for v in [
        kblocks.len() as u64,
        items.len() as u64,
        info.len() as u64,
        info_block.len() as u64,
        kblocks.iter().map(|b| b.0.len() as u64).sum::<u64>(),
    ] {
        kh.extend_from_slice(&v.to_be_bytes());
    }
    put(&mut w, &mut written, &kh)?;
    put(&mut w, &mut written, &adler32(&kh).to_be_bytes())?;
    put(&mut w, &mut written, &info_block)?;
    for (block, ..) in &kblocks {
        put(&mut w, &mut written, block)?;
    }

    // Record blocks: whole records, split by uncompressed size (known before reading).
    let mut plan: Vec<(usize, usize, u64)> = Vec::new(); // (first item, end item, decomp)
    let mut start = 0usize;
    let mut size = 0u64;
    for (i, it) in items.iter().enumerate() {
        size += rec_len(it);
        if size >= BLOCK_TARGET as u64 || i + 1 == items.len() {
            plan.push((start, i + 1, size));
            start = i + 1;
            size = 0;
        }
    }
    for v in [plan.len() as u64, items.len() as u64, plan.len() as u64 * 16] {
        put(&mut w, &mut written, &v.to_be_bytes())?;
    }
    // Record data size and the index are filled in once the blocks are compressed.
    let fill_at = written;
    put(&mut w, &mut written, &vec![0u8; 8 + plan.len() * 16])?;
    let mut sizes = Vec::with_capacity(plan.len());
    let mut rb_total = 0u64;
    let mut done_in = 0u64;
    let mut last_tick = Instant::now();
    let mut data = Vec::new();
    for &(a, b, decomp) in &plan {
        if cancel.load(Ordering::Relaxed) {
            return Err(ExtractError::Cancelled);
        }
        data.clear();
        for it in &items[a..b] {
            match &it.src {
                Src::Text(at) => {
                    let f = text.expect("mdx source");
                    let s = data.len();
                    data.resize(s + it.len as usize, 0);
                    f.read_exact_at(&mut data[s..], *at).map_err(read_error)?;
                    data.push(0);
                }
                Src::File(p) => {
                    let s = data.len();
                    File::open(p).map_err(ExtractError::Io)?.read_to_end(&mut data).map_err(read_error)?;
                    if (data.len() - s) as u64 != it.len {
                        return Err(ExtractError::Io(io::Error::other(format!("{} changed while packing", p.display()))));
                    }
                }
            }
        }
        debug_assert_eq!(data.len() as u64, decomp);
        let block = compress_block(&data);
        put(&mut w, &mut written, &block)?;
        sizes.push((block.len() as u64, decomp));
        rb_total += block.len() as u64;
        done_in += decomp;
        if last_tick.elapsed() >= Duration::from_millis(TICK_MS) {
            last_tick = Instant::now();
            if !on_tick(done_in, total_in) {
                cancel.store(true, Ordering::SeqCst);
            }
        }
    }
    on_tick(done_in, total_in);
    let mut file = w.into_inner().map_err(|e| write_error(e.into_error()))?;
    let mut idx = Vec::with_capacity(8 + sizes.len() * 16);
    idx.extend_from_slice(&rb_total.to_be_bytes());
    for (c, d) in sizes {
        idx.extend_from_slice(&c.to_be_bytes());
        idx.extend_from_slice(&d.to_be_bytes());
    }
    file.seek(SeekFrom::Start(fill_at)).map_err(write_error)?;
    file.write_all(&idx).map_err(write_error)?;
    file.sync_all().map_err(write_error)?;
    Ok(PackReport { entries: 0, bytes_in: total_in, bytes_out: written })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hex(b: &[u8]) -> String {
        b.iter().map(|x| format!("{x:02x}")).collect()
    }

    #[test]
    fn ripemd128_vectors() {
        assert_eq!(hex(&ripemd128(b"")), "cdf26213a150dc3ecb610f18f6b38b46");
        assert_eq!(hex(&ripemd128(b"abc")), "c14a12199c66e4ba84636b0f69144c77");
        assert_eq!(hex(&ripemd128(b"message digest")), "9e327b3d6e523062afc1132d7df9d1b8");
        assert_eq!(
            hex(&ripemd128(b"12345678901234567890123456789012345678901234567890123456789012345678901234567890")),
            "3f45ef194732c2dbb2c4a2c769795fa3"
        );
    }

    #[test]
    fn index_cipher_round_trips() {
        let key = ripemd128(b"key");
        let plain: Vec<u8> = (0..1000u32).map(|i| (i * 7) as u8).collect();
        let mut data = plain.clone();
        fast_encrypt(&mut data, &key);
        assert_ne!(data, plain);
        fast_decrypt(&mut data, &key);
        assert_eq!(data, plain);
    }

    #[test]
    fn lzo_and_stored_blocks() {
        let plain = b"lzo block lzo block lzo block of an old MDict 1.2 dictionary ".repeat(50);
        let mut block = 1u32.to_le_bytes().to_vec();
        block.extend_from_slice(&adler32(&plain).to_be_bytes());
        block.extend_from_slice(&lzokay_native::compress(&plain).unwrap());
        assert_eq!(decompress_block(&block, plain.len() as u64).unwrap(), plain);
        let mut stored = 0u32.to_le_bytes().to_vec();
        stored.extend_from_slice(&adler32(&plain).to_be_bytes());
        stored.extend_from_slice(&plain);
        assert_eq!(decompress_block(&stored, plain.len() as u64).unwrap(), plain);
        stored[10] ^= 1;
        assert!(decompress_block(&stored, plain.len() as u64).is_err(), "checksum");
        assert!(decompress_block(&compress_block(&plain), plain.len() as u64 + 1).is_err(), "size");
    }

    #[test]
    fn header_attributes_and_detection() {
        let attrs = parse_attrs("<Dictionary Title=\"A &amp; B &lt;x&gt;\" Encoding='GBK' Description=\"&#20013;&#x6587;\"/>");
        assert_eq!(attrs[0], ("Title".into(), "A & B <x>".into()));
        assert_eq!(attrs[1], ("Encoding".into(), "GBK".into()));
        assert_eq!(attrs[2].1, "中文");
        let mut head = 600u32.to_be_bytes().to_vec();
        head.extend(utf16le("<Library_Data GeneratedByEngineVersion=\"2.0\""));
        assert_eq!(detect_kind(&head), Some(Kind::Mdd));
        // A Markdown+JSX file named .mdx is not a dictionary.
        assert_eq!(detect_kind(b"# Title\n\nimport X from './x'\n<X />\n"), None);
    }
}
