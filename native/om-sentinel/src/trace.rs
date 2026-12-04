//! The supervisor: every process of the program is traced; each watched syscall is judged on the
//! real path it would touch (cwd, dirfd and symbolic links resolved) and refused with EPERM when it
//! would wipe or rewrite the OS, a partition or the boot chain.

use crate::policy::{self, Policy, Zone};
use crate::regs::Regs;
use crate::seccomp;
use crate::sys_tables::Sys;
use std::collections::{HashMap, HashSet};
use std::ffi::CString;
use std::io::Write;
use std::os::unix::fs::FileTypeExt;

const PTRACE_EVENT_FORK: i32 = 1;
const PTRACE_EVENT_VFORK: i32 = 2;
const PTRACE_EVENT_CLONE: i32 = 3;
const PTRACE_EVENT_EXEC: i32 = 4;
const PTRACE_EVENT_SECCOMP: i32 = 7;
const PTRACE_O_TRACESYSGOOD: i32 = 1;
const PTRACE_O_TRACEFORK: i32 = 2;
const PTRACE_O_TRACEVFORK: i32 = 4;
const PTRACE_O_TRACECLONE: i32 = 8;
const PTRACE_O_TRACEEXEC: i32 = 0x10;
const PTRACE_O_TRACESECCOMP: i32 = 0x80;
const PTRACE_O_EXITKILL: i32 = 0x10_0000;
const AT_FDCWD: i32 = -100;
const S_IFMT: u64 = 0o170000;
const S_IFBLK: u64 = 0o060000;
const MS_REMOUNT: u64 = 32;
const MS_BIND: u64 = 4096;
const MS_MOVE: u64 = 8192;

pub struct Options {
    pub dfroot: bool,
    /// Dead Man is what applies whenever DFRoot is off (the sentinel only runs with one of them).
    #[allow(dead_code)]
    pub deadman: bool,
    pub log: Option<std::fs::File>,
    pub quiet: bool,
    pub policy: Policy,
}

#[derive(Clone, Copy, PartialEq, Eq)]
enum Reason {
    Dfroot,
    DeadMan,
    /// Would let the program get around the sentinel (io_uring, ptrace, raw memory writes...).
    Escape,
}

impl Reason {
    fn label(self) -> &'static str {
        match self {
            Reason::Dfroot => "DFRoot",
            Reason::DeadMan => "Dead Man",
            Reason::Escape => "escape",
        }
    }
}

struct Verdict {
    deny: Option<Reason>,
    path: String,
    /// Allowed but worth a line in the log (a change outside the user's storage).
    notable: bool,
}

impl Verdict {
    fn allow(path: String) -> Verdict {
        Verdict { deny: None, path, notable: false }
    }
}

fn ptrace(req: libc::c_uint, pid: i32, addr: usize, data: usize) -> libc::c_long {
    unsafe { libc::ptrace(req as _, pid, addr as *mut libc::c_void, data as *mut libc::c_void) }
}

fn read_link(path: &str) -> Option<String> {
    std::fs::read_link(path).ok().map(|p| p.to_string_lossy().into_owned())
}

/// A NUL-terminated string from the program's memory.
fn read_string(pid: i32, addr: u64) -> Option<String> {
    if addr == 0 {
        return None;
    }
    use std::os::unix::fs::FileExt;
    let f = std::fs::File::open(format!("/proc/{}/mem", pid)).ok()?;
    let mut out = Vec::new();
    let mut buf = [0u8; 256];
    let mut at = addr;
    while out.len() < 4096 {
        let n = f.read_at(&mut buf, at).ok()?;
        if n == 0 {
            return None;
        }
        if let Some(z) = buf[..n].iter().position(|&b| b == 0) {
            out.extend_from_slice(&buf[..z]);
            return Some(String::from_utf8_lossy(&out).into_owned());
        }
        out.extend_from_slice(&buf[..n]);
        at += n as u64;
    }
    Some(String::from_utf8_lossy(&out).into_owned())
}

