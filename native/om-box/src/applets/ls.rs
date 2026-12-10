use crate::util;
use std::ffi::OsString;
use std::fs::Metadata;
use std::io::Write;
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::MetadataExt;
use std::path::{Path, PathBuf};

struct Options {
    all: bool,
    almost_all: bool,
    long: bool,
    human: bool,
    one_per_line: bool,
    recursive: bool,
    directory: bool,
    sort_time: bool,
    sort_size: bool,
    reverse: bool,
    classify: bool,
    color: bool,
    numeric: bool,
    inode: bool,
    size_blocks: bool,
}

struct Entry {
    name: OsString,
    path: PathBuf,
    meta: Option<Metadata>,
}

/// ls [-aAlh1RdtSrFni] [--color[=auto|always|never]] [FILE...]
pub fn main(args: &[OsString]) -> i32 {
    let p = match util::parse(&args[1..], &[]) {
        Ok(p) => p,
        Err(e) => {
            eprintln!("ls: {e}");
            return 2;
        }
    };
    let tty = util::isatty(1);
    let color = match p.value("color") {
        Some("never") | Some("no") | Some("none") => false,
        Some("always") | Some("yes") | Some("force") => true,
        _ => tty,
    };
    let o = Options {
        all: p.has_any(&["a", "all"]),
        almost_all: p.has_any(&["A", "almost-all"]),
        long: p.has_any(&["l", "n", "o", "g"]),
        human: p.has_any(&["h", "human-readable"]),
        one_per_line: p.has("1") || !tty,
        recursive: p.has_any(&["R", "recursive"]),
        directory: p.has_any(&["d", "directory"]),
        sort_time: p.has("t"),
        sort_size: p.has("S"),
        reverse: p.has_any(&["r", "reverse"]),
        classify: p.has_any(&["F", "classify"]),
        color,
        numeric: p.has("n"),
        inode: p.has_any(&["i", "inode"]),
        size_blocks: p.has_any(&["s", "size"]),
    };
    let mut operands = p.operands.clone();
    if operands.is_empty() {
        operands.push(OsString::from("."));
    }
    let mut out = util::stdout();
    let mut status = 0;
    let mut files = Vec::new();
    let mut dirs = Vec::new();
    for op in &operands {
        let path = PathBuf::from(op);
        match std::fs::symlink_metadata(&path) {
            Ok(m) => {
                // A link to a folder given by name is listed like the folder (ls dir_link).
                let is_dir = m.is_dir() || (m.file_type().is_symlink() && !o.long && path.is_dir());
                if is_dir && !o.directory {
                    dirs.push(path);
                } else {
                    files.push(Entry { name: op.clone(), path, meta: Some(m) });
                }
            }
            Err(e) => {
                eprintln!("ls: {}: {}", op.to_string_lossy(), util::io_err(&e));
                status = 2;
            }
        }
    }
    sort(&mut files, &o);
    let headers = dirs.len() + files.len() > 1 || o.recursive;
    if !files.is_empty() {
        print_entries(&mut out, &files, &o);
    }
    let mut first = files.is_empty();
    dirs.sort();
    for dir in dirs {
        status = status.max(list_dir(&mut out, &dir, &o, headers, &mut first));
    }
    status.max(util::finish(out))
}

