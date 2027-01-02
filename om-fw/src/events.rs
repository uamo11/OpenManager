//! What was blocked lately, and the new connections if the policy asked for them: the lines that our
//! LOG rules leave in the log of the kernel, also when the app is closed.
//!
//! /dev/kmsg gives them one by one with their time; without it, `dmesg` has the same as text.

use crate::exec;
use crate::json::Value;
use crate::rules::{CON_LOG_PREFIX, LOG_PREFIX};
use crate::sys::{self, Errno};
use alloc::collections::VecDeque;
use alloc::format;
use alloc::string::{String, ToString};
use alloc::vec::Vec;
use core::net::{IpAddr, SocketAddr};

const KMSG: &str = "/dev/kmsg";
/// What fits in one record of the kernel. With less, it refuses to give it.
const RECORD: usize = 8192;
/// More than what fits in any log: something may be writing as fast as this reads.
const MAX_RECORDS: usize = 200_000;
/// What each of our rules tells. "allowed" is by us: Android may still have stopped it later.
const ACTIONS: [(&str, &str); 2] = [(LOG_PREFIX, "blocked"), (CON_LOG_PREFIX, "allowed")];

#[derive(Clone, Debug, PartialEq)]
pub struct Event {
    /// Microseconds of the clock of the kernel.
    pub at: u64,
    pub uid: u32,
    /// "blocked" or "allowed".
    pub action: &'static str,
    pub proto: String,
    /// With port 0 when the protocol has none.
    pub remote: SocketAddr,
    pub iface: String,
}

impl Event {
    /// `started`: when the clock of the kernel was at zero, in milliseconds since 1970.
    pub fn to_json(&self, started: i64) -> Value {
        Value::map(alloc::vec![
            ("time", Value::Int(started + (self.at / 1000) as i64)),
            ("at", Value::Int(self.at as i64)),
            ("uid", Value::Int(self.uid.into())),
            ("action", Value::text(self.action)),
            ("proto", Value::text(&self.proto)),
            ("remote", Value::Text(self.remote.to_string())),
            ("iface", Value::text(&self.iface)),
        ])
    }

    /// From what xt_LOG writes: "OMFW_BLK IN= OUT=wlan0 SRC=... DST=... PROTO=TCP SPT=... DPT=443 ... UID=10147".
    fn from_message(at: u64, message: &str) -> Option<Event> {
        let (action, fields) =
            ACTIONS.iter().find_map(|(prefix, action)| Some((*action, message.strip_prefix(*prefix)?)))?;
        // Only the first one of each: an ICMP error brings inside the packet it is about.
        let find = |key: &str| fields.split_whitespace().find_map(|f| f.strip_prefix(key)?.strip_prefix('='));
        let ip: IpAddr = find("DST")?.parse().ok()?;
        let proto = find("PROTO")?.to_ascii_lowercase();
        let is_name = !proto.is_empty() && proto.len() <= 12 && proto.bytes().all(|b| b.is_ascii_alphanumeric());
        Some(Event {
            at,
            uid: find("UID")?.parse().ok()?,
            action,
            proto: if proto == "icmpv6" { "icmp".to_string() } else { Some(proto).filter(|_| is_name)? },
            remote: SocketAddr::new(ip, find("DPT").and_then(|port| port.parse().ok()).unwrap_or(0)),
            iface: find("OUT").unwrap_or_default().to_string(),
        })
    }

    /// From a record of /dev/kmsg: "4,1234,98765432,-;the message", and lines with more details.
    fn from_kmsg(record: &str) -> Option<Event> {
        let (head, message) = record.split_once(';')?;
        let mut head = head.split(',');
        // Above 7 it was not the kernel who wrote it, but a program.
        let _: u8 = head.next()?.parse().ok().filter(|priority| *priority < 8)?;
        let at = head.nth(1)?.parse().ok()?;
        Event::from_message(at, message.lines().next()?)
    }

    /// From a line of dmesg: "[   98.765432] the message", maybe with who wrote it: "[ 98.765432][ T123] ".
    fn from_dmesg(line: &str) -> Option<Event> {
        let (time, rest) = line.trim_start().strip_prefix('[')?.split_once(']')?;
        let (seconds, micros) = time.trim().split_once('.')?;
        let at = seconds.parse::<u64>().ok()?.checked_mul(1_000_000)?.checked_add(micros.parse().ok()?)?;
        let rest = match rest.strip_prefix('[') {
            Some(writer) => writer.split_once(']')?.1,
            None => rest,
        };
        Event::from_message(at, rest.trim_start())
    }
}

