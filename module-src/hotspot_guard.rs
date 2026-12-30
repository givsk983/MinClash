//! Fail-closed rules for tethered clients. They outlive the core, its TUN and
//! the takeover chain, and are recorded separately so that takeover cleanup
//! can never remove them. Rules match interface names and may precede a link.
use super::{Backend, Journal, Result, BOTH, FWD, devices, first};
use std::{fs, io};

const FORWARD: &str = "MINCLASH_GUARD_FWD";
const INPUT: &str = "MINCLASH_GUARD_IN";
const HOOKS: [(&str, &str); 2] = [("FORWARD", FORWARD), ("INPUT", INPUT)];
const NAMES: &str = "hotspot-guard-interfaces";
const STATE: &str = "hotspot-guard-state";

fn body(tun: &str, family: &str, list: &[String]) -> Vec<String> {
    let reject = if family == "-4" { "icmp-port-unreachable" } else { "icmp6-adm-prohibited" };
    let mut rules = Vec::new();
    for dev in list {
        rules.push(format!("-A {FORWARD} -i {dev} -o {tun} -j RETURN"));
        rules.push(format!("-A {FORWARD} -i {dev} -j REJECT --reject-with {reject}"));
        // Clients may query the phone itself, where dnsmasq would forward to the uplink.
        for protocol in ["udp", "tcp"] {
            rules.push(format!("-A {INPUT} -i {dev} -p {protocol} -m {protocol} --dport 53 -j REJECT --reject-with {reject}"));
        }
    }
    rules
}

fn hooks<'a>(rows: &'a str, parent: &str) -> Vec<&'a str> {
    let prefix = format!("-A {parent} ");
    rows.lines().filter(|row| row.starts_with(&prefix)).collect()
}

// The takeover chain must stay first or its own check would reinstall it on
// every pass. It only accepts TUN traffic, so the guard is safe behind it.
fn slot(rows: &str) -> usize { usize::from(first(rows, "FORWARD", FWD)) }

fn complete(tun: &str, rows: &str, family: &str, list: &[String]) -> bool {
    let mut have: Vec<_> = [FORWARD, INPUT].iter().flat_map(|chain| hooks(rows, chain)).collect();
    let want = body(tun, family, list);
    let mut want: Vec<_> = want.iter().map(String::as_str).collect();
    // Order matters within an interface only, which a stable per-chain listing keeps.
    let ordered = list.iter().all(|dev| {
        let pick = |rules: &[&str]| rules.iter().filter(|r| r.starts_with(&format!("-A {FORWARD} -i {dev} ")))
            .map(|r| r.to_string()).collect::<Vec<_>>();
        pick(&have) == pick(&want)
    });
    have.sort_unstable();
    want.sort_unstable();
    ordered && have == want && HOOKS.iter().all(|(parent, chain)| {
        let jump = format!("-A {parent} -j {chain}");
        let rules = hooks(rows, parent);
        let place = if *parent == "FORWARD" { slot(rows) } else { 0 };
        rules.iter().filter(|rule| **rule == jump).count() == 1 && rules.get(place) == Some(&jump.as_str())
    })
}

fn listing(b: &mut dyn Backend, family: &str) -> Result<String> {
    b.call("fw", family, &["-t", "filter", "-S"])
}

fn install(b: &mut dyn Backend, family: &str, list: &[String]) -> Result<()> {
    let rows = listing(b, family)?;
    let tun = b.target().tun;
    if complete(tun, &rows, family, list) { return Ok(()); }
    let mut text = format!("*filter\n:{FORWARD} - [0:0]\n:{INPUT} - [0:0]\n");
    for rule in body(tun, family, list) { text.push_str(&rule); text.push('\n'); }
    for (parent, chain) in HOOKS {
        let jump = format!("-A {parent} -j {chain}");
        for _ in hooks(&rows, parent).iter().filter(|rule| **rule == jump) {
            text.push_str(&format!("-D {parent} -j {chain}\n"));
        }
        let place = if parent == "FORWARD" { slot(&rows) } else { 0 };
        text.push_str(&format!("-I {parent} {} -j {chain}\n", place + 1));
    }
    text.push_str("COMMIT\n");
    // One commit replaces the whole set, leaving no gap between old and new rules.
    b.commit(family, &text)?;
    if complete(tun, &listing(b, family)?, family, list) { Ok(()) } else { Err(()) }
}

