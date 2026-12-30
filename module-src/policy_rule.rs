//! Closed set of policy rules owned by MinClash. No priority-only deletes.
use std::collections::BTreeMap;
use super::{attributes, word, IPV4, IPV6, NEW_RULE};

#[derive(Default, Debug, PartialEq)]
pub(super) struct Rule {
    family: u8,
    prefix: [u8; 3],
    pub(super) priority: u32,
    action: u8,
    flags: u32,
    pub(super) table: u32,
    attrs: BTreeMap<u16, Vec<u8>>,
}

fn targets() -> impl Iterator<Item = &'static super::super::target::Target> {
    super::super::target::ALL.into_iter()
}

impl Rule {
    fn input(&mut self, name: &str) {
        self.attrs.insert(3, [name.as_bytes(), &[0]].concat());
    }

    fn jump(&mut self) {
        self.action = 2;
        self.attrs.insert(4, 8810u32.to_ne_bytes().to_vec());
    }

    pub(super) fn parse(family: &str, args: &[&str]) -> Option<Self> {
        let ["pref", slot, rest @ ..] = args else { return None };
        let mut rule = Self {
            family: match family { "-4" => IPV4, "-6" => IPV6, _ => return None },
            priority: slot.parse().ok()?,
            action: 1,
            ..Default::default()
        };
        match (*slot, rest) {
            ("8810", ["nop"]) => rule.action = 3,
            ("8800", ["fwmark", "0x1000000/0x1000000", "goto", "8810"]) => {
                rule.jump();
                for kind in [10, 16] {
                    rule.attrs.insert(kind, 0x1000000u32.to_ne_bytes().to_vec());
                }
            }
            ("8801" | "8802", ["iif", "lo", "lookup", "20882"]) => {
                rule.table = 20882;
                rule.input("lo");
            }
            ("8799", ["not", "iif", "lo", "goto", "8810"]) => {
                rule.flags = 2;
                rule.input("lo");
                rule.jump();
            }
            ("8795" | "8801", ["iif", "lo", "uidrange", range, "goto", "8810"]) => {
                let (a, b) = range.split_once('-')?;
                if a != b || !match *slot {
                    "8795" => a == "1052",
                    _ => super::super::journal::valid_uid(a),
                } { return None; }
                let id = a.parse::<u32>().ok()?.to_ne_bytes();
                rule.attrs.insert(20, [id, id].concat());
                rule.input("lo");
                rule.jump();
            }
            ("8796", ["iif", tun, "lookup", "97"]) if targets().any(|t| t.tun == *tun) => {
                rule.table = 97;
                rule.input(tun);
            }
            ("8797" | "8798", ["iif", dev, "lookup", table]) => {
                if dev.len() > 15 || !super::super::hotspot::valid_device(dev, "minclash0") {
                    return None;
                }
                rule.table = match (*slot, *table) {
                    ("8797", "97") => 97,
                    ("8798", table) => targets().find(|t| t.table == table)?.table_id,
                    _ => return None,
                };
                rule.input(dev);
            }
            _ => return None,
        }
        Some(rule)
    }

    pub(super) fn request(&self, op: &str) -> Option<Vec<u8>> {
        let (kind, flags) = match op {
            "add" => (NEW_RULE, 0x605u16), // REQUEST | ACK | CREATE | EXCL
            "del" => (NEW_RULE + 1, 5),
            _ => return None,
        };
        let mut msg = vec![0; 28];
        msg[4..6].copy_from_slice(&kind.to_ne_bytes());
        msg[6..8].copy_from_slice(&flags.to_ne_bytes());
        msg[8..12].copy_from_slice(&1u32.to_ne_bytes());
        msg[16] = self.family;
        msg[20] = u8::try_from(self.table).unwrap_or(0);
        msg[23] = self.action;
        msg[24..28].copy_from_slice(&self.flags.to_ne_bytes());
        let mut attr = |kind: u16, value: &[u8]| {
            msg.extend_from_slice(&(4 + value.len() as u16).to_ne_bytes());
            msg.extend_from_slice(&kind.to_ne_bytes());
            msg.extend_from_slice(value);
            msg.resize(msg.len().next_multiple_of(4), 0);
        };
        attr(6, &self.priority.to_ne_bytes());
        if self.table > 255 { attr(15, &self.table.to_ne_bytes()); }
        for (&kind, value) in &self.attrs { attr(kind, value); }
        let size = msg.len() as u32;
        msg[..4].copy_from_slice(&size.to_ne_bytes());
        Some(msg)
    }

