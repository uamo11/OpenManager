//! The TCP and UDP sockets of every app, and closing them.
//!
//! The kernel lists them through NETLINK_SOCK_DIAG, which is what `ss` uses; if it does not have
//! that, /proc/net has the same as text. Closing is SOCK_DESTROY: the app sees its connection
//! aborted, as when Android itself changes network.
//!
//! The UID says little of a program without an app (root, the shell, a service of the system), so
//! the connections also tell what process has them open, looking for their inode in /proc.

use crate::exec;
use crate::json::Value;
use crate::netlink::{attributes, u32_at, Netlink};
use crate::policy::FIRST_APP;
use crate::sys::{self, Errno};
use alloc::format;
use alloc::string::{String, ToString};
use alloc::vec;
use alloc::vec::Vec;
use core::net::{IpAddr, Ipv4Addr, Ipv6Addr, SocketAddr};

const SOCK_DIAG_BY_FAMILY: u16 = 20;
const SOCK_DESTROY: u16 = 21;
const RTM_NEWADDR: u16 = 20;
const RTM_GETADDR: u16 = 22;
const IFA_ADDRESS: u16 = 1;
const IFA_LOCAL: u16 = 2;
/// struct inet_diag_msg: 4 bytes, the socket (48), then expires, rqueue, wqueue, uid and inode.
const DIAG_MESSAGE: usize = 72;
const NO_COOKIE: [u32; 2] = [u32::MAX; 2];

const ESTABLISHED: u8 = 1;
const TIME_WAIT: u8 = 6;
const CLOSE: u8 = 7;
const LISTEN: u8 = 10;
const STATES: [&str; 13] = [
    "UNKNOWN", "ESTABLISHED", "SYN_SENT", "SYN_RECV", "FIN_WAIT1", "FIN_WAIT2", "TIME_WAIT", "CLOSE", "CLOSE_WAIT",
    "LAST_ACK", "LISTEN", "CLOSING", "NEW_SYN_RECV",
];

/// How many sockets go in one call to `ss`.
const SS_BATCH: usize = 32;

/// Looking for the processes ends after these milliseconds, with what was found: the list is asked
/// for again and again while the person looks at it.
const PROCESSES_TIME: i64 = 300;
/// And one with too much open does not take the time of the rest.
const MAX_OPEN: usize = 4096;
const MAX_PATH: usize = 4096;

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Proto {
    Tcp,
    Tcp6,
    Udp,
    Udp6,
}

const TCP: [Proto; 2] = [Proto::Tcp, Proto::Tcp6];
const ALL: [Proto; 4] = [Proto::Tcp, Proto::Tcp6, Proto::Udp, Proto::Udp6];