fn list_dir(out: &mut impl Write, dir: &Path, o: &Options, header: bool, first: &mut bool) -> i32 {
    let mut status = 0;
    let read = match std::fs::read_dir(dir) {
        Ok(r) => r,
        Err(e) => {
            eprintln!("ls: {}: {}", dir.display(), util::io_err(&e));
            return 1;
        }
    };
    let mut entries: Vec<Entry> = Vec::new();
    if o.all {
        for dot in [".", ".."] {
            let path = dir.join(dot);
            entries.push(Entry { name: dot.into(), meta: std::fs::symlink_metadata(&path).ok(), path });
        }
    }
    for item in read.flatten() {
        let name = item.file_name();
        if name.as_bytes().first() == Some(&b'.') && !o.all && !o.almost_all {
            continue;
        }
        let path = item.path();
        entries.push(Entry { name, meta: std::fs::symlink_metadata(&path).ok(), path });
    }
    sort(&mut entries, o);
    if header {
        if !*first {
            let _ = writeln!(out);
        }
        let _ = writeln!(out, "{}:", dir.display());
    }
    *first = false;
    if o.long || o.size_blocks {
        let total: u64 = entries.iter().filter_map(|e| e.meta.as_ref()).map(|m| m.blocks() / 2).sum();
        let _ = writeln!(out, "total {total}");
    }
    print_entries(out, &entries, o);
    if o.recursive {
        for e in &entries {
            let n = e.name.as_bytes();
            if n == b"." || n == b".." {
                continue;
            }
            if e.meta.as_ref().is_some_and(|m| m.is_dir()) {
                status = status.max(list_dir(out, &e.path, o, true, first));
            }
        }
    }
    status
}

fn sort(entries: &mut [Entry], o: &Options) {
    entries.sort_by(|a, b| {
        let by_name = a.name.as_bytes().cmp(b.name.as_bytes());
        let ma = a.meta.as_ref();
        let mb = b.meta.as_ref();
        let ord = if o.sort_time {
            let ta = ma.map(|m| (m.mtime(), m.mtime_nsec())).unwrap_or((0, 0));
            let tb = mb.map(|m| (m.mtime(), m.mtime_nsec())).unwrap_or((0, 0));
            tb.cmp(&ta).then(by_name)
        } else if o.sort_size {
            let sa = ma.map(|m| m.size()).unwrap_or(0);
            let sb = mb.map(|m| m.size()).unwrap_or(0);
            sb.cmp(&sa).then(by_name)
        } else {
            by_name
        };
        if o.reverse { ord.reverse() } else { ord }
    });
}

fn color_of(e: &Entry) -> Option<&'static str> {
    let m = e.meta.as_ref()?;
    let mode = m.mode();
    Some(match util::file_type_char(mode) {
        'd' => {
            if mode & 0o1002 == 0o1002 { "30;42" } else if mode & 0o002 != 0 { "34;42" } else { "01;34" }
        }
        'l' => {
            if e.path.exists() { "01;36" } else { "01;31" }
        }
        'p' => "33",
        's' => "01;35",
        'b' | 'c' => "01;33",
        _ => {
            if mode & 0o4000 != 0 {
                "37;41"
            } else if mode & 0o111 != 0 {
                "01;32"
            } else {
                let lower = e.name.to_string_lossy().to_ascii_lowercase();
                let ext = lower.rsplit_once('.').map(|(_, x)| x).unwrap_or("");
                match ext {
                    "zip" | "tar" | "gz" | "tgz" | "zst" | "tzst" | "xz" | "bz2" | "7z" | "rar" | "apk" | "apks" | "xapk" | "jar" => "01;31",
                    "jpg" | "jpeg" | "png" | "gif" | "webp" | "bmp" | "svg" | "heic" | "mp4" | "mkv" | "webm" | "avi" | "mov" => "01;35",
                    "mp3" | "flac" | "ogg" | "opus" | "wav" | "m4a" | "aac" => "00;36",
                    _ => return None,
                }
            }
        }
    })
}

fn classify_suffix(e: &Entry) -> &'static str {
    let Some(m) = e.meta.as_ref() else { return "" };
    match util::file_type_char(m.mode()) {
        'd' => "/",
        'l' => "@",
        'p' => "|",
        's' => "=",
        '-' if m.mode() & 0o111 != 0 => "*",
        _ => "",
    }
}

fn display_name(e: &Entry, o: &Options) -> (String, usize) {
    let raw = e.name.to_string_lossy();
    let width = raw.chars().count() + if o.classify { classify_suffix(e).len() } else { 0 };
    let mut s = match (o.color, color_of(e)) {
        (true, Some(c)) => format!("\x1b[{c}m{raw}\x1b[0m"),
        _ => raw.into_owned(),
    };
    if o.classify {
        s.push_str(classify_suffix(e));
    }
    (s, width)
}

