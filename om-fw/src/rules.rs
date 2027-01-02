//! The rules as text: what iptables-restore, ip6tables-restore, ipset and nft read, and what
//! iptables-save tells. Nothing here runs anything.
//!
//! Everything lives in one chain per family that is only ours. "Allowed" is RETURN and not ACCEPT:
//! the packet goes on to the rules of Android (data saver, battery saver), which still count.

use crate::policy::{with_clat, Mode, Net, Policy, Uids, FIRST_APP, LAST_UID, MAX_NETS};
use alloc::format;
use alloc::string::{String, ToString};
use alloc::vec;
use alloc::vec::Vec;
use core::fmt::Write;

pub const NFT_TABLE: &str = "om_fw";

/// How the lines of what is blocked start in the log of the kernel.
pub const LOG_PREFIX: &str = "OMFW_BLK ";
/// And those of the new connections that we let out.
pub const CON_LOG_PREFIX: &str = "OMFW_CON ";
/// An app that insists must not fill the log of the kernel.
const LOG_LIMIT: &str = "-m limit --limit 15/sec --limit-burst 30";
const CON_LOG_LIMIT: &str = "-m limit --limit 30/sec --limit-burst 60";
/// The first rule: what does not leave the phone is not looked at, nor written down.
const LOOPBACK: &str = "-o lo -j RETURN";
const NFT_LOOPBACK: &str = "oifname \"lo\" return";

/// What the rules write in the log of the kernel. Not every kernel can do all of it.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Logs {
    Off,
    Blocked,
    /// What is blocked, and the first packet of each new connection. Without conntrack: the SYN of
    /// TCP, and any packet of UDP, that has nothing to tell its first one.
    ConnectionsBySyn,
    /// The same, with conntrack telling which ones are new.
    ConnectionsByState,
}

impl Logs {
    /// All that the policy asks for.
    pub fn wanted(policy: &Policy) -> Logs {
        if policy.log_connections { Logs::ConnectionsByState } else { Logs::Blocked }
    }

    /// The same for nft, where only a policy that needs the log asks for it.
    pub fn wanted_in_nft(policy: &Policy) -> Logs {
        if policy.log_connections || !policy.blocklist.is_empty() { Logs::wanted(policy) } else { Logs::Off }
    }

    /// This one, and then what to try if the kernel refuses it.
    pub fn and_less(self) -> &'static [Logs] {
        match self {
            Logs::Off => &[Logs::Off],
            Logs::Blocked => &[Logs::Blocked, Logs::Off],
            Logs::ConnectionsBySyn => &[Logs::ConnectionsBySyn, Logs::Off],
            Logs::ConnectionsByState => &[Logs::ConnectionsByState, Logs::ConnectionsBySyn, Logs::Off],
        }
    }

    /// How iptables tells the packets that start a connection.
    fn new_connections(self) -> &'static [&'static str] {
        match self {
            Logs::Off | Logs::Blocked => &[],
            Logs::ConnectionsBySyn => &["-p tcp --syn", "-p udp"],
            Logs::ConnectionsByState => &["-m conntrack --ctstate NEW"],
        }
    }

    fn new_connections_in_nft(self) -> &'static [&'static str] {
        match self {
            Logs::Off | Logs::Blocked => &[],
            Logs::ConnectionsBySyn => &["tcp flags & (fin | syn | rst | ack) == syn", "meta l4proto udp"],
            Logs::ConnectionsByState => &["ct state new"],
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Family {
    V4,
    V6,
}

impl Family {
    pub fn chain(self) -> &'static str {
        match self {
            Family::V4 => "OM_FW_OUT",
            Family::V6 => "OM_FW_V6_OUT",
        }
    }

    pub fn restore(self) -> &'static str {
        match self {
            Family::V4 => "iptables-restore",
            Family::V6 => "ip6tables-restore",
        }
    }

    pub fn save(self) -> &'static str {
        match self {
            Family::V4 => "iptables-save",
            Family::V6 => "ip6tables-save",
        }
    }

    /// The set of blocked addresses, the same in ipset and in nft.
    pub fn set(self) -> &'static str {
        match self {
            Family::V4 => "om_fw_blk4",
            Family::V6 => "om_fw_blk6",
        }
    }

    /// Where the program of eBPF that knows the blocked addresses is, without ipset.
    pub fn pinned(self) -> &'static str {
        match self {
            Family::V4 => "/sys/fs/bpf/om_fw_blk4",
            Family::V6 => "/sys/fs/bpf/om_fw_blk6",
        }
    }

    /// Where the new one waits to take its place.
    pub fn spare_pinned(self) -> &'static str {
        match self {
            Family::V4 => "/sys/fs/bpf/om_fw_blk4_new",
            Family::V6 => "/sys/fs/bpf/om_fw_blk6_new",
        }
    }

    /// Where ipset puts the new ones before they take the place of the old ones.
    pub fn spare_set(self) -> &'static str {
        match self {
            Family::V4 => "om_fw_blk4_new",
            Family::V6 => "om_fw_blk6_new",
        }
    }

    /// The app gets "connection refused" at once, instead of waiting for nothing.
    fn reject(self) -> &'static str {
        match self {
            Family::V4 => "REJECT --reject-with icmp-port-unreachable",
            Family::V6 => "REJECT --reject-with icmp6-port-unreachable",
        }
    }

    fn jump(self) -> String {
        format!("-A OUTPUT -j {}", self.chain())
    }

    fn ifaces(self, names: &[String]) -> Vec<String> {
        match self {
            Family::V4 => with_clat(names),
            Family::V6 => names.to_vec(),
        }
    }
}

