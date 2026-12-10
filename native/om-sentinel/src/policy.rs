//! What may happen to a path, with the same zones as CommandGuard.kt (keep both in step).

#[derive(Clone, Copy, PartialEq, Eq, Debug)]
pub enum Zone {
    Root,
    RootChild,
    System,
    BootCritical,
    UserStorageRoot,
    User,
    AppPrivate,
    Other,
}

const SYSTEM_ROOTS: &[&str] = &[
    "/system", "/system_ext", "/vendor", "/product", "/odm", "/oem", "/apex", "/vendor_dlkm",
    "/odm_dlkm", "/system_dlkm", "/sbin", "/bin", "/etc", "/lib", "/lib64", "/linkerconfig", "/dev",
    "/proc", "/sys", "/acct", "/config", "/postinstall", "/debug_ramdisk",
];

const BOOT_CRITICAL_ROOTS: &[&str] = &[
    "/dev/block", "/data/adb", "/data/system", "/data/system_ce", "/data/system_de", "/data/misc",
    "/data/vendor", "/data/unencrypted", "/metadata", "/persist", "/mnt/vendor/persist", "/efs",
    "/boot", "/recovery", "/cache/recovery",
];

const BOOT_CRITICAL_FILES: &[&str] = &["/init", "/default.prop", "/prop.default", "/init.rc"];

const USER_STORAGE_ROOTS: &[&str] = &[
    "/sdcard", "/storage", "/storage/emulated", "/storage/emulated/0", "/storage/self",
    "/storage/self/primary", "/data/media", "/data/media/0", "/mnt/sdcard", "/mnt/user",
];

const USER_ROOTS: &[&str] = &["/sdcard", "/storage", "/data/media", "/data/local/tmp", "/mnt/sdcard"];

pub fn is_under(path: &str, root: &str) -> bool {
    path == root || (path.len() > root.len() && path.starts_with(root) && path.as_bytes()[root.len()] == b'/')
}

/// Absolute, "." and ".." resolved lexically.
pub fn normalize(path: &str) -> String {
    let mut parts: Vec<&str> = Vec::new();
    for seg in path.split('/') {
        match seg {
            "" | "." => {}
            ".." => {
                parts.pop();
            }
            s => parts.push(s),
        }
    }
    let mut out = String::with_capacity(path.len() + 1);
    for p in &parts {
        out.push('/');
        out.push_str(p);
    }
    if out.is_empty() {
        out.push('/');
    }
    out
}

fn is_sd_card_root(path: &str) -> bool {
    // /storage/XXXX-XXXX
    let Some(rest) = path.strip_prefix("/storage/") else { return false };
    let b = rest.as_bytes();
    b.len() == 9 && b[4] == b'-' && b.iter().enumerate().all(|(i, c)| i == 4 || c.is_ascii_hexdigit())
}

fn is_fstab(path: &str) -> bool {
    let name = path.rsplit('/').next().unwrap_or("");
    if !name.starts_with("fstab.") {
        return false;
    }
    let dir = &path[..path.len() - name.len()];
    dir == "/" || dir == "/system/etc/" || dir == "/vendor/etc/" || dir == "/odm/etc/"
}

pub fn is_app_private(path: &str) -> bool {
    let p: Vec<&str> = path.split('/').collect();
    // ["", "data", "data", pkg, ...] or ["", "data", "user"|"user_de", N, pkg, ...]
    if p.len() >= 4 && p[1] == "data" && p[2] == "data" && !p[3].is_empty() {
        return true;
    }
    p.len() >= 5 && p[1] == "data" && (p[2] == "user" || p[2] == "user_de") &&
        !p[3].is_empty() && p[3].bytes().all(|c| c.is_ascii_digit()) && !p[4].is_empty()
}

pub struct Policy {
    /// Extra folders treated as the OS (tests on a desktop, where there is no /system to protect).
    pub extra_system: Vec<String>,
}

