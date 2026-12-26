//! `om-linux`: runs a program inside the small Alpine Linux of the plugins (proot, no root), and
//! the tools those plugins install (`opencode`, `uv`, `pip`...), each one a link with its name.
//!
//! Everything lives in `$OM_LINUX_DIR` (the app's files/om-linux):
//!   rootfs/       Alpine, extracted by the app
//!   tools/NAME    how to run NAME: lines `runtime=linux|android`, `exec=PATH`, `arg=...`, `env=K=V`,
//!                 and `system=ID` and `folder=NAME` for the ones of another Linux
//!   systems/ID/   another Linux that a plugin brings (Ubuntu), used instead of rootfs/ by its tools
//!   access/ID     "all" if the user lets that Linux use all the storage; without it, only its folder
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
const FONTS: &str = "/system/fonts";
const STORAGE: &str = "/storage/emulated/0";
/// Where each Linux with its own storage has its folder.
const FOLDERS: &str = "/storage/emulated/0/OM2";

#[derive(Debug, PartialEq, Default)]
pub struct Tool {
    pub android: bool,
    pub exec: String,
    pub args: Vec<String>,
    pub env: Vec<(String, String)>,
    pub system: Option<System>,
}

/// A Linux other than Alpine: `systems/ID`, and the name of its folder in the storage.
#[derive(Debug, PartialEq, Default, Clone)]
pub struct System {
    pub id: String,
    pub folder: String,
}

impl System {
    /// The parts come from a file that only the app writes; they become paths, so they are checked again.
    fn new(id: &str, folder: &str) -> Option<System> {
        let plain = |s: &str| !s.starts_with('.') && s.bytes().all(|b| b.is_ascii_alphanumeric() || b"._-".contains(&b));
        (!id.is_empty() && plain(id) && plain(folder)).then(|| System { id: id.into(), folder: folder.into() })
    }
}

/// What a program sees of the phone's storage.
#[derive(Debug, PartialEq)]
pub enum Access {
    All,
    Folder(PathBuf),
    Nothing,
}