impl Proto {
    /// Also the name of its file in /proc/net.
    fn name(self) -> &'static str {
        match self {
            Proto::Tcp => "tcp",
            Proto::Tcp6 => "tcp6",
            Proto::Udp => "udp",
            Proto::Udp6 => "udp6",
        }
    }

    fn is_v6(self) -> bool {
        matches!(self, Proto::Tcp6 | Proto::Udp6)
    }

    fn is_udp(self) -> bool {
        matches!(self, Proto::Udp | Proto::Udp6)
    }

    fn family(self) -> u8 {
        (if self.is_v6() { libc::AF_INET6 } else { libc::AF_INET }) as u8
    }

    fn number(self) -> u8 {
        (if self.is_udp() { libc::IPPROTO_UDP } else { libc::IPPROTO_TCP }) as u8
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct Socket {
    pub proto: Proto,
    pub state: u8,
    pub uid: u32,
    pub local: SocketAddr,
    pub remote: SocketAddr,
    pub inode: u64,
    /// The name of the process that has it, as the kernel keeps it: 15 letters at most.
    pub proc: Option<String>,
    /// The program that this process runs.
    pub exe: Option<String>,
    /// The interface it is tied to, or 0.
    bound: u32,
    /// Tells it from a later socket with the same addresses.
    cookie: [u32; 2],
}

/// 1.2.3.4:443 or [2001:db8::1]:443. IPv4 inside an IPv6 socket (most of the ones of Java) shows as
/// the IPv4 it is.
fn show(address: SocketAddr) -> String {
    SocketAddr::new(address.ip().to_canonical(), address.port()).to_string()
}

fn is_loopback(ip: IpAddr) -> bool {
    ip.to_canonical().is_loopback()
}

impl Socket {
    pub fn state_name(&self) -> &'static str {
        // UDP borrows the TCP numbers: its "CLOSE" only means that it has no peer.
        if self.proto.is_udp() && self.state == CLOSE {
            return "UNCONNECTED";
        }
        STATES.get(self.state as usize).copied().unwrap_or(STATES[0])
    }

    pub fn is_established(&self) -> bool {
        self.state == ESTABLISHED
    }

    pub fn is_loopback(&self) -> bool {
        is_loopback(self.local.ip()) || is_loopback(self.remote.ip())
    }

    /// Whether there is a connection to cut: not a server that waits, nor what is already over.
    fn is_connection(&self) -> bool {
        !matches!(self.state, LISTEN | TIME_WAIT | CLOSE) && self.remote.port() != 0
    }

    fn is_same(&self, other: &Socket) -> bool {
        self.proto == other.proto && self.local == other.local && self.remote == other.remote && self.uid == other.uid
    }

    /// "proc" and "exe" only go when they are known.
    pub fn to_json(&self) -> Value {
        let mut fields = vec![
            ("proto", Value::text(self.proto.name())),
            ("state", Value::text(self.state_name())),
            ("uid", Value::Int(self.uid.into())),
            ("local", Value::Text(show(self.local))),
            ("remote", Value::Text(show(self.remote))),
            ("inode", Value::Int(self.inode as i64)),
        ];
        for (key, known) in [("proc", &self.proc), ("exe", &self.exe)] {
            fields.extend(known.as_deref().map(|text| (key, Value::text(text))));
        }
        Value::map(fields)
    }

    /// From a struct inet_diag_msg.
    fn from_diag(proto: Proto, body: &[u8]) -> Option<Socket> {
        if body.len() < DIAG_MESSAGE || body[0] != proto.family() {
            return None;
        }
        let address = |port: usize, ip: usize| {
            let port = u16::from_be_bytes([body[port], body[port + 1]]);
            let ip = if proto.is_v6() {
                IpAddr::from(<[u8; 16]>::try_from(&body[ip..ip + 16]).ok()?)
            } else {
                IpAddr::from(<[u8; 4]>::try_from(&body[ip..ip + 4]).ok()?)
            };
            Some(SocketAddr::new(ip, port))
        };
        Some(Socket {
            proto,
            state: body[1],
            local: address(4, 8)?,
            remote: address(6, 24)?,
            bound: u32_at(body, 40)?,
            cookie: [u32_at(body, 44)?, u32_at(body, 48)?],
            uid: u32_at(body, 64)?,
            inode: u32_at(body, 68)?.into(),
            proc: None,
            exe: None,
        })
    }

    /// From a line of /proc/net/{tcp,tcp6,udp,udp6}.
    fn from_proc(proto: Proto, line: &str) -> Option<Socket> {
        let columns: Vec<&str> = line.split_whitespace().take(10).collect();
        let [_, local, remote, state, _, _, _, uid, _, inode] = columns[..] else {
            return None;
        };
        Some(Socket {
            proto,
            state: u8::from_str_radix(state, 16).ok()?,
            uid: uid.parse().ok()?,
            local: proc_address(proto, local)?,
            remote: proc_address(proto, remote)?,
            inode: inode.parse().ok()?,
            proc: None,
            exe: None,
            bound: 0,
            cookie: NO_COOKIE,
        })
    }
}

