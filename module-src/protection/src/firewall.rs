use crate::policy::SavedPolicy;
use sha2::{Digest, Sha256};
use std::collections::BTreeSet;
use std::io;

const FAMILIES: [&str; 2] = ["iptables", "ip6tables"];
const ANCHOR: &str = "MC_PRIVACY";
const HOLD: &str = "MC_PRIVACY_HOLD";
const ACTIVE: &str = "MC_PRIVACY_RUN";
const ANCHOR_JUMP: &str = "-A OUTPUT -j MC_PRIVACY";
const HOLD_JUMP: &str = "-A OUTPUT -j MC_PRIVACY_HOLD";
const REJECT: [&str; 2] = ["-j", "REJECT"];
// A locally generated ICMP error reaches the socket while connect() still
// holds it, so the kernel drops it and IPv6 fails only after the 1 s SYN
// retransmit. A reset fails the connection at once (P08).
const TCP_RESET: [&str; 4] = ["-j", "REJECT", "--reject-with", "tcp-reset"];

pub struct Firewall<F>(pub F);

impl<F: Fn(&str, &[&str]) -> io::Result<String>> Firewall<F> {
    fn call(&self, family: &str, args: &[&str]) -> io::Result<String> {
        let mut command = vec!["-w", "5", "-t", "filter"];
        command.extend_from_slice(args);
        (self.0)(family, &command)
    }

    fn rule(&self, family: &str, operation: &str, chain: &str, rule: &[&str]) -> io::Result<()> {
        let mut args = vec![operation, chain];
        args.extend_from_slice(rule);
        self.call(family, &args).map(|_| ())
    }

    fn ensure(&self, family: &str, chain: &str) -> io::Result<()> {
        if self.call(family, &["-S", chain]).is_err() {
            self.call(family, &["-N", chain])?;
        }
        Ok(())
    }

    fn list(&self, family: &str, chain: &str) -> io::Result<Vec<String>> {
        let prefix = format!("-A {chain} ");
        Ok(self.call(family, &["-S", chain])?.lines()
            .filter(|line| line.starts_with(&prefix)).map(str::to_owned).collect())
    }

    fn attach_hold(&self, family: &str) -> io::Result<()> {
        if self.list(family, "OUTPUT")?.first().map(String::as_str) != Some(HOLD_JUMP) {
            self.call(family, &["-I", "OUTPUT", "1", "-j", HOLD])?;
        }
        Ok(())
    }

    fn detach(&self, family: &str, chain: &str, output: &[String]) -> io::Result<()> {
        let jump = format!("-A OUTPUT -j {chain}");
        for _ in output.iter().filter(|rule| **rule == jump) {
            self.call(family, &["-D", "OUTPUT", "-j", chain])?;
        }
        Ok(())
    }

    pub fn fingerprint(&self, during_hold: bool) -> io::Result<String> {
        let mut hash = Sha256::new();
        for family in FAMILIES {
            let output = self.list(family, "OUTPUT")?;
            let anchor_index = usize::from(during_hold);
            if (during_hold && output.first().map(String::as_str) != Some(HOLD_JUMP))
                || (!during_hold && output.iter().any(|rule| rule == HOLD_JUMP))
                || output.get(anchor_index).map(String::as_str) != Some(ANCHOR_JUMP)
            {
                return Err(io::Error::other("protection firewall has lost priority or is held"));
            }
            for chain in [ANCHOR, ACTIVE] {
                let rules = self.call(family, &["-S", chain])?;
                hash.update(format!("{family} {chain}\n{rules}\n"));
            }
        }
        Ok(format!("{:x}", hash.finalize()))
    }

    pub fn hold(&self, previous: &SavedPolicy, next: &SavedPolicy, replacements: &[u32]) -> io::Result<()> {
        let uids = previous.apps().iter().chain(next.apps()).map(|app| app.uid)
            .chain(replacements.iter().copied()).collect::<BTreeSet<_>>();
        let uid_args = uids.iter().map(u32::to_string).collect::<Vec<_>>();
        let rules = hold_rules(&uid_args, previous.strict_dns || next.strict_dns);
        combine(self.hold_family(FAMILIES[0], &rules), self.hold_family(FAMILIES[1], &rules))
    }

