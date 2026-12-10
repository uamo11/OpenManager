use crate::util;
use regex_lite::{Regex, RegexBuilder};
use std::ffi::OsString;
use std::io::{BufRead, BufReader, Read, Write};
use std::path::Path;

#[derive(Clone, Copy, PartialEq)]
enum Syntax {
    Basic,
    Extended,
    Fixed,
}

struct Options {
    invert: bool,
    line_numbers: bool,
    count: bool,
    files_with: bool,
    files_without: bool,
    only_matching: bool,
    quiet: bool,
    no_messages: bool,
    with_name: bool,
    color: bool,
    max_count: Option<u64>,
    after: usize,
    before: usize,
    include: Vec<String>,
    exclude: Vec<String>,
}

pub fn main(args: &[OsString]) -> i32 {
    run(args, None)
}

pub fn main_egrep(args: &[OsString]) -> i32 {
    run(args, Some(Syntax::Extended))
}

pub fn main_fgrep(args: &[OsString]) -> i32 {
    run(args, Some(Syntax::Fixed))
}

/// grep [-EFivnclLoqsrRwxHh] [-m N] [-A N] [-B N] [-C N] [-e PATTERN]... [-f FILE] [PATTERN] [FILE...]
fn run(args: &[OsString], forced: Option<Syntax>) -> i32 {
    let p = match util::parse(&args[1..], &["e", "f", "m", "A", "B", "C", "regexp", "file", "max-count", "include", "exclude"]) {
        Ok(p) => p,
        Err(e) => {
            eprintln!("grep: {e}");
            return 2;
        }
    };
    let syntax = forced.unwrap_or(if p.has_any(&["F", "fixed-strings"]) {
        Syntax::Fixed
    } else if p.has_any(&["E", "extended-regexp", "P"]) {
        Syntax::Extended
    } else {
        Syntax::Basic
    });
    let mut patterns: Vec<String> = p.values("e");
    patterns.extend(p.values("regexp"));
    for file in p.values("f").into_iter().chain(p.values("file")) {
        match std::fs::read_to_string(&file) {
            Ok(text) => patterns.extend(text.lines().map(str::to_string)),
            Err(e) => {
                eprintln!("grep: {file}: {}", util::io_err(&e));
                return 2;
            }
        }
    }
    let mut operands = p.operands.clone();
    if patterns.is_empty() {
        if operands.is_empty() {
            eprintln!("usage: grep [OPTION]... PATTERN [FILE]...");
            return 2;
        }
        patterns.push(operands.remove(0).to_string_lossy().into_owned());
    }
    let regex = match compile(&patterns, syntax, p.has_any(&["i", "ignore-case", "y"]), p.has_any(&["w", "word-regexp"]), p.has_any(&["x", "line-regexp"])) {
        Ok(r) => r,
        Err(e) => {
            eprintln!("grep: {e}");
            return 2;
        }
    };
    let recursive = p.has_any(&["r", "R", "recursive", "dereference-recursive"]);
    if operands.is_empty() {
        operands.push(OsString::from(if recursive { "." } else { "-" }));
    }
    let context = p.value("C").and_then(|v| v.parse().ok()).unwrap_or(0);
    let o = Options {
        invert: p.has_any(&["v", "invert-match"]),
        line_numbers: p.has_any(&["n", "line-number"]),
        count: p.has_any(&["c", "count"]),
        files_with: p.has_any(&["l", "files-with-matches"]),
        files_without: p.has_any(&["L", "files-without-match"]),
        only_matching: p.has_any(&["o", "only-matching"]),
        quiet: p.has_any(&["q", "quiet", "silent"]),
        no_messages: p.has_any(&["s", "no-messages"]),
        with_name: if p.has_any(&["h", "no-filename"]) {
            false
        } else {
            p.has_any(&["H", "with-filename"]) || recursive || operands.len() > 1
        },
        color: match p.value("color").or(p.value("colour")) {
            Some("always") => true,
            Some("never") => false,
            Some(_) | None => p.has("color") && util::isatty(1),
        },
        max_count: p.value("m").or(p.value("max-count")).and_then(|v| v.parse().ok()),
        after: p.value("A").and_then(|v| v.parse().ok()).unwrap_or(context),
        before: p.value("B").and_then(|v| v.parse().ok()).unwrap_or(context),
        include: p.values("include"),
        exclude: p.values("exclude"),
    };
    let mut out = util::stdout();
    let mut any_match = false;
    let mut error = false;
    for op in &operands {
        let path = Path::new(op);
        if op != "-" && path.is_dir() {
            if recursive {
                walk(path, &regex, &o, &mut out, &mut any_match, &mut error);
            } else if !o.no_messages {
                eprintln!("grep: {}: Is a directory", op.to_string_lossy());
            }
            continue;
        }
        let name = op.to_string_lossy().into_owned();
        let shown = if op == "-" { "(standard input)".to_string() } else { name };
        match util::open_input(op) {
            Ok(input) => match search(input, &shown, &regex, &o, &mut out) {
                Ok(found) => any_match |= found,
                Err(_) => break,
            },
            Err(e) => {
                error = true;
                if !o.no_messages {
                    eprintln!("grep: {}: {}", op.to_string_lossy(), util::io_err(&e));
                }
            }
        }
        if o.quiet && any_match {
            break;
        }
    }
    let flushed = util::finish(out);
    if error && !(o.quiet && any_match) {
        2
    } else if any_match {
        flushed
    } else {
        1
    }
}

