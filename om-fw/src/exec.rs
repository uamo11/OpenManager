//! Running the programs of the system, as root, without trusting anything around.

use crate::sys::{self, Errno, Fd};
use alloc::format;
use alloc::string::String;
use alloc::vec;
use alloc::vec::Vec;

/// Only where the system keeps its own: PATH may lead to a folder of another app.
const PLACES: [&str; 6] = ["/system/bin", "/system/xbin", "/vendor/bin", "/sbin", "/usr/sbin", "/usr/bin"];
/// All that the programs get: nothing of ours, so no LD_PRELOAD either.
const ENVIRONMENT: [&str; 3] =
    ["PATH=/system/bin:/system/xbin:/vendor/bin:/sbin:/usr/sbin:/usr/bin", "ANDROID_ROOT=/system", "ANDROID_DATA=/data"];
const TIMEOUT: i64 = 15_000;

pub fn find(name: &str) -> Option<String> {
    PLACES.iter().map(|place| format!("{place}/{name}")).find(|path| sys::is_file(path))
}

/// What the program printed, or why it failed.
pub fn run(program: &str, args: &[&str], input: &str) -> Result<String, String> {
    let name = program.rsplit('/').next().unwrap_or_default();
    let mut all = vec![program];
    all.extend_from_slice(args);
    match talk(&all, input.as_bytes()) {
        Ok((0, output, _)) => Ok(output),
        Ok((status, _, errors)) if errors.trim().is_empty() => Err(format!("{name}: it failed ({status:#x})")),
        Ok((_, _, errors)) => Err(format!("{name}: {}", errors.trim())),
        Err(e) => Err(format!("{name}: {e}")),
    }
}

/// Runs a program to its end: its status, what it printed and its errors.
fn talk(args: &[&str], mut input: &[u8]) -> Result<(i32, String, String), Errno> {
    let end = sys::now() + TIMEOUT;
    let (stdin, to) = sys::pipe()?;
    let (from, stdout) = sys::pipe()?;
    let (from_errors, stderr) = sys::pipe()?;
    let child = sys::start(args, &ENVIRONMENT, [&stdin, &stdout, &stderr])?;
    drop((stdin, stdout, stderr));

    // Writing must not wait: the program may be waiting for us to read.
    to.do_not_wait()?;
    let mut to = Some(to);
    let mut from = [Some(from), Some(from_errors)];
    let mut texts = [Vec::new(), Vec::new()];
    let mut buffer = [0; 8192];
    while from.iter().any(Option::is_some) {
        if input.is_empty() {
            to = None;
        }
        // poll() skips the ones with a negative number.
        let wait = |fd: &Option<Fd>, events| libc::pollfd { fd: fd.as_ref().map_or(-1, Fd::number), events, revents: 0 };
        let mut waits = [wait(&from[0], libc::POLLIN), wait(&from[1], libc::POLLIN), wait(&to, libc::POLLOUT)];
        if sys::poll(&mut waits, (end - sys::now()).max(0) as i32)? == 0 {
            return Err(Errno(libc::ETIMEDOUT));
        }
        for i in 0..from.len() {
            if let (true, Some(fd)) = (waits[i].revents != 0, &from[i]) {
                match fd.read(&mut buffer)? {
                    0 => from[i] = None,
                    n => texts[i].extend_from_slice(&buffer[..n]),
                }
            }
        }
        if let (true, Some(fd)) = (waits[2].revents != 0, &to) {
            match fd.write(input) {
                Ok(n) => input = &input[n..],
                Err(Errno(libc::EAGAIN)) => {}
                // It ended without reading everything: its status tells why.
                Err(_) => input = &[],
            }
        }
    }
    let status = child.wait();
    let [output, errors] = texts.map(|t| String::from_utf8_lossy(&t).into_owned());
    Ok((status, output, errors))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sh(script: &str, input: &str) -> Result<String, String> {
        run("/bin/sh", &["-c", script], input)
    }

    #[test]
    fn gives_the_input_and_takes_the_output() {
        // More than what fits in a pipe, both ways.
        let text = "0123456789abcdef".repeat(20_000);
        assert_eq!(sh("cat", &text).unwrap(), text);
        assert_eq!(sh("cat", "").unwrap(), "");
    }

    #[test]
    fn a_failure_brings_its_errors() {
        assert_eq!(sh("echo out; echo no >&2; exit 3", "").unwrap_err(), "sh: no");
        assert_eq!(sh("exit 3", "").unwrap_err(), "sh: it failed (0x300)");
        // It does not read what it gets, and that is not a failure.
        assert_eq!(sh("echo ok", &"x".repeat(200_000)).unwrap(), "ok\n");
    }

    #[test]
    fn the_program_gets_only_our_environment() {
        let given = sh("env", "").unwrap();
        for line in ENVIRONMENT {
            assert!(given.contains(line), "{line}");
        }
        assert!(!given.contains("CARGO"), "{given}");
    }

    #[test]
    fn a_missing_program_is_an_error() {
        assert_eq!(find("om-fw-no-such-program"), None);
        assert!(run("/om-fw-no-such-program", &[], "").is_err());
    }
}
