//! Dedicated TUN table and policy ownership. Never infer ownership from a
//! priority alone or use a partially received dump for a repair.
use super::{attributes, policy::{self, Rule}, word, IPV4, IPV6};
#[cfg(any(target_os = "android", target_os = "linux"))]
use super::{socket, NEW_LINK, NEW_ROUTE, NEW_RULE};

fn af(family: &str) -> Option<u8> {
    match family { "-4" => Some(IPV4), "-6" => Some(IPV6), _ => None }
}

struct Route<'a> {
    table: u32,
    dst: Option<&'a [u8]>,
    bits: u8,
    output: Option<u32>,
    direct: bool,
}

impl<'a> Route<'a> {
    fn decode(data: &'a [u8]) -> Option<Self> {
        let h = data.get(..12)?;
        let size = match h[0] { IPV4 => 4, IPV6 => 16, _ => return None };
        let mut row = Self {
            table: h[4].into(), dst: None, bits: h[1], output: None,
            direct: h[2] == 0 && h[3] == 0 && h[5] == 3 && h[7] == 1 && word(&h[8..])? & 0x210 == 0,
        };
        attributes(&data[12..], |kind, val| {
            match kind {
                1 => {
                    if val.len() != size || row.dst.is_some() { return None; }
                    row.dst = Some(val);
                }
                4 => row.output = Some(word(val)?),
                6 if word(val)? != if h[0] == IPV6 { 1024 } else { 0 } => row.direct = false,
                15 => row.table = word(val)?,
                2 | 5 | 9 | 18 | 22 | 30 => row.direct = false,
                _ => {}
            }
            Some(())
        })?;
        (usize::from(row.bits) <= size * 8 && (row.bits == 0 || row.dst.is_some())).then_some(row)
    }

    fn covers(&self, addr: &[u8]) -> bool {
        if self.bits == 0 { return true; }
        let dst = self.dst.unwrap();
        let n = usize::from(self.bits / 8);
        let rem = self.bits % 8;
        dst[..n] == addr[..n] && (rem == 0 || (dst[n] ^ addr[n]) >> (8-rem) == 0)
    }

    fn dedicated_default(&self) -> bool {
        self.table == 20882 && self.direct && self.bits == 0 && self.output.is_some_and(|i| i != 0)
    }

    fn tun(&self, index: u32) -> bool {
        self.dedicated_default() && self.output == Some(index)
    }
}

// Check the same route identity on the resident fast path. The uplink
// parser resolves the output index to the interface name separately.
pub(super) fn observe_table(data: &[u8], present: &mut bool) -> Option<()> {
    let row = Route::decode(data)?;
    if row.table == 20882 {
        if *present || !row.dedicated_default() { return None; }
        *present = true;
    }
    Some(())
}

fn reserved(rule: &Rule) -> bool { (8800..=8810).contains(&rule.priority) }

fn missing(expected: Vec<Rule>, seen: &[Rule]) -> Option<Vec<Rule>> {
    let mut pending = expected;
    for rule in seen {
        let i = pending.iter().position(|r| r == rule)?;
        pending.remove(i);
    }
    Some(pending)
}

fn repair(family: &str, ids: &str, game: bool, seen: &[Rule]) -> Option<(String, Vec<Rule>)> {
    let mut expected = vec![policy::named(family, "end")?, policy::named(family, "bypass")?];
    policy::games(family, ids, None, &mut expected)?;
    if !game && !ids.is_empty() { return None; }
    let capture = if !game { "capture" } else { "capture-game" };
    expected.push(policy::named(family, capture)?);
    let pending = missing(expected, seen)?;
    let mut bits = String::new();
    for priority in [8810, 8800, if !game {8801} else {8802}] {
        bits.push(if pending.iter().any(|r| r.priority == priority) {'1'} else {'0'});
    }
    Some((bits, pending))
}

#[cfg(any(target_os = "android", target_os = "linux"))]
mod native {
    use super::*;
    use super::super::super::{journal, target::Target};