fn read_u64(pid: i32, addr: u64) -> Option<u64> {
    use std::os::unix::fs::FileExt;
    let f = std::fs::File::open(format!("/proc/{}/mem", pid)).ok()?;
    let mut b = [0u8; 8];
    f.read_exact_at(&mut b, addr).ok()?;
    Some(u64::from_ne_bytes(b))
}

struct Resolved {
    path: String,
    zone: Zone,
    disk: bool,
}

pub struct Tracer {
    opts: Options,
    /// Processes stopped after a refused syscall, waiting for its exit to set EPERM.
    pending_exit: HashMap<i32, u8>,
    known: HashSet<i32>,
    old_kernel: bool,
    /// Messages already shown in the terminal (a program retrying the same thing says it once).
    shown: HashSet<String>,
    /// Stop signals handed to a process: its next stop with that signal is the stop itself.
    injected_stop: HashMap<i32, i32>,
}

impl Tracer {
    pub fn new(opts: Options) -> Tracer {
        let mut uts: libc::utsname = unsafe { std::mem::zeroed() };
        unsafe { libc::uname(&mut uts) };
        let release: String = uts.release.iter().take_while(|&&c| c != 0).map(|&c| c as u8 as char).collect();
        let mut it = release.split(|c: char| !c.is_ascii_digit()).filter_map(|s| s.parse::<u32>().ok());
        let (major, minor) = (it.next().unwrap_or(0), it.next().unwrap_or(0));
        // Before 4.8 the seccomp stop comes before the syscall-entry stop.
        let old_kernel = (major, minor) < (4, 8);
        Tracer { opts, pending_exit: HashMap::new(), known: HashSet::new(), old_kernel, shown: HashSet::new(), injected_stop: HashMap::new() }
    }

    fn resolve(&self, pid: i32, dirfd: u64, path: &str, follow: bool) -> Resolved {
        let dirfd = dirfd as u32 as i32;
        let joined = if path.starts_with('/') {
            path.to_string()
        } else {
            let base = if dirfd == AT_FDCWD {
                read_link(&format!("/proc/{}/cwd", pid))
            } else {
                read_link(&format!("/proc/{}/fd/{}", pid, dirfd))
            };
            match base {
                Some(b) => format!("{}/{}", b, path),
                // Unknown folder: judged by the name alone.
                None => format!("/?/{}", path),
            }
        };
        let lexical = policy::normalize(&joined);
        // The real place: symbolic links in the folders (and the last one when followed).
        let mut real = lexical.clone();
        if follow {
            if let Ok(c) = std::fs::canonicalize(&lexical) {
                real = c.to_string_lossy().into_owned();
            }
        }
        if real == lexical {
            if let Some(slash) = lexical.rfind('/') {
                let (dir, name) = lexical.split_at(slash);
                let dir = if dir.is_empty() { "/" } else { dir };
                if let Ok(c) = std::fs::canonicalize(dir) {
                    real = policy::normalize(&format!("{}{}", c.to_string_lossy(), name));
                }
            }
        }
        let zone = policy::worst(self.opts.policy.classify(&lexical), self.opts.policy.classify(&real));
        let disk = policy::is_disk_path(&lexical) || policy::is_disk_path(&real) ||
            std::fs::metadata(&real).map(|m| m.file_type().is_block_device()).unwrap_or(false);
        Resolved { path: if real != lexical { format!("{} -> {}", lexical, real) } else { lexical }, zone, disk }
    }

    fn fd_path(&self, pid: i32, fd: u64) -> Resolved {
        let fd = fd as u32 as i32;
        let target = read_link(&format!("/proc/{}/fd/{}", pid, fd)).unwrap_or_else(|| format!("fd:{}", fd));
        let zone = if target.starts_with('/') { self.opts.policy.classify(&target) } else { Zone::Other };
        let disk = policy::is_disk_path(&target) ||
            std::fs::metadata(format!("/proc/{}/fd/{}", pid, fd)).map(|m| m.file_type().is_block_device()).unwrap_or(false);
        Resolved { path: target, zone, disk }
    }