fn remove(b: &mut dyn Backend, family: &str) -> Result<()> {
    let rows = listing(b, family)?;
    for (parent, chain) in HOOKS {
        let jump = format!("-A {parent} -j {chain}");
        for _ in hooks(&rows, parent).iter().filter(|rule| **rule == jump) {
            b.call("fw", family, &["-t", "filter", "-D", parent, "-j", chain])?;
        }
        if rows.lines().any(|row| row.split_ascii_whitespace().eq(["-N", chain])) {
            b.call("fw", family, &["-t", "filter", "-F", chain])?;
            b.call("fw", family, &["-t", "filter", "-X", chain])?;
        }
    }
    Ok(())
}

// Replies to other tethered clients enter through the uplink. A name that
// carries a default route must therefore never be guarded.
fn uplinks(b: &mut dyn Backend) -> Result<Vec<String>> {
    let mut found = Vec::new();
    for family in BOTH {
        let rows = b.call("ip", family, &["route", "show", "table", "all", "default"])?;
        for row in rows.lines() {
            let fields: Vec<_> = row.split_ascii_whitespace().collect();
            for pair in fields.windows(2) {
                if pair[0] == "dev" { found.push(pair[1].to_owned()); }
            }
        }
    }
    Ok(found)
}

// Known names stay guarded while tethering is closed, so the next session is
// covered before its first packet. `input` adds downstreams seen just now.
pub(super) fn ensure(b: &mut dyn Backend, journal: &Journal, input: &str) -> Result<String> {
    let saved = journal.read(NAMES)?;
    let mut list: Vec<String> = Vec::new();
    if input != "-" { list.extend(devices(input)?.into_iter().map(str::to_owned)); }
    // A damaged record only loses early coverage. It must not block new names.
    for name in devices(&saved).unwrap_or_default() {
        if !list.iter().any(|known| known == name) { list.push(name.to_owned()); }
    }
    if list.is_empty() { return report(journal, "waiting"); }
    let uplinks = uplinks(b)?;
    let active: Vec<_> = list.iter().filter(|name| !uplinks.contains(name)).cloned().collect();
    let names = list.join("\n");
    if names != saved { journal.save(NAMES, &names)?; }
    let mut ready = 0;
    for family in BOTH {
        let done = if active.is_empty() { remove(b, family) } else { install(b, family, &active) };
        ready += usize::from(done.is_ok());
    }
    report(journal, match ready {
        2 if active.is_empty() => "waiting",
        2 => "ready",
        1 => "partial",
        _ => "error",
    })
}

pub(super) fn clear(b: &mut dyn Backend, journal: &Journal) -> Result<String> {
    let mut failed = false;
    for family in BOTH { failed |= remove(b, family).is_err(); }
    if failed {
        report(journal, "error")?;
        return Err(());
    }
    for name in [NAMES, STATE] {
        match fs::remove_file(journal.dir.join(name)) {
            Ok(()) => {}
            Err(e) if e.kind() == io::ErrorKind::NotFound => {}
            Err(_) => return Err(()),
        }
    }
    Ok("off".into())
}

