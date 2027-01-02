//! Supervisor decisions shared by the Android multi-call binary and host tests.
use std::collections::{BTreeSet, HashMap};
use std::io::{self, Read};
use std::process::ExitCode;
#[path = "target.rs"]
mod target;
#[path = "hotspot_status.rs"]
mod hotspot;
#[path = "hotspot_firewall.rs"]
mod firewall;
#[path = "hotspot_settings.rs"]
mod settings;
#[path = "route_journal.rs"]
mod journal;
#[path = "maintenance.rs"]
mod maintenance;
#[path = "lifecycle.rs"]
mod lifecycle;
#[path = "controller.rs"]
pub(crate) mod controller;
#[cfg(any(test, target_os = "android", target_os = "linux"))]
#[path = "core_process.rs"]
mod core_process;
#[cfg(any(test, target_os = "android", target_os = "linux"))]
#[path = "core_manager.rs"]
mod core_manager;

// /proc/PID/stat field 22 follows the final ')' even if comm contains
// spaces, parentheses, or bytes which are not valid UTF-8.
fn matches_core(record: &str, boot: &str, pid: u32, stat: &[u8]) -> bool {
    let fields: Vec<_> = record.split_ascii_whitespace().collect();
    let [id, stamp, saved_boot] = fields.as_slice() else { return false };
    if *saved_boot != boot || id.parse::<u32>().ok() != Some(pid) || pid < 2 {
        return false;
    }
    process_stamp(stat) == Some(stamp.as_bytes())
}

fn process_stamp(stat: &[u8]) -> Option<&[u8]> {
    let end = stat.iter().rposition(|&c| c == b')')?;
    let mut rest = stat[end+1..].split(|c| c.is_ascii_whitespace()).filter(|s| !s.is_empty());
    if matches!(rest.next(), None | Some(b"Z" | b"X" | b"x")) { return None; }
    rest.nth(18).filter(|stamp| stamp.iter().all(u8::is_ascii_digit))
}

// A single read-only query for the app. Never cache its result for signals,
// live profile changes or another request. Reuse the resident identity check.
fn process_status(data: &std::path::Path, boot: &str) -> Option<String> {
    let read = |name: &str| match std::fs::read_to_string(data.join(name)) {
        Ok(text) => Some(text),
        Err(e) if e.kind() == io::ErrorKind::NotFound => Some(String::new()),
        Err(_) => None,
    };
    let identity = |name: &str| -> Option<(String, &str)> {
        let raw = read(name)?;
        let fields: Vec<_> = raw.split_ascii_whitespace().collect();
        let absent = Some(("-".into(), "-"));
        if fields.is_empty() { return absent; }
        let [id, stamp, saved, rest @ ..] = fields.as_slice() else { return None };
        let backend = match rest {
            // A record without a backend predates the field; only Rust remains.
            [] | ["rust"] => "rust",
            _ => return None,
        };
        if *saved != boot { return absent; }
        let pid = id.parse::<u32>().ok()?;
        if pid < 2 || *id != pid.to_string() { return None; }
        let stat = match std::fs::read(format!("/proc/{pid}/stat")) {
            Ok(stat) => stat,
            Err(e) if e.kind() == io::ErrorKind::NotFound || e.raw_os_error() == Some(3) => return absent,
            Err(_) => return None,
        };
        if matches_core(&format!("{id} {stamp} {saved}"), boot, pid, &stat) {
            Some((format!("{boot}:{id}:{stamp}"), backend))
        } else {
            absent
        }
    };
    let (_, backend) = identity("daemon.pid")?;
    let (session, _) = identity("core.pid")?;
    let state = if backend != "-" {
        let raw = read("state")?;
        match raw.trim_end_matches('\n') {
            "" => "starting".to_owned(),
            s if controller::valid_state(s) => s.to_owned(),
            _ => return None,
        }
    } else {
        let mut orphaned = session != "-";
        for file in ["routes-owned", "forwarding-owned", "tether-dns-owned", "hotspot-owned"] {
            if orphaned { break; }
            orphaned = read(file)?.trim_end_matches('\n') == boot;
        }
        if orphaned { "orphaned".into() } else { "stopped".into() }
    };
    Some(format!("{state} {backend} {session}"))
}