/// "0100007F:1F90" is 127.0.0.1:8080: the address goes in words of 32 bits written as the numbers
/// this processor sees, the port as a plain number.
fn proc_address(proto: Proto, text: &str) -> Option<SocketAddr> {
    let (ip, port) = text.split_once(':')?;
    let port = u16::from_str_radix(port, 16).ok()?;
    if ip.len() != if proto.is_v6() { 32 } else { 8 } {
        return None;
    }
    let mut bytes = [0u8; 16];
    for (i, word) in bytes.chunks_exact_mut(4).enumerate().take(ip.len() / 8) {
        word.copy_from_slice(&u32::from_str_radix(ip.get(i * 8..i * 8 + 8)?, 16).ok()?.to_ne_bytes());
    }
    let ip = if proto.is_v6() {
        IpAddr::V6(Ipv6Addr::from(bytes))
    } else {
        IpAddr::V4(Ipv4Addr::new(bytes[0], bytes[1], bytes[2], bytes[3]))
    };
    Some(SocketAddr::new(ip, port))
}

/// struct inet_diag_req_v2. Without a socket it asks for all of them.
fn diag_request(proto: Proto, socket: Option<&Socket>) -> [u8; 56] {
    let mut body = [0u8; 56];
    body[0] = proto.family();
    body[1] = proto.number();
    body[4..8].copy_from_slice(&u32::MAX.to_ne_bytes());
    if let Some(s) = socket {
        body[8..10].copy_from_slice(&s.local.port().to_be_bytes());
        body[10..12].copy_from_slice(&s.remote.port().to_be_bytes());
        for (at, ip) in [(12, s.local.ip()), (28, s.remote.ip())] {
            match ip {
                IpAddr::V4(ip) => body[at..at + 4].copy_from_slice(&ip.octets()),
                IpAddr::V6(ip) => body[at..at + 16].copy_from_slice(&ip.octets()),
            }
        }
        body[44..48].copy_from_slice(&s.bound.to_ne_bytes());
        body[48..52].copy_from_slice(&s.cookie[0].to_ne_bytes());
        body[52..56].copy_from_slice(&s.cookie[1].to_ne_bytes());
    }
    body
}

fn from_netlink(proto: Proto) -> Result<Vec<Socket>, Errno> {
    let mut found = Vec::new();
    Netlink::open(libc::NETLINK_SOCK_DIAG)?.dump(SOCK_DIAG_BY_FAMILY, &diag_request(proto, None), &mut |kind, body| {
        if kind == SOCK_DIAG_BY_FAMILY {
            found.extend(Socket::from_diag(proto, body));
        }
    })?;
    Ok(found)
}

fn parse_proc(proto: Proto, text: &str) -> Vec<Socket> {
    text.lines().skip(1).filter_map(|line| Socket::from_proc(proto, line)).collect()
}

/// The sockets, and who told: netlink, or /proc for what netlink did not know (a kernel may have
/// it for TCP and not for UDP).
fn list_of(protos: &[Proto]) -> Result<(Vec<Socket>, &'static str), String> {
    let mut all = Vec::new();
    let mut backend = "proc";
    let mut failure = None;
    let mut answered = false;
    for proto in protos {
        match from_netlink(*proto) {
            Ok(found) => {
                all.extend(found);
                backend = "netlink";
                answered = true;
            }
            Err(e) => match sys::read_file(&format!("/proc/net/{}", proto.name())) {
                Ok(text) => {
                    all.extend(parse_proc(*proto, &String::from_utf8_lossy(&text)));
                    answered = true;
                }
                // Without IPv6 in the kernel its files do not exist either, and that is no failure.
                Err(_) => failure = failure.or(Some(e)),
            },
        }
    }
    match failure {
        Some(e) if !answered => Err(format!("the sockets cannot be read: {e}")),
        _ => Ok((all, backend)),
    }
}

/// The ones that are `wanted`, with the processes of those that talk to somebody outside the phone.
pub fn list(wanted: impl FnMut(&Socket) -> bool) -> Result<(Vec<Socket>, &'static str), String> {
    let (mut all, backend) = list_of(&ALL)?;
    all.retain(wanted);
    find_processes(&mut all);
    Ok((all, backend))
}