/// What the rules of iptables ask whether an address is blocked.
#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Lookup {
    Ipset,
    Bpf,
}

impl Lookup {
    fn matches(self, family: Family) -> String {
        match self {
            Lookup::Ipset => format!("-m set --match-set {} dst", family.set()),
            Lookup::Bpf => format!("-m bpf --object-pinned {}", family.pinned()),
        }
    }
}

/// The blocked addresses of one family.
pub fn nets(policy: &Policy, family: Family) -> &[Net] {
    match family {
        Family::V4 => &policy.blocklist.v4,
        Family::V6 => &policy.blocklist.v6,
    }
}

/// The rules of the chain, in order. Loopback goes first, before any UID is looked at, and then the
/// blocked addresses if there is something with them to ask: they are so for everybody, the system too, except
/// this app.
fn verdict_rules(policy: &Policy, family: Family, blocklist: Option<Lookup>) -> Vec<String> {
    let mut rules = vec![LOOPBACK.to_string()];
    if let Some(lookup) = blocklist.filter(|_| !nets(policy, family).is_empty()) {
        rules.extend(policy.self_uid.map(|id| format!("-m owner --uid-owner {id} -j RETURN")));
        rules.push(format!("{} -j {}", lookup.matches(family), family.reject()));
    }
    let verdict = match policy.mode {
        Mode::Denylist => family.reject(),
        Mode::Allowlist => {
            // Root, and with it in the same rule the whole system: DNS, DHCP, clat, netd.
            let system = if policy.allow_essential { format!("0-{}", FIRST_APP - 1) } else { "0".to_string() };
            rules.push(format!("-m owner --uid-owner {system} -j RETURN"));
            "RETURN"
        }
    };
    for uid in &policy.everywhere {
        rules.push(format!("-m owner --uid-owner {uid} -j {verdict}"));
    }
    for (uids, names) in [(&policy.only_wifi, &policy.wifi_ifaces), (&policy.only_mobile, &policy.mobile_ifaces)] {
        let names = family.ifaces(names);
        for uid in uids {
            for name in &names {
                rules.push(format!("-o {name} -m owner --uid-owner {uid} -j {verdict}"));
            }
        }
    }
    if policy.mode == Mode::Allowlist {
        rules.push(format!("-m owner --uid-owner {FIRST_APP}-{LAST_UID} -j {}", family.reject()));
    }
    rules
}

/// The same rules, and with `logs` one more before each refusal that writes it down, and before each
/// place where a packet leaves the chain. Those only tell: what is blocked is the same with and
/// without them. No packet is written down twice, nor as let out if we block it.
fn chain_rules(policy: &Policy, family: Family, logs: Logs, blocklist: Option<Lookup>) -> Vec<String> {
    let mut rules = Vec::new();
    let let_out = |matches: &str| {
        let line = |new: &&str| format!("{new} {matches}{CON_LOG_LIMIT} -j LOG --log-prefix \"{CON_LOG_PREFIX}\" --log-uid");
        logs.new_connections().iter().map(line).collect::<Vec<_>>()
    };
    for rule in verdict_rules(policy, family, blocklist) {
        if let (true, Some((matches, _))) = (logs != Logs::Off, rule.split_once(" -j REJECT")) {
            rules.push(format!("{matches} {LOG_LIMIT} -j LOG --log-prefix \"{LOG_PREFIX}\" --log-uid"));
        } else if let (true, Some(matches)) = (rule != LOOPBACK, rule.strip_suffix("-j RETURN")) {
            rules.extend(let_out(matches));
        }
        rules.push(rule);
    }
    // What no rule named goes out by the end.
    rules.extend(let_out(""));
    rules
}

fn is_log(rule: &str) -> bool {
    rule.contains(" -j LOG ")
}

/// What the kernel has now of ours, from iptables-save.
#[derive(Debug, Default, PartialEq)]
pub struct Current {
    pub exists: bool,
    /// Without the ones that only write down.
    pub rules: usize,
    pub allowlist: bool,
    /// Something is written in the log of the kernel.
    pub logs: bool,
    /// Some rule asks about the blocked addresses.
    pub blocklist: bool,
    /// The rules of other chains that jump to ours, as iptables-save writes them.
    jumps: Vec<String>,
    /// Ours is the first thing in OUTPUT.
    first: bool,
}

impl Current {
    pub fn read(save: &str, family: Family) -> Current {
        let mut now = Current::default();
        let chain = family.chain();
        let mut output_seen = false;
        for line in save.lines().map(str::trim) {
            if let Some(rest) = line.strip_prefix(':') {
                now.exists |= rest.split(' ').next() == Some(chain);
                continue;
            }
            let Some(rest) = line.strip_prefix("-A ") else {
                continue;
            };
            let words: Vec<&str> = rest.split(' ').collect();
            if words[0] == chain && is_log(line) {
                now.logs = true;
            } else if words[0] == chain {
                now.rules += 1;
                now.allowlist |= is_allowlist_end(&words);
                now.blocklist |= words.iter().any(|w| *w == family.set() || w.trim_matches('"') == family.pinned());
            } else if words.windows(2).any(|w| matches!(w[0], "-j" | "-g") && w[1] == chain) {
                now.jumps.push(line.to_string());
                now.first |= !output_seen && line == family.jump();
            }
            output_seen |= words[0] == "OUTPUT";
        }
        now
    }

    pub fn active(&self) -> bool {
        self.jumps.iter().any(|j| j.starts_with("-A OUTPUT "))
    }

    /// The same as if somebody had only ever run us once.
    pub fn hooked_once(family: Family) -> Current {
        Current { exists: true, jumps: vec![family.jump()], first: true, ..Current::default() }
    }