    fn hold_family(&self, family: &str, rules: &[Vec<&str>]) -> io::Result<()> {
        self.ensure(family, HOLD)?;
        let lines = self.list(family, HOLD)?;
        // A matching rule below an unexpected ACCEPT/RETURN cannot protect
        // traffic. Only reuse exact rejects ahead of the first foreign jump.
        let prefix: Vec<_> = lines.iter().take_while(|line| {
            line.rsplit_once(" -j ").and_then(|(_, jump)| jump.split_whitespace().next()) == Some("REJECT")
        }).collect();
        let modified = prefix.len() != lines.len();
        // Preserve old restrictions, including when a new rule cannot be installed.
        // Missing rules go to the top in reverse, so they keep their order.
        // Plain rejects go in first: a reset that cannot be installed never
        // leaves a UID without its catch-all. Resets then sit above every
        // plain reject, including older ones this chain already had.
        let (resets, rejects): (Vec<_>, Vec<_>) = rules.iter().partition(|rule| rule.ends_with(&TCP_RESET));
        let update = rejects.iter().rev().chain(resets.iter().rev()).try_for_each(|rule| {
            let present = if modified {
                prefix.iter().any(|line| same_reject(line, rule))
            } else {
                self.rule(family, "-C", HOLD, rule).is_ok()
            };
            if present { return Ok(()); }
            let mut first = vec!["1"];
            first.extend_from_slice(rule);
            self.rule(family, "-I", HOLD, &first)
        });
        combine(update, self.attach_hold(family))
    }

    pub fn activate(&self, policy: &SavedPolicy) -> io::Result<String> {
        let outputs = [self.list(FAMILIES[0], "OUTPUT")?, self.list(FAMILIES[1], "OUTPUT")?];
        if outputs.iter().any(|output| output.first().map(String::as_str) != Some(HOLD_JUMP)) {
            return Err(io::Error::other("protection HOLD must precede activation"));
        }

        let uids = policy.apps().iter().map(|app| app.uid).collect::<BTreeSet<_>>();
        let uid_args = uids.iter().map(u32::to_string).collect::<Vec<_>>();
        let rules = active_rules(&uid_args, policy.strict_dns);

        for (family, output) in FAMILIES.into_iter().zip(outputs) {
            self.ensure(family, ANCHOR)?;
            self.ensure(family, ACTIVE)?;
            self.call(family, &["-F", ACTIVE])?;
            for rule in &rules {
                self.rule(family, "-A", ACTIVE, rule)?;
            }
            self.call(family, &["-F", ANCHOR])?;
            self.rule(family, "-A", ANCHOR, &["-j", ACTIVE])?;
            if output.get(1).map(String::as_str) != Some(ANCHOR_JUMP)
                || output.iter().filter(|rule| *rule == ANCHOR_JUMP).count() != 1
            {
                self.detach(family, ANCHOR, &output)?;
                self.call(family, &["-I", "OUTPUT", "2", "-j", ANCHOR])?;
            }
        }
        for family in FAMILIES {
            if self.list(family, ANCHOR)? != [format!("-A {ANCHOR} -j {ACTIVE}")]
                || self.list(family, ACTIVE)?.len() != rules.len()
            {
                return Err(io::Error::other("unexpected protection firewall rules"));
            }
            for rule in &rules {
                self.rule(family, "-C", ACTIVE, rule)?;
            }
        }
        self.fingerprint(true)?;
        for family in FAMILIES {
            self.detach(family, HOLD, &self.list(family, "OUTPUT")?)?;
            self.call(family, &["-F", HOLD])?;
        }
        self.fingerprint(false)
    }

    pub fn residual(&self) -> bool {
        FAMILIES.iter().any(|family| [HOLD, ANCHOR].iter().any(|chain| {
            self.call(family, &["-C", "OUTPUT", "-j", chain]).is_ok()
        }))
    }

    pub fn remove(&self) -> io::Result<()> {
        combine(self.remove_family(FAMILIES[0]), self.remove_family(FAMILIES[1]))
    }

    fn remove_family(&self, family: &str) -> io::Result<()> {
        let table = match self.call(family, &["-S"]) {
            Ok(rules) => rules,
            Err(error) if error.kind() == io::ErrorKind::NotFound => return Ok(()),
            Err(error) => {
                let message = error.to_string().to_ascii_lowercase();
                if message.contains("table does not exist") || message.contains("protocol not available") {
                    return Ok(());
                }
                return Err(error);
            }
        };
        let output = self.list(family, "OUTPUT")?;
        for chain in [HOLD, ANCHOR] {
            self.detach(family, chain, &output)?;
        }
        for chain in [ANCHOR, ACTIVE, HOLD] {
            if table.lines().any(|line| line.strip_prefix("-N ") == Some(chain)) {
                self.call(family, &["-F", chain])?;
                self.call(family, &["-X", chain])?;
            }
        }
        Ok(())
    }
}

