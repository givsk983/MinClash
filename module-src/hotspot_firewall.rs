//! Tethering rules. Inputs are data only. The Android backend never invokes
//! a shell. Replay uses the same journal in a test directory but cannot
//! execute any network or Android commands.
use std::{fs, path::Path};
use std::io::{self, BufRead, Write};
use std::process::{Command, Stdio};
use super::target::{LOCAL, Target};

#[path = "hotspot_guard.rs"]
mod guard;

const DNS: &str = "MINCLASH_DNS";
const FWD: &str = "MINCLASH_HOTSPOT";
const BOTH: [&str; 2] = ["-4", "-6"];
const CHAINS: [(&str, &str, &str); 2] =
    [("filter", "FORWARD", FWD), ("nat", "PREROUTING", DNS)];

type Result<T> = std::result::Result<T, ()>;

trait Backend {
    fn target(&self) -> &'static Target { &LOCAL }
    fn call(&mut self, tool: &str, family: &str, args: &[&str]) -> Result<String>;
    #[cfg(any(target_os = "linux", target_os = "android"))]
    fn native(&self) -> bool { false }
    fn rules_match(&mut self, family: &str, devices: Option<&str>) -> Result<bool> {
        #[cfg(any(target_os = "linux", target_os = "android"))]
        if self.native() { return super::netlink::hotspot_rules(self.target(), family, devices).ok_or(()); }
        let rows = self.call("ip", family, &["rule", "show"])?;
        let Some(input) = devices else { return Ok(!occupied(&rows)); };
        let target = self.target();
        Ok(super::hotspot::query(&["hotspot-rules", target.tun, target.table, "8796", "8797", "8798"],
            &format!("{input}\0{rows}")).is_some())
    }
    fn available(&mut self, family: &str, addr: &str) -> Result<bool> {
        #[cfg(any(target_os = "linux", target_os = "android"))]
        if self.native() { return super::netlink::destination_free(family, addr).ok_or(()); }
        for table in ["local", "97"] {
            if !self.call("ip", family, &["route", "show", "table", table, "match", addr])?.trim().is_empty() {
                return Ok(false);
            }
        }
        Ok(true)
    }
    fn batch(&mut self, _family: &str, _op: &str, _list: &[&str]) -> Result<bool> {
        Ok(false)
    }
    // Apply a complete iptables-restore input in one kernel transaction.
    fn commit(&mut self, family: &str, text: &str) -> Result<()> {
        self.call("restore", family, &text.lines().collect::<Vec<_>>()).map(drop)
    }
}

