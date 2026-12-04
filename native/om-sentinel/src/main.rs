//! om-sentinel: runs a program (a script's shell, a binary) as OpenManager's root sentinel.
//!
//!   om-sentinel [--dfroot] [--deadman] [--user-policy block|ask] [--guard-dir DIR] [--exempt DIR]...
//!               [--stats FILE] [--log FILE] [--quiet] [--test-system DIR]... -- PROGRAM [ARGS...]
//!
//! With --dfroot, nothing may write a partition, the OS or the boot chain, mount, load kernel code or
//! reboot. With --deadman, nothing may wipe them (deleting OS files, writing partitions). Either way,
//! the ways around the sentinel (io_uring, ptrace, writing another program's memory) are refused.
//! Hiding the command does not help: the kernel tells the sentinel the real syscall and path.
//! With --user-policy, deleting or overwriting any file that already exists (outside --exempt) follows
//! the script's policy: block refuses it, ask lets OpenManager ask (through --guard-dir); both are
//! written to OpenManager's Activity log. It needs no root: a program may trace its own children.

mod policy;
mod regs;
mod seccomp;
mod sys_tables;
mod trace;

use std::ffi::CString;

fn usage() -> ! {
    eprintln!("usage: om-sentinel [--dfroot] [--deadman] [--user-policy block|ask] [--guard-dir DIR] [--exempt DIR] [--stats FILE] [--log FILE] [--quiet] -- PROGRAM [ARGS...]");
    std::process::exit(125);
}

fn main() {
    let args: Vec<String> = std::env::args().collect();
    let mut dfroot = false;
    let mut deadman = false;
    let mut quiet = false;
    let mut log_path: Option<String> = None;
    let mut extra_system = Vec::new();
    let mut user = trace::UserPolicy::Off;
    let mut guard_dir: Option<String> = None;
    let mut exempt: Vec<String> = Vec::new();
    let mut stats: Option<String> = None;
    let mut i = 1;
    while i < args.len() {
        match args[i].as_str() {
            "--dfroot" => dfroot = true,
            "--deadman" => deadman = true,
            "--quiet" => quiet = true,
            "--log" => {
                i += 1;
                log_path = Some(args.get(i).cloned().unwrap_or_else(|| usage()));
            }
            "--user-policy" => {
                i += 1;
                user = match args.get(i).map(String::as_str) {
                    Some("block") => trace::UserPolicy::Block,
                    Some("ask") => trace::UserPolicy::Ask,
                    Some("off") => trace::UserPolicy::Off,
                    _ => usage(),
                };
            }
            "--guard-dir" => {
                i += 1;
                guard_dir = Some(policy::normalize(args.get(i).map(String::as_str).unwrap_or_else(|| usage())));
            }
            "--exempt" => {
                i += 1;
                exempt.push(policy::normalize(args.get(i).map(String::as_str).unwrap_or_else(|| usage())));
            }
            "--stats" => {
                i += 1;
                stats = Some(args.get(i).cloned().unwrap_or_else(|| usage()));
            }
            "--test-system" => {
                i += 1;
                extra_system.push(policy::normalize(args.get(i).map(String::as_str).unwrap_or_else(|| usage())));
            }
            // Tests: one plain syscall from this binary (a 32-bit build checks the compat path).
            "--probe-unlink" | "--probe-write" => {
                let path = CString::new(args.get(i + 1).cloned().unwrap_or_else(|| usage())).unwrap_or_default();
                let r = unsafe {
                    if args[i] == "--probe-unlink" {
                        libc::unlink(path.as_ptr())
                    } else {
                        libc::open(path.as_ptr(), libc::O_WRONLY | libc::O_CREAT | libc::O_TRUNC, 0o644)
                    }
                };
                let err = std::io::Error::last_os_error();
                println!("probe {} -> {}", if r >= 0 { "ok" } else { "error" }, if r >= 0 { String::new() } else { err.to_string() });
                std::process::exit(if r >= 0 { 0 } else { 1 });
            }
            "--version" => {
                println!("om-sentinel {}", env!("CARGO_PKG_VERSION"));
                return;
            }
            "--" => {
                i += 1;
                break;
            }
            _ => break,
        }
        i += 1;
    }
    let program: Vec<String> = args[i.min(args.len())..].to_vec();
    if program.is_empty() {
        usage();
    }
    // Already supervised (a sentinel started inside a protected script): the outer sentinel's
    // filter and tracer stay on every process it starts, so this one just runs the program.
    // TracerPid comes from the kernel; a script cannot fake it.
    let traced = std::fs::read_to_string("/proc/self/status")
        .ok()
        .and_then(|s| s.lines().find(|l| l.starts_with("TracerPid:")).map(|l| l[10..].trim() != "0"))
        .unwrap_or(false);
    if traced || (!dfroot && !deadman && user == trace::UserPolicy::Off) {
        // Nothing (more) to protect: run it as it is.
        let cargs: Vec<CString> = program.iter().map(|a| CString::new(a.as_str()).unwrap_or_default()).collect();
        let mut ptrs: Vec<*const libc::c_char> = cargs.iter().map(|c| c.as_ptr()).collect();
        ptrs.push(std::ptr::null());
        unsafe { libc::execvp(ptrs[0], ptrs.as_ptr()) };
        eprintln!("[OpenManager] {}: {}", program[0], std::io::Error::last_os_error());
        std::process::exit(127);
    }
    let log = log_path.and_then(|p| std::fs::OpenOptions::new().create(true).append(true).open(p).ok());
    let mut tracer = trace::Tracer::new(trace::Options {
        dfroot,
        deadman,
        log,
        quiet,
        policy: policy::Policy { extra_system },
        user,
        guard_dir,
        exempt,
        stats,
    });
    let code = tracer.run(&program);
    std::process::exit(code);
}
