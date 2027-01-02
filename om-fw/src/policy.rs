//! Who may use the network: the JSON of the app, checked and put in order.
//!
//! What must never be cut (root, OpenManager itself, the system's DNS and addresses) is taken out
//! here, before any rule exists. The addresses that nobody may reach come in a file of their own,
//! and the same goes for them: those that keep the network itself working are left out.

use crate::json::Value;
use crate::sys;
use alloc::format;
use alloc::string::{String, ToString};
use alloc::vec::Vec;
use core::fmt;
use core::net::{IpAddr, Ipv4Addr, Ipv6Addr};

/// The apps start here (AID_APP_START). Below are the parts of the system.
pub const FIRST_APP: u32 = 10000;
/// u32::MAX means "no user" to the kernel.
pub const LAST_UID: u32 = u32::MAX - 1;
/// Without them nobody has a network: dhcp, clat (IPv4 over IPv6-only networks), dns, dns_tether
/// and network_stack.
const ESSENTIAL: [u32; 5] = [1014, 1029, 1051, 1052, 1073];
/// IFNAMSIZ without its final zero.
const MAX_IFACE: usize = 15;
/// On networks with only IPv6, apps reach IPv4 through an interface with this before the name of
/// the real one: v4-rmnet_data0.
const CLAT: &str = "v4-";
/// The file of blocked addresses may not be longer. An entry takes 4 bytes at least ("1::" and the
/// end of the line), so there are never more than MAX_NETS.
const MAX_BLOCKLIST: usize = 4 * 1024 * 1024;
pub const MAX_NETS: usize = MAX_BLOCKLIST / 4;
/// Never blocked, not even a part: this phone, its neighbours (IPv6 finds the router through them)
/// and what is said to everybody, as DHCP does.
const NEVER_BLOCKED: [&str; 7] =
    ["0.0.0.0/8", "127.0.0.0/8", "169.254.0.0/16", "224.0.0.0/3", "::/127", "fe80::/10", "ff00::/8"];
/// Never blocked whole, although one address inside may be: the networks at home, where the router
/// and its DNS are, and those that carry IPv4 over IPv6. Public lists often bring them.
const NEVER_WHOLE: [&str; 7] =
    ["10.0.0.0/8", "100.64.0.0/10", "172.16.0.0/12", "192.168.0.0/16", "::ffff:0:0/96", "64:ff9b::/96", "fc00::/7"];

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Mode {
    Denylist,
    Allowlist,
}

impl Mode {
    pub fn name(self) -> &'static str {
        match self {
            Mode::Denylist => "denylist",
            Mode::Allowlist => "allowlist",
        }
    }
}

/// UIDs in order and without repeating. A BTreeSet of them was 24 KB of code.
pub type Uids = Vec<u32>;

pub fn has(uids: &Uids, id: u32) -> bool {
    uids.binary_search(&id).is_ok()
}

fn insert(uids: &mut Uids, id: u32) {
    if let Err(at) = uids.binary_search(&id) {
        uids.insert(at, id);
    }
}

fn remove(uids: &mut Uids, id: u32) -> bool {
    uids.binary_search(&id).map(|at| uids.remove(at)).is_ok()
}

/// The addresses that start the same: 203.0.113.0/24, or only one of them. The bits go at the
/// start of the number in IPv4 and in IPv6, so the same mask serves both.
///
/// It is only numbers, and it is written again from them: nothing of the text it was read from
/// gets to the rules.
#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord)]
pub struct Net {
    first: u128,
    prefix: u8,
    v6: bool,
}

fn mask(prefix: u8) -> u128 {
    // All the 128 bits out is one too many for "<<".
    u128::MAX.checked_shl(128 - u32::from(prefix)).unwrap_or(0)
}

fn width(v6: bool) -> u8 {
    if v6 { 128 } else { 32 }
}

impl Net {
    fn new(ip: IpAddr, prefix: u8) -> Net {
        let bits = match ip {
            IpAddr::V4(ip) => u128::from(u32::from(ip)) << 96,
            IpAddr::V6(ip) => u128::from(ip),
        };
        Net { first: bits & mask(prefix), prefix, v6: ip.is_ipv6() }
    }

