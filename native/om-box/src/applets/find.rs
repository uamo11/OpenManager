use crate::util;
use std::ffi::OsString;
use std::fs::Metadata;
use std::io::Write;
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::MetadataExt;
use std::path::Path;
use std::time::{SystemTime, UNIX_EPOCH};

#[derive(Debug)]
enum Test {
    Name(Vec<u8>, bool),
    Path(Vec<u8>, bool),
    Type(char),
    /// -size: (comparison, bytes, unit for rounding up)
    Size(i8, u64, u64),
    Empty,
    /// -mtime / -mmin: (comparison, amount, seconds per unit)
    Mtime(i8, i64, i64),
    Newer(i64),
    Perm(u32),
    User(u32),
    True,
}

#[derive(Debug)]
struct Term {
    negate: bool,
    test: Test,
}

/// One alternative of `-o`: every term must hold.
type Conjunction = Vec<Term>;

struct Query {
    alternatives: Vec<Conjunction>,
    min_depth: usize,
    max_depth: usize,
    print0: bool,
    follow: bool,
    xdev: bool,
    now: i64,
}

/// find [-L] [PATH...] [-name GLOB] [-iname GLOB] [-path GLOB] [-type f|d|l|p|s|b|c] [-size [+-]N[ckMG]]
/// [-empty] [-mtime [+-]N] [-mmin [+-]N] [-newer FILE] [-perm MODE] [-user UID] [-maxdepth N]
/// [-mindepth N] [-xdev] [-print] [-print0] [! | -not] [-o | -or] [-a | -and]
pub fn main(args: &[OsString]) -> i32 {
    let mut i = 1;
    let mut follow = false;
    while i < args.len() && (args[i] == "-L" || args[i] == "-H" || args[i] == "-P") {
        follow = args[i] == "-L";
        i += 1;
    }
    let mut roots = Vec::new();
    while i < args.len() {
        let s = args[i].to_string_lossy();
        if (s.starts_with('-') && s.len() > 1) || s == "!" || s == "(" {
            break;
        }
        roots.push(args[i].clone());
        i += 1;
    }
    if roots.is_empty() {
        roots.push(OsString::from("."));
    }
    let query = match build_query(&args[i..], follow) {
        Ok(q) => q,
        Err(e) => {
            eprintln!("find: {e}");
            return 1;
        }
    };
    let mut out = util::stdout();
    let mut status = 0;
    for root in &roots {
        let path = Path::new(root);
        let meta = if follow { std::fs::metadata(path) } else { std::fs::symlink_metadata(path) };
        match meta {
            Ok(m) => {
                let dev = m.dev();
                if walk(&mut out, path, &m, 0, &query, dev).is_err() {
                    break;
                }
            }
            Err(e) => {
                eprintln!("find: '{}': {}", root.to_string_lossy(), util::io_err(&e));
                status = 1;
            }
        }
    }
    status.max(util::finish(out))
}

