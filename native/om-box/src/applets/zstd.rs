use crate::util;
use ruzstd::decoding::StreamingDecoder;
use ruzstd::encoding::{compress, CompressionLevel};
use std::cell::RefCell;
use std::ffi::OsString;
use std::fs::File;
use std::io::{self, BufRead, BufReader, Read, Write};
use std::path::{Path, PathBuf};
use std::rc::Rc;

/// The compressor unwraps every read and write: these adapters keep the first I/O error instead
/// (the source then ends, the drain drops the rest) so the caller can report it.
struct SafeSource<R: Read> {
    inner: R,
    error: Rc<RefCell<Option<io::Error>>>,
}

impl<R: Read> Read for SafeSource<R> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        if self.error.borrow().is_some() {
            return Ok(0);
        }
        match self.inner.read(buf) {
            Ok(n) => Ok(n),
            Err(e) => {
                *self.error.borrow_mut() = Some(e);
                Ok(0)
            }
        }
    }
}

struct SafeDrain<W: Write> {
    inner: W,
    error: Rc<RefCell<Option<io::Error>>>,
}

impl<W: Write> Write for SafeDrain<W> {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        if self.error.borrow().is_none() {
            if let Err(e) = self.inner.write_all(buf) {
                *self.error.borrow_mut() = Some(e);
            }
        }
        Ok(buf.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        if self.error.borrow().is_none() {
            if let Err(e) = self.inner.flush() {
                *self.error.borrow_mut() = Some(e);
            }
        }
        Ok(())
    }
}

/// zstd level 1 (the fastest; what a phone can afford on big folders).
pub fn compress_stream(input: impl Read, output: impl Write) -> io::Result<()> {
    let error = Rc::new(RefCell::new(None));
    let source = SafeSource { inner: input, error: error.clone() };
    let mut drain = SafeDrain { inner: output, error: error.clone() };
    compress(source, &mut drain, CompressionLevel::Fastest);
    let _ = drain.flush();
    drop(drain);
    let taken = error.borrow_mut().take();
    match taken {
        Some(e) => Err(e),
        None => Ok(()),
    }
}

/// Decodes every frame of the input (zstd files can be concatenated).
pub fn decompress_stream(input: impl Read, output: &mut impl Write) -> io::Result<()> {
    let mut reader = BufReader::with_capacity(128 * 1024, input);
    let mut first = true;
    loop {
        if !first && reader.fill_buf()?.is_empty() {
            return Ok(());
        }
        first = false;
        let mut decoder = StreamingDecoder::new(&mut reader)
            .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, format!("not zstd data ({e})")))?;
        io::copy(&mut decoder, output)?;
    }
}

/// A reader that decodes zstd frames one after another (used by tar).
pub struct ZstdReader<R: Read> {
    reader: Option<BufReader<R>>,
    decoder: Option<StreamingDecoder<BufReader<R>, ruzstd::decoding::FrameDecoder>>,
}

impl<R: Read> ZstdReader<R> {
    pub fn new(input: R) -> Self {
        ZstdReader { reader: Some(BufReader::with_capacity(128 * 1024, input)), decoder: None }
    }
}

impl<R: Read> Read for ZstdReader<R> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        loop {
            if let Some(decoder) = self.decoder.as_mut() {
                let n = decoder.read(buf)?;
                if n > 0 || buf.is_empty() {
                    return Ok(n);
                }
                self.reader = Some(self.decoder.take().unwrap().into_inner());
            }
            let mut reader = self.reader.take().unwrap();
            if reader.fill_buf()?.is_empty() {
                self.reader = Some(reader);
                return Ok(0);
            }
            match StreamingDecoder::new(reader) {
                Ok(d) => self.decoder = Some(d),
                Err(e) => return Err(io::Error::new(io::ErrorKind::InvalidData, format!("not zstd data ({e})"))),
            }
        }
    }
}

pub fn main(args: &[OsString]) -> i32 {
    run(args, false, false)
}

pub fn main_unzstd(args: &[OsString]) -> i32 {
    run(args, true, false)
}

pub fn main_zstdcat(args: &[OsString]) -> i32 {
    run(args, true, true)
}

