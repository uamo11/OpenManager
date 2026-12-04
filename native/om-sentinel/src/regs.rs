//! The registers of a stopped process, whatever its architecture (a 32-bit program on a 64-bit
//! kernel included): read and written as the NT_PRSTATUS register set.

const PTRACE_GETREGSET: libc::c_uint = 0x4204;
const PTRACE_SETREGSET: libc::c_uint = 0x4205;
const NT_PRSTATUS: usize = 1;
const NT_ARM_SYSTEM_CALL: usize = 0x404;

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Layout {
    X86_64,
    I386,
    Aarch64,
    Arm,
}

pub struct Regs {
    buf: [u8; 512],
    len: usize,
    pub layout: Layout,
}

impl Regs {
    fn word(&self) -> usize {
        match self.layout {
            Layout::X86_64 | Layout::Aarch64 => 8,
            _ => 4,
        }
    }

    fn get(&self, index: usize) -> u64 {
        let w = self.word();
        let o = index * w;
        if w == 8 {
            u64::from_ne_bytes(self.buf[o..o + 8].try_into().unwrap())
        } else {
            u32::from_ne_bytes(self.buf[o..o + 4].try_into().unwrap()) as u64
        }
    }

    fn set(&mut self, index: usize, value: u64) {
        let w = self.word();
        let o = index * w;
        if w == 8 {
            self.buf[o..o + 8].copy_from_slice(&value.to_ne_bytes());
        } else {
            self.buf[o..o + 4].copy_from_slice(&(value as u32).to_ne_bytes());
        }
    }

    fn arg_index(&self, i: usize) -> usize {
        match self.layout {
            Layout::X86_64 => [14, 13, 12, 7, 9, 8][i],
            _ => i,
        }
    }

    fn ret_index(&self) -> usize {
        match self.layout {
            Layout::X86_64 => 10,
            Layout::I386 => 6,
            _ => 0,
        }
    }

    pub fn arg(&self, i: usize) -> u64 {
        self.get(self.arg_index(i))
    }

    pub fn is_32bit(&self) -> bool {
        self.word() == 4
    }

    pub fn read(pid: i32) -> Option<Regs> {
        let mut r = Regs { buf: [0; 512], len: 0, layout: Layout::X86_64 };
        let mut iov = libc::iovec { iov_base: r.buf.as_mut_ptr() as *mut _, iov_len: r.buf.len() };
        let ok = unsafe { libc::ptrace(PTRACE_GETREGSET as _, pid, NT_PRSTATUS as *mut libc::c_void, &mut iov as *mut _) };
        if ok != 0 {
            return None;
        }
        r.len = iov.iov_len;
        r.layout = if cfg!(target_arch = "x86_64") || cfg!(target_arch = "x86") {
            if r.len == 27 * 8 { Layout::X86_64 } else { Layout::I386 }
        } else if r.len == 34 * 8 {
            Layout::Aarch64
        } else {
            Layout::Arm
        };
        Some(r)
    }

    fn write(&mut self, pid: i32) -> bool {
        let mut iov = libc::iovec { iov_base: self.buf.as_mut_ptr() as *mut _, iov_len: self.len };
        unsafe { libc::ptrace(PTRACE_SETREGSET as _, pid, NT_PRSTATUS as *mut libc::c_void, &mut iov as *mut _) == 0 }
    }

    /// The syscall cannot do anything: every argument is an invalid descriptor and an invalid
    /// address (EBADF/EFAULT/EINVAL), and where the architecture allows it the call is skipped.
    pub fn neutralize(&mut self, pid: i32) -> bool {
        let all = if self.is_32bit() { 0xffff_ffffu64 } else { u64::MAX };
        for i in 0..6 {
            let idx = self.arg_index(i);
            self.set(idx, all);
        }
        match self.layout {
            Layout::X86_64 => self.set(15, u64::MAX),
            Layout::I386 => self.set(11, 0xffff_ffff),
            _ => {}
        }
        let ok = self.write(pid);
        if self.layout == Layout::Aarch64 {
            let mut nr: i32 = -1;
            let mut iov = libc::iovec { iov_base: &mut nr as *mut i32 as *mut _, iov_len: 4 };
            unsafe {
                libc::ptrace(PTRACE_SETREGSET as _, pid, NT_ARM_SYSTEM_CALL as *mut libc::c_void, &mut iov as *mut _);
            }
        }
        ok
    }

    /// At the syscall's exit: make it return -errno.
    pub fn set_error(&mut self, pid: i32, errno: i32) -> bool {
        let v = if self.is_32bit() { (-(errno as i64)) as u32 as u64 } else { (-(errno as i64)) as u64 };
        let idx = self.ret_index();
        self.set(idx, v);
        self.write(pid)
    }
}
