// The lab inserts the method generated for TunnelInner into this mock.
// Supply only rule order, enabled flags, mode and adapter identity.
use std::collections::HashMap;
mod meow_common {
    pub enum RuleType { ProcessName, Domain }
    pub enum AdapterType { Direct, Proxy }
    pub struct RuleMatchHelper;
}
use meow_common::{AdapterType, RuleType};
#[derive(Default)]
struct Metadata { process: String }
struct Rule(&'static str, &'static str, RuleType);
impl Rule {
    fn rule_type(&self) -> &RuleType { &self.2 }
    fn match_metadata(&self, meta: &Metadata, _: &meow_common::RuleMatchHelper) -> bool {
        self.0 == meta.process
    }
    fn adapter(&self) -> &str { self.1 }
}
impl AdapterType { fn adapter_type(&self) -> &Self { self } }
struct Disabled(Option<usize>);
impl Disabled { fn is_disabled(&self, i: usize) -> bool { self.0 == Some(i) } }
struct Route {
    rules: Vec<Rule>,
    rule_stats: Disabled,
    proxies: HashMap<&'static str, AdapterType>,
}
enum TunnelMode { Direct, Global, Rule }
struct Slot<T>(T);
impl<T> Slot<T> { fn read(&self) -> &T { &self.0 } }
struct Tunnel { route: Slot<Route>, mode: Slot<TunnelMode>, owners: bool }
impl Tunnel {
    fn android_socket_ownership_enabled(&self) -> bool { self.owners }
    // INSERT_POLICY
}

#[test]
fn only_decisive_direct_rules_can_reject_syn() {
    let mut tunnel = Tunnel {
        route: Slot(Route {
            rules: vec![
                Rule("a", "proxy", RuleType::ProcessName),
                Rule("b", "DIRECT", RuleType::ProcessName),
                Rule("a", "DIRECT", RuleType::ProcessName),
            ],
            rule_stats: Disabled(None),
            proxies: HashMap::from([("DIRECT", AdapterType::Direct)]),
        }),
        mode: Slot(TunnelMode::Rule),
        owners: true,
    };
    assert!(!tunnel.android_early_direct("a"));
    assert!(tunnel.android_early_direct("b"));
    assert!(!tunnel.android_early_direct("unknown"));
    tunnel.route.0.rule_stats.0 = Some(1);
    assert!(!tunnel.android_early_direct("b"));
    tunnel.route.0.rule_stats.0 = None;
    tunnel.owners = false;
    assert!(!tunnel.android_early_direct("b"));
    tunnel.owners = true;
    tunnel.route.0.rules.insert(0, Rule("example.org", "proxy", RuleType::Domain));
    assert!(!tunnel.android_early_direct("b"));
    tunnel.route.0.rules.remove(0);
    tunnel.route.0.proxies.insert("DIRECT", AdapterType::Proxy);
    assert!(!tunnel.android_early_direct("b"));
    tunnel.mode.0 = TunnelMode::Global;
    assert!(!tunnel.android_early_direct("b"));
    tunnel.mode.0 = TunnelMode::Direct;
    assert!(tunnel.android_early_direct("b"));
}
