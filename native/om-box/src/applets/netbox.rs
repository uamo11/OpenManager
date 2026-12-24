//! `om-netbox PROGRAM [ARGS]...`: runs a program that only needs outgoing TCP connections, behind a
//! filter of the kernel that refuses everything else it could do harm with: new processes, writing
//! or changing files, listening, UDP, local sockets (so no DNS and no system services either) and
//! looking into other processes.
//!
//! The filter is inherited and nothing can remove it, so nobody has to watch the program: it costs
//! no memory and no time worth measuring. It is a list of what is refused, not of what is allowed,
//! because Android's linker and libc use different calls in every version. The program itself is
//! the other half: it is built from reviewed source without code for files or programs.

#![forbid(unsafe_code)]

use std::ffi::OsString;

#[cfg(not(any(target_arch = "aarch64", target_arch = "x86_64")))]
pub fn main(_args: &[OsString]) -> i32 {
    eprintln!("om-netbox: only for 64-bit phones");
    126
}

#[cfg(any(target_arch = "aarch64", target_arch = "x86_64"))]
pub use filter::main;

#[cfg(any(target_arch = "aarch64", target_arch = "x86_64"))]
mod filter {
    use super::OsString;
    use libc as c;
    use seccompiler::{
        apply_filter, BackendError, BpfProgram, SeccompAction, SeccompCmpArgLen::Dword, SeccompCmpOp, SeccompCondition, SeccompFilter,
        SeccompRule, TargetArch,
    };
    use std::collections::BTreeMap;
    use std::os::unix::process::CommandExt;
    use std::process::Command;

    /// Refused whatever their arguments. Numbers that libc does not name for Android are the same
    /// on both processors.
    const REFUSED: &[i64] = &[
        // Files.
        c::SYS_mkdirat, c::SYS_mknodat, c::SYS_unlinkat, c::SYS_linkat, c::SYS_symlinkat, c::SYS_renameat, c::SYS_renameat2,
        TRUNCATE, FTRUNCATE, c::SYS_fallocate, c::SYS_fchmod, c::SYS_fchmodat, c::SYS_fchown, c::SYS_fchownat,
        c::SYS_utimensat, c::SYS_setxattr, c::SYS_lsetxattr, c::SYS_fsetxattr, c::SYS_removexattr, c::SYS_mount, c::SYS_umount2,
        c::SYS_chroot, c::SYS_pivot_root, c::SYS_memfd_create, OPENAT2, OPEN_BY_HANDLE_AT,
        // Network: only connections that it opens.
        c::SYS_bind, c::SYS_listen, c::SYS_accept, c::SYS_accept4, c::SYS_socketpair, c::SYS_sendto, c::SYS_sendmsg, c::SYS_sendmmsg,
        // Other processes and the kernel.
        c::SYS_ptrace, c::SYS_process_vm_readv, c::SYS_process_vm_writev, c::SYS_kill, c::SYS_tkill, c::SYS_unshare, c::SYS_setns,
        c::SYS_bpf, c::SYS_perf_event_open, c::SYS_keyctl, c::SYS_add_key, c::SYS_request_key, c::SYS_userfaultfd, c::SYS_setsid,
        c::SYS_execveat, IO_URING_SETUP, PIDFD_SEND_SIGNAL, PIDFD_OPEN, PIDFD_GETFD,
        #[cfg(target_arch = "x86_64")]
        c::SYS_fork,
        #[cfg(target_arch = "x86_64")]
        c::SYS_vfork,
        #[cfg(target_arch = "x86_64")]
        c::SYS_creat,
        #[cfg(target_arch = "x86_64")]
        c::SYS_mkdir,
        #[cfg(target_arch = "x86_64")]
        c::SYS_rmdir,
        #[cfg(target_arch = "x86_64")]
        c::SYS_unlink,
        #[cfg(target_arch = "x86_64")]
        c::SYS_rename,
        #[cfg(target_arch = "x86_64")]
        c::SYS_link,
        #[cfg(target_arch = "x86_64")]
        c::SYS_symlink,
        #[cfg(target_arch = "x86_64")]
        c::SYS_chmod,
        #[cfg(target_arch = "x86_64")]
        c::SYS_chown,
        #[cfg(target_arch = "x86_64")]
        c::SYS_mknod,
    ];
    #[cfg(target_arch = "aarch64")]
    const TRUNCATE: i64 = 45;
    #[cfg(target_arch = "aarch64")]
    const FTRUNCATE: i64 = 46;
    #[cfg(target_arch = "x86_64")]
    const TRUNCATE: i64 = 76;
    #[cfg(target_arch = "x86_64")]
    const FTRUNCATE: i64 = 77;
    #[cfg(target_arch = "aarch64")]
    const OPEN_BY_HANDLE_AT: i64 = 265;
    #[cfg(target_arch = "x86_64")]
    const OPEN_BY_HANDLE_AT: i64 = 304;
    const PIDFD_SEND_SIGNAL: i64 = 424;
    const IO_URING_SETUP: i64 = 425;
    const PIDFD_OPEN: i64 = 434;
    const CLONE3: i64 = 435;
    const OPENAT2: i64 = 437;
    const PIDFD_GETFD: i64 = 438;