struct Android(&'static Target);
impl Backend for Android {
    fn target(&self) -> &'static Target { self.0 }
    #[cfg(any(target_os = "linux", target_os = "android"))]
    fn native(&self) -> bool { super::netlink::available() }
    #[cfg(any(target_os = "linux", target_os = "android"))]
    fn batch(&mut self, family: &str, op: &str, list: &[&str]) -> Result<bool> {
        match super::netlink::write_batch(&[self.0.batch, op, family, &list.join("\n")]).as_deref() {
            Some("applied") => Ok(true),
            Some("unsupported") => Ok(false),
            _ => Err(()),
        }
    }

    fn commit(&mut self, family: &str, text: &str) -> Result<()> {
        let mut child = Command::new(if family == "-4" { "/system/bin/iptables-restore" }
                                     else { "/system/bin/ip6tables-restore" })
            .args(["-w", "2", "--noflush"]).stdin(Stdio::piped()).stdout(Stdio::null())
            .stderr(Stdio::null()).spawn().map_err(|_| ())?;
        // Always reap the child, even if it closed its input early.
        let sent = child.stdin.take().ok_or(()).and_then(|mut pipe| pipe.write_all(text.as_bytes()).map_err(|_| ()));
        let done = child.wait().map_err(|_| ())?;
        if sent.is_ok() && done.success() { Ok(()) } else { Err(()) }
    }

    fn call(&mut self, tool: &str, family: &str, args: &[&str]) -> Result<String> {
        let mut cmd = match tool {
            "fw" => {
                let mut cmd = Command::new(if family == "-4" { "/system/bin/iptables" }
                                           else { "/system/bin/ip6tables" });
                cmd.args(["-w", "2"]);
                cmd
            }
            "ip" => {
                let mut cmd = Command::new("/system/bin/ip");
                cmd.arg(family);
                cmd
            }
            _ => return Err(()),
        };
        let out = cmd.args(args).stdin(Stdio::null()).stderr(Stdio::null()).output().map_err(|_| ())?;
        if !out.status.success() { return Err(()); }
        String::from_utf8(out.stdout).map_err(|_| ())
    }
}

// A transcript adapter for deterministic fault injection in the same engine.
// Only fixed commands and validated interface names leave this process.
struct Replay;
impl Backend for Replay {
    fn call(&mut self, tool: &str, family: &str, args: &[&str]) -> Result<String> {
        println!("{tool} {family} {}", args.join(" "));
        io::stdout().flush().map_err(|_| ())?;
        let mut result = String::new();
        for row in io::stdin().lock().lines() {
            let row = row.map_err(|_| ())?;
            match row.as_str() {
                "ok" => return Ok(result),
                "error" => return Err(()),
                _ => {
                    result.push_str(row.strip_prefix('>').ok_or(())?);
                    result.push('\n');
                }
            }
        }
        Err(())
    }
}

pub(super) fn devices(input: &str) -> Result<Vec<&str>> {
    let list: Vec<_> = input.lines().collect();
    let mut seen = std::collections::BTreeSet::new();
    if list.is_empty() || list.iter().any(|dev| dev.len() > 15 ||
        !super::hotspot::valid_device(dev, LOCAL.tun) || !seen.insert(*dev)) { return Err(()); }
    Ok(list)
}

fn occupied(list: &str) -> bool {
    list.lines().any(|line| matches!(line.split_ascii_whitespace().next(),
        Some("8796:" | "8797:" | "8798:")))
}

fn first(list: &str, parent: &str, target: &str) -> bool {
    for row in list.lines() {
        let mut fields = row.split_ascii_whitespace();
        if fields.next() == Some("-A") && fields.next() == Some(parent) {
            return fields.eq(["-j", target]);
        }
    }
    false
}

fn free(b: &mut dyn Backend) -> Result<&'static str> {
    let mut capability = "full";
    for family in BOTH {
        if !b.rules_match(family, None)? { return Err(()); }
        for (table, _, chain) in CHAINS {
            // A failed -S <name> can mean a busy table. Require positive
            // evidence of absence before claiming a chain.
            match b.call("fw", family, &["-t", table, "-S"]) {
                Ok(rows) => {
                    if rows.lines().any(|line| line.split_ascii_whitespace().eq(["-N", chain])) {
                        return Err(());
                    }
                }
                Err(()) if family == "-6" && table == "nat" => capability = "ipv4",
                Err(()) => return Err(()),
            }
        }
    }
    Ok(capability)
}

fn destination(b: &mut dyn Backend, family: &str) -> Result<&'static str> {
    for addr in b.target().dns[usize::from(family != "-4")] {
        if b.available(family, addr)? { return Ok(addr); }
    }
    Err(())
}

fn dns(b: &mut dyn Backend, family: &str, list: &[&str], addr: &str) -> Result<bool> {
    b.call("fw", family, &["-t", "nat", "-N", DNS])?;
    for dev in list {
        for protocol in ["udp", "tcp"] {
            if b.call("fw", family, &["-t", "nat", "-A", DNS, "-i", dev, "-p", protocol,
                "--dport", "53", "-j", "DNAT", "--to-destination", addr]).is_err() {
                if family == "-4" { return Err(()); }
                // Only our new, unhooked NAT66 chain can be discarded here.
                b.call("fw", family, &["-t", "nat", "-F", DNS])?;
                b.call("fw", family, &["-t", "nat", "-X", DNS])?;
                return Ok(false);
            }
        }
    }
    Ok(true)
}

pub(super) fn selectors<'a>(target: &Target, list: &[&'a str]) -> Vec<(&'static str, &'a str, &'static str)> {
    let mut entries = vec![("8796", target.tun, "97")];
    for &dev in list {
        entries.push(("8797", dev, "97"));
        entries.push(("8798", dev, target.table));
    }
    entries
}

