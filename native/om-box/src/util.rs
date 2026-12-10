//! Shared helpers: option parsing, I/O, names, sizes, times and glob matching.

use std::collections::HashMap;
use std::ffi::{CStr, OsStr, OsString};
use std::fs::File;
use std::io::{self, BufWriter, Read, Write};
use std::os::unix::ffi::OsStrExt;
use std::sync::Mutex;

pub fn base_name(path: &OsStr) -> String {
    let bytes = path.as_bytes();
    let start = bytes.iter().rposition(|&b| b == b'/').map(|i| i + 1).unwrap_or(0);
    String::from_utf8_lossy(&bytes[start..]).into_owned()
}

/// Options and operands of a command line (argv[0] excluded). Short flags combine (`-la`), values
/// follow the flag or the next argument (`-n5`, `-n 5`, `--lines=5`, `--lines 5`), `--` ends options.
pub struct Parsed {
    pub flags: Vec<(String, Option<String>)>,
    pub operands: Vec<OsString>,
}

impl Parsed {
    pub fn has(&self, name: &str) -> bool {
        self.flags.iter().any(|(n, _)| n == name)
    }

    pub fn has_any(&self, names: &[&str]) -> bool {
        names.iter().any(|n| self.has(n))
    }

    pub fn value(&self, name: &str) -> Option<&str> {
        self.flags.iter().rev().find(|(n, v)| n == name && v.is_some()).and_then(|(_, v)| v.as_deref())
    }

    pub fn values(&self, name: &str) -> Vec<String> {
        self.flags.iter().filter(|(n, _)| n == name).filter_map(|(_, v)| v.clone()).collect()
    }
}

pub fn parse(args: &[OsString], with_value: &[&str]) -> Result<Parsed, String> {
    let mut flags = Vec::new();
    let mut operands = Vec::new();
    let mut i = 0;
    let mut only_operands = false;
    while i < args.len() {
        let arg = &args[i];
        let s = arg.to_string_lossy();
        i += 1;
        if only_operands || s == "-" || !s.starts_with('-') {
            operands.push(arg.clone());
            continue;
        }
        if s == "--" {
            only_operands = true;
            continue;
        }
        if let Some(long) = s.strip_prefix("--") {
            let (name, inline) = match long.split_once('=') {
                Some((n, v)) => (n.to_string(), Some(v.to_string())),
                None => (long.to_string(), None),
            };
            if with_value.contains(&name.as_str()) && inline.is_none() {
                let v = args.get(i).ok_or_else(|| format!("option '--{name}' needs a value"))?;
                i += 1;
                flags.push((name, Some(v.to_string_lossy().into_owned())));
            } else {
                flags.push((name, inline));
            }
            continue;
        }
        let chars: Vec<char> = s[1..].chars().collect();
        let mut j = 0;
        while j < chars.len() {
            let c = chars[j].to_string();
            if with_value.contains(&c.as_str()) {
                let rest: String = chars[j + 1..].iter().collect();
                let value = if !rest.is_empty() {
                    rest
                } else {
                    let v = args.get(i).ok_or_else(|| format!("option '-{c}' needs a value"))?;
                    i += 1;
                    v.to_string_lossy().into_owned()
                };
                flags.push((c, Some(value)));
                break;
            }
            flags.push((c, None));
            j += 1;
        }
    }
    Ok(Parsed { flags, operands })
}

/// "No such file or directory" instead of Rust's "... (os error 2)".
pub fn io_err(e: &io::Error) -> String {
    if let Some(code) = e.raw_os_error() {
        let text = unsafe { CStr::from_ptr(libc::strerror(code)) };
        return text.to_string_lossy().into_owned();
    }
    e.to_string()
}

pub fn open_input(path: &OsStr) -> io::Result<Box<dyn Read>> {
    if path == "-" {
        Ok(Box::new(io::stdin()))
    } else {
        let file = File::open(path)?;
        if file.metadata()?.is_dir() {
            return Err(io::Error::from_raw_os_error(libc::EISDIR));
        }
        Ok(Box::new(file))
    }
}

