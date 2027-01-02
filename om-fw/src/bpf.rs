//! The blocked addresses in a program of eBPF that a rule of iptables asks (xt_bpf).
//!
//! Android brings no ipset and its kernels have no sets, but since Linux 4.9 they have xt_bpf with
//! programs that have a path: the system itself uses it. With an older one the rule is refused. The networks go in order in an array of the kernel, 16 bytes
//! each, and the program looks for the address by halves: 18 steps for 130 000 of them.
//!
//! netd writes the whole table again when it changes something, and then the kernel opens our
//! program once more with the permissions of netd. It is only allowed to open those of bpfloader,
//! so ours is made as bpfloader, and it is checked that netd can open it: if not, it is taken out.

use crate::policy::Net;
use crate::rules::Family;
use crate::sys::{self, Errno};
use alloc::format;
use alloc::string::{String, ToString};
use alloc::vec::Vec;

const LOADER: &str = "u:r:bpfloader:s0";
const USERS: [&str; 2] = ["u:r:netd:s0", "u:r:netutils_wrapper:s0"];
const ENFORCE: &str = "/sys/fs/selinux/enforce";

/// First and last number of a network. In IPv6 only the first 64 bits count: the smallest network
/// that is given to somebody is a /64.
pub type Range = [u64; 2];

const fn op(code: u8, to: u8, from: u8, jump: i16, number: i32) -> u64 {
    code as u64 | (to as u64) << 8 | (from as u64) << 12 | (jump as u16 as u64) << 16 | (number as u32 as u64) << 32
}

// What bpf_common.h and filter.h call them.
const fn copy(to: u8, from: u8) -> u64 {
    op(0xbf, to, from, 0, 0)
}
const fn set(to: u8, number: i32) -> u64 {
    op(0xb7, to, 0, 0, number)
}
/// Four bytes of the IP header, as a number, in r0.
const fn header(at: i32) -> u64 {
    const NETWORK_HEADER: i32 = -0x10_0000;
    op(0x20, 0, 0, 0, NETWORK_HEADER + at)
}
const EXIT: u64 = op(0x95, 0, 0, 0, 0);

/// Ends with 1 if the address where the packet goes is in one of the `count` ranges of the map.
/// The one at 0 is before all of them, so there is always a last one that starts before.
fn program(family: Family, map: i32, count: u32) -> Vec<u64> {
    const LOOK_UP: u64 = op(0x85, 0, 0, 0, 1);
    let find = |code: &mut Vec<u64>| {
        code.extend([
            op(0x63, 10, 1, -4, 0), // *(u32 *)(r10 - 4) = r1
            copy(2, 10),
            op(0x07, 2, 0, 0, -4),
            op(0x18, 1, 1, 0, map), // two places: the file of the map
            0,
            LOOK_UP,
        ]);
    };
    let mut code = Vec::from([copy(6, 1)]);
    match family {
        Family::V4 => code.extend([header(16), copy(7, 0)]),
        Family::V6 => code.extend([
            header(24),
            copy(7, 0),
            op(0x67, 7, 0, 0, 32), // r7 <<= 32
            header(28),
            op(0x4f, 7, 0, 0, 0), // r7 |= r0
            // fc00::/7, fe80::/10 and ff00::/8 never leave the local network.
            op(0x65, 7, 0, 2, -1), // if (s64) r7 > -1 go on
            set(0, 0),
            EXIT,
        ]),
    }
    code.push(set(8, 0));
    let mut step = (count + 1).next_power_of_two() >> 1;
    while step > 0 {
        code.extend([copy(1, 8), op(0x07, 1, 0, 0, step as i32)]);
        find(&mut code);
        code.extend([
            op(0x15, 0, 0, 6, 0),  // past the end: this step is not taken
            op(0x79, 1, 0, 0, 0),  // r1 = the first one
            op(0x1f, 1, 7, 0, 0),  // r1 -= the address
            op(0x07, 1, 0, 0, -1), // r1 is negative now if it starts before the address, or there
            op(0xc7, 1, 0, 0, 63), // all its bits are the sign
            op(0x57, 1, 0, 0, step as i32),
            op(0x0f, 8, 1, 0, 0),
        ]);
        step >>= 1;
    }
    code.push(copy(1, 8));
    find(&mut code);
    code.extend([
        op(0x15, 0, 0, 4, 0),
        op(0x79, 1, 0, 8, 0), // r1 = the last one
        set(0, 0),
        op(0x2d, 7, 1, 1, 0), // if the address > r1, it is not there
        set(0, 1),
        EXIT,
    ]);
    code
}