    fn delete(&self, r: Resolved) -> Verdict {
        if r.disk {
            return Verdict { deny: Some(self.main_reason()), path: r.path, notable: true };
        }
        let volatile = policy::is_volatile(&r.path);
        if !volatile && policy::is_protected(r.zone) {
            return Verdict { deny: Some(self.main_reason()), path: r.path, notable: true };
        }
        let notable = !matches!(r.zone, Zone::User | Zone::UserStorageRoot);
        Verdict { deny: None, path: r.path, notable }
    }

    fn modify(&self, r: Resolved) -> Verdict {
        if r.disk {
            return Verdict { deny: Some(self.main_reason()), path: r.path, notable: true };
        }
        if policy::is_process_memory(&r.path) || r.path.split(" -> ").any(policy::is_process_memory) {
            return Verdict { deny: Some(Reason::Escape), path: r.path, notable: true };
        }
        if policy::is_volatile(&r.path) {
            return Verdict { deny: None, notable: !r.path.starts_with("/dev/"), path: r.path };
        }
        let refuse = if self.opts.dfroot {
            policy::is_protected(r.zone)
        } else {
            // Dead Man is about wiping: changing an OS file is allowed, "/" and its folders are not.
            matches!(r.zone, Zone::Root | Zone::RootChild)
        };
        let notable = !matches!(r.zone, Zone::User | Zone::UserStorageRoot);
        Verdict { deny: if refuse { Some(self.main_reason()) } else { None }, path: r.path, notable }
    }

    fn main_reason(&self) -> Reason {
        if self.opts.dfroot { Reason::Dfroot } else { Reason::DeadMan }
    }

    /// DFRoot refuses it outright; Dead Man lets it through (it does not wipe anything) but logs it.
    fn dfroot_only(&self, what: String) -> Verdict {
        Verdict { deny: if self.opts.dfroot { Some(Reason::Dfroot) } else { None }, path: what, notable: true }
    }

