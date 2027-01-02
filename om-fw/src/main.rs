//! om-fw: which apps may use the network, and what sockets each one has. Needs root.
//!
//!   om-fw status
//!   om-fw apply   [--backend iptables|nft]   (the policy as JSON through stdin)
//!   om-fw plan    [--backend iptables|nft]   (the same policy; shows the rules, runs nothing)
//!   om-fw clear
//!   om-fw sockets [--uid N] [--include-loopback]
//!   om-fw events  [--limit N]                (what was blocked lately, and with "log_connections"
//!                                             what was let out, from the log of the kernel)
//!   om-fw kill    [--uid N]                  (or {"uids":[N,...]} through stdin)
//!   om-fw kill    --all-established-except '{"uids":[N,...]}'
//!
//! Every answer is one JSON object with "ok"; when it is false, "error" says why and the exit code
//! is 1. "rules" counts the ones in our chains, IPv4 and IPv6 together, without those that only
//! write down what happens; "log" tells whether there are any of these.
//!
//! The policy may name a file with addresses that nobody may reach ("blocked_cidrs_file"). They go
//! in a set of nft or of ipset, or without ipset in a program of eBPF (src/bpf.rs); "blocklist"
//! tells which one, and if the kernel has nothing they are not blocked, and "warnings" says why.
//!
//! It only uses what Linux promises to keep: netfilter through the tools of the system, and
//! NETLINK_SOCK_DIAG. It writes no kernel memory and loads no module; of /dev/om_mem it only tells
//! whether it is there. Rebooting leaves nothing of it.

#![cfg_attr(not(test), no_std, no_main)]
#![deny(unsafe_code)]

extern crate alloc;

mod bpf;
mod events;
mod exec;
mod firewall;
mod json;
mod netlink;
mod policy;
mod rules;
mod sockets;
#[allow(unsafe_code)]
mod sys;

use alloc::format;
use alloc::string::{String, ToString};
use alloc::vec;
use alloc::vec::Vec;
use firewall::Backend;
use json::Value;
use policy::{has, Policy, Uids, FIRST_APP};
use rules::{Current, Family, Logs, Lookup};