/// Basic regular expressions: `\(` `\)` `\{` `\}` `\|` `\+` `\?` are the operators and the bare
/// characters are literal, the other way round from extended ones.
pub fn basic_to_extended(pattern: &str) -> String {
    let mut out = String::with_capacity(pattern.len());
    let mut chars = pattern.chars().peekable();
    let mut in_class = false;
    while let Some(c) = chars.next() {
        if in_class {
            out.push(c);
            if c == ']' {
                in_class = false;
            }
            continue;
        }
        match c {
            '\\' => match chars.next() {
                Some(n @ ('(' | ')' | '{' | '}' | '|' | '+' | '?')) => out.push(n),
                Some(n) => {
                    out.push('\\');
                    out.push(n);
                }
                None => out.push_str("\\\\"),
            },
            '(' | ')' | '{' | '}' | '|' | '+' | '?' => {
                out.push('\\');
                out.push(c);
            }
            '[' => {
                in_class = true;
                out.push(c);
                // `[]abc]` and `[^]abc]`: the first ']' is a literal.
                if chars.peek() == Some(&'^') {
                    out.push(chars.next().unwrap());
                }
                if chars.peek() == Some(&']') {
                    out.push_str("\\]");
                    chars.next();
                }
            }
            _ => out.push(c),
        }
    }
    out
}

fn compile(patterns: &[String], syntax: Syntax, fold: bool, word: bool, line: bool) -> Result<Regex, String> {
    let parts: Vec<String> = patterns
        .iter()
        .map(|p| match syntax {
            Syntax::Fixed => regex_lite::escape(p),
            Syntax::Basic => basic_to_extended(p),
            Syntax::Extended => p.clone(),
        })
        .map(|p| {
            if line {
                format!("^(?:{p})$")
            } else if word {
                format!("\\b(?:{p})\\b")
            } else {
                format!("(?:{p})")
            }
        })
        .collect();
    RegexBuilder::new(&parts.join("|")).case_insensitive(fold).build().map_err(|e| e.to_string())
}

fn walk(dir: &Path, regex: &Regex, o: &Options, out: &mut impl Write, any: &mut bool, error: &mut bool) {
    let read = match std::fs::read_dir(dir) {
        Ok(r) => r,
        Err(e) => {
            *error = true;
            if !o.no_messages {
                eprintln!("grep: {}: {}", dir.display(), util::io_err(&e));
            }
            return;
        }
    };
    let mut children: Vec<_> = read.flatten().collect();
    children.sort_by_key(|e| e.file_name());
    for child in children {
        let path = child.path();
        let Ok(ft) = child.file_type() else { continue };
        if ft.is_dir() {
            walk(&path, regex, o, out, any, error);
        } else if ft.is_file() {
            let name = child.file_name();
            let bytes = std::os::unix::ffi::OsStrExt::as_bytes(name.as_os_str());
            if !o.include.is_empty() && !o.include.iter().any(|g| util::glob_match(g.as_bytes(), bytes, false)) {
                continue;
            }
            if o.exclude.iter().any(|g| util::glob_match(g.as_bytes(), bytes, false)) {
                continue;
            }
            match std::fs::File::open(&path) {
                Ok(f) => {
                    if let Ok(found) = search(Box::new(f), &path.to_string_lossy(), regex, o, out) {
                        *any |= found;
                    }
                }
                Err(e) => {
                    *error = true;
                    if !o.no_messages {
                        eprintln!("grep: {}: {}", path.display(), util::io_err(&e));
                    }
                }
            }
        }
    }
}