    fn rules(family: &str, select: impl Fn(&Rule) -> bool) -> Option<Vec<Rule>> {
        let mut list = Vec::new();
        socket::rows(NEW_RULE, af(family)?, &mut |body| {
            let r = Rule::decode(body)?;
            if select(&r) { list.push(r); }
            Some(())
        })?;
        Some(list)
    }

    fn routes(family: &str, mut visit: impl FnMut(Route)) -> Option<()> {
        socket::rows(NEW_ROUTE, af(family)?, &mut |body| {
            visit(Route::decode(body)?);
            Some(())
        })
    }

    pub(crate) fn destination_free(family: &str, addr: &str) -> Option<bool> {
        let bytes = match (af(family)?, addr.parse().ok()?) {
            (IPV4, std::net::IpAddr::V4(a)) => a.octets().to_vec(),
            (IPV6, std::net::IpAddr::V6(a)) => a.octets().to_vec(),
            _ => return None,
        };
        let mut free = true;
        routes(family, |r| {
            if matches!(r.table, 97 | 255) && r.covers(&bytes) { free = false; }
        })?;
        Some(free)
    }

    pub(in super::super::super) fn hotspot_rules(target: &Target, family: &str, devices: Option<&str>) -> Option<bool> {
        let rows = rules(family, |r| (8796..=8798).contains(&r.priority))?;
        let Some(list) = devices else { return Some(rows.is_empty()) };
        let (_, expected) = policy::batch(&[target.batch, "add", family, list])?;
        Some(missing(expected, &rows).is_some_and(|v| v.is_empty()))
    }

    fn table(family: &str, index: u32) -> Option<(usize, usize)> {
        let (mut total, mut owned) = (0, 0);
        routes(family, |r| {
            if r.table == 20882 { total += 1; }
            if r.tun(index) { owned += 1; }
        })?;
        Some((total, owned))
    }

    // Read IFF_UP in the calling network namespace. A sysfs mount can
    // belong to a different namespace, especially during isolated tests.
    fn link_up(index: u32) -> Option<bool> {
        let mut up = false;
        socket::rows(NEW_LINK, 0, &mut |body| {
            let hdr = body.get(..16)?;
            if word(&hdr[4..8])? == index && word(&hdr[8..12])? & 1 != 0 {
                attributes(&body[16..], |kind, value| {
                    if kind == 3 && value == b"minclash0\0" { up = true; }
                    Some(())
                })?;
            }
            Some(())
        })?;
        Some(up)
    }

    fn change(family: &str, op: &str, index: u32) -> Option<()> {
        if socket::tun_index() != index { return None; }
        (socket::change_default(family, op, index)? == "applied").then_some(())
    }

    fn sync(dir: &str, boot: &str, ids: &str, mode: &str, game: bool, index: u32) -> Option<String> {
        if index == 0 || !matches!(mode, "4" | "46" | "offline") { return None; }
        if !link_up(index)? { return None; }
        // The game list must already be authorized and journaled by prepare_game.
        if !ids.is_empty() {
            let saved = journal::cleanup_plan(dir.as_ref(), boot)?;
            for id in ids.split_ascii_whitespace() {
                for family in ["-4", "-6"] {
                    let key = format!("{family} {id}");
                    if !saved.lines().any(|line| line == key) { return None; }
                }
            }
        }
        for family in ["-4", "-6"] {
            // Keep the existing IPv6 capture across loss of both uplinks.
            // Do not install a new route or treat the network as online.
            if family == "-6" && mode == "offline" { break; }
            if family == "-6" && mode == "4" {
                // An inactive family must never interrupt working IPv4.
                return Some(match table(family, index) {
                    Some((_, 0)) => "applied",
                    Some((1, 1)) if change(family, "del", index).is_some() => "applied",
                    _ => "pending",
                }.into());
            }
            let rows = rules(family, reserved)?;
            let (bits, plan) = repair(family, ids, game, &rows)?;
            let state = table(family, index)?;
            if !matches!(state, (0, 0) | (1, 1)) { return None; }
            if !plan.is_empty() {
                let slot = if !game { "8801" } else { "8802" };
                journal::record(dir.as_ref(), boot, &[family, &bits, slot])?;
                if socket::apply("add", &plan)? != "applied" { return None; }
            }
            if state.0 == 0 { change(family, "add", index)?; }
        }
        Some("applied".into())
    }

