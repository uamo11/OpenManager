//! `om-linux`: runs a program inside the small Alpine Linux of the plugins (proot, no root), and
//! the tools those plugins install (`opencode`, `uv`, `pip`...), each one a link with its name.
//!
//! Everything lives in `$OM_LINUX_DIR` (the app's files/om-linux):
//!   rootfs/       Alpine, extracted by the app
//!   tools/NAME    how to run NAME: lines `runtime=linux|android`, `exec=PATH`, `arg=...`, `env=K=V`
//!   home/         HOME of the tools that are native Android programs
//!   open/         addresses that a tool wants to show in the browser, read by the app
//!
//! Android only runs programs from nativeLibraryDir, so proot and its loader are there, next to
//! this one; the loader maps the downloaded programs, which Android does allow.

use std::collections::BTreeMap;
use std::ffi::{CString, OsStr, OsString};
use std::io::Write;
use std::os::unix::ffi::{OsStrExt, OsStringExt};
use std::path::{Path, PathBuf};

pub const DIR_VAR: &str = "OM_LINUX_DIR";
/// An error, with the same mark as the app's own lines (TerminalStatus.kt) when a person reads it.
macro_rules! say {
    ($($arg:tt)*) => {{
        let mark = if unsafe { libc::isatty(2) } == 1 { "\x1b[1;31m✘\x1b[0m " } else { "" };
        eprintln!("{mark}{}", format!($($arg)*));
    }};
}

const LINUX_PATH: &str = "/root/.local/bin:/root/.venv/bin:/root/.opencode/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin";
const STORAGE: &str = "/storage/emulated/0";

#[derive(Debug, PartialEq, Default)]
pub struct Tool {
    pub android: bool,
    pub exec: String,
    pub args: Vec<String>,
    pub env: Vec<(String, String)>,
}

pub fn parse_tool(text: &str) -> Option<Tool> {
    let mut tool = Tool::default();
    for line in text.lines() {
        let Some((key, value)) = line.split_once('=') else { continue };
        match key {
            "runtime" => tool.android = value == "android",
            "exec" => tool.exec = value.to_string(),
            "arg" => tool.args.push(value.to_string()),
            "env" => {
                if let Some((k, v)) = value.split_once('=') {
                    tool.env.push((k.to_string(), v.to_string()));
                }
            }
            _ => {}
        }
    }
    (!tool.exec.is_empty()).then_some(tool)
}

fn dir() -> Option<PathBuf> {
    std::env::var_os(DIR_VAR).map(PathBuf::from).filter(|d| d.is_absolute() && d.is_dir())
}

/// The installed tool called `name`, if there is one.
pub fn find_tool(name: &str) -> Option<Tool> {
    if name.is_empty() || name.starts_with('.') || name.contains('/') {
        return None;
    }
    parse_tool(&std::fs::read_to_string(dir()?.join("tools").join(name)).ok()?)
}

/// `om-linux [COMMAND [ARGS]...]`: a shell without a command.
pub fn main(args: &[OsString]) -> i32 {
    let mut rest = &args[1..];
    if rest.first().is_some_and(|a| a == "--help" || a == "-h") {
        println!("om-linux [COMMAND [ARGS]...]: runs COMMAND (or a shell) in the Alpine Linux of the plugins.");
        println!("Your files are in /sdcard. Install more programs with: om-linux apk add NAME");
        return 0;
    }
    if rest.first().is_some_and(|a| a == "--") {
        rest = &rest[1..];
    }
    let mut command: Vec<OsString> = rest.to_vec();
    if command.is_empty() {
        command = vec!["/bin/sh".into(), "-l".into()];
    }
    run_linux(command, &[])
}

pub fn run_tool(tool: Tool, user_args: &[OsString]) -> i32 {
    let mut command: Vec<OsString> = vec![tool.exec.into()];
    command.extend(tool.args.into_iter().map(OsString::from));
    command.extend(user_args.iter().cloned());
    if tool.android {
        run_android(command, &tool.env)
    } else {
        run_linux(command, &tool.env)
    }
}

fn run_android(command: Vec<OsString>, env: &[(String, String)]) -> i32 {
    let Some(dir) = dir() else { return no_dir() };
    if is_root() {
        return root_refused();
    }
    let mut vars: BTreeMap<OsString, OsString> = std::env::vars_os().collect();
    for name in ["ENV", "BASH_ENV", "PS1", "LD_LIBRARY_PATH", "LD_PRELOAD"] {
        vars.remove(OsStr::new(name));
    }
    vars.insert("HOME".into(), dir.join("home").into());
    vars.insert("SHELL".into(), "/system/bin/sh".into());
    for (k, v) in env {
        vars.insert(k.into(), v.into());
    }
    exec(&command, vars)
}

