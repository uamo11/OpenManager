//! The system calls, and the only `unsafe` of the crate: the compiler refuses it anywhere else.
//!
//! There is no std in the program (the tests do have it): the part of std that prints backtraces
//! when it panics was 200 KB, four times all the rest, and it cannot be left out. What is needed
//! of it is here: memory, files, processes and netlink sockets.

use alloc::ffi::CString;
use alloc::vec;
use alloc::vec::Vec;
use core::ffi::{c_char, c_int, CStr};
use core::fmt;
use core::mem::{size_of, zeroed};
use core::ptr::null;

#[cfg(target_os = "android")]
use libc::__errno as errno_place;
#[cfg(not(target_os = "android"))]
use libc::__errno_location as errno_place;

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Errno(pub i32);

impl Errno {
    fn last() -> Errno {
        // SAFETY: it is always the address of the errno of this thread.
        Errno(unsafe { *errno_place() })
    }
}

impl fmt::Display for Errno {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        // SAFETY: strerror() gives a text that ends in zero for any number. The next call may
        // change it, but there is no other thread, and it is read before.
        let text = unsafe { CStr::from_ptr(libc::strerror(self.0)) };
        write!(f, "{} ({})", text.to_str().unwrap_or("error"), self.0)
    }
}

type Result<T> = core::result::Result<T, Errno>;

/// The answer of a call that gives -1 when it fails, repeating the ones a signal cut.
fn check(mut call: impl FnMut() -> isize) -> Result<usize> {
    loop {
        if let Ok(n) = usize::try_from(call()) {
            return Ok(n);
        }
        let e = Errno::last();
        if e.0 != libc::EINTR {
            return Err(e);
        }
    }
}

/// Something open, that closes itself.
pub struct Fd(c_int);

impl Drop for Fd {
    fn drop(&mut self) {
        // SAFETY: it is ours, and nobody uses it after this.
        unsafe { libc::close(self.0) };
    }
}

fn read_number(fd: c_int, buffer: &mut [u8]) -> Result<usize> {
    // SAFETY: the pointer and the length are those of `buffer`, alive during the call.
    check(|| unsafe { libc::read(fd, buffer.as_mut_ptr().cast(), buffer.len()) })
}

fn write_number(fd: c_int, bytes: &[u8]) -> Result<usize> {
    // SAFETY: the pointer and the length are those of `bytes`, alive during the call.
    check(|| unsafe { libc::write(fd, bytes.as_ptr().cast(), bytes.len()) })
}

/// Everything up to the end, or a little more than `limit` if it is longer.
fn read_all(fd: c_int, limit: usize) -> Result<Vec<u8>> {
    let mut all = Vec::new();
    let mut buffer = [0; 8192];
    while all.len() <= limit {
        match read_number(fd, &mut buffer)? {
            0 => break,
            n => all.extend_from_slice(&buffer[..n]),
        }
    }
    Ok(all)
}

impl Fd {
    pub fn number(&self) -> c_int {
        self.0
    }

    pub fn read(&self, buffer: &mut [u8]) -> Result<usize> {
        read_number(self.0, buffer)
    }

    pub fn write(&self, bytes: &[u8]) -> Result<usize> {
        write_number(self.0, bytes)
    }

    pub fn do_not_wait(&self) -> Result<()> {
        // SAFETY: only numbers go in.
        check(|| unsafe { libc::fcntl(self.0, libc::F_SETFL, libc::O_NONBLOCK) } as isize).map(|_| ())
    }
}

pub fn read_stdin(limit: usize) -> Result<Vec<u8>> {
    read_all(0, limit)
}

pub fn print(text: &str) {
    write_whole(1, text);
}

pub fn print_error(text: &str) {
    write_whole(2, text);
}

/// Nobody reading is not a failure of ours.
fn write_whole(fd: c_int, text: &str) {
    let mut left = text.as_bytes();
    while let Ok(n) = write_number(fd, left) {
        left = &left[n..];
        if n == 0 || left.is_empty() {
            return;
        }
    }
}

fn c_path(path: &str) -> Result<CString> {
    CString::new(path).map_err(|_| Errno(libc::EINVAL))
}

fn open(path: &str, flags: c_int) -> Result<Fd> {
    let path = c_path(path)?;
    // SAFETY: the path ends in zero and is alive during the call.
    let fd = check(|| unsafe { libc::open(path.as_ptr(), libc::O_RDONLY | libc::O_CLOEXEC | flags) } as isize)?;
    Ok(Fd(fd as c_int))
}