#[cfg(any(test, target_os = "android", target_os = "linux"))]
#[path = "uplink_netlink.rs"]
mod netlink;
#[cfg(any(target_os = "android", target_os = "linux"))]
#[path = "resident.rs"]
mod resident;
#[cfg(any(test, target_os = "android", target_os = "linux"))]
#[path = "share.rs"]
mod share;

#[derive(Ord, PartialOrd, Eq, PartialEq)]
struct Route<'a> {
    dev: &'a str,
    via: &'a str,
    table: &'a str,
}

fn routes<'a>(text: &'a str, tun: &str) -> BTreeSet<Route<'a>> {
    text.lines().filter_map(|line| {
        let mut words = line.split_ascii_whitespace();
        if words.next()? != "default" { return None; }
        let mut route = Route { dev: "", via: "-", table: "main" };
        while let Some(word) = words.next() {
            match word {
                "dev" => route.dev = words.next()?,
                "via" => route.via = words.next()?,
                "table" => route.table = words.next()?,
                "linkdown" => return None,
                _ => {}
            }
        }
        (!matches!(route.dev, "" | "lo") && route.dev != tun
            && !route.dev.starts_with("dummy")).then_some(route)
    }).collect()
}

fn mark_pair(text: &str) -> Option<(u32, u32)> {
    let hex = |s: &str| u32::from_str_radix(s.strip_prefix("0x")?, 16).ok();
    let (mark, mask) = text.split_once('/')?;
    let mask = hex(mask)?;
    (mask & 0xffff == 0xffff).then_some((hex(mark)?, mask))
}

#[derive(Default)]
struct Network<'a> {
    ids: Vec<&'a str>,
    explicit: bool,
    public: bool,
}

fn snapshot(tun: &str, tun_table: &str, input: [&str; 4]) -> String {
    let [routes4, routes6, rules4, rules6] = input;
    let mut out = String::new();
    let mut active_v4 = BTreeSet::new();
    for (family, raw, rules) in [("-4", routes4, rules4), ("-6", routes6, rules6)] {
        let candidates = routes(raw, tun);
        let mut networks = HashMap::<&str, Network>::new();
        let mut defaults = Vec::new();
        let mut selected = None;
        let mut blocked = false;
        for rule in rules.lines() {
            let fields: Vec<_> = rule.split_ascii_whitespace().collect();
            let [_, "from", "all", "fwmark", bits, "iif", "lo", action @ ..] =
                fields.as_slice() else { continue };
            let Some((mark, mask)) = mark_pair(bits) else { continue };
            let default = mark & 0xffff == 0;
            match action {
                ["unreachable" | "prohibit" | "blackhole"] if default => {
                    if selected.is_none() { blocked = true; }
                }
                ["lookup", table] if *table != tun && *table != tun_table => {
                    if default {
                        defaults.push((*bits, *table));
                        if selected.is_none() && candidates.iter().any(|r| r.table == *table) {
                            selected = Some(*table);
                        }
                    } else if mask & 0x10000 != 0 {
                        let network = networks.entry(*table).or_default();
                        network.ids.push(*bits);
                        if mark & 0x10000 != 0 {
                            network.explicit = true;
                            network.public |= mark & mask & 0xc0000 == 0;
                        }
                    }
                }
                _ => {}
            }
        }
        // Only a missing policy permits fallback. An empty selected table or
        // terminal denial must never send traffic via a standby interface.
        if blocked || (!defaults.is_empty() && selected.is_none()) { continue; }
        let start = out.len();
        for Route { dev, via, table } in candidates {
            if let Some(chosen) = selected {
                if chosen != table { continue; }
                if family == "-4" { active_v4.insert(dev); }
            } else if (!active_v4.is_empty() && !active_v4.contains(dev))
                || networks.get(table).is_some_and(|n| n.explicit && !n.public) {
                continue;
            }
            out.push_str(&format!("{family} {dev} {via} {table}\n"));
        }
        if out.len() == start { continue; }
        for (bits, table) in defaults {
            out.push_str(&format!("default-rule {family} {bits} {table}"));
            if let Some(network) = networks.get(table) {
                for id in &network.ids {
                    out.push(' ');
                    out.push_str(id);
                }
            }
            out.push('\n');
        }
    }
    out
}