fn run_linux(command: Vec<OsString>, env: &[(String, String)]) -> i32 {
    let Some(dir) = dir() else { return no_dir() };
    if !dir.join("rootfs/bin/busybox").exists() {
        say!("om-linux: not installed yet. Install a tool from Plugins and Themes > Store.");
        return 127;
    }
    if is_root() {
        return root_refused();
    }
    if tracer_pid() != 0 {
        // proot and om-sentinel both need ptrace, and a process can have only one tracer.
        say!("om-linux: this session is supervised (Dead Man, DFRoot or a protected run), and Linux tools cannot start inside it. Open a normal terminal tab without root.");
        return 126;
    }
    let Some(libs) = std::fs::read_link("/proc/self/exe").ok().and_then(|p| p.parent().map(Path::to_path_buf)) else {
        say!("om-linux: cannot find proot");
        return 127;
    };
    let cwd = std::env::current_dir().unwrap_or_else(|_| "/".into());
    let fakes = prepare_proc(&dir);
    for name in ["tmp", "shm", "open"] {
        let _ = std::fs::create_dir_all(dir.join(name));
    }
    let mut argv: Vec<OsString> = vec![libs.join("libom_proot.so").into()];
    argv.extend(proot_args(&dir, &cwd, &fakes, |p| p.exists()));
    argv.extend(command);
    let mut vars = linux_env(std::env::vars_os(), env);
    vars.insert("PROOT_LOADER".into(), libs.join("libom_proot_loader.so").into());
    vars.insert("PROOT_TMP_DIR".into(), dir.join("tmp").into());
    if let Some(zone) = time_zone() {
        vars.entry("TZ".into()).or_insert(zone.into());
    }
    exec(&argv, vars)
}