pub fn parse_tool(text: &str) -> Option<Tool> {
    let mut tool = Tool::default();
    let (mut system, mut folder) = ("", "");
    for line in text.lines() {
        let Some((key, value)) = line.split_once('=') else { continue };
        match key {
            "runtime" => tool.android = value == "android",
            "system" => system = value,
            "folder" => folder = value,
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
    if !system.is_empty() {
        // Without a valid one it would run in Alpine, which sees all the storage.
        tool.system = Some(System::new(system, folder)?);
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
    // For the app, that prepares it: without access to the storage.
    let mut system = None;
    if rest.len() > 1 && rest[0] == "--system" {
        system = System::new(&rest[1].to_string_lossy(), "");
        if system.is_none() {
            say!("om-linux: invalid system");
            return 126;
        }
        rest = &rest[2..];
    }
    let mut command: Vec<OsString> = rest.to_vec();
    if command.is_empty() {
        command = vec!["/bin/sh".into(), "-l".into()];
    }
    run_linux(command, &[], system.as_ref())
}

pub fn run_tool(tool: Tool, user_args: &[OsString]) -> i32 {
    let mut command: Vec<OsString> = vec![tool.exec.into()];
    command.extend(tool.args.into_iter().map(OsString::from));
    command.extend(user_args.iter().cloned());
    if tool.android {
        run_android(command, &tool.env)
    } else {
        run_linux(command, &tool.env, tool.system.as_ref())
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

fn run_linux(command: Vec<OsString>, env: &[(String, String)], system: Option<&System>) -> i32 {
    let Some(dir) = dir() else { return no_dir() };
    let root = system.map_or_else(|| dir.join("rootfs"), |s| dir.join("systems").join(&s.id));
    if !root.join(if system.is_some() { "etc/os-release" } else { "bin/busybox" }).exists() {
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
    let access = system.map_or(Access::All, |s| access_of(&dir, s));
    if let Access::Folder(own) = &access {
        if cwd.starts_with("/storage") && !cwd.starts_with(own) && unsafe { libc::isatty(0) == 1 && libc::isatty(2) == 1 } {
            eprintln!("It only sees its own folder, {}. To let it use all your storage: Plugins and themes > its settings.", own.display());
        }
    }
    let fakes = prepare_proc(&dir);
    for name in ["tmp", "shm", "open"] {
        let _ = std::fs::create_dir_all(dir.join(name));
    }
    let mut argv: Vec<OsString> = vec![libs.join("libom_proot.so").into()];
    argv.extend(proot_args(&dir, &root, &access, &cwd, &fakes, |p| p.exists()));
    argv.extend(command);
    let mut vars = linux_env(std::env::vars_os(), env);
    vars.insert("PROOT_LOADER".into(), libs.join("libom_proot_loader.so").into());
    vars.insert("PROOT_TMP_DIR".into(), dir.join("tmp").into());
    if let Some(zone) = time_zone() {
        vars.entry("TZ".into()).or_insert(zone.into());
    }
    exec(&argv, vars)
}

/// The folder is made here, so that it is there even if the user deleted it.
fn access_of(dir: &Path, system: &System) -> Access {
    if std::fs::read(dir.join("access").join(&system.id)).is_ok_and(|text| text == b"all") {
        return Access::All;
    }
    if system.folder.is_empty() {
        return Access::Nothing;
    }
    let own = Path::new(FOLDERS).join(&system.folder);
    // Not a link: it would open whatever it points to.
    match std::fs::create_dir_all(&own).and_then(|_| std::fs::symlink_metadata(&own)) {
        Ok(meta) if meta.is_dir() => Access::Folder(own),
        _ => Access::Nothing,
    }
}

pub fn proot_args(dir: &Path, root: &Path, access: &Access, cwd: &Path, fakes: &[(PathBuf, &'static str)], exists: impl Fn(&Path) -> bool) -> Vec<OsString> {
    // -v -1: only its errors. It also tells of a program ended by a signal, as in `ffmpeg -version | head -n 1`.
    let mut out: Vec<OsString> = ["-v", "-1", "--kill-on-exit", "--link2symlink", "-0", "-L", "-r"].iter().map(OsString::from).collect();
    out.push(root.into());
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
    // The fonts of the phone have every alphabet: a program that writes documents needs no others.
    if exists(Path::new(FONTS)) {
        bind(Path::new(FONTS), FONTS);
    }
    match access {
        Access::All => {
            if exists(Path::new("/storage")) {
                bind(Path::new("/storage"), "/storage");
            }
            if exists(Path::new(STORAGE)) {
                bind(Path::new(STORAGE), "/sdcard");
            }
        }
        Access::Folder(own) => {
            if let Some(path) = own.to_str() {
                bind(own, path);
            }
        }
        Access::Nothing => {}
    }
    // Where it starts: the same folder as outside, whatever it is.
    let work: PathBuf = if let Ok(inside) = cwd.strip_prefix(root) {
        Path::new("/").join(inside)
    } else if let Access::Folder(own) = access {
        if cwd.starts_with(own) { cwd.to_path_buf() } else { own.clone() }
    } else if *access == Access::Nothing {
        "/root".into()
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

/// `xdg-open URL|FILE` (also `termux-open-url`): the app opens the address in the browser, and the
/// file or folder itself.
pub fn main_open(args: &[OsString]) -> i32 {
    let target = args.iter().skip(1).find_map(|a| {
        let text = a.to_string_lossy();
        if text.starts_with("https://") || text.starts_with("http://") {
            return Some(text.into_owned());
        }
        if text.starts_with('-') {
            return None;
        }
        std::fs::canonicalize(a).ok()?.to_str().map(str::to_string)
    });
    let (Some(url), Some(dir)) = (target, dir()) else {
        eprintln!("xdg-open: it needs an address or a file that exists");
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
            let a = strings(proot_args(dir, &dir.join("rootfs"), &Access::All, Path::new(cwd), &[], |_| true));
            (a[a.iter().position(|x| x == "-w").unwrap() + 1].clone(), a.contains(&format!("{cwd}:{cwd}")))
        };
        assert_eq!(work("/storage/emulated/0/My app"), ("/storage/emulated/0/My app".into(), false));
        assert_eq!(work("/data/app/cache"), ("/data/app/cache".into(), true));
        assert_eq!(work("/data/app/files/om-linux/rootfs/etc"), ("/etc".into(), false));
        assert_eq!(work("/"), ("/root".into(), false));
    }

    #[test]
    fn another_linux_only_sees_its_folder() {
        let dir = Path::new("/data/app/files/om-linux");
        let root = dir.join("systems/org.x.ubuntu");
        let own = PathBuf::from("/storage/emulated/0/OM2/ubuntu-plugin");
        let run = |access: &Access, cwd: &str| {
            let a = strings(proot_args(dir, &root, access, Path::new(cwd), &[], |_| true));
            let binds: Vec<String> = a.iter().filter(|x| x.starts_with("/storage") || x.starts_with("/data/app/cache") || x.contains(":/sdcard")).cloned().collect();
            (a[a.iter().position(|x| x == "-w").unwrap() + 1].clone(), binds)
        };
        let only = Access::Folder(own.clone());
        let bound = format!("{0}:{0}", own.display());
        for cwd in ["/storage/emulated/0/DCIM", "/storage/emulated/0/OM2/ubuntu-plugin2", "/data/app/cache", "/", "/storage/emulated/0"] {
            let (work, binds) = run(&only, cwd);
            assert_eq!(work, own.to_str().unwrap(), "{cwd}");
            assert_eq!(binds.iter().filter(|b| **b != work).collect::<Vec<_>>(), [&bound], "{cwd}");
        }
        assert_eq!(run(&only, "/storage/emulated/0/OM2/ubuntu-plugin/a").0, "/storage/emulated/0/OM2/ubuntu-plugin/a");
        assert_eq!(run(&only, "/data/app/files/om-linux/systems/org.x.ubuntu/etc").0, "/etc");
        assert_eq!(run(&Access::Nothing, "/storage/emulated/0/DCIM"), ("/root".into(), vec![]));
        assert_eq!(run(&Access::All, "/storage/emulated/0/DCIM").0, "/storage/emulated/0/DCIM");
    }

    #[test]
    fn a_broken_system_does_not_fall_back_to_alpine() {
        let t = parse_tool("runtime=linux\nsystem=org.x.ubuntu\nfolder=ubuntu-plugin\nexec=/bin/bash\n").unwrap();
        assert_eq!(t.system, System::new("org.x.ubuntu", "ubuntu-plugin"));
        for bad in ["..", "a/b", "../rootfs", ".x"] {
            assert_eq!(parse_tool(&format!("runtime=linux\nsystem={bad}\nexec=/bin/bash\n")), None, "{bad}");
            assert_eq!(parse_tool(&format!("runtime=linux\nsystem=ok\nfolder={bad}\nexec=/bin/bash\n")), None, "{bad}");
        }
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