/// zstd [-d] [-c] [-k] [-f] [--rm] [-q] [-o FILE] [FILE...] (the source is kept, like zstd does)
fn run(args: &[OsString], force_decompress: bool, force_stdout: bool) -> i32 {
    let p = match util::parse(&args[1..], &["o", "output", "T", "threads", "long"]) {
        Ok(p) => p,
        Err(e) => {
            eprintln!("zstd: {e}");
            return 2;
        }
    };
    let decompress = force_decompress || p.has_any(&["d", "decompress", "uncompress"]);
    let to_stdout = force_stdout || p.has_any(&["c", "stdout"]);
    let force = p.has_any(&["f", "force"]);
    let remove = p.has("rm");
    let quiet = p.has_any(&["q", "quiet"]);
    let output = p.value("o").or(p.value("output")).map(PathBuf::from);
    let mut files = p.operands.clone();
    if files.is_empty() {
        files.push(OsString::from("-"));
    }
    let mut status = 0;
    for file in &files {
        let from_stdin = file == "-";
        let input: Box<dyn Read> = match util::open_input(file) {
            Ok(i) => i,
            Err(e) => {
                eprintln!("zstd: {}: {}", file.to_string_lossy(), util::io_err(&e));
                status = 1;
                continue;
            }
        };
        let target: Option<PathBuf> = if to_stdout || (from_stdin && output.is_none()) {
            None
        } else if let Some(o) = &output {
            Some(o.clone())
        } else if decompress {
            let name = file.to_string_lossy();
            match name.strip_suffix(".zst").or(name.strip_suffix(".zstd")) {
                Some(stem) => Some(PathBuf::from(stem)),
                None if name.ends_with(".tzst") => Some(PathBuf::from(format!("{}.tar", name.trim_end_matches(".tzst")))),
                None => {
                    eprintln!("zstd: {name}: unknown suffix (.zst expected); use -o or -c");
                    status = 1;
                    continue;
                }
            }
        } else {
            Some(PathBuf::from(format!("{}.zst", file.to_string_lossy())))
        };
        let result = match &target {
            None => {
                let mut out = util::stdout();
                let r = if decompress { decompress_stream(input, &mut out) } else { compress_stream(input, &mut out) };
                r.and_then(|_| out.flush())
            }
            Some(path) => write_file(path, force, |out| {
                if decompress { decompress_stream(input, out) } else { compress_stream(input, out) }
            }),
        };
        match result {
            Ok(()) => {
                if let Some(path) = &target {
                    if !quiet && util::isatty(2) {
                        let before = std::fs::metadata(file).map(|m| m.len()).unwrap_or(0);
                        let after = std::fs::metadata(path).map(|m| m.len()).unwrap_or(0);
                        eprintln!("{} : {} => {} bytes, {}", file.to_string_lossy(), before, after, path.display());
                    }
                    if remove && !from_stdin {
                        let _ = std::fs::remove_file(file);
                    }
                }
            }
            Err(e) if e.kind() == io::ErrorKind::BrokenPipe => return 0,
            Err(e) => {
                eprintln!("zstd: {}: {}", file.to_string_lossy(), util::io_err(&e));
                status = 1;
            }
        }
    }
    status
}

/// Writes into a sibling temp file and renames it at the end: a failed run leaves no half file.
fn write_file(path: &Path, force: bool, work: impl FnOnce(&mut io::BufWriter<File>) -> io::Result<()>) -> io::Result<()> {
    if path.exists() && !force {
        return Err(io::Error::new(io::ErrorKind::AlreadyExists, format!("{} already exists (use -f)", path.display())));
    }
    let tmp = path.with_file_name(format!(".{}.ombox-tmp", path.file_name().map(|n| n.to_string_lossy()).unwrap_or_default()));
    let file = File::create(&tmp)?;
    let mut out = io::BufWriter::with_capacity(256 * 1024, file);
    let result = work(&mut out).and_then(|_| out.flush());
    drop(out);
    match result {
        Ok(()) => std::fs::rename(&tmp, path),
        Err(e) => {
            let _ = std::fs::remove_file(&tmp);
            Err(e)
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn round_trip_and_concatenated_frames() {
        let data: Vec<u8> = (0..300_000u32).map(|i| (i % 251) as u8 ^ (i / 1000) as u8).collect();
        let mut packed = Vec::new();
        compress_stream(&data[..], &mut packed).unwrap();
        assert!(packed.len() < data.len());
        let mut unpacked = Vec::new();
        decompress_stream(&packed[..], &mut unpacked).unwrap();
        assert_eq!(unpacked, data);
        let mut twice = packed.clone();
        twice.extend_from_slice(&packed);
        let mut both = Vec::new();
        ZstdReader::new(&twice[..]).read_to_end(&mut both).unwrap();
        assert_eq!(both.len(), data.len() * 2);
        assert!(decompress_stream(&b"not zstd at all"[..], &mut Vec::new()).is_err());
    }
}