    fn one(ip: IpAddr) -> Net {
        Net::new(ip, width(ip.is_ipv6()))
    }

    /// "/0", everything, is not taken: it is a mistake, and ipset does not take it either.
    fn parse(text: &str) -> Option<Net> {
        let Some((ip, prefix)) = text.split_once('/') else {
            return text.parse::<IpAddr>().ok().map(Net::one);
        };
        let ip: IpAddr = ip.parse().ok()?;
        // parse() alone would take "+24".
        if !prefix.bytes().all(|b| b.is_ascii_digit()) {
            return None;
        }
        let prefix: u8 = prefix.parse().ok()?;
        (1..=width(ip.is_ipv6())).contains(&prefix).then(|| Net::new(ip, prefix))
    }

    /// Its first and last number. None for an IPv6 one that is smaller than a /64.
    pub fn range(&self, v6: bool) -> Option<[u64; 2]> {
        let shift = if v6 { 64 } else { 96 };
        let last = self.first | !mask(self.prefix);
        (!v6 || self.prefix <= 64).then_some([(self.first >> shift) as u64, (last >> shift) as u64])
    }

    fn covers(&self, other: &Net) -> bool {
        self.v6 == other.v6 && self.prefix <= other.prefix && other.first & mask(self.prefix) == self.first
    }
}

impl fmt::Display for Net {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        if self.v6 {
            write!(f, "{}", Ipv6Addr::from(self.first))?;
        } else {
            write!(f, "{}", Ipv4Addr::from((self.first >> 96) as u32))?;
        }
        if self.prefix < width(self.v6) {
            write!(f, "/{}", self.prefix)?;
        }
        Ok(())
    }
}

/// The addresses that nobody may reach, in order and without any that is inside another.
#[derive(Debug, Default, PartialEq)]
pub struct Blocklist {
    pub v4: Vec<Net>,
    pub v6: Vec<Net>,
}

impl Blocklist {
    /// One in each line, with "#" before a comment. What is not an address is left out.
    pub fn parse(text: &str, warnings: &mut Vec<String>) -> Blocklist {
        let nets = |list: &[&str]| list.iter().filter_map(|t| Net::parse(t)).collect::<Vec<Net>>();
        let (never, never_whole) = (nets(&NEVER_BLOCKED), nets(&NEVER_WHOLE));
        let (mut v4, mut v6) = (Vec::new(), Vec::new());
        let (mut odd, mut local) = (0, 0);
        for line in text.lines() {
            let entry = line.split('#').next().unwrap_or_default().trim();
            if entry.is_empty() {
                continue;
            }
            let Some(net) = Net::parse(entry) else {
                odd += 1;
                continue;
            };
            if never.iter().any(|n| n.covers(&net) || net.covers(n)) || never_whole.iter().any(|n| net.covers(n)) {
                local += 1;
            } else if net.v6 {
                v6.push(net);
            } else {
                v4.push(net);
            }
        }
        if odd > 0 {
            warnings.push(format!("blocked_cidrs_file: {odd} lines are not addresses"));
        }
        if local > 0 {
            warnings.push(format!("blocked_cidrs_file: {local} were not blocked: without them there is no network"));
        }
        Blocklist { v4: tidy(v4), v6: tidy(v6) }
    }

    pub fn is_empty(&self) -> bool {
        self.v4.is_empty() && self.v6.is_empty()
    }

    pub fn has(&self, ip: IpAddr) -> bool {
        let one = Net::one(ip.to_canonical());
        let nets = if one.v6 { &self.v6 } else { &self.v4 };
        // None is inside another, so only the last one that starts before can have it.
        let after = nets.partition_point(|net| net.first <= one.first);
        after > 0 && nets[after - 1].covers(&one)
    }
}

/// Two networks are one inside the other or have nothing in common. In this order the one that
/// covers others goes just before all of them, so looking at the last one that stayed is enough.
fn tidy(mut nets: Vec<Net>) -> Vec<Net> {
    nets.sort_unstable();
    nets.dedup_by(|net, last| last.covers(net));
    nets
}