    fn judge(&self, pid: i32, sys: Sys, r: &Regs) -> Verdict {
        let a = |i: usize| r.arg(i);
        let s = |i: usize| read_string(pid, a(i)).unwrap_or_default();
        let both = |v1: Verdict, v2: Verdict| -> Verdict {
            if v1.deny.is_some() { v1 } else if v2.deny.is_some() { v2 } else {
                Verdict { deny: None, notable: v1.notable || v2.notable, path: format!("{} => {}", v1.path, v2.path) }
            }
        };
        let write_open = |flags: u64| flags as u32 & seccomp::WRITE_FLAGS != 0;
        match sys {
            Sys::Unlink | Sys::Rmdir => self.delete(self.resolve(pid, AT_FDCWD as u64, &s(0), false)),
            Sys::Unlinkat => self.delete(self.resolve(pid, a(0), &s(1), false)),
            Sys::Rename => both(
                self.delete(self.resolve(pid, AT_FDCWD as u64, &s(0), false)),
                self.modify(self.resolve(pid, AT_FDCWD as u64, &s(1), false)),
            ),
            Sys::Renameat | Sys::Renameat2 => both(
                self.delete(self.resolve(pid, a(0), &s(1), false)),
                self.modify(self.resolve(pid, a(2), &s(3), false)),
            ),
            Sys::Open => {
                if !write_open(a(1)) { return Verdict::allow(s(0)); }
                self.modify(self.resolve(pid, AT_FDCWD as u64, &s(0), true))
            }
            Sys::Creat => self.modify(self.resolve(pid, AT_FDCWD as u64, &s(0), true)),
            Sys::Openat => {
                if !write_open(a(2)) { return Verdict::allow(s(1)); }
                self.modify(self.resolve(pid, a(0), &s(1), true))
            }
            Sys::Openat2 => {
                let flags = read_u64(pid, a(2)).unwrap_or(u64::MAX);
                if !write_open(flags) { return Verdict::allow(s(1)); }
                self.modify(self.resolve(pid, a(0), &s(1), true))
            }
            Sys::Truncate | Sys::Truncate64 | Sys::Chmod | Sys::Chown | Sys::Chown32 | Sys::Setxattr |
            Sys::Removexattr => self.modify(self.resolve(pid, AT_FDCWD as u64, &s(0), true)),
            Sys::Lchown | Sys::Lchown32 | Sys::Lsetxattr | Sys::Lremovexattr =>
                self.modify(self.resolve(pid, AT_FDCWD as u64, &s(0), false)),
            Sys::Ftruncate | Sys::Ftruncate64 | Sys::Fchmod | Sys::Fchown | Sys::Fchown32 | Sys::Fsetxattr |
            Sys::Fremovexattr => self.modify(self.fd_path(pid, a(0))),
            Sys::Fchmodat | Sys::Fchmodat2 | Sys::Fchownat => self.modify(self.resolve(pid, a(0), &s(1), true)),
            Sys::Link | Sys::Symlink => self.modify(self.resolve(pid, AT_FDCWD as u64, &s(1), false)),
            Sys::Linkat => self.modify(self.resolve(pid, a(2), &s(3), false)),
            Sys::Symlinkat => self.modify(self.resolve(pid, a(1), &s(2), false)),
            Sys::Mkdir => self.modify(self.resolve(pid, AT_FDCWD as u64, &s(0), false)),
            Sys::Mkdirat => self.modify(self.resolve(pid, a(0), &s(1), false)),
            Sys::Mknod | Sys::Mknodat => {
                let (dirfd, path, mode) = if sys == Sys::Mknod { (AT_FDCWD as u64, s(0), a(1)) } else { (a(0), s(1), a(2)) };
                let target = self.resolve(pid, dirfd, &path, false);
                if mode & S_IFMT == S_IFBLK {
                    // A new door to a partition, anywhere.
                    return Verdict { deny: Some(self.main_reason()), path: format!("block device {}", target.path), notable: true };
                }
                self.modify(target)
            }
            Sys::Mount => {
                let source = read_string(pid, a(0)).unwrap_or_default();
                let target = self.resolve(pid, AT_FDCWD as u64, &s(1), true);
                let flags = a(3);
                let what = format!("{} on {}", if source.is_empty() { "-" } else { &source }, target.path);
                if self.opts.dfroot {
                    return Verdict { deny: Some(Reason::Dfroot), path: what, notable: true };
                }
                // Dead Man: no door from the user's folders into the OS or a partition.
                let src = if source.starts_with('/') { Some(self.resolve(pid, AT_FDCWD as u64, &source, true)) } else { None };
                let src_bad = src.as_ref().map_or(false, |r| r.disk || (flags & (MS_BIND | MS_MOVE) != 0 && policy::is_protected(r.zone)));
                let remount_root = flags & MS_REMOUNT != 0 && target.zone == Zone::Root;
                Verdict { deny: if src_bad || remount_root { Some(Reason::DeadMan) } else { None }, path: what, notable: true }
            }
            Sys::Umount | Sys::Umount2 => self.dfroot_only(s(0)),
            Sys::PivotRoot | Sys::Chroot | Sys::Reboot | Sys::InitModule | Sys::FinitModule | Sys::DeleteModule |
            Sys::KexecLoad | Sys::KexecFileLoad | Sys::Swapon | Sys::Swapoff => self.dfroot_only(match sys {
                Sys::PivotRoot | Sys::Chroot | Sys::Swapon | Sys::Swapoff | Sys::DeleteModule => s(0),
                _ => String::new(),
            }),
            Sys::Ioctl => {
                let fd = self.fd_path(pid, a(0));
                if fd.disk {
                    Verdict { deny: Some(self.main_reason()), path: format!("{} ioctl 0x{:x}", fd.path, a(1) as u32), notable: true }
                } else {
                    Verdict::allow(fd.path)
                }
            }
            Sys::Ptrace | Sys::ProcessVmWritev | Sys::IoUringSetup | Sys::OpenByHandleAt | Sys::Fsopen |
            Sys::Fsconfig | Sys::Fsmount | Sys::MoveMount | Sys::OpenTree | Sys::MountSetattr => {
                Verdict { deny: Some(Reason::Escape), path: String::new(), notable: true }
            }
        }
    }