    // Kernel delete requests may treat missing selectors as wildcards.
    // Refuse a broader delete if a foreign rule could also match it.
    pub(super) fn decode(data: &[u8]) -> Option<Self> {
        let hdr = data.get(..12)?;
        let mut seen = Self {
            family: hdr[0], action: hdr[7], table: hdr[4].into(),
            prefix: hdr[1..4].try_into().ok()?,
            flags: word(&hdr[8..])? & !(4 | 8), // unresolved goto / detached input
            ..Default::default()
        };
        attributes(&data[12..], |kind, value| {
            match kind {
                6 => seen.priority = word(value)?,
                15 => seen.table = word(value)?,
                13 | 14 if word(value)? == u32::MAX => {}
                18 | 21 => {} // padding and origin protocol
                _ => { if seen.attrs.insert(kind, value.to_vec()).is_some() { return None; } }
            }
            Some(())
        })?;
        Some(seen)
    }

    pub(super) fn inspect(&self, seen: &Self, found: &mut bool) -> Option<()> {
        if self.family != seen.family || self.priority != seen.priority || self.action != seen.action ||
            self.table != seen.table || self.attrs.iter().any(|(k,v)| seen.attrs.get(k) != Some(v)) {
            return Some(());
        }
        if self != seen { return None; }
        *found = true;
        Some(())
    }
}

pub(super) fn delete_counts(targets: &[Rule], seen: &[Rule]) -> Option<Vec<usize>> {
    let mut counts = vec![0; targets.len()];
    for current in seen {
        for (rule, found) in targets.iter().zip(&mut counts) {
            let mut exact = false;
            rule.inspect(current, &mut exact)?;
            if exact { *found += 1; }
        }
    }
    Some(counts)
}

pub(super) fn named(family: &str, name: &str) -> Option<Rule> {
    match name {
        "end" => Rule::parse(family, &["pref", "8810", "nop"]),
        "bypass" => Rule::parse(family, &["pref", "8800", "fwmark", "0x1000000/0x1000000", "goto", "8810"]),
        "capture" | "capture-game" => {
            let slot = if name == "capture" { "8801" } else { "8802" };
            Rule::parse(family, &["pref", slot, "iif", "lo", "lookup", "20882"])
        }
        uid => Rule::parse(family, &["pref", "8801", "iif", "lo", "uidrange",
            &format!("{uid}-{uid}"), "goto", "8810"]),
    }
}

// The bitmap indexes only the authorized list. Validate the entire batch
// before opening a socket, including the last UID of the second family.
pub(super) fn games(family: &str, ids: &str, bits: Option<&str>, rules: &mut Vec<Rule>) -> Option<()> {
    let mut seen = std::collections::BTreeSet::new();
    for (i, uid) in ids.split_ascii_whitespace().enumerate() {
        if i >= 128 || !super::super::journal::valid_uid(uid) || !seen.insert(uid) { return None; }
        if let Some(bits) = bits {
            match bits.as_bytes().get(i)? {
                b'0' => continue,
                b'1' => {}
                _ => return None,
            }
        }
        rules.push(named(family, uid)?);
    }
    if bits.is_some_and(|s| s.len() != seen.len()) { return None; }
    Some(())
}