pub fn read_file(path: &str) -> Result<Vec<u8>> {
    read_all(open(path, 0)?.number(), usize::MAX)
}

/// The start of a file. More than `limit` bytes tell that there was more.
pub fn read_file_up_to(path: &str, limit: usize) -> Result<Vec<u8>> {
    read_all(open(path, 0)?.number(), limit)
}

/// Where a link leads, cut to what fits in `buffer`. Returns how much of it was filled.
pub fn read_link(path: &str, buffer: &mut [u8]) -> Result<usize> {
    let path = c_path(path)?;
    // SAFETY: the path ends in zero, and the pointer and the length are those of `buffer`, both
    // alive during the call.
    check(|| unsafe { libc::readlink(path.as_ptr(), buffer.as_mut_ptr().cast(), buffer.len()) })
}

/// The entries of a folder that are numbers: in /proc, the processes and what each one has open.
pub struct Numbers(*mut libc::DIR);

pub fn numbers_in(path: &str) -> Result<Numbers> {
    let path = c_path(path)?;
    // SAFETY: the path ends in zero and is alive during the call.
    let folder = unsafe { libc::opendir(path.as_ptr()) };
    if folder.is_null() {
        return Err(Errno::last());
    }
    Ok(Numbers(folder))
}

impl Iterator for Numbers {
    type Item = u32;

    fn next(&mut self) -> Option<u32> {
        loop {
            // SAFETY: the folder is open until this is dropped.
            let entry = unsafe { libc::readdir(self.0) };
            if entry.is_null() {
                return None;
            }
            // SAFETY: the entry is valid until the next readdir(), and its name ends in zero.
            let name = unsafe { CStr::from_ptr((&raw const (*entry).d_name).cast()) };
            if let Some(number) = name.to_str().ok().and_then(|name| name.parse().ok()) {
                return Some(number);
            }
        }
    }
}

impl Drop for Numbers {
    fn drop(&mut self) {
        // SAFETY: it is ours, and nobody uses it after this.
        unsafe { libc::closedir(self.0) };
    }
}

/// To read what there is now: after it comes EAGAIN, instead of waiting for more.
pub fn open_without_waiting(path: &str) -> Result<Fd> {
    open(path, libc::O_NONBLOCK)
}

/// What the system knows of what is there, if there is something.
fn look(path: &str) -> Option<libc::stat> {
    let path = c_path(path).ok()?;
    // SAFETY: a stat of zeros is valid, and both pointers are alive during the call.
    let stat = unsafe {
        let mut stat: libc::stat = zeroed();
        check(|| libc::stat(path.as_ptr(), &mut stat) as isize).ok()?;
        stat
    };
    Some(stat)
}

/// Its kind: S_IFREG, S_IFCHR...
#[allow(clippy::unnecessary_cast)]
fn kind(path: &str) -> Option<u32> {
    look(path).map(|stat| stat.st_mode as u32 & libc::S_IFMT as u32)
}

/// The UID it belongs to.
pub fn owner(path: &str) -> Option<u32> {
    look(path).map(|stat| stat.st_uid)
}

pub fn exists(path: &str) -> bool {
    kind(path).is_some()
}

#[allow(clippy::unnecessary_cast)]
pub fn is_file(path: &str) -> bool {
    kind(path) == Some(libc::S_IFREG as u32)
}

#[allow(clippy::unnecessary_cast)]
pub fn is_char_device(path: &str) -> bool {
    kind(path) == Some(libc::S_IFCHR as u32)
}

pub fn is_root() -> bool {
    // SAFETY: it takes nothing and cannot fail.
    unsafe { libc::geteuid() == 0 }
}

/// Milliseconds of a clock that never goes back.
pub fn now() -> i64 {
    clock(libc::CLOCK_MONOTONIC)
}

/// Milliseconds since 1970, by the clock of the phone.
pub fn wall_clock() -> i64 {
    clock(libc::CLOCK_REALTIME)
}

fn clock(which: libc::clockid_t) -> i64 {
    // SAFETY: a timespec of zeros is valid, and the pointer is alive during the call.
    let time = unsafe {
        let mut time: libc::timespec = zeroed();
        libc::clock_gettime(which, &mut time);
        time
    };
    #[allow(clippy::unnecessary_cast)]
    (time.tv_sec as i64 * 1000 + time.tv_nsec as i64 / 1_000_000)
}