/// The UIDs that the rules name: the blocked ones in a denylist, the allowed ones in an allowlist.
#[derive(Debug)]
pub struct Policy {
    pub mode: Mode,
    pub allow_essential: bool,
    pub self_uid: Option<u32>,
    /// The new connections that these rules let out are also written in the log of the kernel.
    pub log_connections: bool,
    /// The path of the list of blocked addresses, or nothing.
    pub blocked_cidrs_file: String,
    /// What that file has, after `read_blocklist`.
    pub blocklist: Blocklist,
    pub everywhere: Uids,
    pub only_wifi: Uids,
    pub only_mobile: Uids,
    pub wifi_ifaces: Vec<String>,
    pub mobile_ifaces: Vec<String>,
    pub warnings: Vec<String>,
}

impl Policy {
    pub fn from_json(json: &Value) -> Result<Policy, String> {
        if !matches!(json, Value::Map(_)) {
            return Err("the policy is not an object".to_string());
        }
        let mode = match json.get("mode") {
            Some(Value::Text(t)) if t == "denylist" => Mode::Denylist,
            Some(Value::Text(t)) if t == "allowlist" => Mode::Allowlist,
            _ => return Err("mode must be \"denylist\" or \"allowlist\"".to_string()),
        };
        let allow_essential = flag(json, "allow_essential", true)?;
        let log_connections = flag(json, "log_connections", false)?;
        let blocked_cidrs_file = match json.get("blocked_cidrs_file") {
            None | Some(Value::Null) => String::new(),
            Some(Value::Text(path)) if path.is_empty() || path.starts_with('/') => path.clone(),
            Some(_) => return Err("blocked_cidrs_file is not a whole path".to_string()),
        };
        let self_uid = match json.get("self_uid") {
            None | Some(Value::Null) => None,
            Some(v) => Some(uid(v).ok_or("self_uid is not a UID")?),
        };
        let (wifi, mobile) = match mode {
            Mode::Denylist => ("wifi_blocked", "mobile_blocked"),
            Mode::Allowlist => ("wifi_allowed", "mobile_allowed"),
        };
        let mut wifi = uids(json, wifi)?;
        let mut mobile = uids(json, mobile)?;
        let mut warnings = Vec::new();
        match mode {
            Mode::Denylist => {
                let mut protect = |id: u32, why: &str| {
                    if remove(&mut wifi, id) | remove(&mut mobile, id) {
                        warnings.push(format!("UID {id} was not blocked: {why}"));
                    }
                };
                protect(0, "it is root");
                if let Some(id) = self_uid {
                    protect(id, "it is this app");
                }
                if allow_essential {
                    ESSENTIAL.iter().for_each(|id| protect(*id, "without it there is no network"));
                }
            }
            Mode::Allowlist => {
                if wifi.is_empty() && mobile.is_empty() {
                    warnings.push("no app is allowed: all of them are blocked".to_string());
                }
                if let Some(id) = self_uid {
                    insert(&mut wifi, id);
                    insert(&mut mobile, id);
                }
                // The system is never blocked in this mode, so it needs no rule.
                wifi.retain(|id| *id >= FIRST_APP);
                mobile.retain(|id| *id >= FIRST_APP);
            }
        }
        let (everywhere, only_wifi) = wifi.iter().partition(|id| has(&mobile, **id));
        mobile.retain(|id| !has(&wifi, *id));
        Ok(Policy {
            mode,
            allow_essential,
            self_uid,
            log_connections,
            blocked_cidrs_file,
            blocklist: Blocklist::default(),
            everywhere,
            only_wifi,
            only_mobile: mobile,
            wifi_ifaces: ifaces(json, "wifi_ifaces", &["wlan+"])?,
            mobile_ifaces: ifaces(json, "mobile_ifaces", &["rmnet+", "ccmni+", "wwan+", "pdp+"])?,
            warnings,
        })
    }