fn install(b: &mut dyn Backend, list: &[&str], mode: &str) -> Result<&'static str> {
    if !matches!(mode, "full" | "ipv4") { return Err(()); }
    let v4 = destination(b, "-4")?;
    dns(b, "-4", list, v4)?;
    let mut full = false;
    if mode == "full" {
        if let Ok(addr) = destination(b, "-6") {
            full = dns(b, "-6", list, addr)?;
        }
    }
    for family in BOTH {
        b.call("fw", family, &["-t", "filter", "-N", FWD])?;
        if family == "-6" && !full {
            for dev in list {
                b.call("fw", family, &["-t", "filter", "-A", FWD, "-i", dev, "-j",
                    "REJECT", "--reject-with", "icmp6-adm-prohibited"])?;
            }
            b.call("fw", family, &["-t", "filter", "-I", "FORWARD", "1", "-j", FWD])?;
            continue;
        }
        for dev in list {
            let tun = b.target().tun;
            for (from, to) in [(*dev, tun), (tun, *dev)] {
                b.call("fw", family, &["-t", "filter", "-A", FWD, "-i", from, "-o", to, "-j", "ACCEPT"])?;
            }
        }
        if !b.batch(family, "add", list)? {
            for (slot, dev, table) in selectors(b.target(), list) {
                b.call("ip", family, &["rule", "add", "pref", slot, "iif", dev, "lookup", table])?;
            }
        }
        // Only publish DNS interception after both directions have routes.
        b.call("fw", family, &["-t", "filter", "-I", "FORWARD", "1", "-j", FWD])?;
        b.call("fw", family, &["-t", "nat", "-I", "PREROUTING", "1", "-j", DNS])?;
    }
    Ok(if full { "full" } else { "ipv4" })
}

fn ready(b: &mut dyn Backend, input: &str, mode: &str) -> Result<&'static str> {
    if !matches!(mode, "ipv4" | "full") { return Err(()); }
    for family in BOTH {
        let reject = family == "-6" && mode == "ipv4";
        if !reject {
            if !b.rules_match(family, Some(input))? { return Ok("changed"); }
        }
        for (table, parent, chain) in CHAINS {
            if reject && table == "nat" { continue; }
            let rows = b.call("fw", family, &["-t", table, "-S", parent])?;
            if !first(&rows, parent, chain) { return Ok("changed"); }
        }
    }
    Ok(if mode == "full" { "full" } else { "ipv4" })
}

fn clean(b: &mut dyn Backend, list: &[&str], mode: &str) -> Result<()> {
    let mut failed = false;
    for family in BOTH {
        // Unhook DNS first. Retain the ownership marker if a table is busy,
        // a jump could not be removed, or a private chain is still referenced.
        for (table, parent, chain) in CHAINS.into_iter().rev() {
            if family == "-6" && table == "nat" && matches!(mode, "ipv4" | "pending-ipv4") { continue; }
            let Ok(rows) = b.call("fw", family, &["-t", table, "-S"]) else {
                if !(family == "-6" && table == "nat" && mode.is_empty()) { failed = true; }
                continue;
            };
            let jump = format!("-A {parent} -j {chain}");
            let count = rows.lines().filter(|row| *row == jump).count();
            let mut removed = count <= 8;
            for _ in 0..count.min(8) {
                if b.call("fw", family, &["-t", table, "-D", parent, "-j", chain]).is_err() {
                    removed = false;
                    break;
                }
            }
            if !removed { failed = true; continue; }
            if rows.lines().any(|row| row.split_ascii_whitespace().eq(["-N", chain])) &&
                (b.call("fw", family, &["-t", table, "-F", chain]).is_err() ||
                 b.call("fw", family, &["-t", table, "-X", chain]).is_err()) {
                failed = true;
            }
        }
        match b.batch(family, "del", list) {
            Ok(true) => {}
            Err(()) => failed = true,
            Ok(false) => for (slot, dev, table) in selectors(b.target(), list).into_iter().rev() {
                for _ in 0..8 {
                    if b.call("ip", family, &["rule", "del", "pref", slot, "iif", dev, "lookup", table]).is_err() {
                        break;
                    }
                }
            },
        }
        if b.rules_match(family, None) != Ok(true) {
            failed = true;
        }
    }
    if failed { Err(()) } else { Ok(()) }
}

// The lock-owning caller serializes CLI and supervisor operations. Persist
// the interface list before ownership, and the mode only after both hooks.
struct Journal<'a> {
    dir: &'a Path,
    boot: &'a str,
}