pub fn proot_args(dir: &Path, cwd: &Path, fakes: &[(PathBuf, &'static str)], exists: impl Fn(&Path) -> bool) -> Vec<OsString> {
    let root = dir.join("rootfs");
    let mut out: Vec<OsString> = ["--kill-on-exit", "--link2symlink", "-0", "-L", "-r"].iter().map(OsString::from).collect();
    out.push(root.clone().into());
    let mut bind = |host: &Path, guest: &str| {
        let mut spec = host.as_os_str().to_os_string();
        spec.push(":");
        spec.push(guest);
        out.push("-b".into());
        out.push(spec);
    };
    for p in ["/dev", "/proc", "/sys"] {
        bind(Path::new(p), p);
    }
    bind(Path::new("/dev/urandom"), "/dev/random");
    bind(Path::new("/proc/self/fd"), "/dev/fd");
    bind(Path::new("/proc/self/fd/0"), "/dev/stdin");
    bind(Path::new("/proc/self/fd/1"), "/dev/stdout");
    bind(Path::new("/proc/self/fd/2"), "/dev/stderr");
    bind(&dir.join("shm"), "/dev/shm");
    bind(&dir.join("open"), "/run/om-open");
    for (host, guest) in fakes {
        bind(host, guest);
    }
    if exists(Path::new("/storage")) {
        bind(Path::new("/storage"), "/storage");
    }
    if exists(Path::new(STORAGE)) {
        bind(Path::new(STORAGE), "/sdcard");
    }
    // Where it starts: the same folder as outside, whatever it is.
    let work: PathBuf = if let Ok(inside) = cwd.strip_prefix(&root) {
        Path::new("/").join(inside)
    } else if cwd.starts_with("/storage") || cwd.starts_with("/sdcard") {
        cwd.to_path_buf()
    } else if cwd == Path::new("/") || !exists(cwd) {
        "/root".into()
    } else {
        if let Some(path) = cwd.to_str() {
            bind(cwd, path);
        }
        cwd.to_path_buf()
    };
    out.push("-w".into());
    out.push(work.into());
    out
}

/// The variables of the shell without the ones that only make sense in Android or in its shell.
pub fn linux_env(vars: impl Iterator<Item = (OsString, OsString)>, extra: &[(String, String)]) -> BTreeMap<OsString, OsString> {
    const DROP: &[&str] = &[
        "ENV", "BASH_ENV", "PS1", "HISTFILE", "PREFIX", "SHELL", "TMPDIR", "LD_LIBRARY_PATH", "LD_PRELOAD", "PWD", "OLDPWD",
        "BOOTCLASSPATH", "DEX2OATBOOTCLASSPATH", "SYSTEMSERVERCLASSPATH", "STANDALONE_SYSTEMSERVER_JARS", "CLASSPATH",
        "EXTERNAL_STORAGE", "ASEC_MOUNTPOINT", "DOWNLOAD_CACHE", "MOZ_PLUGIN_PATH",
    ];
    let mut out: BTreeMap<OsString, OsString> = vars
        .filter(|(k, _)| {
            let k = k.to_string_lossy();
            !DROP.contains(&k.as_ref()) && !k.starts_with("OM_") && !k.starts_with("ANDROID_")
        })
        .collect();
    for (k, v) in [
        ("HOME", "/root"),
        ("USER", "root"),
        ("LOGNAME", "root"),
        ("SHELL", "/bin/sh"),
        ("PATH", LINUX_PATH),
        ("LANG", "C.UTF-8"),
        ("TMPDIR", "/tmp"),
        ("BROWSER", "/usr/local/bin/xdg-open"),
    ] {
        out.insert(k.into(), v.into());
    }
    for (k, v) in extra {
        out.insert(k.into(), v.into());
    }
    out
}

/// Android hides some files of /proc from apps, and programs that count CPUs or read the load
/// stop when they are missing: those get a plain substitute.
fn prepare_proc(dir: &Path) -> Vec<(PathBuf, &'static str)> {
    let cpus = unsafe { libc::sysconf(libc::_SC_NPROCESSORS_CONF) }.clamp(1, 64);
    let mut stat = String::from("cpu  1957 0 2877 93280 262 342 254 87 0 0\n");
    for i in 0..cpus {
        stat.push_str(&format!("cpu{i} 31 0 226 12027 82 10 4 9 0 0\n"));
    }
    stat.push_str("intr 0\nctxt 140223\nbtime 1680020856\nprocesses 772\nprocs_running 2\nprocs_blocked 0\n");
    let files: [(&'static str, String); 6] = [
        ("/proc/stat", stat),
        ("/proc/loadavg", "0.12 0.07 0.02 2/165 765\n".into()),
        ("/proc/uptime", "5400.0 0.0\n".into()),
        ("/proc/version", "Linux version 6.6.0 (om-linux) #1 SMP PREEMPT\n".into()),
        ("/proc/vmstat", "nr_free_pages 146031\n".into()),
        ("/proc/sys/kernel/cap_last_cap", "40\n".into()),
    ];
    let folder = dir.join("proc");
    let mut out = Vec::new();
    for (guest, text) in files {
        if std::fs::read(guest).is_ok() {
            continue;
        }
        let _ = std::fs::create_dir_all(&folder);
        let host = folder.join(guest.rsplit('/').next().unwrap_or("file"));
        if host.exists() || std::fs::write(&host, text).is_ok() {
            out.push((host, guest));
        }
    }
    out
}

/// `xdg-open URL` (also `termux-open-url`): the app opens it in the browser.
pub fn main_open(args: &[OsString]) -> i32 {
    let url = args.iter().skip(1).map(|a| a.to_string_lossy()).find(|a| a.starts_with("https://") || a.starts_with("http://"));
    let (Some(url), Some(dir)) = (url, dir()) else {
        eprintln!("xdg-open: only http:// and https:// addresses");
        return 1;
    };
    let folder = dir.join("open");
    let pid = std::process::id();
    let part = folder.join(format!(".{pid}"));
    let done = std::fs::create_dir_all(&folder)
        .and_then(|_| std::fs::File::create(&part))
        .and_then(|mut f| f.write_all(url.as_bytes()))
        .and_then(|_| std::fs::rename(&part, folder.join(format!("url.{pid}"))));
    match done {
        Ok(()) => 0,
        Err(e) => {
            eprintln!("xdg-open: {e}");
            1
        }
    }
}

fn no_dir() -> i32 {
    say!("om-linux: only works in OpenManager's terminal without root.");
    127
}

fn is_root() -> bool {
    unsafe { libc::geteuid() == 0 }
}

fn root_refused() -> i32 {
    // Its files would end up owned by root, and the app could not use or delete them.
    say!("om-linux: this is a root session. These tools run without root: open a normal terminal tab.");
    126
}

fn tracer_pid() -> i32 {
    std::fs::read_to_string("/proc/self/status")
        .ok()
        .and_then(|s| s.lines().find_map(|l| l.strip_prefix("TracerPid:").and_then(|v| v.trim().parse().ok())))
        .unwrap_or(0)
}

#[cfg(target_os = "android")]
fn time_zone() -> Option<String> {
    let mut buf = [0u8; 92];
    let n = unsafe { libc::__system_property_get(c"persist.sys.timezone".as_ptr(), buf.as_mut_ptr() as *mut libc::c_char) };
    (n > 0).then(|| String::from_utf8_lossy(&buf[..n as usize]).into_owned())
}

#[cfg(not(target_os = "android"))]
fn time_zone() -> Option<String> {
    None
}

fn exec(argv: &[OsString], vars: BTreeMap<OsString, OsString>) -> i32 {
    let c = |s: Vec<u8>| CString::new(s).ok();
    let args: Option<Vec<CString>> = argv.iter().map(|a| c(a.as_bytes().to_vec())).collect();
    let env: Vec<CString> = vars
        .into_iter()
        .filter_map(|(k, v)| {
            let mut line = k.into_vec();
            line.push(b'=');
            line.extend_from_slice(v.as_bytes());
            c(line)
        })
        .collect();
    let Some(args) = args else {
        say!("om-linux: invalid argument");
        return 126;
    };
    let mut argp: Vec<*const libc::c_char> = args.iter().map(|a| a.as_ptr()).collect();
    argp.push(std::ptr::null());
    let mut envp: Vec<*const libc::c_char> = env.iter().map(|a| a.as_ptr()).collect();
    envp.push(std::ptr::null());
    unsafe { libc::execve(argp[0], argp.as_ptr(), envp.as_ptr()) };
    let e = std::io::Error::last_os_error();
    say!("om-linux: {}: {e}", argv[0].to_string_lossy());
    if e.kind() == std::io::ErrorKind::NotFound { 127 } else { 126 }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn strings(v: Vec<OsString>) -> Vec<String> {
        v.into_iter().map(|s| s.into_string().unwrap()).collect()
    }

    #[test]
    fn reads_a_tool() {
        let t = parse_tool("runtime=android\nexec=/system/bin/linker64\narg=/data/x/agy\nenv=A=b=c\nother=1\n").unwrap();
        assert!(t.android);
        assert_eq!(t.exec, "/system/bin/linker64");
        assert_eq!(t.args, ["/data/x/agy"]);
        assert_eq!(t.env, [("A".to_string(), "b=c".to_string())]);
        assert_eq!(parse_tool("runtime=linux\n"), None);
    }

    #[test]
    fn starts_in_the_same_folder() {
        let dir = Path::new("/data/app/files/om-linux");
        let work = |cwd: &str| {
            let a = strings(proot_args(dir, Path::new(cwd), &[], |_| true));
            (a[a.iter().position(|x| x == "-w").unwrap() + 1].clone(), a.contains(&format!("{cwd}:{cwd}")))
        };
        assert_eq!(work("/storage/emulated/0/My app"), ("/storage/emulated/0/My app".into(), false));
        assert_eq!(work("/data/app/cache"), ("/data/app/cache".into(), true));
        assert_eq!(work("/data/app/files/om-linux/rootfs/etc"), ("/etc".into(), false));
        assert_eq!(work("/"), ("/root".into(), false));
    }

    #[test]
    fn keeps_only_useful_variables() {
        let vars = [("TERM", "xterm-256color"), ("OM_GUARD_ON", "1"), ("ANDROID_ROOT", "/system"), ("ENV", "x"), ("PATH", "/system/bin"), ("FOO", "1")];
        let env = linux_env(vars.iter().map(|(k, v)| (k.into(), v.into())), &[("FOO".into(), "2".into())]);
        let get = |k: &str| env.get(OsStr::new(k)).map(|v| v.to_string_lossy().into_owned());
        assert_eq!(get("TERM").as_deref(), Some("xterm-256color"));
        assert_eq!(get("FOO").as_deref(), Some("2"));
        assert_eq!(get("HOME").as_deref(), Some("/root"));
        assert!(get("PATH").unwrap().starts_with("/root/.local/bin:"));
        assert!(get("OM_GUARD_ON").is_none() && get("ANDROID_ROOT").is_none() && get("ENV").is_none());
    }
}