fn report(journal: &Journal, state: &str) -> Result<String> {
    let line = format!("{} {state}", journal.boot);
    if journal.read(STATE)? != line { journal.save(STATE, &line)?; }
    Ok(state.into())
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::BTreeMap;
    use std::path::{Path, PathBuf};

    // A small filter table which applies commands and atomic commits.
    #[derive(Default)]
    struct Table { rules: BTreeMap<&'static str, Vec<(String, Vec<String>)>>, uplink: String, fail: String, commits: usize }
    impl Table {
        fn new() -> Self {
            let base = || vec![("INPUT".into(), vec!["-j fw_INPUT".into()]),
                ("FORWARD".into(), vec!["-j oem_fwd".into(), "-j tetherctrl_FORWARD".into()])];
            Self { rules: BOTH.map(|f| (f, base())).into(), uplink: "wlan0".into(), ..Default::default() }
        }
        fn chain(&mut self, family: &str, name: &str) -> &mut Vec<String> {
            &mut self.rules.get_mut(family).unwrap().iter_mut().find(|c| c.0 == name).unwrap().1
        }
        fn apply(&mut self, family: &str, args: &[&str]) {
            let rest = |n: usize| args[n..].join(" ");
            match args[0] {
                "-A" => { let r = rest(2); self.chain(family, args[1]).push(r); }
                "-I" => { let r = rest(3); let at = args[2].parse::<usize>().unwrap() - 1;
                    self.chain(family, args[1]).insert(at, r); }
                "-D" => { let r = rest(2); let c = self.chain(family, args[1]);
                    let at = c.iter().position(|x| *x == r).unwrap(); c.remove(at); }
                "-F" => self.chain(family, args[1]).clear(),
                "-X" => { assert!(self.chain(family, args[1]).is_empty());
                    self.rules.get_mut(family).unwrap().retain(|c| c.0 != args[1]); }
                other => panic!("{other}"),
            }
        }
    }
    impl Backend for Table {
        fn call(&mut self, tool: &str, family: &str, args: &[&str]) -> Result<String> {
            if !self.fail.is_empty() && format!("{tool} {family}") == self.fail { return Err(()); }
            if tool == "ip" { return Ok(format!("default via 192.0.2.1 dev {} table 1030\n", self.uplink)); }
            assert_eq!(args[..2], ["-t", "filter"]);
            if args[2] == "-S" {
                let mut out = String::new();
                for (name, _) in &self.rules[family] {
                    out += &if matches!(name.as_str(), "INPUT" | "FORWARD") { format!("-P {name} ACCEPT\n") } else { format!("-N {name}\n") };
                }
                for (name, rules) in &self.rules[family] {
                    for rule in rules { out += &format!("-A {name} {rule}\n"); }
                }
                return Ok(out);
            }
            self.apply(family, &args[2..]);
            Ok(String::new())
        }
        fn commit(&mut self, family: &str, text: &str) -> Result<()> {
            if self.fail == format!("commit {family}") { return Err(()); }
            self.commits += 1;
            for line in text.lines().filter(|line| !matches!(*line, "*filter" | "COMMIT")) {
                if let Some(chain) = line.strip_prefix(':') {
                    let name = chain.split(' ').next().unwrap();
                    let chains = self.rules.get_mut(family).unwrap();
                    chains.retain(|c| c.0 != name);
                    chains.push((name.into(), Vec::new()));
                } else { self.apply(family, &line.split(' ').collect::<Vec<_>>()); }
            }
            Ok(())
        }
    }
    struct Dir(PathBuf);
    impl Dir {
        fn new(name: &str) -> Self {
            let path = std::env::temp_dir().join(format!("minclash-guard-{name}-{}", std::process::id()));
            fs::create_dir(&path).unwrap();
            Self(path)
        }
        fn journal(&self) -> Journal<'_> { Journal { dir: Path::new(&self.0), boot: "boot-a" } }
    }
    impl Drop for Dir { fn drop(&mut self) { let _ = fs::remove_dir_all(&self.0); } }

    #[test]
    fn only_tun_forwarding_survives_and_clear_restores_the_table() {
        let (dir, mut t) = (Dir::new("basic"), Table::new());
        let j = dir.journal();
        assert_eq!(ensure(&mut t, &j, "-").as_deref(), Ok("waiting"));
        assert_eq!(t.commits, 0);
        assert_eq!(ensure(&mut t, &j, "ap0").as_deref(), Ok("ready"));
        for family in BOTH {
            assert_eq!(t.chain(family, "FORWARD")[0], format!("-j {FORWARD}"));
            assert_eq!(t.chain(family, "INPUT")[0], format!("-j {INPUT}"));
            assert_eq!(t.chain(family, FORWARD)[0], "-i ap0 -o minclash0 -j RETURN");
            assert!(t.chain(family, FORWARD)[1].starts_with("-i ap0 -j REJECT"));
            assert_eq!(t.chain(family, INPUT).len(), 2);
        }
        // A healthy pass is read-only, and names survive a closed hotspot.
        assert_eq!(ensure(&mut t, &j, "-").as_deref(), Ok("ready"));
        assert_eq!(t.commits, 2);
        assert_eq!(ensure(&mut t, &j, "rndis0").as_deref(), Ok("ready"));
        assert_eq!(j.read(NAMES).unwrap(), "rndis0\nap0");
        assert_eq!(clear(&mut t, &j).as_deref(), Ok("off"));
        assert_eq!(t.rules, Table::new().rules);
        assert_eq!(fs::read_dir(&dir.0).unwrap().count(), 0);
        assert_eq!(clear(&mut t, &j).as_deref(), Ok("off"));
    }
    #[test]
    fn takeover_may_come_and_go_without_moving_the_guard() {
        let (dir, mut t) = (Dir::new("order"), Table::new());
        let j = dir.journal();
        t.chain("-4", "FORWARD").insert(0, format!("-j {FWD}"));
        ensure(&mut t, &j, "ap0").unwrap();
        assert_eq!(t.chain("-4", "FORWARD")[..2], [format!("-j {FWD}"), format!("-j {FORWARD}")]);
        let commits = t.commits;
        t.chain("-4", "FORWARD").remove(0);
        ensure(&mut t, &j, "ap0").unwrap();
        t.chain("-4", "FORWARD").insert(0, format!("-j {FWD}"));
        ensure(&mut t, &j, "ap0").unwrap();
        assert_eq!(t.commits, commits);
    }
    #[test]
    fn damage_is_repaired_once() {
        let (dir, mut t) = (Dir::new("repair"), Table::new());
        let j = dir.journal();
        ensure(&mut t, &j, "ap0").unwrap();
        let good = t.rules.clone();
        let damage: [fn(&mut Table); 5] = [
            |t| t.chain("-4", "FORWARD").insert(0, "-j ACCEPT".into()),
            |t| { t.chain("-4", "INPUT").remove(0); },
            |t| { t.chain("-4", FORWARD).pop(); },
            |t| t.chain("-4", FORWARD).swap(0, 1),
            |t| t.chain("-4", "FORWARD").push(format!("-j {FORWARD}")),
        ];
        for hurt in damage {
            t.rules = good.clone();
            hurt(&mut t);
            let commits = t.commits;
            assert_eq!(ensure(&mut t, &j, "-").as_deref(), Ok("ready"));
            assert_eq!(t.commits, commits + 1);
            assert_eq!(t.chain("-4", "FORWARD")[0], format!("-j {FORWARD}"));
        }
    }
    #[test]
    fn one_family_is_kept_and_failures_are_reported() {
        let (dir, mut t) = (Dir::new("family"), Table::new());
        let j = dir.journal();
        t.fail = "commit -6".into();
        assert_eq!(ensure(&mut t, &j, "ap0").as_deref(), Ok("partial"));
        assert_eq!(t.chain("-4", "FORWARD")[0], format!("-j {FORWARD}"));
        assert_eq!(j.read(STATE).unwrap(), "boot-a partial");
        t.fail = "fw -4".into();
        assert!(clear(&mut t, &j).is_err());
        assert_eq!(j.read(NAMES).unwrap(), "ap0");
        // An unreadable route table must not be mistaken for a safe name.
        t.fail = "ip -4".into();
        assert!(ensure(&mut t, &j, "ap1").is_err());
        t.fail.clear();
        clear(&mut t, &j).unwrap();
    }
    #[test]
    fn uplinks_and_invalid_names_are_never_guarded() {
        let (dir, mut t) = (Dir::new("uplink"), Table::new());
        let j = dir.journal();
        for bad in ["", "lo", "minclash0", "ap0\n-x"] { assert!(ensure(&mut t, &j, bad).is_err()); }
        assert_eq!(ensure(&mut t, &j, "ap0\nwlan2").as_deref(), Ok("ready"));
        // The same name may later serve as the uplink, then as a hotspot again.
        t.uplink = "wlan2".into();
        ensure(&mut t, &j, "-").unwrap();
        assert!(!t.chain("-4", FORWARD).iter().any(|r| r.contains("wlan2")));
        t.uplink = "wlan0".into();
        ensure(&mut t, &j, "-").unwrap();
        assert!(t.chain("-4", FORWARD).iter().any(|r| r.contains("wlan2")));
        fs::write(dir.0.join(NAMES), "ap0\nap0\n").unwrap();
        assert_eq!(ensure(&mut t, &j, "ap1").as_deref(), Ok("ready"));
    }
}