impl Journal<'_> {
    fn read(&self, name: &str) -> Result<String> {
        match fs::read_to_string(self.dir.join(name)) {
            Ok(text) => Ok(text.trim_end_matches('\n').to_owned()),
            Err(err) if err.kind() == io::ErrorKind::NotFound => Ok(String::new()),
            Err(_) => Err(()),
        }
    }

    fn save(&self, name: &str, value: &str) -> Result<()> {
        super::maintenance::publish(self.dir, name, format!("{value}\n").as_bytes()).map_err(|_| ())
    }

    fn prepare(&self, b: &mut dyn Backend, input: &str) -> Result<&'static str> {
        let list = devices(input)?;
        if self.dir.join("hotspot-owned").try_exists().map_err(|_| ())? { return Err(()); }
        let capability = free(b)?;
        self.save("hotspot-interfaces", input)?;
        // Never reclaim a NAT66 chain if we could not inspect its table.
        self.save("hotspot-ipv6-mode", if capability == "ipv4" { "pending-ipv4" } else { "pending" })?;
        self.save("hotspot-owned", self.boot)?;
        let mode = install(b, &list, capability)?;
        self.save("hotspot-ipv6-mode", mode)?;
        Ok(mode)
    }

    fn verify(&self, b: &mut dyn Backend, input: &str) -> Result<&'static str> {
        devices(input)?;
        let mode = self.read("hotspot-ipv6-mode")?;
        if self.read("hotspot-owned")? != self.boot || self.read("hotspot-interfaces")? != input ||
            !matches!(mode.as_str(), "full" | "ipv4") { return Ok("changed"); }
        ready(b, input, &mode)
    }

    fn clear(&self, b: &mut dyn Backend) -> Result<()> {
        let owner = self.read("hotspot-owned")?;
        if owner.is_empty() && self.dir.join("hotspot-owned").try_exists().map_err(|_| ())? {
            return Err(());
        }
        if owner == self.boot {
            let input = self.read("hotspot-interfaces")?;
            clean(b, &devices(&input)?, &self.read("hotspot-ipv6-mode")?)?;
        }
        // Clear ownership only after confirmed cleanup. A crash from here
        // on may leave inert metadata, never a marker with no interfaces.
        for name in ["hotspot-owned", "hotspot-interfaces", "hotspot-ipv6-mode", "hotspot-traffic"] {
            match fs::remove_file(self.dir.join(name)) {
                Ok(()) => {}
                Err(e) if e.kind() == io::ErrorKind::NotFound => {}
                Err(_) => return Err(()),
            }
        }
        Ok(())
    }
}

fn dispatch(b: &mut dyn Backend, journal: &Journal, action: &str, input: &str) -> Result<String> {
    match action {
        "scan" => {
            let mut rules = String::new();
            let mut routes = String::new();
            for family in BOTH {
                rules.push_str(&b.call("ip", family, &["rule", "show"])?);
                rules.push('\n');
                routes.push_str(&b.call("ip", family, &["route", "show", "table", "97"])?);
                routes.push('\n');
            }
            Ok(super::hotspot::interfaces(b.target().tun, &rules, &routes))
        }
        "counters" => {
            let listing = b.call("fw", "-4", &["-t", "filter", "-nvxL", FWD])?;
            super::hotspot::counters(b.target().tun, &listing).ok_or(())
        }
        "install" => journal.prepare(b, input).map(str::to_owned),
        "ready" => journal.verify(b, input).map(str::to_owned),
        "clean" => journal.clear(b).map(|()| "done".into()),
        "guard" => guard::ensure(b, journal, input),
        "unguard" => guard::clear(b, journal),
        _ => Err(()),
    }
}

/// The share supervisor is the only caller. It holds its own lock and passes
/// its own directory, so these records never mix with the phone's.
#[cfg(any(target_os = "linux", target_os = "android"))]
pub(super) fn share(action: &str, dir: &Path, boot: &str, input: &str) -> Option<String> {
    dispatch(&mut Android(&super::target::SHARE), &Journal { dir, boot }, action, input).ok()
}

#[cfg(any(target_os = "linux", target_os = "android"))]
pub(super) fn ip(family: &str, args: &[&str]) -> Option<String> {
    Android(&super::target::SHARE).call("ip", family, args).ok()
}