// Either reject type blocks the traffic, so an existing rule is reused
// whichever reply it sends.
fn same_reject(line: &str, rule: &[&str]) -> bool {
    fn strip<'a, 'b>(args: &'a [&'b str]) -> &'a [&'b str] {
        match args {
            [rest @ .., "--reject-with", _] => rest,
            other => other,
        }
    }
    let args: Vec<_> = line.split_ascii_whitespace().skip(2).collect();
    let (args, rule) = (strip(&args), strip(rule));
    if args == rule { return true; }
    // iptables -S may spell out the implicit TCP/UDP match.
    matches!(args, ["-p", protocol, "-m", module, rest @ ..]
        if protocol == module && rule.starts_with(&["-p", protocol]) && rest == &rule[2..])
}

fn hold_rules(uids: &[String], strict_dns: bool) -> Vec<Vec<&str>> {
    let mut rules = uids.iter().flat_map(|uid| owner_rejects(uid, false)).collect::<Vec<_>>();
    if strict_dns {
        for protocol in ["tcp", "udp"] {
            for port in ["53", "853"] {
                rules.push(port_reject(&[], protocol, port));
            }
        }
    }
    rules
}

fn active_rules(uids: &[String], strict_dns: bool) -> Vec<Vec<&str>> {
    let mut rules = Vec::new();
    if strict_dns {
        for protocol in ["tcp", "udp"] {
            rules.push(port_reject(&[], protocol, "853"));
            rules.push(port_reject(&["!", "-o", "minclash0"], protocol, "53"));
        }
    }
    rules.extend(uids.iter().flat_map(|uid| owner_rejects(uid, true)));
    rules
}

/// The TCP reset must come first: the plain reject also matches TCP.
fn owner_rejects(uid: &str, tun_only: bool) -> [Vec<&str>; 2] {
    let mut matches = vec!["-m", "owner", "--uid-owner", uid];
    if tun_only {
        matches.extend(["!", "-o", "minclash0"]);
    }
    let mut tcp = vec!["-p", "tcp"];
    tcp.extend_from_slice(&matches);
    tcp.extend(TCP_RESET);
    matches.extend(REJECT);
    [tcp, matches]
}

fn port_reject<'a>(prefix: &[&'a str], protocol: &'a str, port: &'a str) -> Vec<&'a str> {
    let mut rule = prefix.to_vec();
    rule.extend(["-p", protocol, "--dport", port]);
    rule.extend_from_slice(if protocol == "tcp" { &TCP_RESET } else { &REJECT });
    rule
}