/// The ranges of a family, after the one that is before all, and how many networks are too small.
fn ranges(nets: &[Net], family: Family) -> (Vec<Range>, usize) {
    let mut ranges = Vec::with_capacity(nets.len() + 1);
    ranges.push([0, 0]);
    ranges.extend(nets.iter().filter_map(|net| net.range(family == Family::V6)));
    let missing = nets.len() + 1 - ranges.len();
    (ranges, missing)
}

fn why(step: &str) -> impl Fn(Errno) -> String + '_ {
    move |e| format!("bpf: {step}: {e}")
}

/// Leaves the program ready for the rule that names `family.pinned()`. Returns how many networks
/// could not be put in it. The rules that are already there go on with the one they have.
pub fn load(nets: &[Net], family: Family) -> Result<usize, String> {
    let (ranges, missing) = ranges(nets, family);
    if ranges.len() == 1 {
        return Err("bpf: all of its networks are too small".to_string());
    }
    let count = ranges.len() as u32;
    sys::allow_much_memory();
    let map = sys::bpf_array(count, size_of::<Range>() as u32).map_err(why("map"))?;
    for (i, range) in ranges.iter().enumerate() {
        sys::bpf_put(&map, i as u32, range).map_err(why("addresses"))?;
    }
    let code = program(family, map.number(), count - 1);
    // The old one stays in its place until the new one is known to work.
    let (path, spare) = (family.pinned(), family.spare_pinned());
    sys::remove_file(spare);
    // With the name of another process, that cannot be given back: so in a child.
    let is_enforcing = sys::read_file(ENFORCE).is_ok_and(|text| text.first() == Some(&b'1'));
    let has_selinux = sys::exists(ENFORCE);
    sys::in_child(|| {
        if has_selinux {
            match sys::become_context(LOADER) {
                Err(e) if is_enforcing => return Err(e),
                _ => {}
            }
        }
        let program = sys::bpf_program(&code)?;
        sys::bpf_pin(&program, spare)
    })
    .map_err(why("program"))?;
    if is_enforcing {
        for user in USERS {
            let opened = sys::in_child(|| {
                // One that this Android does not have opens nothing.
                if sys::become_context(user).is_err() && user != USERS[0] {
                    return Ok(());
                }
                sys::bpf_open(spare).map(|_| ())
            });
            if let Err(e) = opened {
                sys::remove_file(spare);
                return Err(why(user)(e));
            }
        }
    }
    let placed = sys::rename(spare, path).or_else(|_| replace(spare, path));
    sys::remove_file(spare);
    placed.map_err(why("place"))?;
    Ok(missing)
}

/// The same where the kernel cannot rename a program (Linux 4.4).
fn replace(spare: &str, path: &str) -> Result<(), Errno> {
    let program = sys::bpf_open(spare)?;
    sys::remove_file(path);
    sys::bpf_pin(&program, path)
}