/// The two ends of a pipe: to read and to write.
pub fn pipe() -> Result<(Fd, Fd)> {
    let mut ends = [0; 2];
    // SAFETY: the pointer is to the two numbers that it fills.
    check(|| unsafe { libc::pipe2(ends.as_mut_ptr(), libc::O_CLOEXEC) } as isize)?;
    Ok((Fd(ends[0]), Fd(ends[1])))
}

pub fn poll(waits: &mut [libc::pollfd], milliseconds: i32) -> Result<usize> {
    // SAFETY: the pointer and the count are those of `waits`, alive during the call.
    check(|| unsafe { libc::poll(waits.as_mut_ptr(), waits.len() as libc::nfds_t, milliseconds) } as isize)
}

/// A process we started. It is never left behind, whatever happens.
pub struct Child(libc::pid_t);

impl Child {
    /// Its status, as waitpid() gives it: 0 is that all went well.
    pub fn wait(mut self) -> i32 {
        self.reap()
    }

    fn reap(&mut self) -> i32 {
        let mut status = 0;
        // SAFETY: the pointer is to `status`, alive during the call.
        let waited = check(|| unsafe { libc::waitpid(self.0, &mut status, 0) } as isize);
        self.0 = 0;
        waited.map_or(-1, |_| status)
    }
}

impl Drop for Child {
    fn drop(&mut self) {
        if self.0 > 0 {
            // SAFETY: nobody waited for it yet, so the number is still its own.
            unsafe { libc::kill(self.0, libc::SIGKILL) };
            self.reap();
        }
    }
}

/// Starts args[0], with its input, output and errors in these three.
pub fn start(args: &[&str], environment: &[&str], ends: [&Fd; 3]) -> Result<Child> {
    let texts = |list: &[&str]| list.iter().map(|t| c_path(t)).collect::<Result<Vec<_>>>();
    let (args, environment) = (texts(args)?, texts(environment)?);
    if args.is_empty() {
        return Err(Errno(libc::EINVAL));
    }
    let pointers = |list: &[CString]| list.iter().map(|t| t.as_ptr()).chain([null()]).collect::<Vec<_>>();
    let (argv, envp) = (pointers(&args), pointers(&environment));
    // SAFETY: until execve the child only calls functions that are safe after a fork, with memory
    // that was ready before it: the two lists end in null, and so does each text in zero. The
    // three ends are above 2, because main() leaves nothing below closed.
    unsafe {
        match libc::fork() {
            -1 => Err(Errno::last()),
            0 => {
                for (i, end) in ends.iter().enumerate() {
                    if libc::dup2(end.0, i as c_int) < 0 {
                        libc::_exit(126);
                    }
                }
                // We ignore it, and that would be inherited.
                libc::signal(libc::SIGPIPE, libc::SIG_DFL);
                libc::execve(argv[0], argv.as_ptr(), envp.as_ptr());
                libc::_exit(127)
            }
            pid => Ok(Child(pid)),
        }
    }
}

/// A netlink socket, which waits for an answer that long at most.
/// What bpf(2) is told. Each command reads its own fields, from the same place.
#[repr(C)]
union BpfAttr {
    map: BpfMap,
    element: BpfElement,
    program: BpfProgram,
    object: BpfObject,
    run: BpfRun,
    all: [u64; 16],
}

#[derive(Clone, Copy)]
#[repr(C)]
struct BpfMap {
    kind: u32,
    key_size: u32,
    value_size: u32,
    max_entries: u32,
}

#[derive(Clone, Copy)]
#[repr(C, align(8))]
struct BpfElement {
    map: u32,
    _space: u32,
    key: u64,
    value: u64,
    flags: u64,
}

#[derive(Clone, Copy)]
#[repr(C, align(8))]
struct BpfProgram {
    kind: u32,
    count: u32,
    code: u64,
    license: u64,
    log_level: u32,
    log_size: u32,
    log: u64,
}

#[derive(Clone, Copy)]
#[repr(C, align(8))]
struct BpfObject {
    path: u64,
    file: u32,
    flags: u32,
}

#[derive(Clone, Copy)]
#[repr(C, align(8))]
struct BpfRun {
    program: u32,
    answer: u32,
    size_in: u32,
    size_out: u32,
    data_in: u64,
}