/// The last ones.
struct Last {
    list: VecDeque<Event>,
    limit: usize,
}

impl Last {
    fn add(&mut self, event: Option<Event>) {
        let Some(event) = event else {
            return;
        };
        if self.list.len() == self.limit {
            self.list.pop_front();
        }
        self.list.push_back(event);
    }
}

fn from_kmsg(last: &mut Last) -> Result<(), Errno> {
    let log = sys::open_without_waiting(KMSG)?;
    let mut buffer = [0; RECORD];
    for _ in 0..MAX_RECORDS {
        match log.read(&mut buffer) {
            Ok(0) | Err(Errno(libc::EAGAIN)) => break,
            Ok(n) => last.add(core::str::from_utf8(&buffer[..n]).ok().and_then(Event::from_kmsg)),
            // It was written over before being read: it goes on with the oldest that is left.
            Err(Errno(libc::EPIPE)) => {}
            Err(e) => return Err(e),
        }
    }
    Ok(())
}

/// The last `limit` ones, the oldest first.
pub fn read(limit: usize) -> Result<Vec<Event>, String> {
    let mut last = Last { list: VecDeque::new(), limit };
    if let Err(e) = from_kmsg(&mut last) {
        let dmesg = exec::find("dmesg").ok_or_else(|| format!("the log of the kernel cannot be read: {e}"))?;
        last.list.clear();
        exec::run(&dmesg, &[], "")?.lines().for_each(|line| last.add(Event::from_dmesg(line)));
    }
    Ok(last.list.into())
}

/// Another one every time the phone starts.
pub fn boot() -> String {
    let id = sys::read_file("/proc/sys/kernel/random/boot_id").unwrap_or_default();
    String::from_utf8_lossy(&id).trim().to_string()
}

#[cfg(test)]
mod tests {
    use super::*;

    const V4: &str = "OMFW_BLK IN= OUT=wlan0 SRC=192.168.1.5 DST=142.250.98.188 LEN=60 TOS=0x00 PREC=0x00 TTL=64 \
        ID=4242 DF PROTO=TCP SPT=40312 DPT=443 WINDOW=65535 RES=0x00 SYN URGP=0 UID=10147 GID=10147 MARK=0xc0064";
    const V6: &str = "OMFW_BLK IN= OUT=rmnet_data0 SRC=2001:0db8:0000:0000:0000:0000:0000:0005 \
        DST=2606:4700:4700:0000:0000:0000:0000:1111 LEN=71 TC=0 HOPLIMIT=64 FLOWLBL=123 PROTO=UDP SPT=5000 DPT=53 LEN=31 \
        UID=10180 GID=10180";

    #[test]
    fn reads_ipv4_from_kmsg() {
        let event = Event::from_kmsg(&format!("4,1234,98765432,-;{V4}\n SUBSYSTEM=net\n")).unwrap();
        assert_eq!(
            event.to_json(1_700_000_000_000).to_json(),
            "{\"time\":1700000098765,\"at\":98765432,\"uid\":10147,\"action\":\"blocked\",\"proto\":\"tcp\",\
             \"remote\":\"142.250.98.188:443\",\"iface\":\"wlan0\"}"
        );
        // Newer kernels may also say which thread wrote it.
        assert_eq!(Event::from_kmsg(&format!("4,1234,98765432,-,caller=T77;{V4}\n")), Some(event));
    }

    #[test]
    fn reads_ipv6_from_kmsg() {
        let event = Event::from_kmsg(&format!("4,9,5000,-;{V6}\n")).unwrap();
        assert_eq!(event.remote.to_string(), "[2606:4700:4700::1111]:53");
        assert_eq!((event.uid, event.proto.as_str(), event.iface.as_str()), (10180, "udp", "rmnet_data0"));
    }

    #[test]
    fn reads_dmesg_with_and_without_the_writer() {
        let plain = Event::from_dmesg(&format!("[   98.765432] {V4}")).unwrap();
        assert_eq!((plain.at, plain.uid), (98_765_432, 10147));
        assert_eq!(Event::from_dmesg(&format!("[   98.765432][ T4242] {V4}")), Some(plain));
        assert_eq!(Event::from_dmesg(&format!("[    0.005000] {V6}")).unwrap().at, 5000);
    }

