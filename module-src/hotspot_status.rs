//! Tethering observations and publication decisions shared by the firewall and supervisor.
use std::collections::BTreeSet;
use std::{fs, path::Path};

// One status response for the app. Ignore stale active reports after cleanup.
pub(super) fn report(dir: &Path, boot: &str) -> String {
    let read = |name: &str| fs::read_to_string(dir.join(name)).unwrap_or_default();
    let enabled = if dir.join("hotspot-on").is_file() { "1" } else { "0" };
    let record = read("hotspot-report");
    let state = read("hotspot-state");
    let reason = read("hotspot-reason");
    let (mut state, mut reason) = match record.split_ascii_whitespace().collect::<Vec<_>>().as_slice() {
        [id, on, s, r] if *id == boot && *on == enabled => (*s, *r),
        _ => (state.trim(), reason.trim()),
    };
    let token = |v: &str| !v.is_empty() && v.bytes().all(|b| b.is_ascii_lowercase() || b == b'_' || b.is_ascii_digit());
    if !token(state) { state = "off"; }
    if !token(reason) { reason = "none"; }
    if matches!(state, "active" | "active_ipv4") {
        if enabled == "0" { (state, reason) = ("off", "none"); }
        else if read("hotspot-owned").trim_end() != boot { (state, reason) = ("waiting", "none"); }
    }
    let counts = read("hotspot-traffic");
    let mut result = format!("{enabled} {state} {reason}");
    if let [sent, received] = counts.split_ascii_whitespace().collect::<Vec<_>>().as_slice() {
        if let (Ok(s), Ok(r)) = (sent.parse::<u64>(), received.parse::<u64>()) {
            result.push_str(&format!(" {s} {r}"));
        }
    }
    result
}

// The caller owns hotspot.lock. Publish the legacy values first, followed
// by the one boot-scoped record used by current app versions.
pub(super) fn publish(dir: &Path, boot: &str, state: &str, reason: &str) -> Option<String> {
    if boot.is_empty() || boot.chars().any(char::is_whitespace) ||
        !matches!((state, reason),
            ("off" | "waiting" | "active" | "active_ipv4", "none") |
            ("waiting_network", "no_uplink4") | ("reboot", "bpf") |
            ("unsupported", "commands" | "nat4" | "filter6" | "bpf_unknown") |
            ("error", "offload" | "setup")) { return None; }
    let enabled = u8::from(dir.join("hotspot-on").try_exists().ok()?);
    if matches!(state, "active" | "active_ipv4") &&
        (enabled == 0 || fs::read_to_string(dir.join("hotspot-owned")).ok()?.trim_end() != boot) {
        return None;
    }
    for (name, value) in [
        ("hotspot-reason", format!("{reason}\n")),
        ("hotspot-state", format!("{state}\n")),
        ("hotspot-report", format!("{boot} {enabled} {state} {reason}\n")),
    ] {
        if fs::read(dir.join(name)).ok().as_deref() != Some(value.as_bytes()) {
            super::maintenance::publish(dir, name, value.as_bytes()).ok()?;
        }
    }
    Some("published".into())
}

// Inputs are observations, not shell commands. A repair must report the
// actual post-install mode before it can publish an active state.
pub(super) fn transition(observation: &str) -> Option<&'static str> {
    Some(match observation {
        "disabled" => "restore off none",
        "commands" => "clean unsupported commands",
        "nat4" => "clean unsupported nat4",
        "filter6" => "clean unsupported filter6",
        "offline" => "clean waiting_network no_uplink4",
        "offload" => "clean error offload",
        "unknown" => "clean unsupported bpf_unknown",
        "accelerated" => "clean reboot bpf",
        "empty" => "clean waiting none",
        // An unreadable interface list is not evidence of disconnection.
        "probe_failed" => "keep error setup",
        "changed" => "repair waiting none",
        "setup_failed" => "clean error setup",
        "cleanup_failed" => "keep error setup",
        "restore_failed" => "keep error offload",
        "full" => "keep active none",
        "ipv4" => "keep active_ipv4 none",
        "enabled" => "keep waiting none",
        "enable_unknown" => "keep unsupported bpf_unknown",
        "enable_accelerated" => "keep reboot bpf",
        _ => return None,
    })
}