    // Pre-journal Rust sessions have only a boot marker. Never issue a
    // priority-only delete, even if an unknown selector blocks reuse.
    fn legacy() -> Option<bool> {
        let mut undo = Vec::new();
        for family in ["-6", "-4"] {
            let rows = rules(family, reserved)?;
            let mut known = Vec::new();
            for op in ["capture-game", "capture", "bypass", "end"] {
                let rule = policy::named(family, op)?;
                if rows.contains(&rule) { known.push(rule); }
            }
            if known.len() != rows.len() { return Some(false); }
            undo.extend(known);
        }
        if socket::apply("del", &undo)? != "applied" { return None; }
        Some(rules("-4", reserved)?.is_empty() && rules("-6", reserved)?.is_empty())
    }

    pub(crate) fn manage(args: &[&str]) -> Option<String> {
        if !socket::available() { return Some("unsupported".into()); }
        let index = socket::tun_index();
        let ok = match args {
            ["sync", dir, boot, ids, mode, slot @ ("8801" | "8802")] =>
                return sync(dir, boot, ids, mode, *slot == "8802", index),
            ["ready", family] => {
                let captures = [policy::named(family, "capture")?, policy::named(family, "capture-game")?];
                table(family, index)? == (1, 1) && !rules(family, |r| captures.contains(r))?.is_empty()
            }
            ["free"] => {
                if index != 0 { return Some("busy".into()); }
                for family in ["-4", "-6"] {
                    if !rules(family, |r| reserved(r) || matches!(r.priority, 8795 | 8799) || r.table == 20882)?.is_empty()
                        || table(family, index)?.0 != 0 { return Some("busy".into()); }
                }
                true
            }
            ["clear", "legacy"] => legacy()?,
            ["clear", kind] => {
                for family in ["-4", "-6"] {
                    let target = match *kind {
                        "dns" => Some(Rule::parse(family, &["pref","8795","iif","lo","uidrange","1052-1052","goto","8810"])?),
                        "forward" => Some(Rule::parse(family, &["pref","8799","not","iif","lo","goto","8810"])?),
                        "game" | "tun" => None,
                        _ => return None,
                    };
                    let select = |r: &Rule| match *kind {
                        "game" => r.priority == 8801,
                        "tun" => reserved(r),
                        _ => Some(r) == target.as_ref(),
                    };
                    let rows = rules(family, select)?;
                    if rows.is_empty() { continue; }
                    if target.is_none() || rows.len() > 8
                        || socket::apply("del", std::slice::from_ref(target.as_ref()?))? != "applied"
                        || !rules(family, select)?.is_empty() { return Some("busy".into()); }
                }
                true
            }
            _ => return None,
        };
        Some(if ok { "applied" } else { "busy" }.into())
    }
}
#[cfg(any(target_os = "android", target_os = "linux"))]
pub(crate) use native::{destination_free, manage};
#[cfg(any(target_os = "android", target_os = "linux"))]
pub(in super::super) use native::hotspot_rules;

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exact_repairs_are_ordered_and_idempotent() {
        for family in ["-4", "-6"] {
            let ids = "10236 10361";
            let (bits, full) = repair(family, ids, true, &[]).unwrap();
            assert_eq!(bits, "111");
            assert!(full.iter().all(reserved));
            assert_eq!(full, ["end","bypass","10236","10361","capture-game"]
                .map(|op| policy::named(family, op).unwrap()));
            for mask in 0..32 {
                let (seen, lost): (Vec<_>, Vec<_>) = full.iter().enumerate()
                    .map(|(i, r)| (i, Rule::decode(&r.request("add").unwrap()[16..]).unwrap()))
                    .partition(|(i, _)| mask & (1 << i) != 0);
                let values = |rows: Vec<(usize,Rule)>| rows.into_iter().map(|(_,r)| r).collect::<Vec<_>>();
                let (bits, plan) = repair(family, ids, true, &values(seen)).unwrap();
                assert_eq!(plan, values(lost));
                assert_eq!(bits, [1,2,16].map(|b| if mask & b == 0 {'1'} else {'0'}).iter().collect::<String>());
            }
        }
    }

    #[test]
    fn revoked_game_uids_keep_the_current_capture_slot_until_restart() {
        let (_, plan) = repair("-4", "", true, &[]).unwrap();
        assert_eq!(plan.last().unwrap().priority, 8802);
        assert_eq!(repair("-4", "", true, &plan).unwrap().0, "000");
        assert!(repair("-4", "10236", false, &[]).is_none());
    }

    #[test]
    fn never_adopt_a_collision_or_unauthorized_game_uid() {
        let named = |op| policy::named("-4", op).unwrap();
        for seen in [vec![named("capture-game")],vec![named("capture"),named("capture")],
                     vec![named("10361")]] {
            assert!(repair("-4", "", false, &seen).is_none());
        }
        let mut foreign = named("capture");
        foreign.table = 97;
        assert!(repair("-4","",false,&[foreign]).is_none());
        assert!(repair("-4","10236",true,&[named("10361")]).is_none());
        assert!(repair("-4","10236 10236",true,&[]).is_none());
        assert_eq!(repair("-4","",false,&[named("capture")]).unwrap().0, "110");
    }

    #[test]
    fn dedicated_table_requires_a_direct_default_on_the_same_device() {
        let mut msg = super::super::default_request("-6", "add", 42).unwrap().to_vec();
        let route = Route::decode(&msg[16..]).unwrap();
        assert!(route.tun(42));
        let mut seen = false;
        assert!(observe_table(&msg[16..], &mut seen).is_some());
        assert!(seen);
        assert!(observe_table(&msg[16..], &mut seen).is_none());
        let mut foreign = msg.clone();
        foreign[21] = 4; // RTPROT_STATIC
        assert!(observe_table(&foreign[16..], &mut false).is_none());
        assert!(!route.tun(41));
        assert!(route.covers(&[0;16]));
        msg[23] = 7; // unreachable
        assert!(!Route::decode(&msg[16..]).unwrap().tun(42));
        msg[23] = 1;
        msg.extend_from_slice(&[20,0,5,0]);
        msg.extend_from_slice(&[1;16]);
        assert!(!Route::decode(&msg[16..]).unwrap().tun(42));
        msg.pop();
        assert!(Route::decode(&msg[16..]).is_none());
    }

    #[test]
    fn hotspot_prefix_matches_partial_bytes_and_host_routes() {
        for (family, bytes, bits) in [("-4",vec![198,18,0,2],15),("-6",vec![0xfd;16],63)] {
            let mut row = vec![0;12];
            row[0] = af(family).unwrap();
            row[1] = bits;
            row[4] = 97;
            assert!(Route::decode(&row).is_none());
            row.extend_from_slice(&[(bytes.len()+4) as u8,0,1,0]);
            row.extend_from_slice(&bytes);
            let r = Route::decode(&row).unwrap();
            let mut other = bytes.clone();
            other[(bits/8) as usize] ^= 1;
            assert!(r.covers(&other));
            other[(bits/8) as usize] ^= 2;
            assert!(!r.covers(&other));
            row[1] = (bytes.len()*8) as u8;
            assert!(Route::decode(&row).unwrap().covers(&bytes));
            row[1] += 1;
            assert!(Route::decode(&row).is_none());
        }
    }
}