pub fn stdout() -> BufWriter<io::Stdout> {
    BufWriter::with_capacity(64 * 1024, io::stdout())
}

/// Writes ignoring a closed pipe's error noise (SIGPIPE already ends the process).
pub fn finish(mut out: impl Write) -> i32 {
    match out.flush() {
        Ok(()) => 0,
        Err(e) if e.kind() == io::ErrorKind::BrokenPipe => 0,
        Err(e) => {
            eprintln!("write error: {}", io_err(&e));
            1
        }
    }
}

pub fn isatty(fd: i32) -> bool {
    unsafe { libc::isatty(fd) == 1 }
}

pub fn term_width() -> usize {
    if let Some(cols) = std::env::var("COLUMNS").ok().and_then(|c| c.parse::<usize>().ok()) {
        if cols > 0 {
            return cols;
        }
    }
    unsafe {
        let mut ws: libc::winsize = std::mem::zeroed();
        if libc::ioctl(1, libc::TIOCGWINSZ, &mut ws) == 0 && ws.ws_col > 0 {
            return ws.ws_col as usize;
        }
    }
    80
}

/// 1.5K, 23M, 4.0G (one decimal under 10, like ls -h).
pub fn human_size(size: u64) -> String {
    const UNITS: [&str; 6] = ["K", "M", "G", "T", "P", "E"];
    if size < 1024 {
        return size.to_string();
    }
    let mut value = size as f64;
    let mut unit = 0;
    value /= 1024.0;
    while value >= 1024.0 && unit < UNITS.len() - 1 {
        value /= 1024.0;
        unit += 1;
    }
    if value < 10.0 {
        format!("{:.1}{}", value, UNITS[unit])
    } else {
        format!("{:.0}{}", value.round(), UNITS[unit])
    }
}

/// Parses 10, 10k, 5M, 2G (powers of 1024; also kB/MB with 1000) as bytes.
pub fn parse_size(text: &str) -> Option<u64> {
    let t = text.trim();
    let digits_end = t.find(|c: char| !c.is_ascii_digit()).unwrap_or(t.len());
    let number: u64 = t[..digits_end].parse().ok()?;
    let multiplier: u64 = match &t[digits_end..] {
        "" | "c" => 1,
        "b" => 512,
        "k" | "K" | "KiB" => 1 << 10,
        "kB" | "KB" => 1000,
        "M" | "m" | "MiB" => 1 << 20,
        "MB" => 1_000_000,
        "G" | "g" | "GiB" => 1 << 30,
        "GB" => 1_000_000_000,
        "T" | "t" => 1 << 40,
        _ => return None,
    };
    number.checked_mul(multiplier)
}

pub struct LocalTime {
    pub year: i32,
    pub month: u32,
    pub day: u32,
    pub hour: u32,
    pub minute: u32,
    pub second: u32,
    pub offset_seconds: i64,
}

pub fn local_time(secs: i64) -> LocalTime {
    unsafe {
        let t: libc::time_t = secs as libc::time_t;
        let mut tm: libc::tm = std::mem::zeroed();
        libc::localtime_r(&t, &mut tm);
        LocalTime {
            year: tm.tm_year + 1900,
            month: (tm.tm_mon + 1) as u32,
            day: tm.tm_mday as u32,
            hour: tm.tm_hour as u32,
            minute: tm.tm_min as u32,
            second: tm.tm_sec as u32,
            offset_seconds: tm.tm_gmtoff as i64,
        }
    }
}

/// 2026-12-10 14:03 (toybox ls -l style).
pub fn short_time(secs: i64) -> String {
    let t = local_time(secs);
    format!("{:04}-{:02}-{:02} {:02}:{:02}", t.year, t.month, t.day, t.hour, t.minute)
}