fn build_query(args: &[OsString], follow: bool) -> Result<Query, String> {
    let now = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs() as i64).unwrap_or(0);
    let mut q = Query { alternatives: vec![Vec::new()], min_depth: 0, max_depth: usize::MAX, print0: false, follow, xdev: false, now };
    let mut negate = false;
    let mut i = 0;
    let value = |i: usize, name: &str| -> Result<String, String> {
        args.get(i + 1).map(|v| v.to_string_lossy().into_owned()).ok_or_else(|| format!("missing argument to '{name}'"))
    };
    while i < args.len() {
        let a = args[i].to_string_lossy().into_owned();
        let mut push = |t: Test, negate: &mut bool| {
            q.alternatives.last_mut().unwrap().push(Term { negate: *negate, test: t });
            *negate = false;
        };
        match a.as_str() {
            "!" | "-not" => negate = !negate,
            "-a" | "-and" | "(" | ")" => {}
            "-o" | "-or" => q.alternatives.push(Vec::new()),
            "-print" => {}
            "-print0" => q.print0 = true,
            "-xdev" | "-mount" => q.xdev = true,
            "-follow" => q.follow = true,
            "-true" => push(Test::True, &mut negate),
            "-false" => {
                push(Test::True, &mut negate);
                q.alternatives.last_mut().unwrap().last_mut().unwrap().negate ^= true;
            }
            "-empty" => push(Test::Empty, &mut negate),
            "-name" | "-iname" | "-path" | "-ipath" | "-wholename" => {
                let v = value(i, &a)?;
                i += 1;
                let fold = a.starts_with("-i");
                let t = if a.contains("name") && !a.contains("whole") {
                    Test::Name(v.into_bytes(), fold)
                } else {
                    Test::Path(v.into_bytes(), fold)
                };
                push(t, &mut negate);
            }
            "-type" => {
                let v = value(i, &a)?;
                i += 1;
                let c = v.chars().next().filter(|c| "fdlpsbc".contains(*c)).ok_or(format!("unknown -type '{v}'"))?;
                push(Test::Type(c), &mut negate);
            }
            "-size" => {
                let v = value(i, &a)?;
                i += 1;
                let (cmp, rest) = comparison(&v);
                let unit_char = rest.chars().last().filter(|c| c.is_ascii_alphabetic());
                let unit = match unit_char {
                    Some('c') => 1,
                    Some('w') => 2,
                    Some('k') => 1024,
                    Some('M') => 1 << 20,
                    Some('G') => 1 << 30,
                    None => 512,
                    Some(c) => return Err(format!("bad -size unit '{c}'")),
                };
                let digits = rest.trim_end_matches(|c: char| c.is_ascii_alphabetic());
                let n: u64 = digits.parse().map_err(|_| format!("bad -size '{v}'"))?;
                push(Test::Size(cmp, n, unit), &mut negate);
            }
            "-mtime" | "-mmin" => {
                let v = value(i, &a)?;
                i += 1;
                let (cmp, rest) = comparison(&v);
                let n: i64 = rest.parse().map_err(|_| format!("bad {a} '{v}'"))?;
                push(Test::Mtime(cmp, n, if a == "-mmin" { 60 } else { 86400 }), &mut negate);
            }
            "-newer" => {
                let v = value(i, &a)?;
                i += 1;
                let m = std::fs::metadata(&v).map_err(|e| format!("'{v}': {}", util::io_err(&e)))?;
                push(Test::Newer(m.mtime()), &mut negate);
            }
            "-perm" => {
                let v = value(i, &a)?;
                i += 1;
                let mode = u32::from_str_radix(v.trim_start_matches(['-', '/']), 8).map_err(|_| format!("bad -perm '{v}'"))?;
                push(Test::Perm(mode), &mut negate);
            }
            "-user" | "-uid" => {
                let v = value(i, &a)?;
                i += 1;
                let uid: u32 = v.parse().map_err(|_| format!("give -user a numeric uid ('{v}')"))?;
                push(Test::User(uid), &mut negate);
            }
            "-maxdepth" | "-mindepth" => {
                let v = value(i, &a)?;
                i += 1;
                let n: usize = v.parse().map_err(|_| format!("bad {a} '{v}'"))?;
                if a == "-maxdepth" { q.max_depth = n } else { q.min_depth = n }
            }
            other => return Err(format!("unknown predicate '{other}'")),
        }
        i += 1;
    }
    Ok(q)
}

fn comparison(v: &str) -> (i8, &str) {
    if let Some(r) = v.strip_prefix('+') {
        (1, r)
    } else if let Some(r) = v.strip_prefix('-') {
        (-1, r)
    } else {
        (0, v)
    }
}

fn compare(cmp: i8, value: i64, n: i64) -> bool {
    match cmp {
        1 => value > n,
        -1 => value < n,
        _ => value == n,
    }
}