/// Puts the name and the program of its process in each connection, in one pass over /proc. What
/// cannot be known stays without them.
fn find_processes(list: &mut [Socket]) {
    // The inode of each one and where it is, in order to find it at once.
    let mut left: Vec<(u64, usize)> = list
        .iter()
        .enumerate()
        .filter(|(_, s)| s.inode != 0 && s.is_connection() && !s.is_loopback())
        .map(|(i, s)| (s.inode, i))
        .collect();
    if left.is_empty() {
        return;
    }
    left.sort_unstable();
    let end = sys::now() + PROCESSES_TIME;
    let Ok(all) = sys::numbers_in("/proc") else {
        return;
    };
    // The system first: the UID of an app already tells which one it is.
    let mut processes: Vec<(bool, u32, u32)> =
        all.filter_map(|pid| sys::owner(&format!("/proc/{pid}")).map(|uid| (uid >= FIRST_APP, pid, uid))).collect();
    processes.sort_unstable();
    for (_, pid, uid) in processes {
        if left.is_empty() || sys::now() > end {
            return;
        }
        // It may have ended since.
        let Ok(open) = sys::numbers_in(&format!("/proc/{pid}/fd")) else {
            continue;
        };
        let mut names: Option<(Option<String>, Option<String>)> = None;
        for fd in open.take(MAX_OPEN) {
            let mut link = [0; 64];
            let Ok(size) = sys::read_link(&format!("/proc/{pid}/fd/{fd}"), &mut link) else {
                continue;
            };
            let Some(at) = socket_inode(&link[..size]).and_then(|n| left.binary_search_by_key(&n, |(inode, _)| *inode).ok())
            else {
                continue;
            };
            let socket = &mut list[left[at].1];
            // Several may have the same one, because it was inherited or handed over: the one that
            // counts is of the UID of the socket, and any other only until that one appears.
            let is_its_own = socket.uid == uid;
            if is_its_own || (socket.proc.is_none() && socket.exe.is_none()) {
                (socket.proc, socket.exe) = names.get_or_insert_with(|| describe(pid)).clone();
            }
            if is_its_own {
                left.remove(at);
            }
        }
    }
}

/// From "socket:[12345]", which is where the link of an open socket leads.
fn socket_inode(link: &[u8]) -> Option<u64> {
    core::str::from_utf8(link).ok()?.strip_prefix("socket:[")?.strip_suffix(']')?.parse().ok()
}

/// The name of a process, that it chooses itself, and its program, that it does not. A program that
/// is not there any more ends in " (deleted)".
fn describe(pid: u32) -> (Option<String>, Option<String>) {
    let text = |bytes: &[u8]| Some(String::from_utf8_lossy(bytes).trim_end_matches('\n').to_string()).filter(|t| !t.is_empty());
    let name = sys::read_file(&format!("/proc/{pid}/comm")).ok();
    let mut path = [0; MAX_PATH];
    let size = sys::read_link(&format!("/proc/{pid}/exe"), &mut path).unwrap_or(0);
    (name.and_then(|name| text(&name)), text(&path[..size]))
}

/// The TCP connections of the apps with somebody outside the phone.
pub fn connections() -> Result<Vec<Socket>, String> {
    let (mut all, _) = list_of(&TCP)?;
    all.retain(|s| s.is_connection() && !s.is_loopback());
    Ok(all)
}

/// The interface of each address of the phone.
pub struct Addresses(Vec<(IpAddr, String)>);

impl Addresses {
    pub fn read() -> Result<Addresses, Errno> {
        let mut list = Vec::new();
        // struct ifaddrmsg in zeros: all families, all interfaces.
        Netlink::open(libc::NETLINK_ROUTE)?.dump(RTM_GETADDR, &[0; 8], &mut |kind, body| {
            if let Some((ip, index)) = (kind == RTM_NEWADDR).then(|| parse_address(body)).flatten() {
                let name = sys::iface_name(index).and_then(|name| String::from_utf8(name).ok());
                list.extend(name.map(|name| (ip, name)));
            }
        })?;
        Ok(Addresses(list))
    }

    pub fn iface(&self, ip: IpAddr) -> Option<&str> {
        let ip = ip.to_canonical();
        let mut names = self.0.iter().filter(|(a, _)| *a == ip).map(|(_, name)| name.as_str());
        // The same address on two interfaces says nothing.
        names.next().filter(|_| names.next().is_none())
    }
}