    #[test]
    fn a_new_connection_is_allowed() {
        for (line, uid, remote) in [(V4, 10147, "142.250.98.188:443"), (V6, 10180, "[2606:4700:4700::1111]:53")] {
            let line = line.replace("OMFW_BLK ", "OMFW_CON ");
            let event = Event::from_kmsg(&format!("4,1234,98765432,-;{line}\n SUBSYSTEM=net\n")).unwrap();
            assert_eq!((event.action, event.uid, event.remote.to_string().as_str()), ("allowed", uid, remote));
            assert!(event.to_json(0).to_json().contains(",\"action\":\"allowed\","));
            // dmesg tells the same.
            assert_eq!(Event::from_dmesg(&format!("[   98.765432] {line}")), Some(event.clone()));
            assert_eq!(Event::from_dmesg(&format!("[   98.765432][ T4242] {line}")), Some(event));
        }
        assert_eq!(Event::from_message(1, V4).unwrap().action, "blocked");
        // The prefix is whole and goes first, and there is always a UID.
        for line in [
            V4.replace("OMFW_BLK ", "OMFW_CON"),
            V4.replace("OMFW_BLK ", "omfw_con "),
            V4.replace("OMFW_BLK ", "OMFW_XXX "),
            V4.replace("OMFW_BLK ", "x OMFW_CON "),
            V4.replace("OMFW_BLK ", "OMFW_CON ").replace("UID=", "XID="),
        ] {
            assert_eq!(Event::from_message(1, &line), None, "{line}");
        }
    }

    #[test]
    fn what_has_no_ports_has_port_zero() {
        let ping = "OMFW_BLK IN= OUT=wlan0 SRC=192.168.1.5 DST=8.8.8.8 LEN=84 PROTO=ICMP TYPE=8 CODE=0 ID=1 SEQ=1 UID=10147 GID=10147";
        let event = Event::from_message(1, ping).unwrap();
        assert_eq!((event.proto.as_str(), event.remote.to_string().as_str()), ("icmp", "8.8.8.8:0"));
        let v6 = V6.replace("PROTO=UDP SPT=5000 DPT=53", "PROTO=ICMPv6 TYPE=128");
        assert_eq!(Event::from_message(1, &v6).unwrap().proto, "icmp");
        // The packet inside of an error does not count.
        let error = "OMFW_BLK IN= OUT=wlan0 SRC=1.1.1.1 DST=2.2.2.2 PROTO=ICMP TYPE=3 CODE=3 [SRC=3.3.3.3 DST=4.4.4.4 PROTO=UDP SPT=1 DPT=2 ] UID=10147 GID=10147";
        assert_eq!(Event::from_message(1, error).unwrap().remote.ip(), IpAddr::from([2, 2, 2, 2]));
    }

    #[test]
    fn other_lines_are_nothing() {
        for record in [
            String::new(),
            "4,1,2,-".to_string(),
            "4,1,2,-;wlan0: associated".to_string(),
            // Not the kernel: a program that writes to its log.
            format!("12,1,2,-;{V4}"),
            format!("4,1,x,-;{V4}"),
            format!("4,1,2,-;avc: denied {V4}"),
            format!("4,1,2,-;{}", V4.replace("UID=", "XID=")),
            format!("4,1,2,-;{}", V4.replace("142.250.98.188", "nowhere")),
            format!("4,1,2,-;{}", V4.replace("PROTO=TCP", "PROTO=\"},{")),
        ] {
            assert_eq!(Event::from_kmsg(&record), None, "{record}");
        }
        for line in ["", "[", "[1]", "[x.y] a", "OMFW_BLK ", "[99999999999999999999.1] a"] {
            assert_eq!(Event::from_dmesg(line), None, "{line}");
        }
    }

    #[test]
    fn only_the_last_ones_stay() {
        let mut last = Last { list: VecDeque::new(), limit: 2 };
        for at in 1..=5 {
            last.add(Event::from_message(at, V4));
            last.add(None);
        }
        assert_eq!(last.list.iter().map(|e| e.at).collect::<Vec<_>>(), [4, 5]);
    }

    #[test]
    fn the_boot_has_a_name() {
        assert_eq!(boot().len(), 36);
        assert_eq!(boot(), boot());
    }
}