pub(super) fn valid_device(dev: &str, tun: &str) -> bool {
    !dev.is_empty() && !dev.starts_with('-') && dev != "lo" && dev != tun
        && super::target::ALL.iter().all(|own| dev != own.tun)
        && dev.bytes().all(|b| b.is_ascii_alphanumeric() || b"_.-".contains(&b))
}

pub(super) fn interfaces(tun: &str, rules: &str, routes: &str) -> String {
    let mut candidates = BTreeSet::new();
    for rule in rules.lines() {
        let fields: Vec<_> = rule.split_ascii_whitespace().collect();
        let priority = fields.first().and_then(|s| s.strip_suffix(':'))
            .and_then(|n| n.parse::<u32>().ok()).unwrap_or(0);
        if priority < 10000 || fields.contains(&"not") { continue; }
        for pair in fields.windows(2) {
            if pair[0] == "iif" && valid_device(pair[1], tun) {
                candidates.insert(pair[1]);
            }
        }
    }
    let mut result = BTreeSet::new();
    for route in routes.lines() {
        let fields: Vec<_> = route.split_ascii_whitespace().collect();
        if fields.first() == Some(&"default") { continue; }
        for pair in fields.windows(2) {
            if pair[0] == "dev" && candidates.contains(pair[1]) {
                result.insert(pair[1]);
            }
        }
    }
    result.into_iter().collect::<Vec<_>>().join("\n")
}

pub(super) fn counters(tun: &str, listing: &str) -> Option<String> {
    // iptables -nvxL: packets, bytes, target, prot, opt, in, out.
    // Preserve the packet units of the existing hotspot-traffic file.
    let (mut sent, mut received) = (0u64, 0u64);
    for row in listing.lines() {
        let fields: Vec<_> = row.split_ascii_whitespace().take(7).collect();
        if let [packets, _, "ACCEPT", _, _, input, output] = fields.as_slice() {
            let n = packets.parse::<u64>().ok()?;
            if *output == tun { sent = sent.checked_add(n)?; }
            if *input == tun { received = received.checked_add(n)?; }
        }
    }
    Some(format!("{sent} {received}"))
}