    /// Reads the file of blocked addresses. The rules of the apps never wait for it: if it cannot
    /// be read, they go without it and a warning tells.
    pub fn read_blocklist(&mut self) {
        let path = self.blocked_cidrs_file.as_str();
        if path.is_empty() {
            return;
        }
        // Only a file: a pipe would wait for ever.
        let bytes = if sys::is_file(path) {
            sys::read_file_up_to(path, MAX_BLOCKLIST).map_err(|e| e.to_string())
        } else {
            Err("there is no such file".to_string())
        };
        match bytes {
            Ok(bytes) if bytes.len() <= MAX_BLOCKLIST => {
                self.blocklist = Blocklist::parse(&String::from_utf8_lossy(&bytes), &mut self.warnings);
            }
            // What fits is not used either: cut in the middle, 8.8.4.0/24 may become 8.8.4.0/2.
            Ok(_) => self.warnings.push("blocked_cidrs_file was not used: it is too long".to_string()),
            Err(e) => self.warnings.push(format!("blocked_cidrs_file was not used: {e}")),
        }
    }

    /// Whether that address is blocked for that UID: for everybody, the system too, except this app.
    pub fn refuses(&self, uid: u32, ip: IpAddr) -> bool {
        self.self_uid != Some(uid) && self.blocklist.has(ip)
    }

    /// Whether this policy cuts the traffic of a UID that leaves through that interface. `None` is
    /// an interface nobody knows: then only what is cut on all of them. Loopback is always free.
    pub fn blocks(&self, uid: u32, iface: Option<&str>) -> bool {
        if iface == Some("lo") {
            return false;
        }
        let on = |uids: &Uids, ifaces: &[String]| {
            has(uids, uid) && iface.is_some_and(|name| ifaces.iter().any(|p| covers(p, name)))
        };
        let named = has(&self.everywhere, uid)
            || on(&self.only_wifi, &self.wifi_ifaces)
            || on(&self.only_mobile, &self.mobile_ifaces);
        match self.mode {
            Mode::Denylist => named,
            Mode::Allowlist => {
                let unsure = iface.is_none() && (has(&self.only_wifi, uid) || has(&self.only_mobile, uid));
                uid >= FIRST_APP && !named && !unsure
            }
        }
    }
}

/// The names of the interfaces for IPv4, with those of networks that only have IPv6.
pub fn with_clat(ifaces: &[String]) -> Vec<String> {
    let mut all = ifaces.to_vec();
    for name in ifaces {
        let clat = format!("{CLAT}{name}");
        if !name.starts_with(CLAT) && clat.trim_end_matches('+').len() <= MAX_IFACE && !all.contains(&clat) {
            all.push(clat);
        }
    }
    all
}

/// "wlan+" covers wlan0 (and v4-wlan0), as in iptables.
fn covers(pattern: &str, name: &str) -> bool {
    let matches = |name: &str| match pattern.strip_suffix('+') {
        Some(start) => name.starts_with(start),
        None => name == pattern,
    };
    matches(name) || name.strip_prefix(CLAT).is_some_and(matches)
}

fn flag(json: &Value, key: &str, default: bool) -> Result<bool, String> {
    match json.get(key) {
        None | Some(Value::Null) => Ok(default),
        Some(Value::Bool(b)) => Ok(*b),
        Some(_) => Err(format!("{key} is not true or false")),
    }
}

pub fn uid(v: &Value) -> Option<u32> {
    match v {
        Value::Int(n) => u32::try_from(*n).ok().filter(|n| *n <= LAST_UID),
        _ => None,
    }
}

/// One that is not a UID spoils the whole list.
pub fn uid_list(v: &Value) -> Result<Uids, String> {
    let Value::List(items) = v else {
        return Err("not a list of UIDs".to_string());
    };
    let mut uids = Uids::new();
    for item in items {
        insert(&mut uids, uid(item).ok_or_else(|| format!("{} is not a UID", item.to_json()))?);
    }
    Ok(uids)
}

fn uids(json: &Value, key: &str) -> Result<Uids, String> {
    match json.get(key) {
        None | Some(Value::Null) => Ok(Uids::new()),
        Some(v) => uid_list(v).map_err(|e| format!("{key}: {e}")),
    }
}