/// 2026-12-10 14:03:05.123456789 +0100 (stat style).
pub fn full_time(secs: i64, nanos: i64) -> String {
    let t = local_time(secs);
    let off = t.offset_seconds;
    let sign = if off < 0 { '-' } else { '+' };
    let off = off.abs();
    format!(
        "{:04}-{:02}-{:02} {:02}:{:02}:{:02}.{:09} {}{:02}{:02}",
        t.year, t.month, t.day, t.hour, t.minute, t.second, nanos, sign, off / 3600, off % 3600 / 60
    )
}

pub fn file_type_char(mode: u32) -> char {
    match mode & libc::S_IFMT as u32 {
        m if m == libc::S_IFDIR as u32 => 'd',
        m if m == libc::S_IFLNK as u32 => 'l',
        m if m == libc::S_IFCHR as u32 => 'c',
        m if m == libc::S_IFBLK as u32 => 'b',
        m if m == libc::S_IFIFO as u32 => 'p',
        m if m == libc::S_IFSOCK as u32 => 's',
        _ => '-',
    }
}

/// -rwxr-xr-x, with s/S/t/T for setuid, setgid and sticky.
pub fn mode_string(mode: u32) -> String {
    let mut s = String::with_capacity(10);
    s.push(file_type_char(mode));
    let bits = [
        (0o400, 'r'), (0o200, 'w'), (0o100, 'x'),
        (0o040, 'r'), (0o020, 'w'), (0o010, 'x'),
        (0o004, 'r'), (0o002, 'w'), (0o001, 'x'),
    ];
    for (i, (bit, c)) in bits.iter().enumerate() {
        let set = mode & bit != 0;
        let special = match i {
            2 => mode & 0o4000 != 0,
            5 => mode & 0o2000 != 0,
            8 => mode & 0o1000 != 0,
            _ => false,
        };
        let ch = if special {
            let base = if i == 8 { 't' } else { 's' };
            if set { base } else { base.to_ascii_uppercase() }
        } else if set {
            *c
        } else {
            '-'
        };
        s.push(ch);
    }
    s
}

static USERS: Mutex<Option<HashMap<u32, String>>> = Mutex::new(None);
static GROUPS: Mutex<Option<HashMap<u32, String>>> = Mutex::new(None);

/// Name of a uid (u0_a123, root, shell...), or the number when it has none.
pub fn user_name(uid: u32) -> String {
    let mut cache = USERS.lock().unwrap();
    cache.get_or_insert_with(HashMap::new).entry(uid).or_insert_with(|| unsafe {
        let pw = libc::getpwuid(uid);
        if pw.is_null() || (*pw).pw_name.is_null() {
            uid.to_string()
        } else {
            CStr::from_ptr((*pw).pw_name).to_string_lossy().into_owned()
        }
    }).clone()
}

pub fn group_name(gid: u32) -> String {
    let mut cache = GROUPS.lock().unwrap();
    cache.get_or_insert_with(HashMap::new).entry(gid).or_insert_with(|| unsafe {
        let gr = libc::getgrgid(gid);
        if gr.is_null() || (*gr).gr_name.is_null() {
            gid.to_string()
        } else {
            CStr::from_ptr((*gr).gr_name).to_string_lossy().into_owned()
        }
    }).clone()
}