pub(super) fn query(args: &[&str], data: &str) -> Option<String> {
    match args {
        ["hotspot-counters", tun] => counters(tun, data),
        ["hotspot-interfaces", tun] => {
            let (rules, routes) = data.split_once('\0')?;
            Some(interfaces(tun, rules, routes))
        }
        ["hotspot-rules", tun, table, ret, lan, capture] => {
            let (devices, rules) = data.split_once('\0')?;
            let mut inbound = false;
            let mut local = BTreeSet::new();
            let mut intercepted = BTreeSet::new();
            for row in rules.lines() {
                let fields: Vec<_> = row.split_ascii_whitespace().collect();
                let [pref, "from", "all", "iif", dev, "lookup", dst, ..] =
                    fields.as_slice() else { continue };
                let Some(priority) = pref.strip_suffix(':') else { continue };
                if matches!(*dst, "97" | "local_network") {
                    if priority == *ret && dev == tun { inbound = true; }
                    if priority == *lan { local.insert(*dev); }
                }
                if priority == *capture && dst == table { intercepted.insert(*dev); }
            }
            (inbound && !devices.is_empty() && devices.lines().all(|dev|
                valid_device(dev, tun) && local.contains(dev) && intercepted.contains(dev)))
                .then(String::new)
        }
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn report_tracks_current_boot_and_never_claims_unowned_rules() {
        let dir = std::env::temp_dir().join(format!("minclash-hotspot-{}", std::process::id()));
        fs::create_dir(&dir).unwrap();
        fs::write(dir.join("hotspot-on"), "").unwrap();
        fs::write(dir.join("hotspot-owned"), "old\n").unwrap();
        assert!(publish(&dir, "test", "active", "none").is_none());
        fs::write(dir.join("hotspot-owned"), "test\n").unwrap();
        publish(&dir, "test", "active_ipv4", "none").unwrap();
        fs::write(dir.join("hotspot-traffic"), "12 34\n").unwrap();
        assert_eq!(report(&dir, "test"), "1 active_ipv4 none 12 34");
        fs::remove_file(dir.join("hotspot-owned")).unwrap();
        assert_eq!(report(&dir, "test"), "1 waiting none 12 34");
        fs::write(dir.join("hotspot-traffic"), "bad record\n").unwrap();
        assert_eq!(report(&dir, "test"), "1 waiting none");
        assert_eq!(fs::read_to_string(dir.join("hotspot-report")).unwrap(), "test 1 active_ipv4 none\n");
        assert!(publish(&dir, "test", "off", "setup").is_none());
        fs::remove_file(dir.join("hotspot-on")).unwrap();
        publish(&dir, "test", "off", "none").unwrap();
        assert_eq!(fs::read_to_string(dir.join("hotspot-report")).unwrap(), "test 0 off none\n");
        fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn only_verified_modes_are_active() {
        for event in ["disabled", "commands", "nat4", "filter6", "offline", "offload",
                      "unknown", "accelerated", "empty", "probe_failed", "changed",
                      "setup_failed", "cleanup_failed", "restore_failed", "enabled",
                      "enable_unknown", "enable_accelerated"] {
            assert!(!transition(event).unwrap().contains(" active"));
        }
        assert_eq!(transition("full"), Some("keep active none"));
        assert_eq!(transition("ipv4"), Some("keep active_ipv4 none"));
        assert_eq!(transition("probe_failed"), Some("keep error setup"));
        assert_eq!(transition("setup_failed"), Some("clean error setup"));
        assert_eq!(transition("disabled"), Some("restore off none"));
        assert_eq!(transition("bad"), None);
    }

    #[test]
    fn downstream_requires_both_policy_and_route() {
        let rules = "10000: from all iif ap.0 lookup 42\n21000: from all iif ap.0 lookup 43\n\
            9999: from all iif eth0 lookup 42\n10001: not from all iif wlan0 lookup 42\n\
            21000: from all iif lo lookup 42\n21000: from all iif tun lookup 42\n\
            21000: from all iif -bad lookup 42\n21000: from all iif wan lookup 42";
        let routes = "default dev wan\nlocal dev ap.0\nlocal dev lo\nlocal dev tun\n\
            local dev eth0\nlocal dev wlan0\nlocal dev -bad";
        assert_eq!(interfaces("tun", rules, routes), "ap.0");
    }

    #[test]
    fn exact_per_interface_lookups() {
        let args = ["hotspot-rules", "tun", "20882", "8796", "8797", "8798"];
        let sample = "ap.0\08796: from all iif tun lookup local_network\n\
            8797: from all iif ap.0 lookup 97\n8798: from all iif ap.0 lookup 20882";
        assert!(query(&args, sample).is_some());
        assert!(query(&args, &sample.replace("ap.0 lookup", "apX0 lookup")).is_none());
        assert!(query(&args, &sample.replace("20882", "20883")).is_none());
        assert!(query(&args, &sample.replace("iif tun", "iif tun2")).is_none());
    }

    #[test]
    fn exact_packet_counts() {
        let listing = "9007199254740993 5 ACCEPT all -- ap0 tun\n\
            1 200 ACCEPT tcp -- ap0 tun\n23 40 ACCEPT udp -- tun ap0\n\
            65536 300 DROP all -- tun ap0";
        assert_eq!(counters("tun", listing).unwrap(), "9007199254740994 23");
        assert!(counters("tun", "invalid 0 ACCEPT all -- tun ap0").is_none());
    }
}