fn matches(path: &Path, m: &Metadata, q: &Query) -> bool {
    q.alternatives.iter().any(|terms| {
        terms.iter().all(|t| {
            let ok = match &t.test {
                Test::True => true,
                Test::Name(p, fold) => {
                    let name = path.file_name().map(|n| n.as_bytes()).unwrap_or(path.as_os_str().as_bytes());
                    util::glob_match(p, name, *fold)
                }
                Test::Path(p, fold) => util::glob_match(p, path.as_os_str().as_bytes(), *fold),
                Test::Type(c) => util::file_type_char(m.mode()) == if *c == 'f' { '-' } else { *c },
                Test::Size(cmp, n, unit) => {
                    let units = m.size().div_ceil(*unit) as i64;
                    compare(*cmp, units, *n as i64)
                }
                Test::Empty => {
                    if m.is_dir() {
                        std::fs::read_dir(path).map(|mut r| r.next().is_none()).unwrap_or(false)
                    } else {
                        m.is_file() && m.size() == 0
                    }
                }
                Test::Mtime(cmp, n, unit) => {
                    let age = (q.now - m.mtime()).max(0) / unit;
                    compare(*cmp, age, *n)
                }
                Test::Newer(t) => m.mtime() > *t,
                Test::Perm(mode) => m.mode() & 0o7777 & mode == *mode,
                Test::User(uid) => m.uid() == *uid,
            };
            ok != t.negate
        })
    })
}

fn walk(out: &mut impl Write, path: &Path, m: &Metadata, depth: usize, q: &Query, root_dev: u64) -> std::io::Result<()> {
    if depth >= q.min_depth && matches(path, m, q) {
        out.write_all(path.as_os_str().as_bytes())?;
        out.write_all(if q.print0 { b"\0" } else { b"\n" })?;
    }
    if !m.is_dir() || depth >= q.max_depth || (q.xdev && m.dev() != root_dev) {
        return Ok(());
    }
    let read = match std::fs::read_dir(path) {
        Ok(r) => r,
        Err(e) => {
            eprintln!("find: '{}': {}", path.display(), util::io_err(&e));
            return Ok(());
        }
    };
    let mut children: Vec<_> = read.flatten().map(|e| e.path()).collect();
    children.sort();
    for child in children {
        let meta = if q.follow { std::fs::metadata(&child).or_else(|_| std::fs::symlink_metadata(&child)) } else { std::fs::symlink_metadata(&child) };
        if let Ok(cm) = meta {
            walk(out, &child, &cm, depth + 1, q, root_dev)?;
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn run(dir: &Path, expr: &[&str]) -> Vec<String> {
        let args: Vec<OsString> = expr.iter().map(OsString::from).collect();
        let q = build_query(&args, false).unwrap();
        let mut out = Vec::new();
        let m = std::fs::symlink_metadata(dir).unwrap();
        walk(&mut out, dir, &m, 0, &q, m.dev()).unwrap();
        String::from_utf8(out).unwrap().lines().map(|l| l.trim_start_matches(dir.to_str().unwrap()).to_string()).collect()
    }

    #[test]
    fn expressions() {
        let dir = std::env::temp_dir().join(format!("ombox_find_{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(dir.join("sub/deep")).unwrap();
        std::fs::write(dir.join("a.txt"), b"hello").unwrap();
        std::fs::write(dir.join("B.TXT"), b"").unwrap();
        std::fs::write(dir.join("sub/c.log"), vec![0u8; 3000]).unwrap();
        assert_eq!(run(&dir, &["-name", "*.txt"]), vec!["/a.txt"]);
        assert_eq!(run(&dir, &["-iname", "*.txt"]), vec!["/B.TXT", "/a.txt"]);
        assert_eq!(run(&dir, &["-type", "d", "-mindepth", "1"]), vec!["/sub", "/sub/deep"]);
        assert_eq!(run(&dir, &["-type", "f", "-size", "+2k"]), vec!["/sub/c.log"]);
        assert_eq!(run(&dir, &["-empty", "-type", "f"]), vec!["/B.TXT"]);
        assert_eq!(run(&dir, &["-name", "*.log", "-o", "-name", "a.*"]), vec!["/a.txt", "/sub/c.log"]);
        assert_eq!(run(&dir, &["-maxdepth", "1", "!", "-type", "d"]), vec!["/B.TXT", "/a.txt"]);
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