pub fn combine(first: io::Result<()>, second: io::Result<()>) -> io::Result<()> {
    match (first, second) {
        (Err(a), Err(b)) => Err(io::Error::other(format!("{a}\n{b}"))),
        (Err(error), _) | (_, Err(error)) => Err(error),
        (Ok(()), Ok(())) => Ok(()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;
    use std::collections::HashMap;

    #[test]
    fn hold_does_not_accumulate_rules_ahead_of_a_foreign_jump() {
        let inserted = std::cell::RefCell::new(Vec::new());
        let firewall = Firewall(|_: &str, args: &[&str]| match &args[4..] {
            ["-S", HOLD] => Ok(format!("-A {HOLD} -p tcp -m owner --uid-owner 10001 -j REJECT --reject-with tcp-reset\n-A {HOLD} -m owner --uid-owner 10001 -j REJECT --reject-with icmp-port-unreachable\n-A {HOLD} -j RETURN\n-A {HOLD} -m owner --uid-owner 10002 -j REJECT")),
            ["-S", "OUTPUT"] => Ok(HOLD_JUMP.into()),
            ["-I", HOLD, "1", rule @ ..] if rule.contains(&"10002") => {
                inserted.borrow_mut().push(rule.join(" "));
                Ok(String::new())
            }
            _ => panic!("unexpected duplicate: {args:?}"),
        });
        let uids = ["10001".to_owned(), "10002".to_owned()];
        firewall.hold_family("iptables", &hold_rules(&uids, false)).unwrap();
        // Inserted at the top in reverse, so the reset ends up first.
        assert_eq!(*inserted.borrow(), [
            "-m owner --uid-owner 10002 -j REJECT",
            "-p tcp -m owner --uid-owner 10002 -j REJECT --reject-with tcp-reset",
        ]);
        assert!(same_reject("-A MC_PRIVACY_HOLD -p tcp -m tcp --dport 53 -j REJECT",
            &["-p", "tcp", "--dport", "53", "-j", "REJECT"]));
        assert!(same_reject("-A MC_PRIVACY_HOLD -p tcp -m tcp --dport 53 -j REJECT --reject-with tcp-reset",
            &port_reject(&[], "tcp", "53")));
        assert!(!same_reject("-A MC_PRIVACY_HOLD -m owner --uid-owner 10001 -j REJECT",
            &owner_rejects("10001", false)[0]));
        // Either reject type blocks, in both directions.
        assert!(same_reject("-A MC_PRIVACY_HOLD -p tcp -m tcp --dport 853 -j REJECT --reject-with icmp6-port-unreachable",
            &port_reject(&[], "tcp", "853")));
        assert!(same_reject("-A MC_PRIVACY_HOLD -m owner --uid-owner 10001 -j REJECT --reject-with tcp-reset",
            &owner_rejects("10001", false)[1]));
        assert!(!same_reject("-A MC_PRIVACY_HOLD -p tcp -m owner --uid-owner 10001 -j REJECT --reject-with tcp-reset",
            &owner_rejects("10001", false)[1]));
    }

    #[test]
    fn tcp_gets_a_reset_ahead_of_the_plain_reject() {
        let uids = ["10001".to_owned(), "10002".to_owned()];
        for rules in [hold_rules(&uids, true), active_rules(&uids, true)] {
            for rule in &rules {
                let tcp = rule.windows(2).any(|pair| pair == ["-p", "tcp"]);
                assert_eq!(rule.ends_with(&TCP_RESET), tcp, "{rule:?}");
                assert!(tcp || rule.ends_with(&REJECT), "{rule:?}");
            }
            for uid in &uids {
                let owned = rules.iter().filter(|rule| rule.contains(&uid.as_str())).collect::<Vec<_>>();
                assert_eq!(owned.len(), 2);
                assert!(owned[0].ends_with(&TCP_RESET) && owned[1].ends_with(&REJECT));
            }
            for protocol in ["tcp", "udp"] {
                for port in ["53", "853"] {
                    assert!(rules.iter().any(|rule| rule.windows(4).any(|w| w == ["-p", protocol, "--dport", port])));
                }
            }
        }
        let active = active_rules(&uids, false);
        assert_eq!(active[0], ["-p", "tcp", "-m", "owner", "--uid-owner", "10001", "!", "-o", "minclash0",
            "-j", "REJECT", "--reject-with", "tcp-reset"]);
        assert_eq!(active[1], ["-m", "owner", "--uid-owner", "10001", "!", "-o", "minclash0", "-j", "REJECT"]);
        assert_eq!(active.len(), 4);
        assert!(hold_rules(&uids, false).iter().all(|rule| !rule.contains(&"minclash0")));
    }

    type Chains = RefCell<HashMap<(String, String), Vec<Vec<String>>>>;

    /// Enough of iptables for hold and activation. `-S` spells rules the way
    /// iptables does: implicit `-m tcp`, the default reject type, `-o` first.
    fn tables<'a>(chains: &'a Chains, fails: impl Fn(&[&str]) -> bool + 'a) -> impl Fn(&str, &[&str]) -> io::Result<String> + 'a {
        move |family: &str, args: &[&str]| {
            let args = &args[4..];
            if fails(args) { return Err(io::Error::other("simulated failure")); }
            let key = |chain: &str| (family.to_owned(), chain.to_owned());
            let owned = |rule: &[&str]| rule.iter().map(|arg| arg.to_string()).collect::<Vec<_>>();
            let mut chains = chains.borrow_mut();
            match args {
                ["-S", chain] => {
                    let rules = chains.get(&key(chain)).ok_or_else(|| io::Error::other("no chain"))?;
                    let mut text = format!("-N {chain}\n");
                    for rule in rules {
                        let mut rule = rule.clone();
                        if let Some(i) = rule.iter().position(|arg| arg == "-o") {
                            let out: Vec<_> = rule.drain(i - 1..=i + 1).collect();
                            rule.splice(0..0, out);
                        }
                        if let Some(i) = rule.iter().position(|arg| arg == "--dport") {
                            let protocol = rule[i - 1].clone();
                            rule.splice(i..i, ["-m".to_owned(), protocol]);
                        }
                        if rule.ends_with(&["-j".to_owned(), "REJECT".to_owned()]) {
                            let kind = if family == "iptables" { "icmp-port-unreachable" } else { "icmp6-port-unreachable" };
                            rule.extend(["--reject-with".to_owned(), kind.to_owned()]);
                        }
                        text.push_str(&format!("-A {chain} {}\n", rule.join(" ")));
                    }
                    Ok(text)
                }
                ["-N", chain] => { chains.insert(key(chain), Vec::new()); Ok(String::new()) }
                ["-F", chain] => { chains.get_mut(&key(chain)).ok_or_else(|| io::Error::other("no chain"))?.clear(); Ok(String::new()) }
                ["-A", chain, rule @ ..] => { chains.get_mut(&key(chain)).ok_or_else(|| io::Error::other("no chain"))?.push(owned(rule)); Ok(String::new()) }
                ["-I", chain, position, rule @ ..] => {
                    let rules = chains.get_mut(&key(chain)).ok_or_else(|| io::Error::other("no chain"))?;
                    rules.insert(position.parse::<usize>().unwrap() - 1, owned(rule));
                    Ok(String::new())
                }
                ["-C", chain, rule @ ..] => {
                    let found = chains.get(&key(chain)).is_some_and(|rules| rules.contains(&owned(rule)));
                    if found { Ok(String::new()) } else { Err(io::Error::other("missing rule")) }
                }
                ["-D", chain, rule @ ..] => {
                    let rules = chains.get_mut(&key(chain)).ok_or_else(|| io::Error::other("no chain"))?;
                    let index = rules.iter().position(|line| *line == owned(rule)).ok_or_else(|| io::Error::other("missing rule"))?;
                    rules.remove(index);
                    Ok(String::new())
                }
                _ => panic!("unexpected firewall operation: {args:?}"),
            }
        }
    }

    fn output(chains: &Chains, family: &str) -> Vec<String> {
        chains.borrow()[&(family.to_owned(), "OUTPUT".to_owned())].iter().map(|rule| rule.join(" ")).collect()
    }

    fn chain(chains: &Chains, family: &str, name: &str) -> Vec<String> {
        chains.borrow().get(&(family.to_owned(), name.to_owned())).map_or_else(Vec::new,
            |rules| rules.iter().map(|rule| rule.join(" ")).collect())
    }

    fn vendor_output() -> Chains {
        let chains = HashMap::new();
        let chains = RefCell::new(chains);
        for family in FAMILIES {
            chains.borrow_mut().insert((family.to_owned(), "OUTPUT".to_owned()), vec![vec!["-j".to_owned(), "oem_out".to_owned()]]);
        }
        chains
    }

    fn policy(uids: &[u32], strict_dns: bool) -> SavedPolicy {
        let apps = uids.iter().map(|uid| format!(r#"{{"package":"app.p{uid}","uid":{uid},"target":"P"}}"#)).collect::<Vec<_>>();
        serde_json::from_str(&format!(r#"{{"version":1,"apps":[{}],"strictDns":{strict_dns},"dnsProxy":"P","bootstrap":false}}"#,
            apps.join(","))).unwrap()
    }

    #[test]
    fn hold_then_activate_keeps_resets_first_and_releases_hold() {
        let chains = vendor_output();
        let firewall = Firewall(tables(&chains, |_| false));
        let (none, next) = (SavedPolicy::default(), policy(&[10001, 10002], true));
        firewall.hold(&none, &next, &[]).unwrap();
        let uids = ["10001".to_owned(), "10002".to_owned()];
        for family in FAMILIES {
            assert_eq!(output(&chains, family)[0], "-j MC_PRIVACY_HOLD");
            let hold = chain(&chains, family, HOLD);
            for uid in &uids {
                let reset = hold.iter().position(|rule| rule.contains(uid.as_str()) && rule.ends_with("tcp-reset")).unwrap();
                let plain = hold.iter().position(|rule| rule.contains(uid.as_str()) && rule.ends_with("-j REJECT")).unwrap();
                assert!(reset < plain, "{hold:?}");
            }
            assert_eq!(hold.len(), hold_rules(&uids, true).len());
        }
        let fingerprint = firewall.activate(&next).unwrap();
        assert_eq!(fingerprint, firewall.fingerprint(false).unwrap());
        let expected = active_rules(&uids, true).iter().map(|rule| rule.join(" ")).collect::<Vec<_>>();
        for family in FAMILIES {
            assert_eq!(output(&chains, family), ["-j MC_PRIVACY", "-j oem_out"]);
            assert!(chain(&chains, family, HOLD).is_empty());
            assert_eq!(chain(&chains, family, ACTIVE), expected);
        }
        // A second hold, as on the next switch, puts the same rules back without duplicates.
        firewall.hold(&next, &next, &[]).unwrap();
        firewall.hold(&next, &next, &[]).unwrap();
        assert_eq!(chain(&chains, "ip6tables", HOLD).len(), hold_rules(&uids, true).len());
    }

    #[test]
    fn older_hold_gets_resets_ahead_of_its_plain_rejects() {
        // Left by an older bootstrap helper that only had plain rejects.
        let chains = vendor_output();
        for family in FAMILIES {
            chains.borrow_mut().insert((family.to_owned(), HOLD.to_owned()),
                vec![owner_rejects("10001", false)[1].iter().map(|arg| arg.to_string()).collect()]);
            chains.borrow_mut().get_mut(&(family.to_owned(), "OUTPUT".to_owned())).unwrap()
                .insert(0, vec!["-j".to_owned(), HOLD.to_owned()]);
        }
        let firewall = Firewall(tables(&chains, |_| false));
        let next = policy(&[10001], true);
        firewall.hold(&next, &next, &[]).unwrap();
        for family in FAMILIES {
            let hold = chain(&chains, family, HOLD);
            assert_eq!(hold[0], owner_rejects("10001", false)[0].join(" "));
            assert_eq!(hold.last().unwrap(), &owner_rejects("10001", false)[1].join(" "));
            assert_eq!(hold.len(), 6);
            assert_eq!(output(&chains, family).iter().filter(|rule| rule.contains(HOLD)).count(), 1);
        }
    }

    #[test]
    fn a_failing_reset_still_leaves_every_plain_reject() {
        let chains = vendor_output();
        let firewall = Firewall(tables(&chains, |args| args.contains(&"tcp-reset")));
        let next = policy(&[10001, 10002], true);
        assert!(firewall.hold(&SavedPolicy::default(), &next, &[]).is_err());
        for family in FAMILIES {
            let hold = chain(&chains, family, HOLD);
            assert_eq!(hold, [
                "-m owner --uid-owner 10001 -j REJECT",
                "-m owner --uid-owner 10002 -j REJECT",
                "-p udp --dport 53 -j REJECT",
                "-p udp --dport 853 -j REJECT",
            ]);
            assert_eq!(output(&chains, family)[0], "-j MC_PRIVACY_HOLD");
        }
        assert!(firewall.activate(&next).is_err());
        assert_eq!(chain(&chains, "iptables", HOLD).len(), 4);
    }

    #[test]
    fn activation_never_flushes_when_ipv6_hold_has_lost_priority() {
        let firewall = Firewall(|family: &str, args: &[&str]| {
            assert_eq!(&args[4..], ["-S", "OUTPUT"]);
            Ok(if family == "iptables" { HOLD_JUMP.into() } else { ANCHOR_JUMP.into() })
        });
        assert!(firewall.activate(&SavedPolicy::default()).is_err());
    }

    #[test]
    fn partial_hold_still_attaches_blocks_and_checks_both_families() {
        let insertions = std::cell::RefCell::new(Vec::new());
        let firewall = Firewall(|family: &str, args: &[&str]| {
            match &args[4..] {
                ["-S", _] => Ok(String::new()),
                ["-C", HOLD, ..] => Err(io::Error::other("missing rule")),
                ["-I", HOLD, "1", rule @ ..] if rule.contains(&"110003") => {
                    if family == "iptables" { Err(io::Error::other("simulated v4 failure")) }
                    else { Ok(String::new()) }
                }
                ["-I", "OUTPUT", "1", "-j", HOLD] => {
                    insertions.borrow_mut().push(family.to_owned());
                    Ok(String::new())
                }
                _ => panic!("unexpected firewall operation: {args:?}"),
            }
        });
        let policy = SavedPolicy::default();
        assert!(firewall.hold(&policy, &policy, &[110003]).is_err());
        assert_eq!(*insertions.borrow(), FAMILIES);
    }
}
