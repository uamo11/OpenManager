use crate::util;
use std::ffi::OsString;
use std::fs::Metadata;
use std::io::Write;
use std::os::unix::fs::MetadataExt;

/// stat [-L] [-c FORMAT] [-t] FILE...
pub fn main(args: &[OsString]) -> i32 {
    let p = match util::parse(&args[1..], &["c", "format", "printf"]) {
        Ok(p) => p,
        Err(e) => {
            eprintln!("stat: {e}");
            return 2;
        }
    };
    if p.operands.is_empty() {
        eprintln!("stat: missing operand");
        return 2;
    }
    let follow = p.has_any(&["L", "dereference"]);
    let format = p.value("c").or(p.value("format")).map(|f| format!("{f}\n")).or(p.value("printf").map(unescape));
    let terse = p.has_any(&["t", "terse"]);
    let mut out = util::stdout();
    let mut status = 0;
    for file in &p.operands {
        let meta = if follow { std::fs::metadata(file) } else { std::fs::symlink_metadata(file) };
        let meta = match meta {
            Ok(m) => m,
            Err(e) => {
                eprintln!("stat: cannot stat '{}': {}", file.to_string_lossy(), util::io_err(&e));
                status = 1;
                continue;
            }
        };
        let name = file.to_string_lossy();
        let text = match (&format, terse) {
            (Some(f), _) => render(f, &name, &meta),
            (None, true) => render("%n %s %b %f %u %g %D %i %h %t %T %X %Y %Z %o\n", &name, &meta),
            (None, false) => default_view(&name, &meta),
        };
        if out.write_all(text.as_bytes()).is_err() {
            break;
        }
    }
    status.max(util::finish(out))
}

fn unescape(f: &str) -> String {
    f.replace("\\n", "\n").replace("\\t", "\t")
}

fn type_name(mode: u32) -> &'static str {
    match util::file_type_char(mode) {
        'd' => "directory",
        'l' => "symbolic link",
        'c' => "character special file",
        'b' => "block special file",
        'p' => "fifo",
        's' => "socket",
        _ => "regular file",
    }
}

fn link_target(name: &str) -> String {
    std::fs::read_link(name).map(|t| t.to_string_lossy().into_owned()).unwrap_or_default()
}

fn default_view(name: &str, m: &Metadata) -> String {
    let mode = m.mode();
    let shown = if util::file_type_char(mode) == 'l' {
        format!("'{name}' -> '{}'", link_target(name))
    } else {
        name.to_string()
    };
    let type_label = if m.size() == 0 && util::file_type_char(mode) == '-' { "regular empty file" } else { type_name(mode) };
    format!(
        "  File: {shown}\n  Size: {:<10}\tBlocks: {:<10} IO Block: {:<6} {type_label}\nDevice: {:x}h/{}d\tInode: {:<11} Links: {}\nAccess: ({:04o}/{})  Uid: ({:5}/{:>8})   Gid: ({:5}/{:>8})\nAccess: {}\nModify: {}\nChange: {}\n",
        m.size(), m.blocks(), m.blksize(),
        m.dev(), m.dev(), m.ino(), m.nlink(),
        mode & 0o7777, util::mode_string(mode),
        m.uid(), util::user_name(m.uid()), m.gid(), util::group_name(m.gid()),
        util::full_time(m.atime(), m.atime_nsec()),
        util::full_time(m.mtime(), m.mtime_nsec()),
        util::full_time(m.ctime(), m.ctime_nsec()),
    )
}

/// The common `-c` sequences of GNU/toybox stat.
pub fn render(format: &str, name: &str, m: &Metadata) -> String {
    let mode = m.mode();
    let mut out = String::new();
    let mut chars = format.chars().peekable();
    while let Some(c) = chars.next() {
        if c != '%' {
            out.push(c);
            continue;
        }
        let Some(spec) = chars.next() else {
            out.push('%');
            break;
        };
        match spec {
            '%' => out.push('%'),
            'n' => out.push_str(name),
            'N' => {
                if util::file_type_char(mode) == 'l' {
                    out.push_str(&format!("'{name}' -> '{}'", link_target(name)));
                } else {
                    out.push_str(&format!("'{name}'"));
                }
            }
            's' => out.push_str(&m.size().to_string()),
            'b' => out.push_str(&m.blocks().to_string()),
            'B' => out.push_str("512"),
            'o' => out.push_str(&m.blksize().to_string()),
            'a' => out.push_str(&format!("{:o}", mode & 0o7777)),
            'A' => out.push_str(&util::mode_string(mode)),
            'f' => out.push_str(&format!("{mode:x}")),
            'F' => out.push_str(type_name(mode)),
            'h' => out.push_str(&m.nlink().to_string()),
            'i' => out.push_str(&m.ino().to_string()),
            'd' => out.push_str(&m.dev().to_string()),
            'D' => out.push_str(&format!("{:x}", m.dev())),
            't' => out.push_str(&format!("{:x}", m.rdev() >> 8 & 0xfff)),
            'T' => out.push_str(&format!("{:x}", m.rdev() & 0xff)),
            'u' => out.push_str(&m.uid().to_string()),
            'U' => out.push_str(&util::user_name(m.uid())),
            'g' => out.push_str(&m.gid().to_string()),
            'G' => out.push_str(&util::group_name(m.gid())),
            'x' => out.push_str(&util::full_time(m.atime(), m.atime_nsec())),
            'X' => out.push_str(&m.atime().to_string()),
            'y' => out.push_str(&util::full_time(m.mtime(), m.mtime_nsec())),
            'Y' => out.push_str(&m.mtime().to_string()),
            'z' => out.push_str(&util::full_time(m.ctime(), m.ctime_nsec())),
            'Z' => out.push_str(&m.ctime().to_string()),
            other => {
                out.push('%');
                out.push(other);
            }
        }
    }
    out
}

#[cfg(test)]
mod tests {
    #[test]
    fn format_sequences() {
        let dir = std::env::temp_dir().join(format!("ombox_stat_{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let f = dir.join("a.txt");
        std::fs::write(&f, b"12345").unwrap();
        let m = std::fs::metadata(&f).unwrap();
        assert_eq!(super::render("%s %F %n", "a.txt", &m), "5 regular file a.txt");
        assert!(super::render("%A", "a.txt", &m).starts_with("-rw"));
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