/// Shell glob: `*`, `?`, `[abc]`, `[a-z]`, `[!x]`, `\x`.
pub fn glob_match(pattern: &[u8], name: &[u8], fold_case: bool) -> bool {
    fn eq(a: u8, b: u8, fold: bool) -> bool {
        if fold { a.eq_ignore_ascii_case(&b) } else { a == b }
    }
    // Returns (matched, length of the class) for a [...] at the start of `p`.
    fn class(p: &[u8], c: u8, fold: bool) -> Option<(bool, usize)> {
        let mut i = 1;
        let negate = matches!(p.get(i), Some(b'!') | Some(b'^'));
        if negate {
            i += 1;
        }
        let mut matched = false;
        let mut first = true;
        while i < p.len() {
            if p[i] == b']' && !first {
                return Some((matched != negate, i + 1));
            }
            first = false;
            let lo = p[i];
            if i + 2 < p.len() && p[i + 1] == b'-' && p[i + 2] != b']' {
                let hi = p[i + 2];
                let (lc, ll, lh) = if fold {
                    (c.to_ascii_lowercase(), lo.to_ascii_lowercase(), hi.to_ascii_lowercase())
                } else {
                    (c, lo, hi)
                };
                if ll <= lc && lc <= lh {
                    matched = true;
                }
                i += 3;
            } else {
                if eq(lo, c, fold) {
                    matched = true;
                }
                i += 1;
            }
        }
        None
    }
    let (mut p, mut n) = (0usize, 0usize);
    let (mut star_p, mut star_n) = (usize::MAX, 0usize);
    while n < name.len() {
        if p < pattern.len() {
            match pattern[p] {
                b'*' => {
                    star_p = p;
                    star_n = n;
                    p += 1;
                    continue;
                }
                b'?' => {
                    p += 1;
                    n += 1;
                    continue;
                }
                b'[' => {
                    if let Some((ok, len)) = class(&pattern[p..], name[n], fold_case) {
                        if ok {
                            p += len;
                            n += 1;
                            continue;
                        }
                    } else if name[n] == b'[' {
                        p += 1;
                        n += 1;
                        continue;
                    }
                }
                b'\\' if p + 1 < pattern.len() => {
                    if eq(pattern[p + 1], name[n], fold_case) {
                        p += 2;
                        n += 1;
                        continue;
                    }
                }
                c => {
                    if eq(c, name[n], fold_case) {
                        p += 1;
                        n += 1;
                        continue;
                    }
                }
            }
        }
        if star_p != usize::MAX {
            p = star_p + 1;
            star_n += 1;
            n = star_n;
            continue;
        }
        return false;
    }
    while p < pattern.len() && pattern[p] == b'*' {
        p += 1;
    }
    p == pattern.len()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn globs() {
        assert!(glob_match(b"*.txt", b"a.txt", false));
        assert!(!glob_match(b"*.txt", b"a.txt.bak", false));
        assert!(glob_match(b"a?c", b"abc", false));
        assert!(glob_match(b"[a-c]x", b"bx", false));
        assert!(!glob_match(b"[!a-c]x", b"bx", false));
        assert!(glob_match(b"*.JPG", b"photo.jpg", true));
        assert!(glob_match(b"*", b"", false));
        assert!(glob_match(b"a*b*c", b"axxbyyc", false));
        assert!(glob_match(b"\\*", b"*", false));
    }

    #[test]
    fn options() {
        let args: Vec<OsString> = ["-la", "-n5", "x", "--color=never", "-e", "pat", "--", "-y"]
            .iter().map(OsString::from).collect();
        let p = parse(&args, &["n", "e"]).unwrap();
        assert!(p.has("l") && p.has("a"));
        assert_eq!(p.value("n"), Some("5"));
        assert_eq!(p.value("color"), Some("never"));
        assert_eq!(p.value("e"), Some("pat"));
        assert_eq!(p.operands, vec![OsString::from("x"), OsString::from("-y")]);
    }

    #[test]
    fn sizes_and_modes() {
        assert_eq!(human_size(1000), "1000");
        assert_eq!(human_size(1536), "1.5K");
        assert_eq!(human_size(25 * 1024 * 1024), "25M");
        assert_eq!(parse_size("5M"), Some(5 << 20));
        assert_eq!(parse_size("2k"), Some(2048));
        assert_eq!(mode_string(0o100755), "-rwxr-xr-x");
        assert_eq!(mode_string(0o041777), "drwxrwxrwt");
        assert_eq!(mode_string(0o104644), "-rwSr--r--");
    }
}