/// From a struct ifaddrmsg and its attributes.
fn parse_address(body: &[u8]) -> Option<(IpAddr, u32)> {
    let index = u32_at(body, 4)?;
    let attributes = attributes(body.get(8..)?);
    let find = |kind: u16| attributes.iter().find(|(k, _)| *k == kind).map(|(_, data)| *data);
    // On a point-to-point link IFA_ADDRESS is the other end.
    let data = find(IFA_LOCAL).or_else(|| find(IFA_ADDRESS))?;
    let ip = match data.len() {
        4 => IpAddr::from(<[u8; 4]>::try_from(data).ok()?),
        16 => IpAddr::from(<[u8; 16]>::try_from(data).ok()?),
        _ => return None,
    };
    Some((ip, index))
}

/// Closes connections. Returns how many, and with what.
pub fn kill(list: &[Socket]) -> Result<(usize, &'static str), String> {
    let mut killed = 0;
    let mut left = Vec::new();
    let mut failure = None;
    match Netlink::open(libc::NETLINK_SOCK_DIAG) {
        Ok(mut netlink) => {
            for socket in list {
                match netlink.request(SOCK_DESTROY, &diag_request(socket.proto, Some(socket))) {
                    Ok(()) => killed += 1,
                    // It ended by itself in the meantime.
                    Err(e) if matches!(e.0, libc::ENOENT | libc::ESTALE) => {}
                    Err(e) => {
                        failure = Some(e);
                        left.push(socket.clone());
                    }
                }
            }
        }
        Err(e) => {
            failure = Some(e);
            left = list.to_vec();
        }
    }
    let Some(failure) = failure else {
        return Ok((killed, "netlink"));
    };
    kill_with_ss(&left).map(|n| (killed + n, "ss")).map_err(|e| {
        format!("{killed} connections were closed and {} were not: {failure}; {e}", left.len())
    })
}

/// `ss -K` says nothing about what it could not close, so what is left is counted again.
fn kill_with_ss(list: &[Socket]) -> Result<usize, String> {
    let ss = exec::find("ss").ok_or("there is no ss")?;
    for batch in list.chunks(SS_BATCH) {
        exec::run(&ss, &["-K", "-n", "-t", &ss_filter(batch)], "")?;
    }
    let after = connections()?;
    let gone = list.iter().filter(|s| !after.iter().any(|a| a.is_same(s))).count();
    if gone == 0 {
        return Err("ss closed none".to_string());
    }
    Ok(gone)
}