// Only fixed tokens cross the shell boundary. State belongs to this core
// session and is never read from a file left behind by a previous daemon.
#[derive(Default)]
struct Health {
    started: u64,
    delay: u32,
    ready: bool,
    since: Option<u64>,
    age: u32,
    last: String,
}

impl Health {
    fn observe(&mut self, now: u64, sample: &str) -> Option<&'static str> {
        if sample == "ok" {
            if now.saturating_sub(*self.since.get_or_insert(now)) >= 30 {
                self.delay = 0;
            }
            self.ready = true;
            self.age = 0;
            self.last = "ok".into();
            return Some("healthy");
        }
        if !matches!(sample, "route" | "controller" | "mode") { return None; }
        self.since = None;
        self.age = self.age.checked_add(1)?;
        let repeated = self.last == sample;
        self.last = sample.into();
        Some(if self.ready {
            if repeated || self.age >= 3 { "rebuild" } else { "recheck" }
        } else if now.saturating_sub(self.started) >= 45 {
            "timeout"
        } else {
            "starting"
        })
    }

    fn reply(&self, action: &str) -> String {
        let since = self.since.map_or_else(|| "-".to_owned(), |v| v.to_string());
        format!("{action} {} {} {since} {} {}", self.delay, u8::from(self.ready), self.age, self.last)
    }
}

// Single-pass compatibility path restores the last state acknowledged by
// the shell, including elapsed startup and consecutive failures.
fn health(args: &[&str]) -> Option<String> {
    let [now, started, delay, ready, since, age, last, sample] = *args else { return None };
    let mut state = Health {
        started: started.parse().ok()?,
        delay: delay.parse().ok()?,
        ready: match ready { "1" => true, "0" => false, _ => return None },
        since: if since == "-" { None } else { Some(since.parse().ok()?) },
        age: age.parse().ok()?,
        last: last.into(),
    };
    let action = state.observe(now.parse().ok()?, sample)?;
    Some(state.reply(action))
}

// Match only the same reserved priorities as the shell repair code.
// Occupied slots are never replaced here, including unknown vendor formats.
fn missing_rules(rules: &str, last: u32, first: u32, capture: u32) -> String {
    let mut missing = [1; 3];
    let priorities = [last, first, capture].map(|p| format!("{p}:"));
    for row in rules.lines() {
        for (index, prefix) in priorities.iter().enumerate() {
            if row.starts_with(prefix) { missing[index] = 0; }
        }
    }
    format!("{}{}{}", missing[0], missing[1], missing[2])
}

// Selection and authorization stay in protection/game-uids. Return only
// positions within that ordered list, never a UID extracted from ip output.
fn game_repairs(rules: &str, first: u32, last: u32, ids: &str) -> Option<String> {
    let slot = format!("{}:", first.checked_add(1)?);
    let mut seen = BTreeSet::new();
    let mut bits = String::new();
    for uid in ids.split_ascii_whitespace() {
        if uid.len() != 5 || !uid.starts_with('1') || !uid.bytes().all(|b| b.is_ascii_digit())
            || !seen.insert(uid) || seen.len() > 128 {
            return None;
        }
        let range = format!("{uid}-{uid}");
        let target = last.to_string();
        let found = rules.lines().any(|row| {
            let mut fields = row.split_ascii_whitespace();
            [slot.as_str(), "from", "all", "iif", "lo", "uidrange", &range, "goto", &target]
                .into_iter().all(|field| fields.next() == Some(field))
                && matches!(fields.next(), None | Some("[unresolved]")) && fields.next().is_none()
        });
        bits.push(if found { '0' } else { '1' });
    }
    if bits.is_empty() { return None; }
    if bits.contains('1') {
        let occupied = rules.lines()
            .filter(|row| row.split_ascii_whitespace().next() == Some(slot.as_str())).count();
        if occupied != bits.matches('0').count() { return None; }
    }
    Some(bits)
}