    fn unhook(&self, script: &mut String) {
        for jump in &self.jumps {
            // "-A CHAIN ..." is taken out with "-D CHAIN ...".
            let _ = writeln!(script, "-D {}", jump.trim_start_matches("-A "));
        }
    }
}

/// The last rule of an allowlist: every app that was not named before.
fn is_allowlist_end(words: &[&str]) -> bool {
    let from = format!("{FIRST_APP}-");
    words.windows(2).any(|w| w[0] == "--uid-owner" && w[1].starts_with(&from)) && words.contains(&"REJECT")
}

/// For iptables-restore --noflush. The kernel changes the whole table at the COMMIT or not at all,
/// so there is no moment without rules or with half of them. With `blocklist`, the sets of
/// `ipset_script` must be there before. Returns the script and its rules, without counting the ones
/// that `logs` adds.
pub fn apply_script(policy: &Policy, family: Family, now: &Current, logs: Logs, blocklist: Option<Lookup>) -> (String, usize) {
    let chain = family.chain();
    let rules = chain_rules(policy, family, logs, blocklist);
    // ":CHAIN" creates it, or empties it if it exists.
    let mut script = format!("*filter\n:{chain} - [0:0]\n");
    for rule in &rules {
        let _ = writeln!(script, "-A {chain} {rule}");
    }
    if !(now.first && now.jumps.len() == 1) {
        now.unhook(&mut script);
        let _ = writeln!(script, "-I OUTPUT 1 -j {chain}");
    }
    script.push_str("COMMIT\n");
    (script, rules.iter().filter(|rule| !is_log(rule)).count())
}

/// Takes out the jumps, empties the chain and deletes it, all at once.
pub fn clear_script(family: Family, now: &Current) -> String {
    let chain = family.chain();
    let mut script = format!("*filter\n:{chain} - [0:0]\n");
    now.unhook(&mut script);
    let _ = write!(script, "-X {chain}\nCOMMIT\n");
    script
}

/// For ipset restore -exist: the blocked addresses in a set, which the kernel looks up at once
/// however many there are. It fills another one, and both change places in one step: the rules that
/// already look at it never see it half full.
pub fn ipset_script(policy: &Policy, family: Family) -> String {
    let (set, spare) = (family.set(), family.spare_set());
    let inet = if family == Family::V4 { "inet" } else { "inet6" };
    let mut script = String::new();
    for name in [set, spare] {
        // One that exists is only taken if it was made with these same numbers: they never change.
        let _ = writeln!(script, "create {name} hash:net family {inet} maxelem {MAX_NETS}");
    }
    // It may be left from one that did not end.
    let _ = writeln!(script, "flush {spare}");
    for net in nets(policy, family) {
        let _ = writeln!(script, "add {spare} {net}");
    }
    let _ = write!(script, "swap {spare} {set}\ndestroy {spare}\n");
    script
}

pub fn nft_has_blocklist(rules: &str) -> bool {
    [Family::V4, Family::V6].iter().any(|family| rules.contains(family.set()))
}

/// Works whether the table exists or not.
pub fn nft_clear_script() -> String {
    format!("add table inet {NFT_TABLE}\ndelete table inet {NFT_TABLE}\n")
}

/// Whether the rules of `nft list table`, or of a script, write something in the log.
pub fn nft_has_log(rules: &str) -> bool {
    rules.contains(" log prefix ")
}

/// With the ones that write down, as in `chain_rules`.
fn nft_with_logs(rules: &[String], logs: Logs) -> Vec<String> {
    let mut all = Vec::new();
    let let_out = |matches: &str| {
        let line = |new: &&str| {
            format!("{matches}{new} limit rate 30/second burst 60 packets log prefix \"{CON_LOG_PREFIX}\" flags skuid")
        };
        logs.new_connections_in_nft().iter().map(line).collect::<Vec<_>>()
    };
    for rule in rules {
        if let (true, Some((matches, _))) = (logs != Logs::Off, rule.split_once(" reject ")) {
            all.push(format!("{matches} limit rate 15/second burst 30 packets log prefix \"{LOG_PREFIX}\" flags skuid"));
        } else if let (true, Some(matches)) = (rule != NFT_LOOPBACK, rule.strip_suffix("return")) {
            all.extend(let_out(matches));
        }
        all.push(rule.clone());
    }
    all.extend(let_out(""));
    all
}