    fn report(&mut self, pid: i32, sys: Sys, v: &Verdict) {
        if let Some(reason) = v.deny {
            let line = if v.path.is_empty() {
                format!("[OpenManager] Blocked {} ({})", sys.name(), reason.label())
            } else {
                format!("[OpenManager] Blocked {} {} ({})", sys.name(), v.path, reason.label())
            };
            if !self.opts.quiet && self.shown.len() < 50 && self.shown.insert(line.clone()) {
                let _ = writeln!(std::io::stderr(), "{}", line);
            }
        }
        if v.deny.is_none() && !v.notable {
            return;
        }
        if let Some(log) = self.opts.log.as_mut() {
            let esc = |t: &str| t.replace('\\', "\\\\").replace('"', "\\\"").replace('\n', "\\n");
            let _ = writeln!(
                log,
                "{{\"pid\":{},\"sys\":\"{}\",\"path\":\"{}\",\"verdict\":\"{}\",\"reason\":\"{}\"}}",
                pid,
                sys.name(),
                esc(&v.path),
                if v.deny.is_some() { "deny" } else { "allow" },
                v.deny.map_or("", |r| r.label())
            );
        }
    }

    fn on_seccomp(&mut self, pid: i32) {
        let mut msg: libc::c_ulong = 0;
        ptrace(libc::PTRACE_GETEVENTMSG as _, pid, 0, &mut msg as *mut _ as usize);
        let (_, sys) = seccomp::decode_data(msg as u32);
        let Some(mut regs) = Regs::read(pid) else {
            ptrace(libc::PTRACE_CONT as _, pid, 0, 0);
            return;
        };
        let verdict = self.judge(pid, sys, &regs);
        self.report(pid, sys, &verdict);
        if verdict.deny.is_some() {
            regs.neutralize(pid);
            // Old kernels stop once more at the syscall entry before the exit.
            self.pending_exit.insert(pid, if self.old_kernel { 2 } else { 1 });
            ptrace(libc::PTRACE_SYSCALL as _, pid, 0, 0);
        } else {
            ptrace(libc::PTRACE_CONT as _, pid, 0, 0);
        }
    }

    fn on_syscall_stop(&mut self, pid: i32) {
        let Some(left) = self.pending_exit.get_mut(&pid) else {
            ptrace(libc::PTRACE_CONT as _, pid, 0, 0);
            return;
        };
        *left -= 1;
        if *left > 0 {
            ptrace(libc::PTRACE_SYSCALL as _, pid, 0, 0);
            return;
        }
        self.pending_exit.remove(&pid);
        if let Some(mut regs) = Regs::read(pid) {
            regs.set_error(pid, libc::EPERM);
        }
        ptrace(libc::PTRACE_CONT as _, pid, 0, 0);
    }