fn decide(args: &[&str]) -> Option<String> {
    match args {
        ["--supervisor", "step", phase, event, delay] => lifecycle::reply(phase, event, delay),
        ["--supervisor", "record-rules", dir, boot, changes @ ..] =>
            journal::record(dir.as_ref(), boot, changes),
        ["--supervisor", "missing-rules", last, first, capture, ids] => {
            let mut rules = String::new();
            io::stdin().read_to_string(&mut rules).ok()?;
            let (last, first) = (last.parse().ok()?, first.parse().ok()?);
            let plan = missing_rules(&rules, last, first, capture.parse().ok()?);
            if ids.is_empty() { return Some(plan); }
            let game = game_repairs(&rules, first, last, ids).unwrap_or_else(|| "blocked".into());
            Some(format!("{plan}:{game}"))
        }
        ["--supervisor", "state", data, phase] => {
            controller::phase(data.as_ref(), phase).ok()?;
            Some(String::new())
        }
        #[cfg(any(target_os = "android", target_os = "linux"))]
        ["--supervisor", "switch-mode", data, boot, mode] =>
            controller::switch(data.as_ref(), boot, mode),
        #[cfg(any(target_os = "android", target_os = "linux"))]
        ["--supervisor", "controller", data, boot, pid, restored @ ("0" | "1")] =>
            Some(controller::check(data.as_ref(), boot, pid.parse().ok()?, *restored == "1").into()),
        #[cfg(any(target_os = "android", target_os = "linux"))]
        ["--supervisor", "report", data, boot, pid, sample, network] => {
            controller::report(data.as_ref(), boot, pid.parse().ok()?, sample, network)?;
            Some("published".into())
        }
        ["--supervisor", "app-status", data, boot, now] => {
            let dir = std::path::Path::new(data);
            if *now != "-" { maintenance::heartbeat(dir, boot, now.parse().ok()?).ok()?; }
            let summary = process_status(dir, boot)?;
            #[cfg(any(target_os = "android", target_os = "linux"))]
            let ready = controller::ready(dir, summary.split_ascii_whitespace().nth(2)?);
            #[cfg(not(any(target_os = "android", target_os = "linux")))]
            let ready = false;
            Some(format!("{summary} {} {}", u8::from(ready), hotspot::report(dir, boot)))
        }
        ["--supervisor", "process-status", data, boot] => process_status(data.as_ref(), boot),
        ["--supervisor", "process-status-heartbeat", data, boot, now] => {
            maintenance::heartbeat(data.as_ref(), boot, now.parse().ok()?).ok()?;
            process_status(data.as_ref(), boot)
        }
        ["--supervisor", "heartbeat", data, boot, now] => {
            maintenance::heartbeat(data.as_ref(), boot, now.parse().ok()?).ok()?;
            Some(String::new())
        }
        ["--supervisor", "hotspot-plan", event] => Some(hotspot::transition(event)?.into()),
        ["--supervisor", "hotspot-publish", dir, boot, state, reason] =>
            hotspot::publish(dir.as_ref(), boot, state, reason),
        ["--supervisor", kind @ ("hotspot-settings" | "hotspot-settings-replay"), action, dir, boot, now] =>
            settings::run(kind, action, dir, boot, now),
        ["--supervisor", kind @ ("hotspot-firewall" | "hotspot-replay"), action, dir, boot, devices] =>
            firewall::run(kind, action, dir, boot, devices),
        ["--supervisor", op, ..] if op.starts_with("hotspot-") => {
            let mut data = String::new();
            io::stdin().read_to_string(&mut data).ok()?;
            hotspot::query(&args[1..], &data)
        }
        #[cfg(any(target_os = "android", target_os = "linux"))]
        ["--supervisor", "launch", bb, script, reason, backend] =>
            resident::launch(bb, script, reason, backend),
        #[cfg(any(target_os = "android", target_os = "linux"))]
        ["--supervisor", "share", args @ ..] => share::command(args),
        #[cfg(any(target_os = "android", target_os = "linux"))]
        ["--supervisor", "resident"] => resident::run(),
        #[cfg(any(target_os = "android", target_os = "linux"))]
        ["--supervisor", "exec-core", module, data, boot, backend] =>
            core_manager::enter(module, data, boot, backend),
        #[cfg(any(target_os = "android", target_os = "linux"))]
        ["--supervisor", "start-core", args @ ..] =>
            Some(core_manager::start(args)?.id().to_string()),
        #[cfg(any(target_os = "android", target_os = "linux"))]
        ["--supervisor", "retire-core", data, boot] => core_manager::retire(data, boot),
        #[cfg(any(target_os = "android", target_os = "linux"))]
        ["--supervisor", action @ ("wifi-handoff" | "stop-core" | "await-daemon" | "stop-daemon"), pid, data, boot] =>
            core_process::native::run(action, pid, data, boot),
        #[cfg(any(target_os = "android", target_os = "linux"))]
        ["--supervisor", "routing", args @ ..] => netlink::manage(args),
        #[cfg(any(target_os = "android", target_os = "linux"))]
        ["--supervisor", "policy", family, "rule", op, spec @ ..] =>
            netlink::write_policy(family, op, spec),
        #[cfg(any(target_os = "android", target_os = "linux"))]
        ["--supervisor", "policy-batch", args @ ..] => netlink::write_batch(args),
        #[cfg(any(target_os = "android", target_os = "linux"))]
        ["--supervisor", "tun-route", family, action, "minclash0", "20882"] =>
            netlink::write_default(family, action),
        #[cfg(any(target_os = "android", target_os = "linux"))]
        ["--supervisor", "netlink", tun, table] => Some(netlink::read(tun, table)?.0),
        ["--supervisor", "uplink", tun, table] => {
            // Four NUL-terminated ip outputs. Reject a truncated capture.
            let mut data = String::new();
            io::stdin().read_to_string(&mut data).ok()?;
            let fields: Vec<_> = data.strip_suffix('\0')?.split('\0').collect();
            Some(snapshot(tun, table, fields.try_into().ok()?))
        }
        ["--supervisor", "health", state @ ..] => health(state),
        ["--supervisor", "retry", delay] => {
            let delay = delay.parse::<u32>().ok()?;
            Some(format!("{}", delay.saturating_mul(2).clamp(1, 60)))
        }
        _ => None,
    }
}

