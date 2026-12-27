//! Boot-scoped intent log for Rust TUN policy rules. Under daemon.lock the
//! supervisor is the only installer. The ordinary stop path waits for it.
use std::collections::BTreeSet;
use std::fs::{self, OpenOptions};
use std::io::Write;
use std::path::Path;

#[derive(Default)]
struct Journal {
    entries: BTreeSet<(String, String)>,
}

pub(super) fn valid_uid(uid: &str) -> bool {
    uid.len() == 5 && uid.starts_with('1') && uid.bytes().all(|c| c.is_ascii_digit())
}

impl Journal {
    fn parse(text: &str, boot: &str) -> Option<Self> {
        if !text.ends_with('\n') { return None; }
        let mut lines = text.lines();
        if lines.next()? != format!("v1 {boot}") { return None; }
        let mut journal = Self::default();
        for line in lines {
            let (family, op) = line.split_once(' ')?;
            if !matches!(family, "-4" | "-6") ||
                !(matches!(op, "end" | "bypass" | "capture" | "capture-game") || valid_uid(op)) {
                return None;
            }
            if !journal.entries.insert((family.into(), op.into())) { return None; }
        }
        Some(journal)
    }

    fn add(&mut self, args: &[&str]) -> Option<()> {
        match args {
            ["game", ids] => {
                let list: Vec<_> = ids.split_ascii_whitespace().collect();
                if !(1..=128).contains(&list.len()) { return None; }
                for uid in list {
                    if !valid_uid(uid) { return None; }
                    for family in ["-4", "-6"] {
                        self.entries.insert((family.into(), uid.into()));
                    }
                }
            }
            [family @ ("-4" | "-6"), bits, capture @ ("8801" | "8802")] => {
                if bits.len() != 3 { return None; }
                let slot = if *capture == "8801" { "capture" } else { "capture-game" };
                for (bit, op) in bits.bytes().zip(["end", "bypass", slot]) {
                    match bit {
                        b'0' => {}
                        b'1' => { self.entries.insert((family.to_string(), op.into())); }
                        _ => return None,
                    }
                }
            }
            _ => return None,
        }
        Some(())
    }

    fn encode(&self, boot: &str) -> String {
        let mut output = format!("v1 {boot}\n");
        // Remove the capture before its exemptions, and the jump target last.
        for family in ["-6", "-4"] {
            for op in ["capture-game", "capture", "bypass"] {
                if self.entries.contains(&(family.into(), op.into())) {
                    output.push_str(&format!("{family} {op}\n"));
                }
            }
            for (f, uid) in &self.entries {
                if f == family && valid_uid(uid) { output.push_str(&format!("{family} {uid}\n")); }
            }
            if self.entries.contains(&(family.into(), "end".into())) {
                output.push_str(&format!("{family} end\n"));
            }
        }
        output
    }
}

pub(super) fn cleanup_plan(dir: &Path, boot: &str) -> Option<String> {
    let text = fs::read_to_string(dir.join("routes-intent")).ok()?;
    Some(Journal::parse(&text, boot)?.encode(boot))
}

pub(super) fn record(dir: &Path, boot: &str, args: &[&str]) -> Option<String> {
    let file = dir.join("routes-intent");
    let text = fs::read_to_string(&file).ok()?;
    let mut journal = Journal::parse(&text, boot)?;
    let before = journal.entries.len();
    journal.add(args)?;
    if journal.entries.len() != before {
        let next = dir.join("routes-intent.new");
        // Only affects this boot. Atomic replacement covers process death
        // without a disk flush on the network recovery path.
        match fs::remove_file(&next) {
            Ok(()) => {}
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
            Err(_) => return None,
        }
        let mut stage = OpenOptions::new().write(true).create_new(true).open(&next).ok()?;
        stage.write_all(journal.encode(boot).as_bytes()).ok()?;
        drop(stage);
        fs::rename(next, file).ok()?;
    }
    Some(String::new())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn repair_merges_without_duplicates_and_undoes_capture_first() {
        let mut j = Journal::parse("v1 boot\n", "boot").unwrap();
        j.add(&["game", "11001 11002"]).unwrap();
        j.add(&["-4", "101", "8802"]).unwrap();
        j.add(&["-4", "011", "8802"]).unwrap();
        j.add(&["-6", "100", "8802"]).unwrap();
        let text = j.encode("boot");
        assert_eq!(text, "v1 boot\n-6 11001\n-6 11002\n-6 end\n-4 capture-game\n-4 bypass\n-4 11001\n-4 11002\n-4 end\n");
        assert_eq!(Journal::parse(&text, "boot").unwrap().encode("boot"), text);
    }

    #[test]
    fn reject_corruption_and_foreign_boot() {
        for invalid in ["v1 old\n", "v1 boot\n-4 capture", "v1 boot\n-4 1000\n",
                        "v1 boot\n-6 exec\n", "v1 boot\n-4 end\n-4 end\n"] {
            assert!(Journal::parse(invalid, "boot").is_none());
        }
        assert!(Journal::default().add(&["-4", "111", "9999"]).is_none());
        assert!(Journal::default().add(&["game", "10000 999"]).is_none());
    }
}