/// `fill` puts the fields of the command; the rest is zero, as the kernel asks.
fn bpf(command: c_int, fill: impl FnOnce(&mut BpfAttr)) -> Result<(usize, BpfAttr)> {
    let mut attr = BpfAttr { all: [0; 16] };
    fill(&mut attr);
    // SAFETY: the pointer and the size are those of `attr`. The addresses in it are of things that
    // the callers below keep until it returns, as long as they say.
    let n = check(|| unsafe { libc::syscall(libc::SYS_bpf, command, &mut attr as *mut BpfAttr, size_of::<BpfAttr>()) } as isize)?;
    Ok((n, attr))
}

/// Since Linux 5.11 it is not needed: before, 64 KB was all that a program could ask for.
pub fn allow_much_memory() {
    let all = libc::rlimit { rlim_cur: libc::RLIM_INFINITY, rlim_max: libc::RLIM_INFINITY };
    // SAFETY: the pointer is to `all`, alive during the call.
    unsafe { libc::setrlimit(libc::RLIMIT_MEMLOCK, &all) };
}

pub fn bpf_array(count: u32, value_size: u32) -> Result<Fd> {
    const ARRAY: u32 = 2;
    let map = BpfMap { kind: ARRAY, key_size: 4, value_size, max_entries: count };
    bpf(0, |a| a.map = map).map(|(fd, _)| Fd(fd as c_int))
}

/// The values of the map are of 16 bytes.
pub fn bpf_put(map: &Fd, key: u32, value: &[u64; 2]) -> Result<()> {
    let (key, value) = (&key as *const u32 as usize as u64, value.as_ptr() as usize as u64);
    bpf(2, |a| a.element = BpfElement { map: map.0 as u32, _space: 0, key, value, flags: 0 }).map(|_| ())
}

/// One of BPF_PROG_TYPE_SOCKET_FILTER, which is what xt_bpf takes.
pub fn bpf_program(code: &[u64]) -> Result<Fd> {
    const SOCKET_FILTER: u32 = 1;
    let program = BpfProgram {
        kind: SOCKET_FILTER,
        count: code.len() as u32,
        code: code.as_ptr() as usize as u64,
        license: c"GPL".as_ptr() as usize as u64,
        log_level: 0,
        log_size: 0,
        log: 0,
    };
    bpf(5, |a| a.program = program).map(|(fd, _)| Fd(fd as c_int))
}

fn bpf_object(command: c_int, path: &str, file: u32) -> Result<usize> {
    let path = c_path(path)?;
    let object = BpfObject { path: path.as_ptr() as usize as u64, file, flags: 0 };
    bpf(command, |a| a.object = object).map(|(n, _)| n)
}

pub fn bpf_pin(program: &Fd, path: &str) -> Result<()> {
    bpf_object(6, path, program.0 as u32).map(|_| ())
}

pub fn bpf_open(path: &str) -> Result<Fd> {
    bpf_object(7, path, 0).map(|fd| Fd(fd as c_int))
}

/// What the program answers to a packet.
#[cfg(test)]
pub fn bpf_run(program: &Fd, packet: &[u8]) -> Result<u32> {
    let run = BpfRun {
        program: program.0 as u32,
        answer: 0,
        size_in: packet.len() as u32,
        size_out: 0,
        data_in: packet.as_ptr() as usize as u64,
    };
    let (_, attr) = bpf(10, |a| a.run = run)?;
    // SAFETY: all of it is numbers, and any of them is right.
    Ok(unsafe { attr.run.answer })
}

pub fn remove_file(path: &str) {
    if let Ok(path) = c_path(path) {
        // SAFETY: a text that ends in zero, alive during the call.
        unsafe { libc::unlink(path.as_ptr()) };
    }
}

pub fn rename(from: &str, to: &str) -> Result<()> {
    let (from, to) = (c_path(from)?, c_path(to)?);
    // SAFETY: two texts that end in zero, alive during the call.
    check(|| unsafe { libc::rename(from.as_ptr(), to.as_ptr()) } as isize).map(|_| ())
}

/// Goes on as another process for SELinux. There is no way back: see [in_child].
pub fn become_context(name: &str) -> Result<()> {
    let file = open("/proc/self/attr/current", libc::O_WRONLY)?;
    write_number(file.0, name.as_bytes()).map(|_| ())
}