pub(super) fn run(kind: &str, action: &str, dir: &str, boot: &str, input: &str) -> Option<String> {
    if boot.is_empty() || boot.chars().any(char::is_whitespace) { return None; }
    let journal = Journal { dir: Path::new(dir), boot };
    #[cfg(any(target_os = "linux", target_os = "android"))]
    if kind == "hotspot-firewall" && action == "scan" {
        if let Some(list) = super::netlink::downstreams() { return Some(list); }
        // A partial dump never contributes to the compatibility snapshot.
    }
    match kind {
        "hotspot-firewall" => dispatch(&mut Android(&LOCAL), &journal, action, input).ok(),
        "hotspot-replay" => match dispatch(&mut Replay, &journal, action, input) {
            Ok(output) => Some(format!("result {output}\n")),
            Err(()) => Some("error\n".into()),
        },
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[derive(Default)]
    struct Mock { calls: Vec<String>, fail: String }
    impl Backend for Mock {
        fn call(&mut self, tool: &str, family: &str, args: &[&str]) -> Result<String> {
            let line = format!("{tool} {family} {}", args.join(" "));
            self.calls.push(line.clone());
            if !self.fail.is_empty() && line.contains(&self.fail) { return Err(()); }
            Ok(String::new())
        }
    }
    #[test]
    fn validate_before_touching_firewall() {
        let mut mock = Mock::default();
        let journal = Journal { dir: Path::new("."), boot: "test" };
        for bad in ["", "lo", "minclash0", "ap0\nap0", "ap0\n-x", "ap+", "ap0\n\nwlan0", "0123456789abcdef"] {
            assert!(journal.prepare(&mut mock, bad).is_err());
        }
        assert!(mock.calls.is_empty());
    }
    #[test]
    fn partial_setup_is_recoverable_and_boot_scoped() {
        let path = std::env::temp_dir().join(format!("minclash-firewall-{}", std::process::id()));
        fs::create_dir(&path).unwrap();
        let j = Journal { dir: &path, boot: "boot-a" };
        let mut mock = Mock { fail: "-6 -t filter -I".into(), ..Default::default() };
        assert!(j.prepare(&mut mock, "ap0").is_err());
        assert_eq!(j.read("hotspot-owned").unwrap(), "boot-a");
        assert_eq!(j.read("hotspot-ipv6-mode").unwrap(), "pending");
        assert_eq!(j.verify(&mut mock, "ap0"), Ok("changed"));
        mock.fail = "-6 -t nat -S".into();
        assert!(j.clear(&mut mock).is_err());
        assert_eq!(j.read("hotspot-owned").unwrap(), "boot-a");
        assert!(j.prepare(&mut mock, "ap1").is_err());
        mock.fail.clear();
        j.clear(&mut mock).unwrap();
        assert!(!path.join("hotspot-owned").exists());
        // A missing NAT66 table at preflight gives no ownership over
        // a chain which might become visible later.
        j.save("hotspot-interfaces", "ap0").unwrap();
        j.save("hotspot-ipv6-mode", "pending-ipv4").unwrap();
        j.save("hotspot-owned", "boot-a").unwrap();
        mock.calls.clear();
        j.clear(&mut mock).unwrap();
        assert!(!mock.calls.iter().any(|call| call.contains("-6 -t nat")));
        assert_eq!(j.prepare(&mut mock, "ap1"), Ok("full"));
        mock.calls.clear();
        Journal { dir: &path, boot: "boot-b" }.clear(&mut mock).unwrap();
        assert!(mock.calls.is_empty());
        fs::remove_dir(path).unwrap();
    }
    #[test]
    fn both_families_are_ready_before_dns_hook() {
        let mut mock = Mock::default();
        assert_eq!(install(&mut mock, &["ap0", "ap1"], "full"), Ok("full"));
        for f in BOTH {
            let position = |text: &str| mock.calls.iter().position(|s|
                s.contains(f) && s.contains(text)).unwrap();
            assert!(position("8798 iif ap1") < position("-I FORWARD"));
            assert!(position("-I FORWARD") < position("-I PREROUTING"));
        }
    }
    #[test]
    fn nat66_failure_blocks_only_v6_forwarding() {
        let mut mock = Mock { fail: "-6 -t nat -A".into(), ..Default::default() };
        assert_eq!(install(&mut mock, &["ap0"], "full"), Ok("ipv4"));
        assert!(mock.calls.iter().any(|s| s.contains("-j REJECT")));
        assert!(!mock.calls.iter().any(|s| s.starts_with("ip -6 rule add")));
        mock.fail = "-6 -t filter -I".into();
        assert!(install(&mut mock, &["ap0"], "full").is_err());
    }
    #[test]
    fn only_unconditional_first_jump_counts() {
        assert!(first("-P FORWARD DROP\n-A FORWARD -j MINCLASH_HOTSPOT", "FORWARD", FWD));
        assert!(!first("-A FORWARD -i ap0 -j MINCLASH_HOTSPOT", "FORWARD", FWD));
        assert!(!first("-A FORWARD -j OTHER\n-A FORWARD -j MINCLASH_HOTSPOT", "FORWARD", FWD));
    }
}