    fn rule(conditions: &[(u8, SeccompCmpOp, u64)]) -> Result<SeccompRule, BackendError> {
        let conditions = conditions
            .iter()
            .map(|(index, op, value)| SeccompCondition::new(*index, Dword, op.clone(), *value))
            .collect::<Result<Vec<_>, _>>()?;
        SeccompRule::new(conditions)
    }

    /// One rule per flag: any of them refuses the call.
    fn any_flag(argument: u8, flags: &[i32]) -> Result<Vec<SeccompRule>, BackendError> {
        flags.iter().map(|&f| rule(&[(argument, SeccompCmpOp::MaskedEq(f as u64), f as u64)])).collect()
    }

    fn compile(rules: BTreeMap<i64, Vec<SeccompRule>>, errno: i32) -> Result<BpfProgram, BackendError> {
        let arch = if cfg!(target_arch = "aarch64") { TargetArch::aarch64 } else { TargetArch::x86_64 };
        SeccompFilter::new(rules, SeccompAction::Allow, SeccompAction::Errno(errno as u32), arch)?.try_into()
    }

    fn programs() -> Result<Vec<BpfProgram>, BackendError> {
        const WRITES: &[i32] = &[c::O_WRONLY, c::O_CREAT, c::O_TRUNC];
        /// O_RDWR alone, with none of the others: see `read_and_write` below.
        const MODES: u64 = (c::O_WRONLY | c::O_RDWR | c::O_CREAT | c::O_TRUNC) as u64;
        let mut rules: BTreeMap<i64, Vec<SeccompRule>> = REFUSED.iter().map(|&number| (number, vec![])).collect();
        rules.insert(c::SYS_openat, any_flag(2, WRITES)?);
        #[cfg(target_arch = "x86_64")]
        rules.insert(c::SYS_open, any_flag(1, WRITES)?);
        // Threads, not processes.
        rules.insert(c::SYS_clone, vec![rule(&[(0, SeccompCmpOp::MaskedEq(c::CLONE_THREAD as u64), 0)])?]);
        // TCP over IPv4 or IPv6. The low four bits are the type.
        let mut sockets = vec![rule(&[(0, SeccompCmpOp::Ne, c::AF_INET as u64), (0, SeccompCmpOp::Ne, c::AF_INET6 as u64)])?];
        for kind in (0..16).filter(|&k| k != c::SOCK_STREAM as u64) {
            sockets.push(rule(&[(1, SeccompCmpOp::MaskedEq(0xf), kind)])?);
        }
        rules.insert(c::SYS_socket, sockets);
        // clone3() keeps its flags in memory, where a filter cannot look. "Not implemented" makes
        // libc and Go use clone().
        let clone3 = BTreeMap::from([(CLONE3, vec![])]);
        // The linker of Android 10 opens /dev/null to read and write before anything else, and
        // crashes if it cannot. A filter does not see paths, so nobody gets a file this way: "error
        // 0" is a success that returns descriptor 0. The linker only wants one that exists, and
        // whoever asked for a file has the standard input again, which cannot be written.
        let mut read_and_write = BTreeMap::from([(c::SYS_openat, vec![rule(&[(2, SeccompCmpOp::MaskedEq(MODES), c::O_RDWR as u64)])?])]);
        #[cfg(target_arch = "x86_64")]
        read_and_write.insert(c::SYS_open, vec![rule(&[(1, SeccompCmpOp::MaskedEq(MODES), c::O_RDWR as u64)])?]);
        #[cfg(not(target_arch = "x86_64"))]
        let _ = &mut read_and_write;
        Ok(vec![compile(rules, c::EPERM)?, compile(clone3, c::ENOSYS)?, compile(read_and_write, 0)?])
    }

    pub fn main(args: &[OsString]) -> i32 {
        let Some(program) = args.get(1) else {
            eprintln!("om-netbox PROGRAM [ARGS]...");
            return 2;
        };
        let locked = programs().map_err(|e| e.to_string()).and_then(|all| {
            all.iter().try_for_each(|one| apply_filter(one).map_err(|e| e.to_string()))
        });
        // Never without the lock.
        if let Err(e) = locked {
            eprintln!("om-netbox: the kernel does not accept the filter: {e}");
            return 126;
        }
        let error = Command::new(program).args(&args[2..]).env_clear().exec();
        eprintln!("om-netbox: {}: {error}", program.to_string_lossy());
        127
    }

    #[cfg(test)]
    mod tests {
        #[test]
        fn the_filter_compiles() {
            assert_eq!(super::programs().unwrap().len(), 3);
        }
    }
}