/// Does something in a copy of this process, that ends with it.
pub fn in_child(work: impl FnOnce() -> Result<()>) -> Result<()> {
    // SAFETY: there is no other thread, so the child can go on as if it were the same.
    match unsafe { libc::fork() } {
        -1 => Err(Errno::last()),
        0 => {
            let code = work().map_or_else(|e| e.0.clamp(1, 255), |_| 0);
            // SAFETY: it only ends the child, without what the program does when it ends.
            unsafe { libc::_exit(code) }
        }
        pid => match Child(pid).wait() {
            0 => Ok(()),
            status if libc::WIFEXITED(status) => Err(Errno(libc::WEXITSTATUS(status))),
            _ => Err(Errno(libc::ECHILD)),
        },
    }
}

pub fn netlink(protocol: c_int, seconds: u8) -> Result<Fd> {
    // SAFETY: only numbers go in.
    let fd = check(|| unsafe { libc::socket(libc::AF_NETLINK, libc::SOCK_RAW | libc::SOCK_CLOEXEC, protocol) } as isize)?;
    let fd = Fd(fd as c_int);
    // SAFETY: a timeval of zeros is valid.
    let mut wait: libc::timeval = unsafe { zeroed() };
    wait.tv_sec = seconds.into();
    let size = size_of::<libc::timeval>() as libc::socklen_t;
    // SAFETY: the pointer and the size are those of `wait`, alive during the call.
    check(|| unsafe {
        libc::setsockopt(fd.0, libc::SOL_SOCKET, libc::SO_RCVTIMEO, (&raw const wait).cast(), size) as isize
    })?;
    Ok(fd)
}

/// The next message, its whole size (it may not have fit) and whether the kernel sent it: another
/// process could.
pub fn receive(socket: &Fd, buffer: &mut [u8]) -> Result<(usize, bool)> {
    // SAFETY: a sockaddr_nl of zeros is valid.
    let mut from: libc::sockaddr_nl = unsafe { zeroed() };
    let got = check(|| {
        let mut size = size_of::<libc::sockaddr_nl>() as libc::socklen_t;
        // SAFETY: each pointer goes with the size of what it points to, alive during the call.
        unsafe {
            libc::recvfrom(
                socket.0,
                buffer.as_mut_ptr().cast(),
                buffer.len(),
                libc::MSG_TRUNC,
                (&raw mut from).cast(),
                &mut size,
            )
        }
    })?;
    Ok((got, from.nl_pid == 0))
}

/// The name of an interface from its number.
pub fn iface_name(index: u32) -> Option<Vec<u8>> {
    let mut name = vec![0u8; libc::IF_NAMESIZE];
    // SAFETY: the buffer has the IF_NAMESIZE bytes that the function asks for.
    if unsafe { libc::if_indextoname(index, name.as_mut_ptr().cast()) }.is_null() {
        return None;
    }
    name.truncate(name.iter().position(|b| *b == 0)?);
    Some(name)
}

/// The arguments after the name of the program, or nothing if one is not text.
///
/// # Safety
/// They must be the ones main() got.
#[cfg_attr(test, allow(dead_code))]
unsafe fn arguments(count: c_int, values: *const *const c_char) -> Option<Vec<&'static str>> {
    (1..usize::try_from(count).ok()?).map(|i| CStr::from_ptr(*values.add(i)).to_str().ok()).collect()
}

/// What std does before main() and when something goes wrong.
#[cfg(not(test))]
mod start {
    use super::*;
    use core::alloc::{GlobalAlloc, Layout};

    #[no_mangle]
    extern "C" fn main(count: c_int, values: *const *const c_char) -> c_int {
        // SAFETY: the texts end in zero, only numbers go in otherwise, and there are no threads.
        let arguments = unsafe {
            // A program that ends before reading its input must not take us with it.
            libc::signal(libc::SIGPIPE, libc::SIG_IGN);
            // If 0, 1 or 2 were closed, what we open would take their place.
            loop {
                match libc::open(c"/dev/null".as_ptr(), libc::O_RDWR) {
                    0..=2 => {}
                    fd => {
                        libc::close(fd);
                        break;
                    }
                }
            }
            arguments(count, values)
        };
        crate::run(&arguments.unwrap_or_default())
    }

    struct Malloc;

    #[global_allocator]
    static MALLOC: Malloc = Malloc;

    /// What malloc() promises on every ABI.
    const ALIGN: usize = 2 * size_of::<usize>();

    // SAFETY: it is malloc(), which keeps the contract as long as nobody asks for more alignment
    // than it gives; then there is no memory.
    unsafe impl GlobalAlloc for Malloc {
        unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
            if layout.align() > ALIGN {
                return core::ptr::null_mut();
            }
            libc::malloc(layout.size()).cast()
        }