/// The kernel keeps it while a rule asks it.
pub fn remove(family: Family) {
    sys::remove_file(family.spare_pinned());
    sys::remove_file(family.pinned());
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::policy::Blocklist;
    use core::net::IpAddr;

    fn packet(ip: IpAddr) -> Vec<u8> {
        // Ethernet goes before, as bpf(2) wants it to run a program by hand.
        let mut packet = vec![0u8; 14];
        match ip {
            IpAddr::V4(ip) => {
                packet[12..].copy_from_slice(&[8, 0]);
                packet.extend([0x45, 0, 0, 20, 0, 0, 0, 0, 64, 6, 0, 0, 10, 0, 0, 1]);
                packet.extend(ip.octets());
            }
            IpAddr::V6(ip) => {
                packet[12..].copy_from_slice(&[0x86, 0xdd]);
                packet.extend([0x60, 0, 0, 0, 0, 0, 59, 64]);
                packet.extend([0xfd; 16]);
                packet.extend(ip.octets());
            }
        }
        packet
    }

    #[test]
    fn the_ranges_are_in_order_after_nothing() {
        let list = Blocklist::parse("9.9.9.0/24\n1.1.1.1\n2001:db8::/32\n2001:db9::1", &mut Vec::new());
        assert_eq!(ranges(&list.v4, Family::V4).0, [[0, 0], [0x0101_0101, 0x0101_0101], [0x0909_0900, 0x0909_09ff]]);
        let (v6, missing) = ranges(&list.v6, Family::V6);
        assert_eq!((v6, missing), (vec![[0, 0], [0x2001_0db8_0000_0000, 0x2001_0db8_ffff_ffff]], 1));
    }

    /// The program as the kernel runs it, with lists of many lengths, and against what
    /// Blocklist says of the same addresses.
    #[test]
    #[ignore = "needs root"]
    fn the_kernel_finds_the_same_addresses() {
        sys::allow_much_memory();
        let mut random = 1u64;
        let mut next = || {
            random ^= random << 13;
            random ^= random >> 7;
            random ^= random << 17;
            random
        };
        for length in [1, 2, 3, 4, 7, 8, 1000, 150_000] {
            let mut text = String::from("203.0.113.0/24\n2001:db8::/32\n");
            for _ in 1..length {
                let n = next();
                let [a, b, c, d, e, f, ..] = n.to_be_bytes();
                text += &format!("{}.{b}.{c}.{d}/{}\n", 1 + a % 9, 20 + e % 13);
                text += &format!("2a0{:x}:{b:x}{c:02x}:{d:x}::/{}\n", a % 16, 33 + f % 32);
            }
            let list = Blocklist::parse(&text, &mut Vec::new());
            for (family, nets) in [(Family::V4, &list.v4), (Family::V6, &list.v6)] {
                let (ranges, missing) = ranges(nets, family);
                assert_eq!(missing, 0);
                let map = sys::bpf_array(ranges.len() as u32, 16).unwrap();
                for (i, range) in ranges.iter().enumerate() {
                    sys::bpf_put(&map, i as u32, range).unwrap();
                }
                let code = program(family, map.number(), ranges.len() as u32 - 1);
                let loaded = sys::bpf_program(&code).unwrap();
                let mut found = 0;
                let mut ask = |first: u64| {
                    let ip: IpAddr = match family {
                        Family::V4 => IpAddr::from((first as u32).to_be_bytes()),
                        Family::V6 => IpAddr::from((u128::from(first) << 64 | 7).to_be_bytes()),
                    };
                    let is_there = sys::bpf_run(&loaded, &packet(ip)).unwrap() != 0;
                    assert_eq!(is_there, list.has(ip), "{ip} of {length}");
                    found += usize::from(is_there);
                };
                let last = ranges.len() - 1;
                for i in [1, last, 1 + last / 2, 1 + last / 3].into_iter().chain((0..300).map(|_| 1 + next() as usize % last)) {
                    for first in [ranges[i.min(last)][0], ranges[i.min(last)][1]] {
                        ask(first);
                        ask(first - 1);
                        ask(first + 1);
                    }
                }
                for _ in 0..300 {
                    ask(if family == Family::V4 { next() >> 32 } else { next() });
                }
                assert!(found >= 600, "{found}");
            }
        }
    }
}