/// Searches one input; Err only when the output is closed.
fn search(input: Box<dyn Read>, name: &str, regex: &Regex, o: &Options, out: &mut impl Write) -> std::io::Result<bool> {
    let mut reader = BufReader::with_capacity(64 * 1024, input);
    // A NUL in the first block marks a binary file: report a match, never print its lines.
    let binary = reader.fill_buf().map(|b| b[..b.len().min(8192)].contains(&0)).unwrap_or(false);
    let mut count = 0u64;
    let mut line_no = 0u64;
    let mut raw = Vec::new();
    let mut before: std::collections::VecDeque<(u64, String)> = std::collections::VecDeque::new();
    let mut after_left = 0usize;
    let mut last_printed = 0u64;
    let listing = o.files_with || o.files_without || o.quiet || o.count;
    loop {
        raw.clear();
        match reader.read_until(b'\n', &mut raw) {
            Ok(0) => break,
            Ok(_) => {}
            Err(_) => break,
        }
        line_no += 1;
        let text = String::from_utf8_lossy(raw.strip_suffix(b"\n").unwrap_or(&raw));
        let text = text.strip_suffix('\r').unwrap_or(&text).to_string();
        let matched = regex.is_match(&text) != o.invert;
        if !matched {
            if after_left > 0 && !listing && !binary {
                print_line(out, name, line_no, &text, '-', o, None)?;
                last_printed = line_no;
                after_left -= 1;
            } else if o.before > 0 {
                before.push_back((line_no, text));
                if before.len() > o.before {
                    before.pop_front();
                }
            }
            continue;
        }
        count += 1;
        if listing || binary {
            if o.quiet || o.files_with || o.files_without || binary {
                break;
            }
        } else {
            if (o.before > 0 || o.after > 0) && last_printed > 0 && before.front().map(|(n, _)| *n).unwrap_or(line_no) > last_printed + 1 {
                writeln!(out, "--")?;
            }
            for (n, t) in before.drain(..) {
                print_line(out, name, n, &t, '-', o, None)?;
            }
            if o.only_matching && !o.invert {
                for m in regex.find_iter(&text) {
                    if !m.as_str().is_empty() {
                        print_line(out, name, line_no, m.as_str(), ':', o, None)?;
                    }
                }
            } else {
                print_line(out, name, line_no, &text, ':', o, if o.invert { None } else { Some(regex) })?;
            }
            last_printed = line_no;
            after_left = o.after;
        }
        if o.max_count.is_some_and(|m| count >= m) {
            break;
        }
    }
    let found = count > 0;
    if o.quiet {
        return Ok(found);
    }
    if o.count {
        if o.with_name {
            writeln!(out, "{name}:{count}")?;
        } else {
            writeln!(out, "{count}")?;
        }
    } else if o.files_with && found {
        writeln!(out, "{name}")?;
    } else if o.files_without && !found {
        writeln!(out, "{name}")?;
    } else if binary && found && !o.files_without {
        writeln!(out, "Binary file {name} matches")?;
    }
    Ok(found)
}

fn print_line(out: &mut impl Write, name: &str, line_no: u64, text: &str, sep: char, o: &Options, highlight: Option<&Regex>) -> std::io::Result<()> {
    if o.with_name {
        if o.color {
            write!(out, "\x1b[35m{name}\x1b[36m{sep}\x1b[0m")?;
        } else {
            write!(out, "{name}{sep}")?;
        }
    }
    if o.line_numbers {
        if o.color {
            write!(out, "\x1b[32m{line_no}\x1b[36m{sep}\x1b[0m")?;
        } else {
            write!(out, "{line_no}{sep}")?;
        }
    }
    match (o.color, highlight) {
        (true, Some(re)) => {
            let mut last = 0;
            for m in re.find_iter(text) {
                if m.as_str().is_empty() {
                    continue;
                }
                out.write_all(text[last..m.start()].as_bytes())?;
                write!(out, "\x1b[01;31m{}\x1b[0m", m.as_str())?;
                last = m.end();
            }
            out.write_all(text[last..].as_bytes())?;
        }
        _ => out.write_all(text.as_bytes())?,
    }
    out.write_all(b"\n")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn basic_regex_translation() {
        assert_eq!(basic_to_extended("a\\(b\\)c"), "a(b)c");
        assert_eq!(basic_to_extended("a(b)c+"), "a\\(b\\)c\\+");
        assert_eq!(basic_to_extended("x\\{2\\}"), "x{2}");
        assert_eq!(basic_to_extended("[]a]"), "[\\]a]");
        let re = compile(&["err\\|warn".into()], Syntax::Basic, false, false, false).unwrap();
        assert!(re.is_match("a warn line"));
        let re = compile(&["a.b".into()], Syntax::Fixed, false, false, false).unwrap();
        assert!(re.is_match("xa.by") && !re.is_match("axb"));
        let re = compile(&["foo".into()], Syntax::Extended, true, true, false).unwrap();
        assert!(re.is_match("a FOO b") && !re.is_match("foobar"));
    }
}