pub(super) fn batch(args: &[&str]) -> Option<(&'static str, Vec<Rule>)> {
    let mut rules = Vec::new();
    let op = match args {
        [name, op @ ("add" | "del"), family @ ("-4" | "-6"), input] if targets().any(|t| t.batch == *name) => {
            let target = targets().find(|t| t.batch == *name)?;
            let devices = super::super::firewall::devices(input).ok()?;
            for (slot, dev, table) in super::super::firewall::selectors(target, &devices) {
                rules.push(Rule::parse(family, &["pref", slot, "iif", dev, "lookup", table])?);
            }
            if *op == "del" { rules.reverse(); "del" } else { "add" }
        }
        ["game", op @ ("add" | "del"), ids] => {
            for family in ["-4", "-6"] { games(family, ids, None, &mut rules)?; }
            if rules.is_empty() { return None; }
            if *op == "add" { "add" } else { "del" }
        }
        ["repair", family @ ("-4" | "-6"), plan, slot @ ("8801" | "8802"), ids, bits] => {
            if plan.len() != 3 || !plan.bytes().all(|b| matches!(b, b'0' | b'1')) ||
                (*slot == "8801" && !ids.is_empty()) { return None; }
            let mask = plan.as_bytes();
            if mask[0] == b'1' { rules.push(named(family, "end")?); }
            if mask[1] == b'1' { rules.push(named(family, "bypass")?); }
            games(family, ids, Some(bits), &mut rules)?;
            if mask[2] == b'1' {
                rules.push(named(family, if *slot == "8801" { "capture" } else { "capture-game" })?);
            }
            "add"
        }
        ["undo", dir, boot] => {
            let plan = super::super::journal::cleanup_plan(dir.as_ref(), boot)?;
            for row in plan.lines().skip(1) {
                let (family, name) = row.split_once(' ')?;
                rules.push(named(family, name)?);
            }
            "del"
        }
        _ => return None,
    };
    Some((op, rules))
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn hotspot_batch_unwinds_in_reverse_order() {
        let (_, mut add) = batch(&["hotspot", "add", "-6", "ap0\nwlan1"]).unwrap();
        let (_, del) = batch(&["hotspot", "del", "-6", "ap0\nwlan1"]).unwrap();
        assert_eq!(add.iter().map(|r| r.priority).collect::<Vec<_>>(), [8796,8797,8798,8797,8798]);
        add.reverse();
        assert_eq!(add, del);
        assert!(batch(&["hotspot", "add", "-6", "ap0\nlo"]).is_none());
    }
    #[test]
    fn ordered_batch_and_selected_repairs() {
        let (_, full) = batch(&["game", "add", "10361 10236"]).unwrap();
        assert_eq!(full.len(), 4);
        assert_eq!(full[0], named("-4", "10361").unwrap());
        assert_eq!(full[3], named("-6", "10236").unwrap());
        let (_, repair) = batch(&["repair", "-6", "111", "8802", "10361 10236", "01"]).unwrap();
        assert_eq!(repair, ["end", "bypass", "10236", "capture-game"].map(|name| named("-6", name).unwrap()));
        for bad in ["1", "010", "blocked", "0x"] {
            assert!(batch(&["repair", "-6", "111", "8802", "10361 10236", bad]).is_none());
        }
        for bad in ["", "10000 10000", "10361 999", "10000 end"] {
            assert!(batch(&["game", "add", bad]).is_none());
        }
    }
    #[test]
    fn allow_only_known_policy_shapes() {
        for bad in ["pref 8801", "pref 8802 iif lo lookup 97", "pref 8797 iif lo lookup 97",
            "pref 8801 iif lo uidrange 10000-10001 goto 8810", "pref 8795 iif lo uidrange 10000-10000 goto 8810",
            "pref 8810 lookup main", "pref 8798 iif ../bad lookup 20882"] {
            assert!(Rule::parse("-4", &bad.split_whitespace().collect::<Vec<_>>()).is_none());
        }
    }

    #[test]
    fn round_trip_exact_inverse_and_refuse_extra_selectors() {
        for family in ["-4","-6"] {
            for args in ["pref 8810 nop", "pref 8800 fwmark 0x1000000/0x1000000 goto 8810",
                "pref 8799 not iif lo goto 8810", "pref 8801 iif lo uidrange 10000-10000 goto 8810",
                "pref 8797 iif ap0 lookup 97", "pref 8802 iif lo lookup 20882"] {
                let rule = Rule::parse(family, &args.split_whitespace().collect::<Vec<_>>()).unwrap();
                let add = rule.request("add").unwrap();
                let del = rule.request("del").unwrap();
                assert_eq!(super::super::half(&del[4..]), 33);
                assert_eq!(&add[16..], &del[16..]);
                let mut found = false;
                rule.inspect(&Rule::decode(&add[16..]).unwrap(), &mut found).unwrap();
                assert!(found);
                let mut foreign = add[16..].to_vec();
                foreign.extend_from_slice(&[8, 0, 17, 0, b'a', b'p', b'0', 0]);
                assert!(rule.inspect(&Rule::decode(&foreign).unwrap(), &mut false).is_none());
            }
        }
    }

    #[test]
    fn single_template_counts_exact_duplicates_without_squaring() {
        for family in ["-4", "-6"] {
            let af = if family == "-4" { IPV4 } else { IPV6 };
            for (slot, args) in [
                (8795u32, ["pref", "8795", "iif", "lo", "uidrange", "1052-1052", "goto", "8810"].as_slice()),
                (8799u32, ["pref", "8799", "not", "iif", "lo", "goto", "8810"].as_slice()),
            ] {
                let target = Rule::parse(family, args).unwrap();
                let encoded = target.request("add").unwrap()[16..].to_vec();
                let mut same_pref_other = vec![af, 0, 0, 0, 0, 0, 0, 1, 0, 0, 0, 0];
                same_pref_other.extend_from_slice(&[8, 0, 6, 0]);
                same_pref_other.extend_from_slice(&slot.to_ne_bytes());
                same_pref_other.extend_from_slice(&[8, 0, 15, 0]);
                same_pref_other.extend_from_slice(&7777u32.to_ne_bytes());
                let other = Rule::decode(&same_pref_other).unwrap();
                for n in [0usize, 1, 2, 8, 9] {
                    let mut seen: Vec<Rule> = (0..n).map(|_| Rule::decode(&encoded).unwrap()).collect();
                    seen.push(Rule::decode(&same_pref_other).unwrap());
                    assert_eq!(delete_counts(std::slice::from_ref(&target), &seen), Some(vec![n]));
                }
                assert_eq!(delete_counts(std::slice::from_ref(&target), &[other]), Some(vec![0]));
                let mut extra_selector = encoded;
                extra_selector.extend_from_slice(&[8, 0, 17, 0, b'a', b'p', b'0', 0]);
                assert_eq!(
                    delete_counts(std::slice::from_ref(&target), &[Rule::decode(&extra_selector).unwrap()]),
                    None
                );
            }
        }
    }
}