        unsafe fn dealloc(&self, memory: *mut u8, _: Layout) {
            libc::free(memory.cast());
        }

        unsafe fn realloc(&self, memory: *mut u8, _: Layout, size: usize) -> *mut u8 {
            libc::realloc(memory.cast(), size).cast()
        }
    }

    /// The compiled alloc of Rust names what unwinds a panic, although here a panic never does.
    mod unwind {
        #[no_mangle]
        extern "C" fn rust_eh_personality() {}

        #[no_mangle]
        extern "C" fn _Unwind_Resume() -> ! {
            // SAFETY: it does not come back.
            unsafe { libc::abort() }
        }

        #[cfg(target_arch = "arm")]
        #[no_mangle]
        extern "C" fn __aeabi_unwind_cpp_pr0() {}

        #[cfg(target_arch = "arm")]
        #[no_mangle]
        extern "C" fn __aeabi_unwind_cpp_pr1() {}
    }

    /// A check that failed (an index out of bounds, a sum that overflows): it ends here, and the
    /// kernel keeps the rules it had.
    #[panic_handler]
    fn panic(_: &core::panic::PanicInfo) -> ! {
        print("{\"ok\":false,\"error\":\"internal error\"}\n");
        // SAFETY: it does not come back.
        unsafe { libc::abort() }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn errors_have_text_and_number() {
        assert_eq!(read_file("/om-fw/none"), Err(Errno(libc::ENOENT)));
        assert_eq!(read_file("/a\0b"), Err(Errno(libc::EINVAL)));
        assert!(Errno(libc::ENOENT).to_string().ends_with("(2)"));
        assert!(!Errno(i32::MIN).to_string().is_empty());
    }

    #[test]
    fn knows_what_is_there() {
        assert!(is_char_device("/dev/null") && exists("/dev/null") && !is_file("/dev/null"));
        assert!(is_file("/proc/self/status") && !is_file("/proc") && exists("/proc"));
        assert!(!exists("/om-fw/none"));
    }

    #[test]
    fn lists_the_numbers_of_a_folder() {
        let me = std::process::id();
        assert!(numbers_in("/proc").unwrap().any(|pid| pid == me));
        let (from, _to) = pipe().unwrap();
        assert!(numbers_in("/proc/self/fd").unwrap().any(|fd| fd == from.number() as u32));
        assert_eq!(numbers_in("/om-fw/none").err(), Some(Errno(libc::ENOENT)));
    }

    #[test]
    fn reads_links_and_owners() {
        let mut buffer = [0; 4096];
        let size = read_link("/proc/self/exe", &mut buffer).unwrap();
        assert_eq!(buffer[..size], *std::env::current_exe().unwrap().to_str().unwrap().as_bytes());
        assert_eq!(read_link("/proc/self/exe", &mut buffer[..5]), Ok(5));
        assert_eq!(read_link("/proc", &mut buffer), Err(Errno(libc::EINVAL)));
        // SAFETY: it takes nothing and cannot fail.
        let me = unsafe { libc::geteuid() };
        assert_eq!((owner("/proc/self"), owner("/om-fw/none")), (Some(me), None));
    }

    #[test]
    fn reads_up_to_the_limit() {
        let (from, to) = pipe().unwrap();
        assert_eq!(to.write(&[7; 20_000]), Ok(20_000));
        drop(to);
        let some = read_all(from.number(), 10_000).unwrap().len();
        assert!((10_001..20_000).contains(&some), "{some}");
        assert_eq!(some + read_all(from.number(), usize::MAX).unwrap().len(), 20_000);
    }

    #[test]
    fn the_clock_goes_on() {
        let before = now();
        assert!(before > 0 && now() >= before);
    }

    #[test]
    fn loopback_has_its_name() {
        assert_eq!(iface_name(1).as_deref(), Some(&b"lo"[..]));
        assert_eq!(iface_name(0), None);
    }

    #[test]
    fn arguments_without_the_program() {
        let texts = [c"om-fw", c"kill", c"--uid"].map(CStr::as_ptr);
        // SAFETY: three texts that end in zero.
        assert_eq!(unsafe { arguments(3, texts.as_ptr()) }, Some(vec!["kill", "--uid"]));
        assert_eq!(unsafe { arguments(0, texts.as_ptr()) }, Some(vec![]));
        let odd = [c"om-fw".as_ptr(), c"\xff".as_ptr()];
        assert_eq!(unsafe { arguments(2, odd.as_ptr()) }, None);
    }
}