impl Policy {
    pub fn classify(&self, path: &str) -> Zone {
        if path == "/" {
            return Zone::Root;
        }
        if self.extra_system.iter().any(|r| is_under(path, r)) {
            return Zone::System;
        }
        if BOOT_CRITICAL_FILES.contains(&path) || is_fstab(path) ||
            BOOT_CRITICAL_ROOTS.iter().any(|r| is_under(path, r))
        {
            return Zone::BootCritical;
        }
        let my_partition = path.strip_prefix("/my_").map_or(false, |r| {
            r.split('/').next().map_or(false, |s| !s.is_empty() && s.bytes().all(|c| c.is_ascii_lowercase() || c == b'_'))
        });
        if SYSTEM_ROOTS.iter().any(|r| is_under(path, r)) || my_partition {
            return Zone::System;
        }
        if USER_STORAGE_ROOTS.contains(&path) || is_sd_card_root(path) {
            return Zone::UserStorageRoot;
        }
        if USER_ROOTS.iter().any(|r| is_under(path, r)) {
            return Zone::User;
        }
        if is_app_private(path) {
            return Zone::AppPrivate;
        }
        if path.matches('/').count() == 1 {
            return Zone::RootChild;
        }
        Zone::Other
    }
}

pub fn severity(z: Zone) -> u8 {
    match z {
        Zone::Root => 0,
        Zone::BootCritical => 1,
        Zone::System => 2,
        Zone::RootChild => 3,
        Zone::UserStorageRoot => 4,
        Zone::AppPrivate => 5,
        Zone::User => 6,
        Zone::Other => 7,
    }
}

pub fn worst(a: Zone, b: Zone) -> Zone {
    if severity(a) <= severity(b) { a } else { b }
}

/// Kernel files and character devices (/proc, /sys, /dev/null, a tty...): writing them is how
/// settings are changed, never how the OS or a partition is erased.
pub fn is_volatile(path: &str) -> bool {
    if is_under(path, "/dev/block") {
        return false;
    }
    is_under(path, "/proc") || is_under(path, "/sys") || is_under(path, "/dev")
}

/// /proc/<pid>/mem (or /proc/self/mem): writing it changes another program, the sentinel included.
pub fn is_process_memory(path: &str) -> bool {
    let p: Vec<&str> = path.split('/').collect();
    p.len() == 4 && p[1] == "proc" && (p[3] == "mem") ||
        p.len() == 6 && p[1] == "proc" && p[3] == "task" && p[5] == "mem"
}

/// A disk: block devices and the raw SCSI/MMC doors to them.
pub fn is_disk_path(path: &str) -> bool {
    is_under(path, "/dev/block") || is_under(path, "/dev/bsg") || path.starts_with("/dev/sg") ||
        path.starts_with("/dev/mmcblk") || path.starts_with("/dev/sd") || path.starts_with("/dev/nvme") ||
        path.starts_with("/dev/mtd") || path.starts_with("/dev/dm-") || path.starts_with("/dev/ufs")
}

pub fn is_protected(z: Zone) -> bool {
    matches!(z, Zone::Root | Zone::RootChild | Zone::System | Zone::BootCritical)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn zones_match_command_guard() {
        let p = Policy { extra_system: vec![] };
        assert_eq!(p.classify("/"), Zone::Root);
        assert_eq!(p.classify("/system/app/x"), Zone::System);
        assert_eq!(p.classify("/systemx"), Zone::RootChild);
        assert_eq!(p.classify("/dev/block/by-name/boot"), Zone::BootCritical);
        assert_eq!(p.classify("/data/adb/modules"), Zone::BootCritical);
        assert_eq!(p.classify("/sdcard"), Zone::UserStorageRoot);
        assert_eq!(p.classify("/storage/1A2B-3C4D"), Zone::UserStorageRoot);
        assert_eq!(p.classify("/sdcard/Download/system/x"), Zone::User);
        assert_eq!(p.classify("/data/local/tmp/x"), Zone::User);
        assert_eq!(p.classify("/data/data/com.x/cache"), Zone::AppPrivate);
        assert_eq!(p.classify("/data/user/0/com.x"), Zone::AppPrivate);
        assert_eq!(p.classify("/data"), Zone::RootChild);
        assert_eq!(p.classify("/data/app/x"), Zone::Other);
        assert_eq!(p.classify("/my_product/etc"), Zone::System);
        assert_eq!(p.classify("/vendor/etc/fstab.qcom"), Zone::BootCritical);
        assert_eq!(normalize("/sdcard/../../system//bin/./sh"), "/system/bin/sh");
        assert!(is_process_memory("/proc/123/mem"));
        assert!(is_process_memory("/proc/self/task/9/mem"));
        assert!(!is_process_memory("/proc/123/maps"));
        assert!(is_volatile("/dev/null") && is_volatile("/proc/sys/vm/swappiness") && !is_volatile("/dev/block/sda"));
    }
}