fn ifaces(json: &Value, key: &str, default: &[&str]) -> Result<Vec<String>, String> {
    let mut names = Vec::new();
    match json.get(key) {
        None | Some(Value::Null) => {}
        Some(Value::List(items)) => {
            for item in items {
                match item {
                    Value::Text(name) if is_iface(name) => {
                        if !names.contains(name) {
                            names.push(name.clone());
                        }
                    }
                    _ => return Err(format!("{key}: {} is not an interface", item.to_json())),
                }
            }
        }
        Some(_) => return Err(format!("{key} is not a list")),
    }
    // Without a name the UIDs of that network would have no rule, and nobody would notice.
    if names.is_empty() {
        names = default.iter().map(|n| n.to_string()).collect();
    }
    Ok(names)
}

/// These names are written into the rules, so nothing else than a name gets there.
fn is_iface(name: &str) -> bool {
    let stem = name.strip_suffix('+').unwrap_or(name);
    !stem.is_empty()
        && stem.len() <= MAX_IFACE
        && stem.starts_with(|c: char| c.is_ascii_alphanumeric())
        && stem.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '_' | '-' | '.'))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::json::parse;

    fn policy(text: &str) -> Result<Policy, String> {
        Policy::from_json(&parse(text).unwrap())
    }

    #[test]
    fn splits_and_dedupes() {
        let p = policy(r#"{"mode":"denylist","wifi_blocked":[10150,10147,10147],"mobile_blocked":[10147,10160,10160]}"#)
            .unwrap();
        assert_eq!(p.everywhere, [10147]);
        assert_eq!(p.only_wifi, [10150]);
        assert_eq!(p.only_mobile, [10160]);
        assert_eq!(p.wifi_ifaces, ["wlan+"]);
        assert_eq!(p.mobile_ifaces, ["rmnet+", "ccmni+", "wwan+", "pdp+"]);
        assert!(p.allow_essential && p.warnings.is_empty());
    }

    #[test]
    fn root_self_and_essential_are_never_blocked() {
        let p = policy(
            r#"{"mode":"denylist","self_uid":10123,"wifi_blocked":[0,10123,1051,10147],"mobile_blocked":[0,1029,1052]}"#,
        )
        .unwrap();
        assert_eq!(p.only_wifi, [10147]);
        assert!(p.everywhere.is_empty() && p.only_mobile.is_empty());
        assert_eq!(p.warnings.len(), 5);
        for id in [0, 10123, 1051, 1029, 1052] {
            assert!(!p.blocks(id, Some("wlan0")) && !p.blocks(id, Some("rmnet0")) && !p.blocks(id, None));
        }
    }

    #[test]
    fn essential_is_optional_but_root_is_not() {
        let p = policy(r#"{"mode":"denylist","allow_essential":false,"wifi_blocked":[0,1051],"mobile_blocked":[0,1051]}"#)
            .unwrap();
        assert_eq!(p.everywhere, [1051]);
    }

    #[test]
    fn the_lists_of_the_other_mode_do_not_count() {
        let p = policy(r#"{"mode":"allowlist","wifi_blocked":[10147],"wifi_allowed":[10180],"mobile_allowed":[10180]}"#)
            .unwrap();
        assert_eq!(p.everywhere, [10180]);
        assert!(!p.blocks(10180, Some("wlan0")) && p.blocks(10147, Some("wlan0")) && p.blocks(10147, None));
        assert!(!p.blocks(1000, Some("wlan0")) && !p.blocks(0, Some("wlan0")) && !p.blocks(10147, Some("lo")));
    }

    #[test]
    fn an_allowlist_keeps_this_app() {
        let p = policy(r#"{"mode":"allowlist","self_uid":10123}"#).unwrap();
        assert_eq!(p.everywhere, [10123]);
        assert_eq!(p.warnings.len(), 1);
    }

    #[test]
    fn an_unknown_interface_only_counts_for_what_is_cut_everywhere() {
        let p = policy(r#"{"mode":"denylist","wifi_blocked":[10147,10150],"mobile_blocked":[10147]}"#).unwrap();
        assert!(p.blocks(10147, None) && !p.blocks(10150, None));
        let p = policy(r#"{"mode":"allowlist","wifi_allowed":[10150]}"#).unwrap();
        assert!(!p.blocks(10150, None) && p.blocks(10150, Some("rmnet_data0")) && !p.blocks(10150, Some("wlan1")));
    }

    #[test]
    fn clat_belongs_to_the_network_under_it() {
        let p = policy(r#"{"mode":"denylist","mobile_blocked":[10147]}"#).unwrap();
        assert!(p.blocks(10147, Some("v4-rmnet_data0")) && !p.blocks(10147, Some("v4-wlan0")));
        let names = |list: &[&str]| list.iter().map(|n| n.to_string()).collect::<Vec<_>>();
        assert_eq!(with_clat(&names(&["wlan+"])), ["wlan+", "v4-wlan+"]);
        assert_eq!(with_clat(&names(&["wlan+", "v4-wlan+"])), ["wlan+", "v4-wlan+"]);
        assert_eq!(with_clat(&names(&["abcdefghijklmno"])), ["abcdefghijklmno"]);
    }

    fn texts(nets: &[Net]) -> Vec<String> {
        nets.iter().map(|net| net.to_string()).collect()
    }

    fn blocklist(text: &str) -> (Blocklist, Vec<String>) {
        let mut warnings = Vec::new();
        (Blocklist::parse(text, &mut warnings), warnings)
    }

    #[test]
    fn the_log_and_the_file_are_optional() {
        for text in [
            r#"{"mode":"denylist"}"#,
            r#"{"mode":"denylist","log_connections":null,"blocked_cidrs_file":null}"#,
            r#"{"mode":"denylist","log_connections":false,"blocked_cidrs_file":""}"#,
        ] {
            let mut p = policy(text).unwrap();
            p.read_blocklist();
            assert!(!p.log_connections && p.blocked_cidrs_file.is_empty() && p.blocklist.is_empty(), "{text}");
            assert!(p.warnings.is_empty(), "{:?}", p.warnings);
        }
        let p = policy(r#"{"mode":"denylist","log_connections":true,"blocked_cidrs_file":"/data/blocked.txt"}"#).unwrap();
        assert!(p.log_connections);
        assert_eq!(p.blocked_cidrs_file, "/data/blocked.txt");
    }

    #[test]
    fn a_list_of_addresses_is_put_in_order() {
        let (list, warnings) = blocklist(
            "# C2 servers\r\n\r\n  203.0.113.9  # one\r\n198.51.100.77/24\n198.51.100.0/25\n198.51.100.3\n\
             203.0.113.9/32\n2001:DB8:0:0::1\n2001:db8:5::/48\n2001:db8:5:1::/64\n#1.1.1.1\n8.8.0.0/16#two",
        );
        assert!(warnings.is_empty(), "{warnings:?}");
        // The bits after the prefix go away, and so does what is repeated or inside another.
        assert_eq!(texts(&list.v4), ["8.8.0.0/16", "198.51.100.0/24", "203.0.113.9"]);
        assert_eq!(texts(&list.v6), ["2001:db8::1", "2001:db8:5::/48"]);
    }

    #[test]
    fn only_addresses_come_out_of_the_file() {
        let bad = [
            "1.2.3.4; flush ruleset",
            "1.2.3.4 }",
            "1.2.3.4, 5.6.7.8",
            "1.2.3.4 -j ACCEPT",
            "1.2.3.4\u{b}add x",
            "1.2.3.4\0",
            "1.2.3.4/24 }; delete table inet x",
            "$(reboot)",
            "`reboot`",
            "add om_fw_blk4 1.2.3.4",
            "-exist",
            "include \"/etc/passwd\"",
            "root:x:0:0:root:/root:/bin/sh",
            "1.2.3",
            "1.2.3.256",
            "01.2.3.4",
            "1.2.3.4/",
            "1.2.3.4/33",
            "1.2.3.4/0",
            "1.2.3.4/+24",
            "1.2.3.4/-1",
            "1.2.3.4/ 24",
            "1.2.3.4/24/24",
            "1.2.3.4/255.255.255.0",
            "1.2.3.4-1.2.3.9",
            "1.2.3.4:443",
            "[2001:db8::1]",
            "2001:db8::1%wlan0",
            "2001:db8::/129",
            "::/0",
            "example.com",
            "１.2.3.4",
        ];
        for text in bad {
            let (list, warnings) = blocklist(text);
            assert!(list.is_empty(), "{text}: {list:?}");
            assert_eq!(warnings, ["blocked_cidrs_file: 1 lines are not addresses"], "{text}");
        }
        // They do not take the good ones with them.
        let (list, warnings) = blocklist(&format!("5.6.7.8\n{}\n9.9.9.9", bad.join("\n")));
        assert_eq!(texts(&list.v4), ["5.6.7.8", "9.9.9.9"]);
        assert_eq!(warnings, [format!("blocked_cidrs_file: {} lines are not addresses", bad.len())]);
    }

    #[test]
    fn what_keeps_the_network_working_is_never_blocked() {
        let local = [
            "127.0.0.1", "0.0.0.0/8", "0.0.0.0/1", "128.0.0.0/1", "169.254.1.1", "224.0.0.251", "240.0.0.0/4",
            "255.255.255.255", "10.0.0.0/8", "8.0.0.0/5", "100.64.0.0/10", "172.16.0.0/12", "192.168.0.0/16", "::1", "::",
            "::/1", "fe80::1", "ff02::1", "fc00::/7", "64:ff9b::/96", "::ffff:0:0/96",
        ];
        let (list, warnings) = blocklist(&local.join("\n"));
        assert!(list.is_empty(), "{list:?}");
        assert_eq!(warnings.len(), 1);
        assert!(warnings[0].contains(&format!(" {} were not blocked", local.len())), "{warnings:?}");
        // One computer at home may be named.
        let (list, _) = blocklist("192.168.1.50\n10.9.0.0/16\nfd00::5");
        assert_eq!(texts(&list.v4), ["10.9.0.0/16", "192.168.1.50"]);
        assert_eq!(texts(&list.v6), ["fd00::5"]);
    }

    #[test]
    fn finds_an_address_in_its_network() {
        let (list, _) = blocklist("203.0.113.9\n198.51.100.0/24\n2001:db8:5::/48\n1.0.0.0/9");
        for (ip, is_there) in [
            ("203.0.113.9", true),
            ("203.0.113.8", false),
            ("203.0.113.10", false),
            ("198.51.100.0", true),
            ("198.51.100.255", true),
            ("198.51.101.0", false),
            ("198.51.99.255", false),
            ("1.127.255.255", true),
            ("1.128.0.0", false),
            ("0.255.255.255", false),
            // IPv4 inside an IPv6 socket.
            ("::ffff:198.51.100.7", true),
            ("2001:db8:5:ffff::1", true),
            ("2001:db8:6::", false),
            // The same bits as 198.51.100.0, but in IPv6.
            ("c633:6400::", false),
        ] {
            assert_eq!(list.has(ip.parse().unwrap()), is_there, "{ip}");
        }
        assert!(!Blocklist::default().has(IpAddr::from([1, 1, 1, 1])));
    }

    #[test]
    fn this_app_reaches_what_is_blocked_for_the_rest() {
        let mut p = policy(r#"{"mode":"denylist","self_uid":10123}"#).unwrap();
        p.blocklist = blocklist("203.0.113.0/24").0;
        let ip = IpAddr::from([203, 0, 113, 1]);
        assert!(p.refuses(10147, ip) && p.refuses(0, ip) && !p.refuses(10123, ip));
        assert!(!p.refuses(10147, IpAddr::from([203, 0, 114, 1])));
    }

    #[test]
    fn the_file_is_read_and_a_bad_one_is_told() {
        let path = std::env::temp_dir().join(format!("om-fw-blocklist-{}", std::process::id()));
        let read = |path: &str| {
            let mut p = policy(&format!(r#"{{"mode":"denylist","blocked_cidrs_file":"{path}"}}"#)).unwrap();
            p.read_blocklist();
            p
        };
        let name = path.to_str().unwrap();
        // Bytes that are not text spoil only their line.
        std::fs::write(&path, b"203.0.113.9\n\xff\xfe\n2001:db8::1\n").unwrap();
        let p = read(name);
        assert_eq!(texts(&p.blocklist.v4), ["203.0.113.9"]);
        assert_eq!(texts(&p.blocklist.v6), ["2001:db8::1"]);
        assert_eq!(p.warnings, ["blocked_cidrs_file: 1 lines are not addresses"]);

        std::fs::write(&path, "1.1.1.1\n".repeat(MAX_BLOCKLIST / 8)).unwrap();
        let p = read(name);
        assert_eq!((p.blocklist.v4.len(), p.warnings.len()), (1, 0));
        std::fs::write(&path, "1.1.1.1\n".repeat(MAX_BLOCKLIST / 8 + 1)).unwrap();
        let p = read(name);
        assert!(p.blocklist.is_empty());
        assert_eq!(p.warnings, ["blocked_cidrs_file was not used: it is too long"]);
        std::fs::remove_file(&path).unwrap();

        for path in [name, "/dev/zero", "/proc"] {
            let p = read(path);
            assert!(p.blocklist.is_empty());
            assert_eq!(p.warnings, ["blocked_cidrs_file was not used: there is no such file"], "{path}");
        }
    }

    #[test]
    fn empty_interfaces_are_the_usual_ones() {
        let p = policy(r#"{"mode":"denylist","wifi_ifaces":[],"mobile_ifaces":["rmnet+","rmnet+"]}"#).unwrap();
        assert_eq!(p.wifi_ifaces, ["wlan+"]);
        assert_eq!(p.mobile_ifaces, ["rmnet+"]);
    }

    #[test]
    fn injection_and_nonsense_are_refused() {
        for bad in [
            r#"[]"#,
            r#"{}"#,
            r#"{"mode":"DENYLIST"}"#,
            r#"{"mode":1}"#,
            r#"{"mode":"denylist","allow_essential":"yes"}"#,
            r#"{"mode":"denylist","log_connections":1}"#,
            r#"{"mode":"denylist","blocked_cidrs_file":["/a"]}"#,
            r#"{"mode":"denylist","blocked_cidrs_file":"blocked.txt"}"#,
            r#"{"mode":"denylist","self_uid":-1}"#,
            r#"{"mode":"denylist","wifi_blocked":10147}"#,
            r#"{"mode":"denylist","wifi_blocked":["10147"]}"#,
            r#"{"mode":"denylist","wifi_blocked":["10147 -j ACCEPT\n-F"]}"#,
            r#"{"mode":"denylist","wifi_blocked":[-1]}"#,
            r#"{"mode":"denylist","wifi_blocked":[10147.5]}"#,
            r#"{"mode":"denylist","wifi_blocked":[4294967295]}"#,
            r#"{"mode":"denylist","wifi_blocked":[4294977443]}"#,
            r#"{"mode":"denylist","mobile_blocked":[null]}"#,
            r#"{"mode":"denylist","wifi_ifaces":"wlan+"}"#,
            r#"{"mode":"denylist","wifi_ifaces":["wlan+\n-F OUTPUT"]}"#,
            r#"{"mode":"denylist","wifi_ifaces":["wlan0 -j ACCEPT"]}"#,
            r#"{"mode":"denylist","wifi_ifaces":["!wlan0"]}"#,
            r#"{"mode":"denylist","wifi_ifaces":["-j"]}"#,
            r#"{"mode":"denylist","wifi_ifaces":["\"} flush ruleset"]}"#,
            r#"{"mode":"denylist","wifi_ifaces":["+"]}"#,
            r#"{"mode":"denylist","wifi_ifaces":[""]}"#,
            r#"{"mode":"denylist","wifi_ifaces":["wl+an"]}"#,
            r#"{"mode":"denylist","wifi_ifaces":["abcdefghijklmnop"]}"#,
            r#"{"mode":"denylist","wifi_ifaces":["wlañ"]}"#,
        ] {
            assert!(policy(bad).is_err(), "{bad} was taken");
        }
    }
}