const KMOD_DEVICE: &str = "/dev/om_mem";
const MAX_INPUT: usize = 1024 * 1024;
const EVENTS: usize = 200;
const MAX_EVENTS: usize = 1000;
const USAGE: &str = "om-fw status | clear
om-fw apply|plan [--backend iptables|nft] < policy.json
om-fw sockets [--uid N] [--include-loopback]
om-fw events [--limit N]
om-fw kill --uid N | --all-established-except JSON | < {\"uids\":[N]}
";

#[derive(Debug)]
enum Failure {
    /// The arguments make no sense: exit code 2, and nothing on stdout.
    Usage,
    Because(String),
}

impl From<String> for Failure {
    fn from(why: String) -> Failure {
        Failure::Because(why)
    }
}

type Answer = Result<Vec<(&'static str, Value)>, Failure>;

/// The whole program: main(), in src/sys.rs, calls it. Returns the exit code.
#[cfg_attr(test, allow(dead_code))]
fn run(args: &[&str]) -> i32 {
    let result = match args {
        ["status"] => cmd_status(),
        ["clear"] => cmd_clear(),
        ["apply", rest @ ..] => backend(rest).and_then(cmd_apply),
        ["plan", rest @ ..] => backend(rest).and_then(cmd_plan),
        ["sockets", rest @ ..] => cmd_sockets(rest),
        ["events", rest @ ..] => cmd_events(rest),
        ["kill", rest @ ..] => cmd_kill(rest),
        _ => Err(Failure::Usage),
    };
    let (answer, code) = match result {
        Ok(mut fields) => {
            fields.insert(0, ("ok", Value::Bool(true)));
            (Value::map(fields), 0)
        }
        Err(Failure::Because(e)) => (Value::map(vec![("ok", Value::Bool(false)), ("error", Value::Text(e))]), 1),
        Err(Failure::Usage) => {
            sys::print_error(USAGE);
            return 2;
        }
    };
    sys::print(&(answer.to_json() + "\n"));
    code
}

fn need_root() -> Result<(), String> {
    if sys::is_root() {
        Ok(())
    } else {
        Err("needs root".to_string())
    }
}

fn kmod_present() -> Value {
    Value::Bool(sys::is_char_device(KMOD_DEVICE))
}

fn read_input() -> Result<Value, String> {
    let bytes = sys::read_stdin(MAX_INPUT).map_err(|e| format!("stdin: {e}"))?;
    if bytes.len() > MAX_INPUT {
        return Err("stdin has too much".to_string());
    }
    json::parse(core::str::from_utf8(&bytes).map_err(|_| "stdin is not text")?)
}

fn read_policy() -> Result<Policy, String> {
    let mut policy = Policy::from_json(&read_input()?)?;
    policy.read_blocklist();
    Ok(policy)
}

fn backend(rest: &[&str]) -> Result<Backend, Failure> {
    match rest {
        [] | ["--backend", "iptables"] => Ok(Backend::Iptables),
        ["--backend", "nft"] => Ok(Backend::Nft),
        _ => Err(Failure::Usage),
    }
}

fn cmd_status() -> Answer {
    need_root()?;
    let now = firewall::status()?;
    Ok(vec![
        ("active", Value::Bool(now.active)),
        ("backend", Value::text(now.backend.map_or("none", Backend::name))),
        ("mode", Value::text(now.mode.name())),
        ("rules", Value::count(now.rules)),
        ("log", Value::Bool(now.logs)),
        ("blocklist", Value::Bool(now.blocklist)),
        ("kmod_present", kmod_present()),
    ])
}

fn cmd_apply(backend: Backend) -> Answer {
    need_root()?;
    let policy = read_policy()?;
    let applied = firewall::apply(&policy, backend)?;
    Ok(vec![
        ("backend", Value::text(applied.backend.name())),
        ("mode", Value::text(policy.mode.name())),
        ("rules", Value::count(applied.rules)),
        ("log", Value::Bool(applied.logs)),
        ("ipv6", Value::Bool(applied.ipv6)),
        ("blocklist", Value::text(applied.blocklist_engine())),
        ("warnings", Value::texts(&applied.warnings)),
    ])
}

fn cmd_plan(backend: Backend) -> Answer {
    plan(&read_policy()?, backend)
}

/// The scripts for a phone where nothing of ours is yet, and that can do all that they ask for.
fn plan(policy: &Policy, backend: Backend) -> Answer {
    let script = |family| rules::apply_script(policy, family, &Current::default(), Logs::wanted(policy), Some(Lookup::Ipset));
    let ((v4, v4_rules), (v6, v6_rules)) = (script(Family::V4), script(Family::V6));
    let (nft, nft_rules) = rules::nft_script(policy, Logs::wanted_in_nft(policy), true);
    let rules = if backend == Backend::Nft { nft_rules } else { v4_rules + v6_rules };
    let mut fields = vec![
        ("backend", Value::text(backend.name())),
        ("mode", Value::text(policy.mode.name())),
        ("rules", Value::count(rules)),
        ("iptables_restore", Value::Text(v4)),
        ("ip6tables_restore", Value::Text(v6)),
        ("nft", Value::Text(nft)),
        ("warnings", Value::texts(&policy.warnings)),
    ];
    // They go before the rules, that look for their sets.
    for (key, family) in [("ipset_restore", Family::V4), ("ipset_restore6", Family::V6)] {
        if !rules::nets(policy, family).is_empty() {
            fields.push((key, Value::Text(rules::ipset_script(policy, family))));
        }
    }
    Ok(fields)
}

fn cmd_clear() -> Answer {
    need_root()?;
    firewall::clear()?;
    Ok(vec![])
}

fn parse_uid(text: &str) -> Result<u32, String> {
    text.parse().ok().and_then(|n| policy::uid(&Value::Int(n))).ok_or_else(|| format!("{text} is not a UID"))
}

fn cmd_sockets(mut rest: &[&str]) -> Answer {
    let mut uid = None;
    let mut loopback = false;
    loop {
        rest = match rest {
            [] => break,
            ["--uid", n, more @ ..] => {
                uid = Some(parse_uid(n)?);
                more
            }
            ["--include-loopback", more @ ..] => {
                loopback = true;
                more
            }
            _ => return Err(Failure::Usage),
        };
    }
    let (list, backend) = sockets::list(|s| uid.is_none_or(|uid| s.uid == uid) && (loopback || !s.is_loopback()))?;
    Ok(vec![
        ("backend", Value::text(backend)),
        ("kmod_present", kmod_present()),
        ("sockets", Value::List(list.iter().map(|s| s.to_json()).collect())),
    ])
}

/// The oldest one first. "at" is the clock of the kernel, in microseconds: with "boot" it names an
/// event for ever, while "time" moves a little from one reading to the next.
fn cmd_events(rest: &[&str]) -> Answer {
    let limit = match rest {
        [] => EVENTS,
        ["--limit", n] => match n.parse() {
            Ok(n) if (1..=MAX_EVENTS).contains(&n) => n,
            _ => return Err(format!("--limit goes from 1 to {MAX_EVENTS}").into()),
        },
        _ => return Err(Failure::Usage),
    };
    need_root()?;
    let list = events::read(limit)?;
    let started = sys::wall_clock() - sys::now();
    Ok(vec![
        ("boot", Value::Text(events::boot())),
        ("events", Value::List(list.iter().map(|e| e.to_json(started)).collect())),
    ])
}

/// {"uids":[...]}, or the list alone.
fn uids_of(json: &Value) -> Result<Uids, String> {
    policy::uid_list(json.get("uids").unwrap_or(json))
}

/// Which connections to close.
#[derive(Debug, PartialEq)]
enum Target {
    These(Uids),
    AllExcept(Uids),
}

impl Target {
    fn covers(&self, uid: u32, established: bool) -> bool {
        match self {
            // Root is never cut.
            Target::These(uids) => uid != 0 && has(uids, uid),
            // "All" is all the apps: the system keeps its own.
            Target::AllExcept(uids) => established && uid >= FIRST_APP && !has(uids, uid),
        }
    }
}

fn cmd_kill(rest: &[&str]) -> Answer {
    let target = match rest {
        [] => Target::These(uids_of(&read_input()?)?),
        ["--uid", n] => Target::These(vec![parse_uid(n)?]),
        ["--all-established-except"] => Target::AllExcept(uids_of(&read_input()?)?),
        ["--all-established-except", text] => Target::AllExcept(uids_of(&json::parse(text)?)?),
        _ => return Err(Failure::Usage),
    };
    need_root()?;
    let mut list = sockets::connections()?;
    list.retain(|s| target.covers(s.uid, s.is_established()));
    let (killed, method) = sockets::kill(&list)?;
    Ok(vec![("killed", Value::count(killed)), ("method", Value::text(method))])
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_plan_has_everything_to_check_it() {
        let text = r#"{"mode":"allowlist","allow_essential":true,"self_uid":10123,"wifi_blocked":[10147],
            "mobile_blocked":[10147],"wifi_allowed":[10180],"mobile_allowed":[10180],"wifi_ifaces":["wlan+"],
            "mobile_ifaces":["rmnet+","ccmni+","wwan+","pdp+"]}"#;
        let policy = Policy::from_json(&json::parse(text).unwrap()).unwrap();
        let answer = Value::map(plan(&policy, Backend::Iptables).unwrap());
        // It is still JSON after writing it, with the scripts whole.
        let answer = json::parse(&answer.to_json()).unwrap();
        assert_eq!(answer.get("mode"), Some(&Value::text("allowlist")));
        // lo, system, this app, the browser and the rest: five for each family.
        assert_eq!(answer.get("rules"), Some(&Value::Int(10)));
        for (key, chain) in [("iptables_restore", "OM_FW_OUT"), ("ip6tables_restore", "OM_FW_V6_OUT")] {
            let Some(Value::Text(script)) = answer.get(key) else {
                panic!("{key}");
            };
            assert!(script.starts_with(&format!("*filter\n:{chain} - [0:0]\n")) && script.ends_with("COMMIT\n"));
        }
    }

    #[test]
    fn the_plan_shows_the_sets_only_when_there_are_some() {
        let mut policy = Policy::from_json(&json::parse(r#"{"mode":"denylist","log_connections":true}"#).unwrap()).unwrap();
        let answer = Value::map(plan(&policy, Backend::Iptables).unwrap());
        assert!(answer.get("ipset_restore").is_none() && answer.get("ipset_restore6").is_none());
        policy.blocklist = policy::Blocklist::parse("203.0.113.9", &mut Vec::new());
        let answer = Value::map(plan(&policy, Backend::Iptables).unwrap());
        assert!(answer.get("ipset_restore6").is_none());
        for (key, text) in [
            ("ipset_restore", "add om_fw_blk4_new 203.0.113.9\n"),
            ("iptables_restore", "--match-set om_fw_blk4 dst -j REJECT"),
            ("ip6tables_restore", "OMFW_CON "),
            ("nft", "elements = { 203.0.113.9 }"),
        ] {
            assert!(matches!(answer.get(key), Some(Value::Text(script)) if script.contains(text)), "{key}");
        }
    }

    #[test]
    fn root_and_the_system_survive_a_kill() {
        let all = Target::AllExcept(vec![10180]);
        assert!(all.covers(10147, true) && !all.covers(10147, false));
        assert!(!all.covers(10180, true) && !all.covers(0, true) && !all.covers(1000, true));
        let these = Target::These(vec![0, 10147]);
        assert!(these.covers(10147, false) && !these.covers(0, true) && !these.covers(10148, true));
    }

    #[test]
    fn uids_come_in_an_object_or_alone() {
        for text in [r#"{"uids":[10147,10147]}"#, "[10147]"] {
            assert_eq!(uids_of(&json::parse(text).unwrap()), Ok(vec![10147]));
        }
        for text in ["{}", r#"{"uids":"10147"}"#, r#"["10147"]"#, "10147"] {
            assert!(uids_of(&json::parse(text).unwrap()).is_err(), "{text}");
        }
        assert!(parse_uid("-1").is_err() && parse_uid("4294967295").is_err() && parse_uid("10147 ").is_err());
    }

    #[test]
    fn arguments_that_make_no_sense_do_nothing() {
        for args in [&[][..], &["aply"], &["status", "x"], &["clear", "--all"], &["apply", "--backend"], &["sockets", "x"], &["events", "x"]] {
            assert_eq!(run(args), 2, "{args:?}");
        }
        assert!(matches!(cmd_kill(&["--uid"]), Err(Failure::Usage)));
        assert_eq!(run(&["sockets", "--uid", "x"]), 1);
        for limit in ["0", "-1", "1001", "x"] {
            assert_eq!(run(&["events", "--limit", limit]), 1, "{limit}");
        }
    }

    #[test]
    fn the_sockets_have_the_agreed_fields() {
        let answer = Value::map(cmd_sockets(&["--include-loopback"]).unwrap());
        assert!(matches!(answer.get("backend"), Some(Value::Text(b)) if b == "netlink" || b == "proc"));
        assert_eq!(answer.get("kmod_present"), Some(&Value::Bool(false)));
        assert!(matches!(answer.get("sockets"), Some(Value::List(_))));
    }
}