#[cfg(any(test, target_os = "android", target_os = "linux"))]
fn uplink_decision(last: &str, current: &str, deadline: Option<u64>, now: u64) -> Option<bool> {
    let (last, current) = (last.trim_end_matches('\n'), current.trim_end_matches('\n'));
    if !current.is_empty() && (deadline.is_none() || current != last) { return Some(true); }
    if deadline.is_some_and(|end| now >= end) { return Some(false); }
    None
}

pub fn main() -> ExitCode {
    let args: Vec<_> = std::env::args().skip(1).collect();
    let words = args.iter().map(String::as_str).collect::<Vec<_>>();
    #[cfg(any(target_os = "android", target_os = "linux"))]
    if let ["--supervisor", "recover-core", module, data, delay, previous] = words.as_slice() {
        return ExitCode::from(core_manager::retry(module, data, delay, previous).unwrap_or(1));
    }
    #[cfg(any(target_os = "android", target_os = "linux"))]
    if let ["--supervisor", "await-uplink", dir, until, previous] = words.as_slice() {
        return match resident::await_uplink(dir, until, previous) {
            Some(true) => ExitCode::SUCCESS,
            Some(false) => ExitCode::from(2),
            None => ExitCode::FAILURE,
        };
    }
    match decide(&words) {
        Some(result) => { print!("{result}"); ExitCode::SUCCESS }
        None => ExitCode::FAILURE,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn uplink_wait_returns_on_first_recovery_and_keeps_deadline() {
        assert_eq!(uplink_decision("", "", None, 99), None);
        assert_eq!(uplink_decision("", "mobile", None, 99), Some(true));
        assert_eq!(uplink_decision("mobile", "", Some(5), 1), None);
        assert_eq!(uplink_decision("", "mobile", Some(5), 2), Some(true));
        assert_eq!(uplink_decision("mobile", "wifi", Some(5), 5), Some(true));
        assert_eq!(uplink_decision("mobile", "mobile", Some(5), 5), Some(false));
        assert_eq!(uplink_decision("mobile", "mobile\n", Some(5), 2), None);
    }

    #[test]
    fn game_repair_positions() {
        let row = "8801: from all iif lo uidrange 10236-10236 goto 8810";
        let check = |rules: &str, ids: &str| game_repairs(rules, 8800, 8810, ids);
        assert_eq!(check(row, "10361 10236 11919").unwrap(), "101");
        assert_eq!(check(row, "10236").unwrap(), "0");
        assert!(check(&format!("{row}0"), "10236").is_none());
        assert_eq!(check(&row.replace("8801:", "7801:"), "10236").unwrap(), "1");
        assert_eq!(check(&row.replace("iif lo", "iif\tlo"), "10236").unwrap(), "0");
        assert_eq!(check(&format!("{row} [unresolved]"), "10236").unwrap(), "0");
        assert!(check("8801: vendor", "10236").is_none());
        assert!(check(row, "10236 10236").is_none());
        assert!(check(row, "10236 1000").is_none());
        assert!(check(&format!("{row}\n{row}"), "10236 11919").is_none());
    }

    #[test]
    fn missing_priority_order_and_vendor_slots() {
        for bits in 0..8 {
            let mut rows = "88000: other\n8802: game capture\n".to_owned();
            for (bit, priority) in [(4, 8810), (2, 8800), (1, 8801)] {
                if bits & bit == 0 { rows.push_str(&format!("{priority}: vendor\n")); }
            }
            assert_eq!(missing_rules(&rows, 8810, 8800, 8801), format!("{bits:03b}"));
        }
        assert_eq!(missing_rules("8801: uid\n8802: capture", 8810, 8800, 8802), "110");
    }

    #[test]
    fn core_identity() {
        let stat = b"42 (bad) \xff (name)) S 1 2 3 4 5 6 7 8 9 10 11 12 13 14 15 16 17 18 999 20";
        assert!(matches_core("42 999 boot\n", "boot", 42, stat));
        for stale in ["41 999 boot", "42 0 boot", "42 999 old", "42 999 boot extra", ""] {
            assert!(!matches_core(stale, "boot", 42, stat));
        }
        assert!(!matches_core("42 999 boot", "boot", 42, &stat[..24]));
        let mut zombie = stat.to_vec();
        zombie[stat.iter().position(|&c| c == b'S').unwrap()] = b'Z';
        assert!(!matches_core("42 999 boot", "boot", 42, &zombie));
    }

    const WIFI: &str = "default dev wlan0 table wifi\n";
    const LOOKUP: &str = "90: from all fwmark 0x0/0xffff iif lo lookup wifi\n";

    #[test]
    fn terminal_rules_block_only_later_lookups_of_the_same_family() {
        for action in ["unreachable", "prohibit", "blackhole"] {
            let deny = format!("80: from all fwmark 0x0/0xffff iif lo {action}\n");
            let first = format!("{deny}{LOOKUP}");
            let last = format!("{LOOKUP}{deny}");
            assert_eq!(snapshot("tun", "20882", [WIFI, WIFI, &first, &last]),
                "-6 wlan0 - wifi\ndefault-rule -6 0x0/0xffff wifi\n");
        }
    }

    #[test]
    fn distinct_explicit_ids_change_the_signature_without_switching_interface() {
        let sample = |id| {
            let rules = format!("{LOOKUP}91: from all fwmark 0x{id:x}/0x1ffff iif lo lookup wifi");
            snapshot("tun", "20882", [WIFI, "", &rules, ""])
        };
        assert_ne!(sample(0x10064), sample(0x10065));
    }

    #[test]
    fn no_policy_deduplicates_and_filters_routes() {
        let raw = format!("{WIFI}{WIFI}default dev tun\ndefault dev eth0 linkdown\n\
            default dev dummy0\ndefault dev lo\nunreachable default table 77");
        assert_eq!(snapshot("tun", "20882", [&raw, "", "", ""]), "-4 wlan0 - wifi\n");
    }

    #[test]
    fn only_continuous_health_resets_backoff() {
        let sample = |now| health(&[now, "0", "32", "1", "4", "0", "ok", "ok"]).unwrap();
        assert_eq!(sample("33"), "healthy 32 1 4 0 ok");
        assert_eq!(sample("34"), "healthy 0 1 4 0 ok");
        assert_eq!(health(&["33", "0", "32", "1", "4", "0", "ok", "route"]).unwrap(),
            "recheck 32 1 - 1 route");
    }

    #[test]
    fn failure_limits_depend_on_readiness() {
        let action = |time, ready, count, previous| {
            let reply = health(&[time, "1", "0", ready, "-", count, previous, "controller"]).unwrap();
            reply.split_once(' ').unwrap().0.to_owned()
        };
        assert_eq!(action("45", "0", "4", "controller"), "starting");
        assert_eq!(action("46", "0", "4", "controller"), "timeout");
        assert_eq!(action("46", "1", "1", "route"), "recheck");
        assert_eq!(action("46", "1", "1", "controller"), "rebuild");
        assert_eq!(action("46", "1", "2", "route"), "rebuild");
    }
}
