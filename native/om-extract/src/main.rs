//! om-extract launcher: loads libomextract.so from its own folder and runs its command line, so
//! the APK ships the engine once (the JNI library) plus this small program for the root shell.

use std::ffi::{CStr, CString};
use std::os::unix::ffi::OsStrExt;

type CliMain = unsafe extern "C" fn(libc::c_int, *const *const libc::c_char) -> libc::c_int;

fn main() {
    let exe = std::env::current_exe().unwrap_or_default();
    let lib = exe.with_file_name("libomextract.so");
    let lib_c = CString::new(lib.as_os_str().as_bytes()).unwrap_or_default();
    let code = unsafe {
        let handle = libc::dlopen(lib_c.as_ptr(), libc::RTLD_NOW | libc::RTLD_LOCAL);
        if handle.is_null() {
            let err = libc::dlerror();
            let msg = if err.is_null() { "?".into() } else { CStr::from_ptr(err).to_string_lossy() };
            eprintln!("om-extract: cannot load {}: {msg}", lib.display());
            println!("R 9 0 0 0 0 0 0 0 0 0");
            std::process::exit(127);
        }
        let sym = libc::dlsym(handle, c"om_extract_cli".as_ptr());
        if sym.is_null() {
            eprintln!("om-extract: om_extract_cli missing");
            std::process::exit(127);
        }
        let cli: CliMain = std::mem::transmute(sym);
        let args: Vec<CString> = std::env::args_os()
            .map(|a| CString::new(a.as_bytes()).unwrap_or_default())
            .collect();
        let mut argv: Vec<*const libc::c_char> = args.iter().map(|a| a.as_ptr()).collect();
        argv.push(std::ptr::null());
        cli(args.len() as libc::c_int, argv.as_ptr())
    };
    std::process::exit(code);
}