    /// Runs argv under supervision; returns its exit code.
    pub fn run(&mut self, argv: &[String]) -> i32 {
        let filter = seccomp::build();
        let cargs: Vec<CString> = argv.iter().map(|a| CString::new(a.as_str()).unwrap_or_default()).collect();
        let mut ptrs: Vec<*const libc::c_char> = cargs.iter().map(|c| c.as_ptr()).collect();
        ptrs.push(std::ptr::null());
        let child = unsafe { libc::fork() };
        if child < 0 {
            eprintln!("[OpenManager] sentinel: fork failed");
            return 126;
        }
        if child == 0 {
            unsafe {
                libc::prctl(libc::PR_SET_PDEATHSIG, libc::SIGKILL);
                if ptrace(libc::PTRACE_TRACEME as _, 0, 0, 0) != 0 {
                    libc::_exit(126);
                }
                libc::raise(libc::SIGSTOP);
                if let Err(e) = seccomp::install(&filter) {
                    // A kernel without seccomp filters (some Android 6/7 phones): the script runs as
                    // before, with the command guard and the seatbelt, instead of not running at all.
                    let _ = writeln!(
                        std::io::stderr(),
                        "[OpenManager] sentinel unavailable on this kernel ({}): running with the command guard only.",
                        e
                    );
                }
                libc::execvp(ptrs[0], ptrs.as_ptr());
                let _ = writeln!(std::io::stderr(), "[OpenManager] {}: {}", argv[0], std::io::Error::last_os_error());
                libc::_exit(127);
            }
        }
        // Ctrl+C and the like are for the program; the sentinel stays to the end.
        unsafe {
            libc::signal(libc::SIGINT, libc::SIG_IGN);
            libc::signal(libc::SIGQUIT, libc::SIG_IGN);
            libc::signal(libc::SIGHUP, libc::SIG_IGN);
            libc::signal(libc::SIGTSTP, libc::SIG_IGN);
        }
        let mut status = 0;
        unsafe { libc::waitpid(child, &mut status, libc::__WALL) };
        if !libc::WIFSTOPPED(status) {
            return 126;
        }
        let opts = PTRACE_O_EXITKILL | PTRACE_O_TRACESECCOMP | PTRACE_O_TRACEFORK | PTRACE_O_TRACEVFORK |
            PTRACE_O_TRACECLONE | PTRACE_O_TRACEEXEC | PTRACE_O_TRACESYSGOOD;
        ptrace(libc::PTRACE_SETOPTIONS as _, child, 0, opts as usize);
        self.known.insert(child);
        ptrace(libc::PTRACE_CONT as _, child, 0, 0);

        let mut exit_code = 0;
        loop {
            let mut st = 0;
            let pid = unsafe { libc::waitpid(-1, &mut st, libc::__WALL) };
            if pid < 0 {
                if std::io::Error::last_os_error().raw_os_error() == Some(libc::EINTR) {
                    continue;
                }
                break; // ECHILD: everyone is gone.
            }
            if libc::WIFEXITED(st) || libc::WIFSIGNALED(st) {
                if pid == child {
                    exit_code = if libc::WIFEXITED(st) { libc::WEXITSTATUS(st) } else { 128 + libc::WTERMSIG(st) };
                }
                self.known.remove(&pid);
                self.pending_exit.remove(&pid);
                self.injected_stop.remove(&pid);
                continue;
            }
            if !libc::WIFSTOPPED(st) {
                continue;
            }
            let sig = libc::WSTOPSIG(st);
            let event = (st >> 16) & 0xff;
            if sig == libc::SIGTRAP | 0x80 {
                self.on_syscall_stop(pid);
            } else if sig == libc::SIGTRAP && event == PTRACE_EVENT_SECCOMP {
                self.on_seccomp(pid);
            } else if sig == libc::SIGTRAP &&
                (event == PTRACE_EVENT_FORK || event == PTRACE_EVENT_VFORK || event == PTRACE_EVENT_CLONE ||
                    event == PTRACE_EVENT_EXEC)
            {
                ptrace(libc::PTRACE_CONT as _, pid, 0, 0);
            } else if sig == libc::SIGSTOP && self.known.insert(pid) {
                // A new process starts stopped: let it go without that SIGSTOP.
                ptrace(libc::PTRACE_CONT as _, pid, 0, 0);
            } else if matches!(sig, libc::SIGSTOP | libc::SIGTSTP | libc::SIGTTIN | libc::SIGTTOU) {
                if self.injected_stop.remove(&pid) == Some(sig) {
                    // The group stop that follows: going on (never handing the signal again).
                    ptrace(libc::PTRACE_CONT as _, pid, 0, 0);
                } else {
                    self.injected_stop.insert(pid, sig);
                    ptrace(libc::PTRACE_CONT as _, pid, 0, sig as usize);
                }
            } else {
                // A real signal for the program.
                ptrace(libc::PTRACE_CONT as _, pid, 0, sig as usize);
            }
        }
        exit_code
    }
}