fn ss_filter(list: &[Socket]) -> String {
    let each: Vec<String> = list.iter().map(|s| format!("( src {} and dst {} )", s.local, s.remote)).collect();
    each.join(" or ")
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::{TcpListener, TcpStream, UdpSocket};

    fn diag(family: i32, state: u8, local: (&[u8], u16), remote: (&[u8], u16), uid: u32, inode: u32) -> Vec<u8> {
        let mut m = vec![0u8; DIAG_MESSAGE];
        m[0] = family as u8;
        m[1] = state;
        m[4..6].copy_from_slice(&local.1.to_be_bytes());
        m[6..8].copy_from_slice(&remote.1.to_be_bytes());
        m[8..8 + local.0.len()].copy_from_slice(local.0);
        m[24..24 + remote.0.len()].copy_from_slice(remote.0);
        m[40..44].copy_from_slice(&3u32.to_ne_bytes());
        m[44..48].copy_from_slice(&0x1111u32.to_ne_bytes());
        m[48..52].copy_from_slice(&0x2222u32.to_ne_bytes());
        m[64..68].copy_from_slice(&uid.to_ne_bytes());
        m[68..72].copy_from_slice(&inode.to_ne_bytes());
        m
    }

    #[test]
    fn decodes_ipv4_from_the_kernel() {
        let m = diag(libc::AF_INET, 1, (&[192, 168, 1, 5], 40000), (&[142, 250, 1, 2], 443), 10147, 777);
        let s = Socket::from_diag(Proto::Tcp, &m).unwrap();
        assert_eq!(
            s.to_json().to_json(),
            "{\"proto\":\"tcp\",\"state\":\"ESTABLISHED\",\"uid\":10147,\"local\":\"192.168.1.5:40000\",\
             \"remote\":\"142.250.1.2:443\",\"inode\":777}"
        );
        assert!(s.is_connection() && !s.is_loopback());
    }

    #[test]
    fn decodes_ipv6_and_ipv4_inside_it() {
        let ip: Ipv6Addr = "2001:db8::1".parse().unwrap();
        let mapped = Ipv4Addr::new(127, 0, 0, 1).to_ipv6_mapped();
        let m = diag(libc::AF_INET6, 2, (&ip.octets(), 1), (&ip.octets(), 65535), 10180, 1);
        let s = Socket::from_diag(Proto::Tcp6, &m).unwrap();
        assert_eq!((show(s.local), show(s.remote)), ("[2001:db8::1]:1".into(), "[2001:db8::1]:65535".into()));
        assert_eq!(s.state_name(), "SYN_SENT");
        let m = diag(libc::AF_INET6, 7, (&mapped.octets(), 53), (&[0; 16], 0), 0, 0);
        let s = Socket::from_diag(Proto::Udp6, &m).unwrap();
        assert_eq!((show(s.local), show(s.remote)), ("127.0.0.1:53".into(), "[::]:0".into()));
        assert_eq!(s.state_name(), "UNCONNECTED");
        assert!(s.is_loopback());
    }

    #[test]
    fn short_or_foreign_messages_are_nothing() {
        let m = diag(libc::AF_INET, 1, (&[1, 2, 3, 4], 1), (&[1, 2, 3, 4], 1), 1, 1);
        for len in 0..m.len() {
            assert_eq!(Socket::from_diag(Proto::Tcp, &m[..len]), None);
        }
        assert_eq!(Socket::from_diag(Proto::Tcp6, &m), None);
    }

    #[test]
    fn what_is_destroyed_is_exactly_what_was_listed() {
        let ip: Ipv6Addr = "2001:db8::1".parse().unwrap();
        let m = diag(libc::AF_INET6, 1, (&ip.octets(), 40000), (&ip.octets(), 443), 10147, 9);
        let body = diag_request(Proto::Tcp6, Socket::from_diag(Proto::Tcp6, &m).as_ref());
        assert_eq!(body[..8], [libc::AF_INET6 as u8, libc::IPPROTO_TCP as u8, 0, 0, 0xff, 0xff, 0xff, 0xff]);
        // struct inet_diag_sockid goes back as it came, with its interface and cookie.
        assert_eq!(body[8..56], m[4..52]);
        assert_eq!(diag_request(Proto::Udp, None)[8..], [0; 48]);
    }

    /// The 32 bits as the kernel of this processor would print them.
    fn word(bytes: [u8; 4]) -> String {
        format!("{:08X}", u32::from_ne_bytes(bytes))
    }

    #[test]
    fn reads_proc_net() {
        let text = format!(
            "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n\
             \x20  0: {}:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 12345 1 0000 100\n\
             \x20  1: {}:9C40 {}:01BB 01 00000000:00000000 02:000005F2 00000000 10147        0 99999 2 0000 20 4\n\
             \x20  2: broken\n\
             \x20  3: ZZ:1 00000000:0000 0A 0:0 0:0 0 1000 0 1\n\
             \x20  4: 0:1 00000000:0000 0A 0:0 0:0 0 1000 0 1\n",
            word([127, 0, 0, 1]),
            word([192, 168, 1, 5]),
            word([142, 250, 1, 2]),
        );
        let list = parse_proc(Proto::Tcp, &text);
        assert_eq!(list.len(), 2);
        assert_eq!((show(list[0].local), list[0].state_name()), ("127.0.0.1:8080".into(), "LISTEN"));
        assert!(list[0].is_loopback() && !list[0].is_connection());
        assert_eq!((show(list[1].local), show(list[1].remote)), ("192.168.1.5:40000".into(), "142.250.1.2:443".into()));
        assert_eq!((list[1].uid, list[1].inode, list[1].state_name()), (10147, 99999, "ESTABLISHED"));
        assert_eq!((list[1].bound, list[1].cookie), (0, NO_COOKIE));
    }

    #[test]
    fn reads_proc_net_of_ipv6() {
        let text = format!(
            "header\n 0: {}{}{}{}:0035 {}:0000 07 00000000:00000000 00:00000000 00000000 1051 0 5 2 0 0\n",
            word([0x20, 0x01, 0x0d, 0xb8]),
            word([0; 4]),
            word([0; 4]),
            word([0, 0, 0, 1]),
            "0".repeat(32),
        );
        let list = parse_proc(Proto::Udp6, &text);
        assert_eq!(list.len(), 1);
        assert_eq!((show(list[0].local), list[0].state_name()), ("[2001:db8::1]:53".into(), "UNCONNECTED"));
        assert!(parse_proc(Proto::Tcp, &text).is_empty(), "an IPv6 address is not an IPv4 one");
        // 32 bytes, but not of ASCII: it must not cut a character in two.
        assert_eq!(proc_address(Proto::Tcp6, &format!("{}:0", "ñ".repeat(16))), None);
    }

    #[test]
    fn states_have_the_names_of_the_kernel() {
        let mut s = Socket::from_diag(Proto::Tcp, &diag(libc::AF_INET, 0, (&[1; 4], 1), (&[1; 4], 1), 1, 1)).unwrap();
        for (state, name) in [(1, "ESTABLISHED"), (6, "TIME_WAIT"), (7, "CLOSE"), (10, "LISTEN"), (12, "NEW_SYN_RECV")] {
            s.state = state;
            assert_eq!(s.state_name(), name);
        }
        s.state = 200;
        assert_eq!(s.state_name(), "UNKNOWN");
    }

    #[test]
    fn an_address_belongs_to_its_interface() {
        let mut body = vec![libc::AF_INET as u8, 24, 0, 0];
        body.extend_from_slice(&7u32.to_ne_bytes());
        for (kind, ip) in [(IFA_ADDRESS, [10, 0, 0, 1]), (IFA_LOCAL, [10, 0, 0, 2])] {
            body.extend_from_slice(&8u16.to_ne_bytes());
            body.extend_from_slice(&kind.to_ne_bytes());
            body.extend_from_slice(&ip);
        }
        assert_eq!(parse_address(&body), Some((IpAddr::from([10, 0, 0, 2]), 7)));
        assert_eq!(parse_address(&body[..16]), Some((IpAddr::from([10, 0, 0, 1]), 7)));
        assert_eq!(parse_address(&body[..10]), None);

        let ip = |t: &str| t.parse::<IpAddr>().unwrap();
        let list = Addresses(vec![
            (ip("10.0.0.2"), "wlan0".to_string()),
            (ip("192.0.0.4"), "v4-rmnet_data0".to_string()),
            (ip("192.0.0.4"), "v4-wlan0".to_string()),
        ]);
        assert_eq!(list.iface(ip("::ffff:10.0.0.2")), Some("wlan0"));
        assert_eq!(list.iface(ip("192.0.0.4")), None);
        assert_eq!(list.iface(ip("10.0.0.9")), None);
    }

    #[test]
    fn the_filter_for_ss_names_both_ends() {
        let m = diag(libc::AF_INET, 1, (&[192, 168, 1, 5], 40000), (&[142, 250, 1, 2], 443), 10147, 777);
        let s = Socket::from_diag(Proto::Tcp, &m).unwrap();
        assert_eq!(
            ss_filter(&[s.clone(), s]),
            "( src 192.168.1.5:40000 and dst 142.250.1.2:443 ) or ( src 192.168.1.5:40000 and dst 142.250.1.2:443 )"
        );
    }

    /// With the kernel of this machine: our own sockets, by both ways.
    #[test]
    fn finds_our_own_sockets() {
        let server = TcpListener::bind("127.0.0.1:0").unwrap();
        let client = TcpStream::connect(server.local_addr().unwrap()).unwrap();
        let udp = UdpSocket::bind("127.0.0.1:0").unwrap();
        let (mine, peer) = (client.local_addr().unwrap(), client.peer_addr().unwrap());
        let proc = |proto: Proto| parse_proc(proto, &std::fs::read_to_string(format!("/proc/net/{}", proto.name())).unwrap());
        let mut lists = vec![proc(Proto::Tcp).into_iter().chain(proc(Proto::Udp)).collect::<Vec<_>>()];
        lists.push(list(|_| true).unwrap().0);
        for all in lists {
            let s = all.iter().find(|s| s.local == mine && s.remote == peer).unwrap();
            assert!(s.is_established() && s.inode != 0 && s.is_loopback());
            assert!(all.iter().any(|s| s.local == peer && s.state_name() == "LISTEN"));
            assert!(all.iter().any(|s| s.local == udp.local_addr().unwrap() && s.state_name() == "UNCONNECTED"));
        }
        // What does not leave the phone is never there to be closed.
        assert!(connections().unwrap().iter().all(|s| s.local != mine && s.local != peer));
    }

    #[test]
    fn the_process_only_goes_when_it_is_known() {
        let m = diag(libc::AF_INET, 1, (&[192, 168, 1, 5], 40000), (&[142, 250, 1, 2], 443), 0, 777);
        let mut s = Socket::from_diag(Proto::Tcp, &m).unwrap();
        let before = s.to_json().to_json();
        assert!(before.ends_with(",\"inode\":777}"), "{before}");
        s.exe = Some("/data/local/tmp/miner (deleted)".into());
        assert!(s.to_json().to_json().ends_with(",\"inode\":777,\"exe\":\"/data/local/tmp/miner (deleted)\"}"));
        // A process gives itself the name it wants.
        s.proc = Some("a\",\"uid\":1,\n\\".into());
        let json = s.to_json().to_json();
        assert!(json.contains(",\"proc\":\"a\\\",\\\"uid\\\":1,\\n\\\\\",\"exe\":"), "{json}");
        assert_eq!(crate::json::parse(&json).unwrap(), s.to_json());
    }

    #[test]
    fn only_the_link_of_a_socket_has_an_inode() {
        assert_eq!(socket_inode(b"socket:[12345]"), Some(12345));
        for link in [&b""[..], b"socket:[]", b"socket:[12345", b"socket:[1x]", b"pipe:[12345]", b"/dev/null", b"\xff"] {
            assert_eq!(socket_inode(link), None);
        }
    }

    /// Our own socket, as if it were with somebody outside: the tests may have no network.
    #[test]
    fn finds_the_process_of_a_connection() {
        let server = TcpListener::bind("127.0.0.1:0").unwrap();
        let client = TcpStream::connect(server.local_addr().unwrap()).unwrap();
        let mine = client.local_addr().unwrap();
        let (list, _) = list(|s| s.local == mine).unwrap();
        // Inside the phone it is not looked for.
        assert!(list.len() == 1 && list[0].proc.is_none() && list[0].exe.is_none());

        let mut outside = list[0].clone();
        outside.local = "192.0.2.1:40000".parse().unwrap();
        outside.remote = "203.0.113.9:443".parse().unwrap();
        let mut waiting = outside.clone();
        waiting.state = LISTEN;
        let mut nobody = outside.clone();
        nobody.inode = u64::MAX;
        let mut all = [nobody, waiting, outside];
        find_processes(&mut all);
        let name = std::fs::read_to_string("/proc/self/comm").unwrap();
        assert_eq!(all[2].proc.as_deref(), Some(name.trim_end()));
        assert_eq!(all[2].exe.as_deref(), std::env::current_exe().unwrap().to_str());
        assert!(all[..2].iter().all(|s| s.proc.is_none() && s.exe.is_none()));
    }

    #[test]
    fn a_process_that_ended_has_no_name() {
        assert_eq!(describe(u32::MAX), (None, None));
    }

    #[test]
    fn loopback_is_on_lo() {
        assert_eq!(Addresses::read().unwrap().iface(IpAddr::from([127, 0, 0, 1])), Some("lo"));
    }
}