fn print_entries(out: &mut impl Write, entries: &[Entry], o: &Options) {
    if o.long {
        print_long(out, entries, o);
        return;
    }
    let names: Vec<(String, usize)> = entries
        .iter()
        .map(|e| {
            let (mut s, mut w) = display_name(e, o);
            let mut prefix = String::new();
            if o.inode {
                prefix.push_str(&format!("{} ", e.meta.as_ref().map(|m| m.ino()).unwrap_or(0)));
            }
            if o.size_blocks {
                prefix.push_str(&format!("{} ", e.meta.as_ref().map(|m| m.blocks() / 2).unwrap_or(0)));
            }
            w += prefix.chars().count();
            s.insert_str(0, &prefix);
            (s, w)
        })
        .collect();
    if o.one_per_line || names.is_empty() {
        for (n, _) in &names {
            if writeln!(out, "{n}").is_err() {
                return;
            }
        }
        return;
    }
    let width = util::term_width();
    let col_width = names.iter().map(|(_, w)| *w).max().unwrap_or(0) + 2;
    let mut cols = (width / col_width.max(1)).max(1);
    let rows = names.len().div_ceil(cols);
    cols = names.len().div_ceil(rows);
    for r in 0..rows {
        let mut line = String::new();
        for c in 0..cols {
            let i = c * rows + r;
            let Some((n, w)) = names.get(i) else { break };
            line.push_str(n);
            let last = c + 1 == cols || (c + 1) * rows + r >= names.len();
            if !last {
                line.push_str(&" ".repeat(col_width - w));
            }
        }
        if writeln!(out, "{line}").is_err() {
            return;
        }
    }
}

fn print_long(out: &mut impl Write, entries: &[Entry], o: &Options) {
    struct Row {
        inode: String,
        mode: String,
        links: String,
        user: String,
        group: String,
        size: String,
        time: String,
        name: String,
    }
    let rows: Vec<Row> = entries
        .iter()
        .map(|e| {
            let Some(m) = e.meta.as_ref() else {
                return Row {
                    inode: String::new(), mode: "??????????".into(), links: "?".into(), user: "?".into(),
                    group: "?".into(), size: "?".into(), time: "?".into(), name: display_name(e, o).0,
                };
            };
            let file_type = util::file_type_char(m.mode());
            let size = if file_type == 'c' || file_type == 'b' {
                format!("{}, {}", (m.rdev() >> 8) & 0xfff, m.rdev() & 0xff)
            } else if o.human {
                util::human_size(m.size())
            } else {
                m.size().to_string()
            };
            let mut name = display_name(e, o).0;
            if file_type == 'l' {
                if let Ok(target) = std::fs::read_link(&e.path) {
                    name.push_str(" -> ");
                    name.push_str(&target.to_string_lossy());
                }
            }
            Row {
                inode: if o.inode { m.ino().to_string() } else { String::new() },
                mode: util::mode_string(m.mode()),
                links: m.nlink().to_string(),
                user: if o.numeric { m.uid().to_string() } else { util::user_name(m.uid()) },
                group: if o.numeric { m.gid().to_string() } else { util::group_name(m.gid()) },
                size,
                time: util::short_time(m.mtime()),
                name,
            }
        })
        .collect();
    let w = |f: fn(&Row) -> usize| rows.iter().map(f).max().unwrap_or(0);
    let (wi, wl, wu, wg, ws) = (
        w(|r| r.inode.len()), w(|r| r.links.len()), w(|r| r.user.len()), w(|r| r.group.len()), w(|r| r.size.len()),
    );
    for r in rows {
        let inode = if o.inode { format!("{:>wi$} ", r.inode) } else { String::new() };
        let line = format!(
            "{inode}{} {:>wl$} {:<wu$} {:<wg$} {:>ws$} {} {}",
            r.mode, r.links, r.user, r.group, r.size, r.time, r.name
        );
        if writeln!(out, "{line}").is_err() {
            return;
        }
    }
}