/// The same policy for nft -f: one table for IPv4 and IPv6, and the UIDs and the blocked addresses
/// in sets, which the kernel looks up at once however many there are. Returns the script and its
/// rules, without counting the ones that `logs` adds.
pub fn nft_script(policy: &Policy, logs: Logs, blocklist: bool) -> (String, usize) {
    const REJECT: &str = "reject with icmpx type port-unreachable";
    let verdict = if policy.mode == Mode::Denylist { REJECT } else { "return" };
    let mut rules = vec![NFT_LOOPBACK.to_string()];
    let mut sets = String::new();
    if blocklist && !policy.blocklist.is_empty() {
        rules.extend(policy.self_uid.map(|id| format!("meta skuid {id} return")));
        for (family, ip, kind) in [(Family::V4, "ip", "ipv4_addr"), (Family::V6, "ip6", "ipv6_addr")] {
            let nets = nets(policy, family);
            // "elements = { }" is an error.
            if nets.is_empty() {
                continue;
            }
            let set = family.set();
            let _ = write!(sets, "\tset {set} {{\n\t\ttype {kind}\n\t\tflags interval\n\t\tauto-merge\n\t\telements = {{ ");
            for (i, net) in nets.iter().enumerate() {
                let _ = write!(sets, "{}{net}", if i > 0 { ", " } else { "" });
            }
            sets.push_str(" }\n\t}\n");
            rules.push(format!("{ip} daddr @{set} {REJECT}"));
        }
    }
    if policy.mode == Mode::Allowlist {
        let system = if policy.allow_essential { format!("0-{}", FIRST_APP - 1) } else { "0".to_string() };
        rules.push(format!("meta skuid {system} return"));
    }
    let set = |uids: &Uids| {
        let list: Vec<String> = uids.iter().map(u32::to_string).collect();
        format!("meta skuid {{ {} }}", list.join(", "))
    };
    if !policy.everywhere.is_empty() {
        rules.push(format!("{} {verdict}", set(&policy.everywhere)));
    }
    for (uids, names) in [(&policy.only_wifi, &policy.wifi_ifaces), (&policy.only_mobile, &policy.mobile_ifaces)] {
        if uids.is_empty() {
            continue;
        }
        for name in with_clat(names) {
            rules.push(format!("oifname \"{}\" {} {verdict}", name.replace('+', "*"), set(uids)));
        }
    }
    if policy.mode == Mode::Allowlist {
        rules.push(format!("meta skuid {FIRST_APP}-{LAST_UID} {REJECT}"));
    }
    let mut script = nft_clear_script();
    let _ = write!(
        script,
        "table inet {NFT_TABLE} {{\n{sets}\tchain {} {{\n\t\ttype filter hook output priority 0; policy accept;\n",
        Family::V4.chain()
    );
    for rule in &nft_with_logs(&rules, logs) {
        let _ = writeln!(script, "\t\t{rule}");
    }
    script.push_str("\t}\n}\n");
    (script, rules.len())
}

/// How many rules `nft list table` shows, and whether they are an allowlist.
pub fn read_nft(list: &str) -> (usize, bool) {
    let from = format!("skuid {FIRST_APP}-");
    let mut rules = 0;
    let mut allowlist = false;
    for line in list.lines().map(str::trim) {
        if line.ends_with("return") || line.contains(" reject") {
            rules += 1;
        }
        allowlist |= line.contains(&from) && line.contains(" reject");
    }
    (rules, allowlist)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::json::parse;
    use crate::policy::Blocklist;

    fn policy(text: &str) -> Policy {
        Policy::from_json(&parse(text).unwrap()).unwrap()
    }

    fn script(text: &str, family: Family) -> String {
        apply_script(&policy(text), family, &Current::default(), Logs::Off, None).0
    }

    /// The same with addresses in its file.
    fn policy_with(text: &str, addresses: &str) -> Policy {
        let mut p = policy(text);
        p.blocklist = Blocklist::parse(addresses, &mut Vec::new());
        p
    }

    #[test]
    fn what_is_refused_is_written_down_just_before() {
        let text = r#"{"mode":"denylist","wifi_blocked":[10147,10150],"mobile_blocked":[10147]}"#;
        let (script, rules) = apply_script(&policy(text), Family::V6, &Current::default(), Logs::Blocked, None);
        let log = "-m limit --limit 15/sec --limit-burst 30 -j LOG --log-prefix \"OMFW_BLK \" --log-uid";
        assert_eq!(
            script,
            format!(
                "*filter\n\
                 :OM_FW_V6_OUT - [0:0]\n\
                 -A OM_FW_V6_OUT -o lo -j RETURN\n\
                 -A OM_FW_V6_OUT -m owner --uid-owner 10147 {log}\n\
                 -A OM_FW_V6_OUT -m owner --uid-owner 10147 -j REJECT --reject-with icmp6-port-unreachable\n\
                 -A OM_FW_V6_OUT -o wlan+ -m owner --uid-owner 10150 {log}\n\
                 -A OM_FW_V6_OUT -o wlan+ -m owner --uid-owner 10150 -j REJECT --reject-with icmp6-port-unreachable\n\
                 -I OUTPUT 1 -j OM_FW_V6_OUT\n\
                 COMMIT\n"
            )
        );
        // The count is of what blocks or allows: the same as without the log.
        assert_eq!(rules, 3);
        let now = Current::read(&script.replace("-I OUTPUT 1", "-A OUTPUT"), Family::V6);
        assert!(now.logs && now.active() && !now.allowlist);
        assert_eq!(now.rules, 3);
    }

    #[test]
    fn without_the_log_only_the_log_is_missing() {
        for text in [
            r#"{"mode":"denylist","wifi_blocked":[10147,10150],"mobile_blocked":[10147]}"#,
            r#"{"mode":"allowlist","wifi_allowed":[10180],"mobile_allowed":[10180]}"#,
        ] {
            for family in [Family::V4, Family::V6] {
                let p = policy_with(text, "203.0.113.0/24\n2001:db8::/32");
                let (without, same) = apply_script(&p, family, &Current::default(), Logs::Off, Some(Lookup::Ipset));
                assert!(!without.contains("LOG") && !without.contains("limit"));
                for logs in [Logs::Blocked, Logs::ConnectionsBySyn, Logs::ConnectionsByState] {
                    let (with, count) = apply_script(&p, family, &Current::default(), logs, Some(Lookup::Ipset));
                    assert_eq!(count, same);
                    assert_eq!(with.matches(LOG_PREFIX).count(), without.matches("-j REJECT").count());
                    let rest: String = with.lines().filter(|l| !is_log(l)).map(|l| format!("{l}\n")).collect();
                    assert_eq!(rest, without);
                }
            }
        }
    }

    const CON: &str = "-m limit --limit 30/sec --limit-burst 60 -j LOG --log-prefix \"OMFW_CON \" --log-uid";

    #[test]
    fn a_denylist_writes_down_what_reaches_its_end() {
        let p = policy(r#"{"mode":"denylist","log_connections":true,"wifi_blocked":[10147],"mobile_blocked":[10147]}"#);
        assert_eq!(Logs::wanted(&p), Logs::ConnectionsByState);
        let rules = chain_rules(&p, Family::V4, Logs::ConnectionsByState, None);
        assert_eq!(
            rules,
            [
                "-o lo -j RETURN".to_string(),
                "-m owner --uid-owner 10147 -m limit --limit 15/sec --limit-burst 30 -j LOG --log-prefix \"OMFW_BLK \" --log-uid"
                    .to_string(),
                "-m owner --uid-owner 10147 -j REJECT --reject-with icmp-port-unreachable".to_string(),
                format!("-m conntrack --ctstate NEW {CON}"),
            ]
        );
        let rules = chain_rules(&p, Family::V4, Logs::ConnectionsBySyn, None);
        assert_eq!(rules[3..], [format!("-p tcp --syn {CON}"), format!("-p udp {CON}")]);
        assert_eq!(Logs::wanted(&policy(r#"{"mode":"denylist"}"#)), Logs::Blocked);
    }

    #[test]
    fn an_allowlist_writes_down_what_it_lets_out() {
        let p = policy(r#"{"mode":"allowlist","log_connections":true,"wifi_allowed":[10180]}"#);
        let rules = chain_rules(&p, Family::V6, Logs::ConnectionsByState, None);
        let new = "-m conntrack --ctstate NEW";
        assert_eq!(rules[0], "-o lo -j RETURN");
        assert_eq!(rules[1], format!("{new} -m owner --uid-owner 0-9999 {CON}"));
        assert_eq!(rules[2], "-m owner --uid-owner 0-9999 -j RETURN");
        assert_eq!(rules[3], format!("{new} -o wlan+ -m owner --uid-owner 10180 {CON}"));
        assert_eq!(rules[4], "-o wlan+ -m owner --uid-owner 10180 -j RETURN");
        // The refusal of the rest is written down as blocked, and only as that.
        assert!(rules[5].starts_with("-m owner --uid-owner 10000-4294967294 ") && rules[5].contains(LOG_PREFIX));
        assert!(rules[6].contains(" -j REJECT "));
        assert_eq!(rules[7..], [format!("{new} {CON}")]);
    }

    #[test]
    fn the_prefixes_fit_in_the_log() {
        for prefix in [LOG_PREFIX, CON_LOG_PREFIX] {
            // 30 with the final zero, for iptables.
            assert!(prefix.len() < 30 && prefix.ends_with(' '));
        }
    }

    #[test]
    fn what_to_try_next_always_ends_without_the_log() {
        for logs in [Logs::Off, Logs::Blocked, Logs::ConnectionsBySyn, Logs::ConnectionsByState] {
            assert_eq!((logs.and_less().first(), logs.and_less().last()), (Some(&logs), Some(&Logs::Off)));
        }
    }

    #[test]
    fn the_blocked_addresses_go_before_any_app() {
        let p = policy_with(
            r#"{"mode":"allowlist","self_uid":10123,"wifi_allowed":[10180],"mobile_allowed":[10180]}"#,
            "203.0.113.0/24",
        );
        let rules = chain_rules(&p, Family::V4, Logs::Blocked, Some(Lookup::Ipset));
        assert_eq!(
            rules[..5],
            [
                "-o lo -j RETURN",
                "-m owner --uid-owner 10123 -j RETURN",
                "-m set --match-set om_fw_blk4 dst -m limit --limit 15/sec --limit-burst 30 -j LOG --log-prefix \"OMFW_BLK \" --log-uid",
                "-m set --match-set om_fw_blk4 dst -j REJECT --reject-with icmp-port-unreachable",
                "-m owner --uid-owner 0-9999 -j RETURN",
            ]
        );
        // Without addresses of that family there is no set to look at, nor without ipset.
        assert!(!chain_rules(&p, Family::V6, Logs::Blocked, Some(Lookup::Ipset)).iter().any(|rule| rule.contains("set")));
        assert!(!chain_rules(&p, Family::V4, Logs::Blocked, None).iter().any(|rule| rule.contains("set")));
        let v6 = policy_with(r#"{"mode":"denylist"}"#, "2001:db8::/32");
        assert_eq!(
            chain_rules(&v6, Family::V6, Logs::Off, Some(Lookup::Ipset)),
            ["-o lo -j RETURN", "-m set --match-set om_fw_blk6 dst -j REJECT --reject-with icmp6-port-unreachable"]
        );
    }

    /// Whatever the file says, only its addresses get to what root runs.
    const HOSTILE: &str = "203.0.113.9 # a comment }\nadd x 1.2.3.4\n1.2.3.4 }; flush ruleset\n1.2.3.4\\\nswap a b\n\
        198.51.100.7/24\n\"; reboot\n$(reboot)\n2001:db8::1\n2001:db8::2 -j ACCEPT\n";

    #[test]
    fn ipset_gets_only_the_addresses() {
        let p = policy_with(r#"{"mode":"denylist"}"#, HOSTILE);
        assert_eq!(
            ipset_script(&p, Family::V4),
            "create om_fw_blk4 hash:net family inet maxelem 1048576\n\
             create om_fw_blk4_new hash:net family inet maxelem 1048576\n\
             flush om_fw_blk4_new\n\
             add om_fw_blk4_new 198.51.100.0/24\n\
             add om_fw_blk4_new 203.0.113.9\n\
             swap om_fw_blk4_new om_fw_blk4\n\
             destroy om_fw_blk4_new\n"
        );
        assert_eq!(
            ipset_script(&p, Family::V6),
            "create om_fw_blk6 hash:net family inet6 maxelem 1048576\n\
             create om_fw_blk6_new hash:net family inet6 maxelem 1048576\n\
             flush om_fw_blk6_new\n\
             add om_fw_blk6_new 2001:db8::1\n\
             swap om_fw_blk6_new om_fw_blk6\n\
             destroy om_fw_blk6_new\n"
        );
    }

    #[test]
    fn nft_gets_only_the_addresses() {
        let p = policy_with(r#"{"mode":"denylist","self_uid":10123}"#, HOSTILE);
        assert_eq!(Logs::wanted_in_nft(&p), Logs::Blocked);
        let (script, rules) = nft_script(&p, Logs::Blocked, true);
        assert_eq!(
            script,
            "add table inet om_fw\n\
             delete table inet om_fw\n\
             table inet om_fw {\n\
             \tset om_fw_blk4 {\n\
             \t\ttype ipv4_addr\n\
             \t\tflags interval\n\
             \t\tauto-merge\n\
             \t\telements = { 198.51.100.0/24, 203.0.113.9 }\n\
             \t}\n\
             \tset om_fw_blk6 {\n\
             \t\ttype ipv6_addr\n\
             \t\tflags interval\n\
             \t\tauto-merge\n\
             \t\telements = { 2001:db8::1 }\n\
             \t}\n\
             \tchain OM_FW_OUT {\n\
             \t\ttype filter hook output priority 0; policy accept;\n\
             \t\toifname \"lo\" return\n\
             \t\tmeta skuid 10123 return\n\
             \t\tip daddr @om_fw_blk4 limit rate 15/second burst 30 packets log prefix \"OMFW_BLK \" flags skuid\n\
             \t\tip daddr @om_fw_blk4 reject with icmpx type port-unreachable\n\
             \t\tip6 daddr @om_fw_blk6 limit rate 15/second burst 30 packets log prefix \"OMFW_BLK \" flags skuid\n\
             \t\tip6 daddr @om_fw_blk6 reject with icmpx type port-unreachable\n\
             \t}\n}\n"
        );
        assert_eq!((rules, read_nft(&script)), (4, (4, false)));
        assert!(nft_has_log(&script));
        // Without them it is the script of always.
        assert_eq!(nft_script(&p, Logs::Off, false), nft_script(&policy(r#"{"mode":"denylist"}"#), Logs::Off, true));
    }

    #[test]
    fn nft_writes_down_what_it_lets_out() {
        let p = policy(r#"{"mode":"allowlist","log_connections":true,"wifi_allowed":[10180],"mobile_allowed":[10180]}"#);
        assert_eq!(Logs::wanted_in_nft(&p), Logs::ConnectionsByState);
        let (script, rules) = nft_script(&p, Logs::ConnectionsByState, true);
        let con = "limit rate 30/second burst 60 packets log prefix \"OMFW_CON \" flags skuid";
        let expected = format!(
            "\t\toifname \"lo\" return\n\
             \t\tmeta skuid 0-9999 ct state new {con}\n\
             \t\tmeta skuid 0-9999 return\n\
             \t\tmeta skuid {{ 10180 }} ct state new {con}\n\
             \t\tmeta skuid {{ 10180 }} return\n\
             \t\tmeta skuid 10000-4294967294 limit rate 15/second burst 30 packets log prefix \"OMFW_BLK \" flags skuid\n\
             \t\tmeta skuid 10000-4294967294 reject with icmpx type port-unreachable\n\
             \t\tct state new {con}\n\
             \t}}\n}}\n"
        );
        assert!(script.ends_with(&expected), "{script}");
        assert_eq!((rules, read_nft(&script)), (4, (4, true)));
        let (script, _) = nft_script(&p, Logs::ConnectionsBySyn, true);
        assert!(script.contains(&format!("\t\ttcp flags & (fin | syn | rst | ack) == syn {con}\n\t\tmeta l4proto udp {con}\n")));
        assert!(!script.contains("ct state"));
        // A policy that asks for nothing new gets the rules of always.
        let plain = policy(r#"{"mode":"denylist","wifi_blocked":[10147]}"#);
        assert!(Logs::wanted_in_nft(&plain) == Logs::Off && !nft_has_log(&nft_script(&plain, Logs::Off, true).0));
    }

    #[test]
    fn denylist_everywhere_is_one_rule_per_uid() {
        let text = r#"{"mode":"denylist","wifi_blocked":[10150,10147,10147],"mobile_blocked":[10147,10150]}"#;
        assert_eq!(
            script(text, Family::V4),
            "*filter\n\
             :OM_FW_OUT - [0:0]\n\
             -A OM_FW_OUT -o lo -j RETURN\n\
             -A OM_FW_OUT -m owner --uid-owner 10147 -j REJECT --reject-with icmp-port-unreachable\n\
             -A OM_FW_OUT -m owner --uid-owner 10150 -j REJECT --reject-with icmp-port-unreachable\n\
             -I OUTPUT 1 -j OM_FW_OUT\n\
             COMMIT\n"
        );
        assert_eq!(
            script(text, Family::V6),
            "*filter\n\
             :OM_FW_V6_OUT - [0:0]\n\
             -A OM_FW_V6_OUT -o lo -j RETURN\n\
             -A OM_FW_V6_OUT -m owner --uid-owner 10147 -j REJECT --reject-with icmp6-port-unreachable\n\
             -A OM_FW_V6_OUT -m owner --uid-owner 10150 -j REJECT --reject-with icmp6-port-unreachable\n\
             -I OUTPUT 1 -j OM_FW_V6_OUT\n\
             COMMIT\n"
        );
    }

    #[test]
    fn denylist_of_one_network_names_its_interfaces() {
        let wifi = r#"{"mode":"denylist","wifi_blocked":[10147]}"#;
        assert_eq!(
            script(wifi, Family::V6),
            "*filter\n\
             :OM_FW_V6_OUT - [0:0]\n\
             -A OM_FW_V6_OUT -o lo -j RETURN\n\
             -A OM_FW_V6_OUT -o wlan+ -m owner --uid-owner 10147 -j REJECT --reject-with icmp6-port-unreachable\n\
             -I OUTPUT 1 -j OM_FW_V6_OUT\n\
             COMMIT\n"
        );
        // IPv4 also leaves through the clat interface of a network that only has IPv6.
        assert!(script(wifi, Family::V4).contains("-o v4-wlan+ -m owner --uid-owner 10147 -j REJECT"));
        assert!(!script(wifi, Family::V4).contains("rmnet"));

        let mobile = script(r#"{"mode":"denylist","mobile_blocked":[10147]}"#, Family::V6);
        for name in ["rmnet+", "ccmni+", "wwan+", "pdp+"] {
            assert!(mobile.contains(&format!("-o {name} -m owner --uid-owner 10147 -j REJECT")), "{name}");
        }
        assert!(!mobile.contains("wlan"));
    }

    #[test]
    fn only_the_browser_is_four_rules() {
        let text = r#"{"mode":"allowlist","allow_essential":true,"wifi_allowed":[10180],"mobile_allowed":[10180]}"#;
        let (script, rules) = apply_script(&policy(text), Family::V4, &Current::default(), Logs::Off, None);
        assert_eq!(rules, 4);
        assert_eq!(
            script,
            "*filter\n\
             :OM_FW_OUT - [0:0]\n\
             -A OM_FW_OUT -o lo -j RETURN\n\
             -A OM_FW_OUT -m owner --uid-owner 0-9999 -j RETURN\n\
             -A OM_FW_OUT -m owner --uid-owner 10180 -j RETURN\n\
             -A OM_FW_OUT -m owner --uid-owner 10000-4294967294 -j REJECT --reject-with icmp-port-unreachable\n\
             -I OUTPUT 1 -j OM_FW_OUT\n\
             COMMIT\n"
        );
    }

    #[test]
    fn root_is_allowed_even_without_the_essential() {
        let text = r#"{"mode":"allowlist","allow_essential":false}"#;
        for family in [Family::V4, Family::V6] {
            assert!(script(text, family).contains("-m owner --uid-owner 0 -j RETURN\n"));
        }
    }

    /// What the kernel would do with a packet, following the rules one by one.
    fn passes(rules: &[String], iface: &str, uid: u32) -> bool {
        // One that writes down is not a verdict: the packet goes on.
        for rule in rules.iter().filter(|rule| !is_log(rule)) {
            let words: Vec<&str> = rule.split(' ').collect();
            let after = |flag: &str| words.iter().position(|w| *w == flag).map(|i| words[i + 1]);
            let iface_ok = after("-o").is_none_or(|p| match p.strip_suffix('+') {
                Some(start) => iface.starts_with(start),
                None => iface == p,
            });
            let uid_ok = after("--uid-owner").is_none_or(|range| {
                let (from, to) = range.split_once('-').unwrap_or((range, range));
                (from.parse().unwrap()..=to.parse().unwrap()).contains(&uid)
            });
            if iface_ok && uid_ok {
                return after("-j") == Some("RETURN");
            }
        }
        true
    }

    #[test]
    fn the_rules_do_what_the_policy_says() {
        let lists = r#""wifi_blocked":[10147,10150,0,1051],"mobile_blocked":[10147,10160],
            "wifi_allowed":[10147,10150],"mobile_allowed":[10147,10160],"self_uid":10123"#;
        for mode in ["denylist", "allowlist"] {
            for essential in [true, false] {
                let p = policy(&format!("{{\"mode\":\"{mode}\",\"allow_essential\":{essential},{lists}}}"));
                let some = [Logs::Off, Logs::Blocked, Logs::ConnectionsByState];
                for (family, logs) in some.into_iter().flat_map(|logs| [(Family::V4, logs), (Family::V6, logs)]) {
                    let rules = chain_rules(&p, family, logs, None);
                    for uid in [0, 1000, 1029, 1051, 1052, 9999, 10000, 10123, 10147, 10150, 10160, 99999, 1010147, LAST_UID] {
                        for iface in ["lo", "wlan0", "wlan1", "rmnet_data0", "ccmni0", "wwan0", "pdp0", "tun0", "eth0"] {
                            let passes = passes(&rules, iface, uid);
                            assert_eq!(passes, !p.blocks(uid, Some(iface)), "{mode} {family:?} {uid} {iface}");
                            if uid == 0 || uid == 10123 || iface == "lo" || (essential && uid == 1051) {
                                assert!(passes, "{mode} {family:?} {uid} {iface}");
                            }
                        }
                    }
                }
                let rules = chain_rules(&p, Family::V4, Logs::Blocked, None);
                for uid in [0, 10147, 10150, 10160, 10170] {
                    for iface in ["v4-wlan0", "v4-rmnet_data0"] {
                        assert_eq!(passes(&rules, iface, uid), !p.blocks(uid, Some(iface)), "{mode} {uid} {iface}");
                    }
                }
            }
        }
    }

    #[test]
    fn every_line_of_a_script_is_ours() {
        let p = policy_with(r#"{"mode":"denylist","wifi_blocked":[10147],"mobile_blocked":[10148]}"#, HOSTILE);
        for family in [Family::V4, Family::V6] {
            let chain = family.chain();
            for line in apply_script(&p, family, &Current::default(), Logs::ConnectionsByState, Some(Lookup::Ipset)).0.lines() {
                assert!(
                    line == "*filter"
                        || line == "COMMIT"
                        || line == format!(":{chain} - [0:0]")
                        || line == format!("-I OUTPUT 1 -j {chain}")
                        || line.starts_with(&format!("-A {chain} ")),
                    "{line}"
                );
            }
        }
    }

    const SAVED: &str = "# Generated by iptables-save v1.8.10\n\
        *filter\n\
        :INPUT ACCEPT [0:0]\n\
        :OUTPUT ACCEPT [12:3400]\n\
        :OM_FW_OUT - [0:0]\n\
        :oem_out - [0:0]\n\
        -A OUTPUT -j OM_FW_OUT\n\
        -A OUTPUT -j oem_out\n\
        -A OM_FW_OUT -o lo -j RETURN\n\
        -A OM_FW_OUT -m owner --uid-owner 10000-4294967294 -j REJECT --reject-with icmp-port-unreachable\n\
        COMMIT\n";

    #[test]
    fn reads_what_the_kernel_has() {
        let now = Current::read(SAVED, Family::V4);
        assert!(now.exists && now.active() && now.first && now.allowlist);
        assert_eq!(now.rules, 2);
        // The chain of the other family is another one, and a longer name is not ours.
        assert_eq!(Current::read(SAVED, Family::V6), Current::default());
        assert!(!Current::read(":OM_FW_OUT2 - [0:0]\n-A OUTPUT -j OM_FW_OUT2\n", Family::V4).exists);
        let loose = Current::read(":OM_FW_OUT - [0:0]\n-A OM_FW_OUT -o lo -j RETURN\n", Family::V4);
        assert!(loose.exists && !loose.active() && !loose.allowlist);
    }

    #[test]
    fn a_jump_in_its_place_is_not_touched() {
        let p = policy(r#"{"mode":"denylist"}"#);
        let (script, _) = apply_script(&p, Family::V4, &Current::read(SAVED, Family::V4), Logs::Blocked, None);
        assert!(!script.contains("OUTPUT"), "{script}");
    }

    #[test]
    fn a_jump_out_of_place_or_repeated_ends_up_once_and_first() {
        let p = policy(r#"{"mode":"denylist"}"#);
        let save = ":OM_FW_OUT - [0:0]\n-A OUTPUT -j oem_out\n-A OUTPUT -j OM_FW_OUT\n-A OUTPUT -j OM_FW_OUT\n";
        let (script, _) = apply_script(&p, Family::V4, &Current::read(save, Family::V4), Logs::Blocked, None);
        assert!(script.ends_with("-D OUTPUT -j OM_FW_OUT\n-D OUTPUT -j OM_FW_OUT\n-I OUTPUT 1 -j OM_FW_OUT\nCOMMIT\n"));
        let twice = ":OM_FW_OUT - [0:0]\n-A OUTPUT -j OM_FW_OUT\n-A OUTPUT -j OM_FW_OUT\n";
        let (script, _) = apply_script(&p, Family::V4, &Current::read(twice, Family::V4), Logs::Blocked, None);
        assert_eq!(script.matches("-D OUTPUT").count(), 2);
    }

    #[test]
    fn clearing_unhooks_before_deleting() {
        assert_eq!(
            clear_script(Family::V6, &Current::hooked_once(Family::V6)),
            "*filter\n:OM_FW_V6_OUT - [0:0]\n-D OUTPUT -j OM_FW_V6_OUT\n-X OM_FW_V6_OUT\nCOMMIT\n"
        );
        let save = ":OM_FW_OUT - [0:0]\n-A oem_out -o wlan0 -j OM_FW_OUT\n";
        assert!(clear_script(Family::V4, &Current::read(save, Family::V4))
            .contains("-D oem_out -o wlan0 -j OM_FW_OUT\n-X OM_FW_OUT\n"));
    }

    #[test]
    fn nft_keeps_the_uids_in_sets() {
        let p = policy(r#"{"mode":"denylist","wifi_blocked":[10147,10150,10151],"mobile_blocked":[10147]}"#);
        let (script, rules) = nft_script(&p, Logs::wanted_in_nft(&p), true);
        assert_eq!(rules, 4);
        assert_eq!(
            script,
            "add table inet om_fw\n\
             delete table inet om_fw\n\
             table inet om_fw {\n\
             \tchain OM_FW_OUT {\n\
             \t\ttype filter hook output priority 0; policy accept;\n\
             \t\toifname \"lo\" return\n\
             \t\tmeta skuid { 10147 } reject with icmpx type port-unreachable\n\
             \t\toifname \"wlan*\" meta skuid { 10150, 10151 } reject with icmpx type port-unreachable\n\
             \t\toifname \"v4-wlan*\" meta skuid { 10150, 10151 } reject with icmpx type port-unreachable\n\
             \t}\n}\n"
        );
        assert_eq!(read_nft(&script), (4, false));
        let p = policy(r#"{"mode":"allowlist","wifi_allowed":[10180],"mobile_allowed":[10180]}"#);
        let (script, rules) = nft_script(&p, Logs::Off, true);
        assert_eq!(rules, 4);
        assert!(script.contains("meta skuid 0-9999 return\n"));
        assert_eq!(read_nft(&script), (4, true));
    }
}
