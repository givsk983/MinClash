"""Android Root TUN port for the pinned meow-rs source."""

from pathlib import Path
from textwrap import indent


class PatchPlan:
    """Validate the whole pinned source layout before writing any upstream file."""

    def __init__(self, source):
        self.source = source
        self.files = {}

    def read(self, path):
        if path not in self.files:
            self.files[path] = (self.source / path).read_text(encoding="utf-8")
        return self.files[path]

    def _position(self, path, anchor):
        code = self.read(path)
        count = code.count(anchor)
        if count != 1:
            raise RuntimeError(f"{path}: expected one patch anchor, found {count}: {anchor[:100]!r}")
        return code.index(anchor)

    def section(self, path, first, after):
        start = self._position(path, first)
        end = self._position(path, after)
        if end <= start:
            raise RuntimeError(f"{path}: out-of-order patch anchors: {first!r}, {after!r}")
        return self.read(path)[start:end]

    def replace(self, path, anchor, value):
        start = self._position(path, anchor)
        code = self.read(path)
        self.files[path] = code[:start] + value + code[start + len(anchor):]

    def add(self, path, overlay):
        if path in self.files or (self.source / path).exists():
            raise RuntimeError(f"Upstream already provides overlay path: {path}")
        self.files[path] = overlay.read_text(encoding="utf-8")

    def write(self):
        for path, code in self.files.items():
            (self.source / path).write_text(code, encoding="utf-8", newline="\n")


def patch_android_reload(plan, overlay, routes, tunnel):
    replace = plan.replace
    stats = "crates/meow-tunnel/src/statistics.rs"
    plan.add("crates/meow-api/src/android_reload.rs", overlay / "android_reload.rs")
    replace(routes, "async fn put_configs(", '''#[path = "android_reload.rs"]
mod android_reload;

async fn put_configs(''')
    replace(routes, "CancelTrackedTcp { mode: Option<TunnelMode> },",
            "CancelTrackedTcp { mode: Option<TunnelMode>, apps: Option<std::collections::HashSet<String>> },")
    replace(routes, "install: RouteInstall::CancelTrackedTcp { mode },", '''install: RouteInstall::CancelTrackedTcp {
                mode,
                apps: if minclash_module_trial() && !force && mode.is_none_or(|m| m == state.tunnel.mode()) {
                    android_reload::affected(&state.raw_config.read(), &raw_config)
                } else { None },
            },''')
    replace(routes, '''RouteInstall::CancelTrackedTcp { mode } => {
                    let n = state.tunnel.reload_routing(''', '''RouteInstall::CancelTrackedTcp { mode, apps } => {
                    let n = state.tunnel.reload_routing_for_apps(
                        apps.as_ref(),''')
    # Keep the generation barrier and the original DNS exception for all reloads.
    signature = plan.section(tunnel, "    pub fn reload_routing(", "        // A `type: dns` leaf's conn is an in-process")
    replace(tunnel, signature, signature + '''        self.reload_routing_for_apps(None, proxies, rules, sub_rules, mode, dialer_registry)
    }

''' + signature.replace("reload_routing(", "reload_routing_for_apps(").replace(
        "&self,", "&self,\n        apps: Option<&std::collections::HashSet<String>>,"))
    replace(tunnel, "\n            .close_connections_counted_where(|leaf| match leaf {",
            "\n            .close_connections_for_apps(apps, |leaf| match leaf {")
    anchor = "    pub fn close_connections_counted_where("
    signature = plan.section(stats, anchor, "        let mut closed = 0;\n        // Signal and remove under the same shard lock.")
    replace(stats, signature, signature + '''        self.close_connections_for_apps(None, should_close)
    }

    pub(crate) fn close_connections_for_apps(
        &self,
        apps: Option<&std::collections::HashSet<String>>,
        should_close: impl Fn(Option<&str>) -> bool,
    ) -> usize {
        if apps.is_some_and(|names| names.is_empty()) { return 0; }
        // Headless entries lack attribution and still take the cold path.
''')
    replace(stats, "            if !should_close(info.chains.first().map(std::convert::AsRef::as_ref)) {",
            '''            if let Some(names) = apps {
                let meta = &info.metadata;
                if !meta.process.is_empty() {
                    if !names.contains(&meta.process.to_ascii_lowercase()) { return true; }
                } else if meta.uid.is_some_and(|uid| uid < 10000) {
                    return true;
                }
            }
            if !should_close(info.chains.first().map(std::convert::AsRef::as_ref)) {''')


def patch_rule_strictness(plan):
    replace = plan.replace
    rule_parser = "crates/meow-config/src/rule_parser.rs"
    sub_rules = "crates/meow-config/src/sub_rules_parser.rs"

    replace(rule_parser, '''pub fn parse_rules_full(
    raw_rules: &[String],
    providers: &HashMap<String, Arc<dyn RuleSet>>,
    ctx: &ParserContext,
    sub_rules: &SubRuleBlocks,
    strict: bool,
) -> Result<Vec<Box<dyn Rule>>, anyhow::Error> {''', '''#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[allow(dead_code)]
pub(crate) enum RuleStrictness {
    Lenient,
    Trial,
    Strict,
}

impl RuleStrictness {
    pub(crate) fn from_strict(strict: bool) -> Self {
        if strict { Self::Strict } else { Self::Lenient }
    }

    pub(crate) fn reject_parse_error(self) -> bool {
        !matches!(self, Self::Lenient)
    }

    pub(crate) fn check_domain_defect(self, rule: &dyn Rule) -> (Option<&'static str>, bool) {
        match self {
            Self::Lenient => (domain_payload_defect(rule), false),
            Self::Strict => (domain_payload_defect(rule), true),
            Self::Trial => {
                if let Some(reason) = strict_domain_payload_defect(rule, false) {
                    (Some(reason), true)
                } else {
                    (domain_payload_defect(rule), false)
                }
            }
        }
    }
}

fn strict_domain_payload_defect(rule: &dyn Rule, negated: bool) -> Option<&'static str> {
    use meow_rules::logic::{AndRule, NotRule, OrRule};
    if let Some(any) = rule.as_any() {
        if let Some(and) = any.downcast_ref::<AndRule>() {
            return and
                .sub_rules()
                .iter()
                .find_map(|leg| strict_domain_payload_defect(leg.as_ref(), negated));
        }
        if let Some(or) = any.downcast_ref::<OrRule>() {
            return or
                .sub_rules()
                .iter()
                .find_map(|leg| strict_domain_payload_defect(leg.as_ref(), negated));
        }
        if let Some(not) = any.downcast_ref::<NotRule>() {
            return strict_domain_payload_defect(not.inner(), true);
        }
        if let Some(sub) = any.downcast_ref::<meow_rules::sub_rule::SubRuleRule>() {
            return sub
                .cond()
                .and_then(|cond| strict_domain_payload_defect(cond, negated));
        }
    }
    let defect = domain_payload_defect(rule)?;
    if !negated && defect == "a dead domain payload — it can never match a normalized host" {
        None
    } else {
        Some(defect)
    }
}

pub fn parse_rules_full(
    raw_rules: &[String],
    providers: &HashMap<String, Arc<dyn RuleSet>>,
    ctx: &ParserContext,
    sub_rules: &SubRuleBlocks,
    strict: bool,
) -> Result<Vec<Box<dyn Rule>>, anyhow::Error> {
    parse_rules_with_strictness(
        raw_rules,
        providers,
        ctx,
        sub_rules,
        RuleStrictness::from_strict(strict),
    )
}

pub(crate) fn parse_rules_with_strictness(
    raw_rules: &[String],
    providers: &HashMap<String, Arc<dyn RuleSet>>,
    ctx: &ParserContext,
    sub_rules: &SubRuleBlocks,
    strictness: RuleStrictness,
) -> Result<Vec<Box<dyn Rule>>, anyhow::Error> {''')

    replace(rule_parser, '''                if let Some(reason) = domain_payload_defect(rule.as_ref()) {
                    let message = format!("rules: '{line}' has {reason}");
                    if strict {
                        return Err(anyhow::anyhow!("{message} (strict mode)"));
                    }
                    warn!("{message}");
                }''', '''                let (defect, reject) = strictness.check_domain_defect(rule.as_ref());
                if let Some(reason) = defect {
                    let message = format!("rules: '{line}' has {reason}");
                    if reject {
                        return Err(anyhow::anyhow!("{message} (strict mode)"));
                    }
                    warn!("{message}");
                }''')

    replace(rule_parser, '''                if strict {
                    return Err(anyhow::anyhow!(
                        "rules: failed to parse '{line}' (strict mode): {e}"
                    ));
                }''', '''                if strictness.reject_parse_error() {
                    return Err(anyhow::anyhow!(
                        "rules: failed to parse '{line}' (strict mode): {e}"
                    ));
                }''')

    replace(rule_parser, "    fn dead_domain_rule_payload_warns_lenient_errors_strict() {", '''    fn minclash_trial_rule_strictness() {
        use crate::sub_rules_parser::SubRuleBlocks;
        use crate::test_support::WarnCapture;
        let providers = providers();
        let ctx = ParserContext::default();
        let sub_rules: SubRuleBlocks = HashMap::from([("blk".to_string(), Arc::new(Vec::new()))]);

        for line in [
            "DOMAIN-SUFFIX,smartdns链接全球.com,DIRECT",
            "DOMAIN,x.com.,REJECT",
            "DOMAIN-WILDCARD,,REJECT",
            "DOMAIN-KEYWORD,foo*bar,DIRECT",
            "AND,((DOMAIN,a..b),(DST-PORT,443)),REJECT",
            "OR,((DOMAIN-SUFFIX,smartdns链接全球.com),(DST-PORT,443)),REJECT",
            "SUB-RULE,(DOMAIN,a..b),blk",
        ] {
            let raw = vec![line.to_string()];
            let cap = WarnCapture::start();
            let rules = parse_rules_with_strictness(&raw, &providers, &ctx, &sub_rules, RuleStrictness::Trial)
                .unwrap_or_else(|e| panic!("trial must allow positive dead domain {line}: {e}"));
            let warns = cap.take();
            assert_eq!(rules.len(), 1, "{line}");
            assert!(warns.contains("dead domain payload"), "{line}: {warns}");
            assert!(
                parse_rules_with_strictness(&raw, &providers, &ctx, &sub_rules, RuleStrictness::Strict).is_err(),
                "explicit strict must still reject {line}"
            );
        }

        for (line, needle) in [
            ("NOT,((DOMAIN,smartdns链接全球.com)),REJECT", "dead domain payload"),
            ("NOT,((NOT,((DOMAIN,a..b)))),REJECT", "dead domain payload"),
            ("AND,((DOMAIN,a..b),(NOT,((DOMAIN,c..d)))),REJECT", "dead domain payload"),
            ("SUB-RULE,(!(DOMAIN,a..b)),blk", "dead domain payload"),
            ("DOMAIN,,REJECT", "IP-literal"),
            ("DOMAIN-SUFFIX,,REJECT", "IP-literal"),
            ("DOMAIN-KEYWORD,,REJECT", "matches every flow"),
            ("DOMAIN-REGEX,,REJECT", "matches every flow"),
            ("OR,((DOMAIN,a..b),(NOT,((DOMAIN,c..d)))),REJECT", "dead domain payload"),
            ("AND,((DOMAIN,a..b),(DOMAIN-KEYWORD,,DIRECT)),REJECT", "failed to parse"),
            ("UNKNOWN-RULE,example.com,DIRECT", "failed to parse"),
            ("RULE-SET,missing,DIRECT", "failed to parse"),
            ("IP-CIDR,not-a-cidr,DIRECT", "failed to parse"),
        ] {
            let raw = vec![line.to_string()];
            let err = parse_rules_with_strictness(&raw, &providers, &ctx, &sub_rules, RuleStrictness::Trial)
                .err()
                .unwrap_or_else(|| panic!("trial must reject {line}"));
            assert!(err.to_string().contains(needle), "{line}: unexpected {err}");
        }
    }

    #[test]
    fn dead_domain_rule_payload_warns_lenient_errors_strict() {''')

    replace(sub_rules, "use crate::rule_parser::{domain_payload_defect, parse_one_rule_or_subrule};",
            "use crate::rule_parser::{parse_one_rule_or_subrule, RuleStrictness};")

    replace(sub_rules, '''pub fn parse_sub_rules(
    raw: &HashMap<String, Vec<String>>,
    providers: &HashMap<String, Arc<dyn RuleSet>>,
    ctx: &ParserContext,
    strict: bool,
) -> Result<SubRuleBlocks, anyhow::Error> {''', '''pub fn parse_sub_rules(
    raw: &HashMap<String, Vec<String>>,
    providers: &HashMap<String, Arc<dyn RuleSet>>,
    ctx: &ParserContext,
    strict: bool,
) -> Result<SubRuleBlocks, anyhow::Error> {
    parse_sub_rules_with_strictness(raw, providers, ctx, RuleStrictness::from_strict(strict))
}

pub(crate) fn parse_sub_rules_with_strictness(
    raw: &HashMap<String, Vec<String>>,
    providers: &HashMap<String, Arc<dyn RuleSet>>,
    ctx: &ParserContext,
    strictness: RuleStrictness,
) -> Result<SubRuleBlocks, anyhow::Error> {''')

    replace(sub_rules, '''            if let Some(reason) = domain_payload_defect(rule.as_ref()) {
                let message = format!("sub-rules '{block_name}': '{line}' has {reason}");
                if strict {
                    return Err(anyhow!("{message} (strict mode)"));
                }
                warn!("{message}");
            }''', '''            let (defect, reject) = strictness.check_domain_defect(rule.as_ref());
            if let Some(reason) = defect {
                let message = format!("sub-rules '{block_name}': '{line}' has {reason}");
                if reject {
                    return Err(anyhow!("{message} (strict mode)"));
                }
                warn!("{message}");
            }''')

    replace(sub_rules, "    fn domain_payload_defects_inside_block_warn_lenient_error_strict() {", '''    fn minclash_trial_sub_rules_strictness() {
        use crate::test_support::WarnCapture;
        let providers = HashMap::new();
        let ctx = ParserContext::default();

        let positive = raw(&[("a", &["DOMAIN-SUFFIX,smartdns链接全球.com,DIRECT"])]);
        let cap = WarnCapture::start();
        let blocks = parse_sub_rules_with_strictness(&positive, &providers, &ctx, RuleStrictness::Trial)
            .expect("trial must allow positive dead domain inside sub-rules");
        assert_eq!(blocks["a"].len(), 1);
        assert!(cap.take().contains("dead domain payload"));
        assert!(parse_sub_rules_with_strictness(&positive, &providers, &ctx, RuleStrictness::Strict).is_err());

        for (line, needle) in [
            ("NOT,((DOMAIN,x.com.)),DIRECT", "dead domain payload"),
            ("DOMAIN-KEYWORD,,DIRECT", "matches every flow"),
        ] {
            let map = raw(&[("a", &[line])]);
            let err = parse_sub_rules_with_strictness(&map, &providers, &ctx, RuleStrictness::Trial)
                .err()
                .unwrap_or_else(|| panic!("trial must reject {line} inside sub-rules"));
            assert!(err.to_string().contains(needle), "{line}: unexpected {err}");
        }
    }

    #[test]
    fn domain_payload_defects_inside_block_warn_lenient_error_strict() {''')


def apply(source):
    overlay = Path(__file__).with_name("meow-patches")
    plan = PatchPlan(source)
    replace = plan.replace
    cli = "crates/meow-app/src/main.rs"
    plan.add("crates/meow-common/src/protection_policy.rs", overlay.parent / "module-src/protection/src/policy.rs")
    install = "        Command::Install { config } => {"
    uninstall = "        Command::Uninstall => uninstall_service(),"
    status = "        Command::Status => service_status(),"
    for handler in (install, uninstall, status):
        replace(cli, handler, f'        #[cfg(not(target_os = "android"))]\n{handler}')
    replace(cli, '        #[cfg(target_os = "windows")]\n        Command::RunService =>',
            '''        #[cfg(target_os = "android")]
        Command::Install { .. } | Command::Uninstall | Command::Status =>
            anyhow::bail!("service management is unsupported on Android"),
        #[cfg(target_os = "windows")]
        Command::RunService =>''')
    replace(cli, "fn handle_subcommand(cmd: &Command, args: &Args) -> Result<()> {",
            '''fn handle_subcommand(cmd: &Command, args: &Args) -> Result<()> {
    #[cfg(target_os = "android")]
    let _ = args;''')
    replace(cli, "    if args.test {\n        // Validate config only", '''    #[cfg(target_os = "android")]
    {
        meow_common::minclash_instance::init()?;
        meow_common::minclash_protection::init()?;
    }

    if args.test {
        // Validate config only''')
    replace(cli, "        // `log-level:` is the deployment's stated level", '''        #[cfg(all(target_os = "android", feature = "listener-tun"))]
        if raw.tun.as_ref().is_some_and(|tun| tun.enable) || std::env::var_os("MINCLASH_DNS_DIR").is_some() {
            meow_listener::tun::install_android_root_socket_protector()?;
        }

        // `log-level:` is the deployment's stated level''')

    manifest = "crates/meow-listener/Cargo.toml"
    dep = 'route_manager = { workspace = true, optional = true }\n'
    replace(manifest, dep, "")
    replace(manifest, '# listener-tun: the Wintun adapter',
            f'''[target.'cfg(not(target_os = "android"))'.dependencies]
{dep}
# listener-tun: the Wintun adapter''')

    config = "crates/meow-config/src/lib.rs"
    plan.add("crates/meow-config/src/module_trial.rs", overlay / "module_trial.rs")
    replace(config, "pub mod raw;", '''pub mod raw;
#[cfg(target_os = "android")]
mod module_trial;''')
    replace(config, "    Ok(meow_common::OutboundTcpKeepalive {", "    let keepalive = meow_common::OutboundTcpKeepalive {")
    replace(config, '''        probes: meow_common::tcp_opts::OUTBOUND_KEEPALIVE_PROBES,
    })''', '''        probes: meow_common::tcp_opts::OUTBOUND_KEEPALIVE_PROBES,
    };
    #[cfg(target_os = "android")]
    if module_trial::enabled() {
        return Ok(module_trial::outbound_tcp_keepalive(keepalive));
    }
    Ok(keepalive)''')
    replace(config, "    // Alias-conflict warnings are scoped to the document admission", '''    #[cfg(target_os = "android")]
    let raw = if module_trial::enabled() {
        let mut candidate = raw;
        module_trial::prepare(&mut candidate)?;
        candidate
    } else {
        raw
    };
    // Alias-conflict warnings are scoped to the document admission''')
    # A skipped rule can send traffic through a different outlet, but a positive-position
    # dead domain payload can never match a normalized host and only warns under module trial.
    patch_rule_strictness(plan)
    replace(config, "    // Parse sub-rules before top-level rules so that SUB-RULE entries in",
            '''    // A skipped rule can send traffic through a different outlet.
    let rule_strictness = if strict {
        rule_parser::RuleStrictness::Strict
    } else {
        #[cfg(target_os = "android")]
        if module_trial::enabled() {
            rule_parser::RuleStrictness::Trial
        } else {
            rule_parser::RuleStrictness::Lenient
        }
        #[cfg(not(target_os = "android"))]
        {
            rule_parser::RuleStrictness::Lenient
        }
    };

    // Parse sub-rules before top-level rules so that SUB-RULE entries in''')
    replace(config, "            sub_rules_parser::parse_sub_rules(map, &ruleset_map, ctx, strict)?",
            "            sub_rules_parser::parse_sub_rules_with_strictness(map, &ruleset_map, ctx, rule_strictness)?")
    replace(config, '''    let rules = rule_parser::parse_rules_full(
        raw.rules.as_deref().unwrap_or(&[]),
        &ruleset_map,
        ctx,
        &sub_rules,
        strict,
    )?;''', '''    let rules = rule_parser::parse_rules_with_strictness(
        raw.rules.as_deref().unwrap_or(&[]),
        &ruleset_map,
        ctx,
        &sub_rules,
        rule_strictness,
    )?;''')
    replace(cli, "    if args.test {\n        // Validate config only", '''    #[cfg(target_os = "android")]
    if std::env::var("MINCLASH_MODULE_TRIAL").as_deref() == Ok("1") {
        meow_config::set_external_plugins_allowed(false);
    }

    if args.test {
        // Validate config only''')
    replace(config, "    // Warn on upstream-only fields (Class B per ADR-0002; policy of #328:",
            '''    #[cfg(target_os = "android")]
    let managed;
    #[cfg(target_os = "android")]
    let r = if module_trial::enabled() {
        managed = module_trial::tun_for_supervisor(r)?;
        &managed
    } else {
        r
    };

    #[cfg(target_os = "android")]
    if r.enable {
        for (name, value) in [
            ("strict-route", &r.strict_route),
            ("auto-detect-interface", &r.auto_detect_interface),
            ("auto-redirect", &r.auto_redirect),
            ("route-address", &r.route_address),
            ("route-exclude-address", &r.route_exclude_address),
            ("include-uid", &r.include_uid),
            ("exclude-uid", &r.exclude_uid),
        ] {
            if value.as_ref().is_some_and(|value| value != &serde_json::Value::Bool(false)) {
                anyhow::bail!("tun.{name}: Android Root TUN delegates policy to its supervisor");
            }
        }
    }

    // Warn on upstream-only fields (Class B per ADR-0002; policy of #328:''')
    replace(config, "    let (auto_route, route_mode) = parse_auto_route(r)?;",
            '''    let (auto_route, route_mode) = parse_auto_route(r)?;
    if cfg!(target_os = "android") && r.enable && auto_route {
        anyhow::bail!("Android Root TUN requires auto-route: false and supervisor-managed routes");
    }''')
    replace(config, '''    if inet6_address.is_some() && !global {
        warn!(
            "tun.inet6-address:''', '''    let supports_ipv6 = global || cfg!(target_os = "android");
    if inet6_address.is_some() && !supports_ipv6 {
        warn!(
            "tun.inet6-address:''')
    replace(config, "    let inet6_address = inet6_address.filter(|_| global);\n\n    Ok(TunConfig {\n        enable: r.enable,",
            "    let inet6_address = inet6_address.filter(|_| supports_ipv6);\n\n    Ok(TunConfig {\n        enable: r.enable,")

    tun = "crates/meow-listener/src/tun/"
    for overlay_file in ("android_owner.rs", "android_udp.rs", "socket_table.rs", "android_root.rs", "android_routes.rs", "android_webrtc.rs"):
        plan.add(tun + overlay_file, overlay / overlay_file)
    replace(tun + "mod.rs", "mod route;", '''#[cfg(target_os = "android")]
mod android_owner;
#[cfg(target_os = "android")]
mod android_udp;
#[cfg(target_os = "android")]
mod android_root;
#[cfg(target_os = "android")]
mod android_webrtc;
#[cfg(target_os = "android")]
pub use android_root::install_socket_protector as install_android_root_socket_protector;
#[cfg_attr(target_os = "android", path = "android_routes.rs")]
mod route;''')
    tunnel = "crates/meow-tunnel/src/tunnel.rs"
    replace(tunnel, "    pub fn pre_handle_metadata(&self, metadata: &mut Metadata)", '''    #[cfg(target_os = "android")]
    pub fn android_socket_ownership_enabled(&self) -> bool {
        self.process_policy.get() != ProcessLookupMode::Off
            || !meow_common::minclash_protection::policy().apps.is_empty()
    }

    pub fn pre_handle_metadata(&self, metadata: &mut Metadata)''')
    replace(tun + "mod.rs", "                            if let Some(ov) = route_override {", '''                            #[cfg(target_os = "android")]
                            if !attach_android_owner(&tunnel, &mut metadata, src, dst).await {
                                return;
                            }
                            if let Some(ov) = route_override {''')
    replace(tun + "mod.rs", "    // The named entry's `proxy`/`rule` override stamps before sniffing", '''    #[cfg(target_os = "android")]
    if !attach_android_owner(&tunnel, &mut metadata, src, dst).await {
        return;
    }
    // The named entry's `proxy`/`rule` override stamps before sniffing''')
    replace(tun + "mod.rs", "mod android_owner;", '''mod android_owner;

#[cfg(target_os = "android")]
async fn attach_android_owner(tunnel: &Tunnel, metadata: &mut Metadata, src: SocketAddr, dst: SocketAddr) -> bool {
    let filter = android_webrtc::tcp_candidate(dst.port());
    let populate = tunnel.inner().android_socket_ownership_enabled();
    if filter || populate {
        let owner = android_owner::lookup(metadata.network, src, dst).await;
        if populate {
            return android_owner::apply(metadata, owner.map(|owner| owner.uid))
                && !(filter && android_webrtc::blocks_package(&metadata.process));
        }
        return !owner.and_then(|owner| android_owner::package_name(owner.uid))
            .is_some_and(|package| android_webrtc::blocks_package(&package));
    }
    true
}''')
    apply_udp(tun, replace)
    apply_udp_feedback(tun, plan, overlay)
    apply_udp_uplink(tun, replace)
    apply_protection(plan, overlay, replace, tunnel)

    device = plan.section(tun + "mod.rs", "        // Try up to 5 device names", "        let tun_create_ms = t0.elapsed()")
    gateway = plan.section(tun + "mod.rs", "        let fake_ip_gateway = match", "        let mut device:")
    if gateway not in device:
        raise RuntimeError("TUN gateway initialization moved outside the device setup block")
    desktop = device.replace(gateway, "", 1)
    replace(tun + "mod.rs", device, gateway + '''        #[cfg(target_os = "android")]
        let (device, dev_name, used_addr, used_addr6, if_index) = android_root::open(cfg)?;
        #[cfg(not(target_os = "android"))]
        let (device, dev_name, used_addr, used_addr6, if_index) = {
''' + indent(desktop, "    ") + '''            (device, dev_name, used_addr, used_addr6, if_index)
        };

        let prefix = cfg.inet4_address.prefix_len();
''')
    for function in ("device_name_for_attempt", "rotate_v4", "rotate_v6"):
        replace(tun + "mod.rs", f"fn {function}(", f'#[cfg(any(not(target_os = "android"), test))]\nfn {function}(')

    routes = "crates/meow-api/src/routes.rs"
    # Only the requesting overview probe opts into HEAD. Never change
    # subscription health checks or the global unified-delay setting.
    health = "crates/meow-proxy/src/health.rs"
    replace(health, "async fn send_get_and_check<S>(",
            "tokio::task_local! { pub static MINCLASH_HEAD: bool; }\n\nasync fn send_get_and_check<S>(")
    replace(health, '    send_request(&mut stream, parsed, "GET", "close").await?;',
            '    let method = if MINCLASH_HEAD.try_with(|head| *head).unwrap_or(false) { "HEAD" } else { "GET" };\n'
            '    send_request(&mut stream, parsed, method, "close").await?;')
    replace(routes, "struct DelayParams {\n    url:", "struct DelayParams {\n    method: Option<String>,\n    url:")
    replace(routes, "    match probe_and_record(&proxy, &url, expected.as_deref(), timeout).await {",
            '    let head = params.method.as_deref() == Some("HEAD");\n'
            '    let request = probe_and_record(&proxy, &url, expected.as_deref(), timeout);\n'
            '    match meow_proxy::health::MINCLASH_HEAD.scope(head, request).await {')
    patch_android_reload(plan, overlay, routes, tunnel)
    plan.add("crates/meow-api/src/minclash_api.rs", overlay / "minclash_api.rs")
    apply_app_traffic(replace)
    replace(routes, "fn dns_uses_runtime_refs(raw: &RawConfig) -> bool {", '''fn dns_uses_runtime_refs(raw: &RawConfig) -> bool {
    #[cfg(target_os = "android")]
    {
        let policy = meow_common::minclash_protection::policy();
        // The typed DoH bindings are absent from the raw YAML. Rebind them
        // and validate the protected app targets against each new route table.
        if policy.strict_dns.is_some() || !policy.apps.is_empty() {
            return true;
        }
    }''')
    replace(routes, "pub fn create_router(state: Arc<AppState>) -> Router {", '''fn minclash_module_trial() -> bool {
    cfg!(target_os = "android") && std::env::var("MINCLASH_MODULE_TRIAL").as_deref() == Ok("1")
}

pub fn create_router(state: Arc<AppState>) -> Router {
    let configs = get(get_configs).put(put_configs).patch(update_configs);
    let configs = if minclash_module_trial() {
        // The App sends up to 2 MiB of YAML, with JSON escapes of up to six bytes each.
        configs.layer(axum::extract::DefaultBodyLimit::max(6 * 2 * 1024 * 1024 + 32))
    } else {
        configs
    };''')
    replace(routes, '''        .route(
            "/configs",
            get(get_configs).put(put_configs).patch(update_configs),
        )''', '        .route("/configs", configs)')
    replace(routes, '        (_, Some(b64)) => {', '''        (_, Some(payload)) if minclash_module_trial() => payload,
        (_, Some(b64)) => {''')
    replace(routes, '    // YAML syntax check — always 400 even with force=true (per spec).', '''    if minclash_module_trial() && yaml.len() > 2 * 1024 * 1024 {
        return reload_rejected(StatusCode::BAD_REQUEST, "MinClash profile exceeds 2 MiB");
    }

    // YAML syntax check — always 400 even with force=true (per spec).''')
    replace(routes, '        .route("/statistics", get(get_statistics))',
            '''        .route("/statistics", get(get_statistics))
        .route("/minclash/statistics", get(minclash_api::minclash_statistics))
        .route("/minclash/overview", get(minclash_api::overview))''')
    replace(routes, "async fn connections_json(state: &AppState) -> String {", '''#[path = "minclash_api.rs"]
mod minclash_api;

async fn connections_json(state: &AppState) -> String {''')
    # Keep names unique in the API and selector cache across provider refreshes.
    provider = "crates/meow-config/src/proxy_provider.rs"
    anchor = "            match self.parse_node(raw_map, raw_name, &mut declared) {"
    replace(provider, anchor, """            let mut scoped;
            let (raw_map, raw_name) = if let Some((id, _)) = self.name.split_once("::")
                .filter(|(id, _)| id.len() == 18 && id.starts_with("MC") && id[2..].bytes().all(|b| b.is_ascii_hexdigit()))
            {
                scoped = raw_map.clone();
                scoped.insert("name".into(), serde_json::Value::String(format!("{id}::{raw_name}")));
                if let Some(v) = scoped.get_mut("dialer-proxy") {
                    if let Some(hop) = v.as_str().filter(|s| !matches!(*s, "" | "DIRECT" | "REJECT" | "PASS")) {
                        *v = serde_json::Value::String(format!("{id}::{hop}"));
                    }
                }
                (&scoped, scoped["name"].as_str().unwrap())
            } else { (raw_map, raw_name) };
""" + anchor)
    replace(provider, "        let name = proxy.name();", """        let name = proxy.name();
        let name = name.split_once("::").filter(|(id, _)| id.len() == 18 && id.starts_with("MC")
            && id[2..].bytes().all(|b| b.is_ascii_hexdigit())).map_or(name, |(_, raw)| raw);""")
    apply_direct_health(plan, overlay)
    apply_udp_ingress(plan, overlay)
    apply_private_dns(plan, overlay, tun)
    client = "crates/meow-dns/src/client.rs"
    common = "crates/meow-common/src/socket_protect.rs"
    tcp = "pub async fn connect_tcp(addr: SocketAddr) -> io::Result<TcpStream> {"
    replace(common, tcp, '''#[cfg(target_os = "android")]
tokio::task_local! { pub static MINCLASH_DNS_TCP: (); }

''' + tcp)
    connect = "            let tcp = factory().connect_tcp(addr).await?;"
    replace(client, connect, '''            #[cfg(target_os = "android")]
            let tcp = meow_common::socket_protect::MINCLASH_DNS_TCP
                .scope((), factory().connect_tcp(addr)).await?;
            #[cfg(not(target_os = "android"))]
''' + connect)
    anchor = "    async fn tls_exchange_pooled(\n"
    replace(client, anchor, (overlay / "dns_recovery.rs").read_text(encoding="utf-8") +
            '\n    #[cfg(feature = "encrypted")]\n    async fn minclash_pooled_attempt(\n')
    plan.write()


def apply_udp_ingress(plan, overlay):
    common = "crates/meow-common/src/"
    proxy = "crates/meow-proxy/src/"
    direct = proxy + "direct.rs"
    android = '#[cfg(target_os = "android")]\n'
    plan.add(common + "android_ingress.rs", overlay / "android_ingress.rs")
    plan.replace(common + "lib.rs", "pub mod android_direct;",
                 "pub mod android_direct;\n" + android + "pub mod android_ingress;")
    plan.add(proxy + "android_recv.rs", overlay / "android_recv.rs")
    plan.replace(direct, "pub struct DirectAdapter {", android +
                 '#[path = "android_recv.rs"]\nmod android_recv;\n\npub struct DirectAdapter {')
    for anchor, family in [("                match socket.connect(addr).await {", "addr.ip()"),
                           ("        meow_common::enlarge_udp_recv_buffer(&socket);\n        Ok(Box::new(DirectPacketConn {", "peer.to_canonical()")]:
        indent = anchor[:len(anchor) - len(anchor.lstrip())]
        plan.replace(direct, anchor, indent + android + indent +
                     f"android_recv::enable(&socket, {family}.is_ipv4()).map_err(MeowError::Io)?;\n" + anchor)
    for anchor, call in [
        ("        self.socket.recv_from(buf).await.map_err(MeowError::Io)",
         "std::future::poll_fn(|cx| android_recv::poll_recv(&self.socket, cx, buf)).await"),
        ("        let mut rb = tokio::io::ReadBuf::new(buf);",
         "android_recv::poll_recv(&self.socket, cx, buf)")]:
        if "ReadBuf" in anchor:
            anchor = plan.section(direct, anchor, "\n    }\n\n    fn poll_write_packet(")
        plan.replace(direct, anchor, "        " + android +
                     f"        {{ {call}.map_err(MeowError::Io) }}\n" +
                     '        #[cfg(not(target_os = "android"))]\n        {\n' +
                     "\n".join("    " + line for line in anchor.splitlines()) + "\n        }")


def apply_direct_health(plan, overlay):
    apply_syn_feedback(plan, overlay)
    common = "crates/meow-common/src/"
    plan.add(common + "android_direct.rs", overlay / "android_direct.rs")
    plan.replace(common + "lib.rs", "pub mod dial;", '''pub mod dial;
#[cfg(target_os = "android")]
pub mod android_direct;''')
    plan.replace("crates/meow-tunnel/src/tcp.rs", "                proxy.dial_tcp(&metadata),", '''                #[cfg(target_os = "android")]
                meow_common::android_direct::DIRECT.scope(
                    matches!(metadata.conn_type, meow_common::ConnType::Tun)
                        && matches!(proxy.adapter_type(), meow_common::AdapterType::Direct),
                    proxy.dial_tcp(&metadata),
                ),
                #[cfg(not(target_os = "android"))]
                proxy.dial_tcp(&metadata),''')
    plan.replace("crates/meow-proxy/src/direct.rs",
                 "            apply_connect_timeout(meow_common::connect_tcp(dest), self.connect_timeout, dest)",
                 '''            let dial = meow_common::connect_tcp(dest);
            #[cfg(target_os = "android")]
            let dial = meow_common::android_direct::connect(dest, dial);
            apply_connect_timeout(dial, self.connect_timeout, dest)''')
    plan.replace(common + "socket_protect.rs", "    const STAGGER: Duration = Duration::from_millis(250);",
                 '''    let stagger = Duration::from_millis(250);
    #[cfg(target_os = "android")]
    let direct_dual = crate::android_direct::active()
        && addrs.iter().any(|a| a.ip().to_canonical().is_ipv4())
        && addrs.iter().any(|a| a.ip().to_canonical().is_ipv6());
    #[cfg(target_os = "android")]
    let stagger = if direct_dual
    {
        Duration::from_millis(100)
    } else {
        stagger
    };''')
    plan.replace(common + "socket_protect.rs", "next = now + STAGGER.min(", "next = now + stagger.min(")
    scheduler = common + "socket_protect.rs"
    plan.replace(scheduler, "    let mut next = Instant::now();", '''    #[cfg(target_os = "android")]
    let mut recovery = crate::android_direct::Recovery::default();
    // A recovered endpoint may start once beyond the two-way limit.
    let mut extra = false;
    let mut next = Instant::now();''')
    plan.replace(scheduler, "        if pending.is_empty() || (pending.len() < 2 && now >= next) {",
                 '''        let extra_now = std::mem::take(&mut extra);
        if extra_now || pending.is_empty() || (pending.len() < 2 && now >= next) {''')
    plan.replace(scheduler, "                    match timeout_at(attempt_deadline, &mut attempt).await {",
                 "                    let result = match timeout_at(attempt_deadline, &mut attempt).await {")
    plan.replace(scheduler, '''                    }
                });
                // Compress staggering''', '''                    };
                    (addr, result)
                });
                // Compress staggering''')
    plan.replace(scheduler, '''                match result.expect("pending candidate") {
                    Ok(stream) => return Ok(stream),
                    Err(error) => last_err = crate::MeowError::prefer_errno_io(last_err, error),
                }''', '''                let (_addr, result) = result.expect("pending candidate");
                match result {
                    Ok(stream) => {
                        #[cfg(target_os = "android")]
                        crate::android_direct::connected(_addr);
                        return Ok(stream);
                    }
                    Err(error) => {
                        #[cfg(target_os = "android")]
                        if direct_dual && (!ordered.is_empty() || !pending.is_empty()) {
                            recovery.failed(_addr, &error);
                        }
                        last_err = crate::MeowError::prefer_errno_io(last_err, error);
                    }
                }''')
    plan.replace(scheduler, "            () = sleep_until(next), if pending.len() < 2 && !ordered.is_empty() => {}",
                 '''            () = sleep_until(next), if pending.len() < 2 && !ordered.is_empty() => {}
            addr = async {
                #[cfg(target_os = "android")]
                { return recovery.next().await; }
                #[cfg(not(target_os = "android"))]
                std::future::pending::<SocketAddr>().await
            }, if !pending.is_empty() => {
                // Another dial to this exact endpoint just succeeded. Retry it
                // first even while two other candidates are still pending.
                ordered.push_front(addr);
                extra = true;
                next = Instant::now();
            }''')


def apply_syn_feedback(plan, overlay):
    tun = "crates/meow-listener/src/tun/"
    plan.add(tun + "android_syn.rs", overlay / "android_syn.rs")
    plan.replace(tun + "mod.rs", "mod android_feedback;", '''mod android_feedback;
#[cfg(target_os = "android")]
mod android_syn;''')
    plan.replace("crates/meow-tunnel/src/tunnel.rs", "    pub fn android_socket_ownership_enabled(&self) -> bool {",
                 '''    pub fn android_early_direct(&self, process: &str) -> bool {
        // Stop at the first condition that could require SNI, an IP lookup,
        // a provider or another predicate unavailable at SYN time.
        match *self.mode.read() {
            TunnelMode::Global => false,
            TunnelMode::Direct => true,
            TunnelMode::Rule => {
                if !self.android_socket_ownership_enabled() { return false; }
                let route = self.route.read();
                let metadata = Metadata { process: process.into(), ..Default::default() };
                for (i, rule) in route.rules.iter().enumerate() {
                    if route.rule_stats.is_disabled(i) { continue; }
                    if !matches!(rule.rule_type(), meow_common::RuleType::ProcessName) {
                        return false;
                    }
                    if rule.match_metadata(&metadata, &meow_common::RuleMatchHelper) {
                        return rule.adapter() == "DIRECT" && route.proxies.get("DIRECT")
                            .is_some_and(|p| matches!(p.adapter_type(), meow_common::AdapterType::Direct));
                    }
                }
                false
            }
        }
    }

    #[cfg(target_os = "android")]
    pub fn android_socket_ownership_enabled(&self) -> bool {''')
    plan.replace(tun + "mod.rs", "            direct_udp,\n        );", '''            direct_udp,
            #[cfg(target_os = "android")]
            self.route_override.is_none().then(|| (self.tunnel.clone(), used_addr6)),
        );''')
    device = tun + "device.rs"
    arg = '''    #[cfg(target_os = "android")]
    early: Option<(meow_tunnel::Tunnel, Option<std::net::Ipv6Addr>)>,'''
    for anchor in ("    udp: Option<DirectUdp>,", "    udp: Option<mpsc::Sender<UdpPkt>>,"):
        plan.replace(device, anchor, anchor + "\n" + arg)
    plan.replace(device, "        udp_in,\n        vnet,", '''        udp_in,
        #[cfg(target_os = "android")]
        early,
        vnet,''')
    plan.replace(device, """    loop {
        let n = end.device.device.recv(&mut buf).await?;""", """    #[cfg(target_os = "android")]
    let mut checks = futures::stream::FuturesUnordered::new();
    loop {
        #[cfg(not(target_os = "android"))]
        let n = end.device.device.recv(&mut buf).await?;
        #[cfg(target_os = "android")]
        let n = if checks.is_empty() {
            end.device.device.recv(&mut buf).await?
        } else {
            tokio::select! {
                result = checks.next() => {
                    let (packet, epoch, dst, process): (Vec<u8>, u64, std::net::SocketAddr, Option<String>) = result.unwrap();
                    if let (Some((tunnel, _)), Some(name)) = (&early, process) {
                        if tunnel.inner().android_early_direct(&name)
                            && meow_common::android_direct::reject_syn(epoch)
                        {
                            let error = super::android_syn::unreachable(&packet);
                            if end.device.device.try_send(&error).ok() == Some(error.len()) {
                                meow_common::android_direct::sent(epoch, dst);
                                continue;
                            }
                        }
                    }
                    end.half.send(packet).await.map_err(io::Error::other)?;
                    continue;
                }
                n = end.device.device.recv(&mut buf) => n?,
            }
        };
        #[cfg(target_os = "android")]
        if !vnet && nat.is_none() && checks.len() < 16 {
            if let (Some((_, Some(local))), Some((src, dst))) = (&early, super::android_syn::syn(&buf[..n])) {
                if src.ip() == std::net::IpAddr::V6(*local) && !super::android_webrtc::tcp_candidate(dst.port()) {
                    if let Some(epoch) = meow_common::android_direct::syn_epoch(dst.ip()) {
                        checks.push(super::android_syn::classify(buf[..n].to_vec(), src, dst, epoch));
                        continue;
                    }
                }
            }
        }""")


def apply_udp_feedback(tun, plan, overlay):
    udp = tun + "udp.rs"
    listener = tun + "mod.rs"
    replace = plan.replace
    plan.add(tun + "android_feedback.rs", overlay / "android_feedback.rs")
    replace(listener, "mod direct_udp;", '''mod direct_udp;
#[cfg(target_os = "android")]
mod android_feedback;''')
    for name in ("sum16", "fold"):
        replace(tun + "direct_udp.rs", "fn " + name + "(", "pub(super) fn " + name + "(")
    pumps = "        let (mut pump_in, mut pump_out) = device::spawn_pumps("
    replace(listener, pumps, '''        #[cfg(target_os = "android")]
        let feedback = Arc::downgrade(&device);
''' + pumps)
    for spaces in (12, 16):
        pad = " " * spaces
        anchor = "\n" + pad + "self.tunnel.clone(),\n" + pad + ("udp_io," if spaces == 12 else "udp::UdpIo::Lwip(socket),")
        replace(listener, anchor, '\n' + pad + '#[cfg(target_os = "android")]\n' + pad + 'feedback.clone(),' + anchor)
    weak = '    #[cfg(target_os = "android")]\n    feedback: std::sync::Weak<super::TunDevice>,'
    for anchor in ("pub(super) async fn run_udp(", "struct FlowSpec {"):
        replace(udp, anchor, anchor + "\n" + weak)
    replace(udp, "            FlowSpec {\n                rx,", '''            FlowSpec {
                #[cfg(target_os = "android")]
                feedback: feedback.clone(),
                #[cfg(target_os = "android")]
                direct: Arc::clone(&uplink.direct),
                #[cfg(target_os = "android")]
                grant: Arc::clone(&uplink.grant),
                rx,''')
    replace(udp, "    let FlowSpec {", '''    let FlowSpec {
        #[cfg(target_os = "android")]
        feedback,
        #[cfg(target_os = "android")]
        direct,
        #[cfg(target_os = "android")]
        grant,''')
    for spaces, exit_flow in ((16, "break 'flow"), (28, "break")):
        pad = " " * (spaces + 4)
        anchor = pad + exit_flow + ' Err(format!("upstream write {dst_addr}: {e}"));'
        replace(udp, anchor, indent('''#[cfg(target_os = "android")]
if uid.is_some() && conn.minclash_raw_udp() {
    super::android_feedback::report(&feedback, src, dst, &data, &e);
}''', pad) + "\n" + anchor)
    # Unit fixtures have no live TUN device.
    fixtures = plan.read(udp).split("#[cfg(test)]\nmod tests {", 1)[1]
    if fixtures.count("run_udp(\n") != 5 or fixtures.count("FlowSpec {\n") != 2:
        raise RuntimeError("Unexpected TUN UDP test fixtures")
    replace(udp, fixtures, fixtures.replace("run_udp(\n", 'run_udp(\n            #[cfg(target_os = "android")] std::sync::Weak::new(),\n')
            .replace("FlowSpec {\n", 'FlowSpec {\n            #[cfg(target_os = "android")] feedback: std::sync::Weak::new(),\n            #[cfg(target_os = "android")] direct: Default::default(),\n            #[cfg(target_os = "android")] grant: Default::default(),\n'))


def apply_udp_uplink(tun, replace):
    udp = tun + "udp.rs"
    # Android's mips stack receives from lwIP. Only change the UDP ingress
    # channel, not TCP, replies, the device queue or the batching window.
    replace("crates/meow-lwip/rust/core.rs",
            "        let (udp_in_tx, udp_in_rx) = tokio::sync::mpsc::channel(udp_buffer_size);",
            '''        let ingress = if cfg!(target_os = "android") { udp_buffer_size.max(128) } else { udp_buffer_size };
        let (udp_in_tx, udp_in_rx) = tokio::sync::mpsc::channel(ingress);''')
    replace(udp, "struct FlowSpec {", '''struct FlowSpec {
    #[cfg(target_os = "android")]
    direct: Arc<std::sync::atomic::AtomicBool>,
    #[cfg(target_os = "android")]
    grant: Arc<super::android_udp::Grant>,''')
    replace(udp, "        let (tx, rx) = mpsc::channel(FLOW_QUEUE);", '''        #[cfg(target_os = "android")]
        let uplink = super::android_udp::Uplink::default();
        #[cfg(target_os = "android")]
        let (tx, rx) = mpsc::channel(FLOW_QUEUE + super::android_udp::EXTRA);
        #[cfg(not(target_os = "android"))]
        let (tx, rx) = mpsc::channel(FLOW_QUEUE);''')
    replace(udp, "    drop(_route);", '''    drop(_route);
    #[cfg(target_os = "android")]
    direct.store(conn.minclash_raw_udp(), Ordering::Release);''')
    replace(udp, "        let data = match flows.get(&key) {", "        let data = match current_entry {")
    replace(udp, "                match entry.tx.try_send(data) {", '''                #[cfg(target_os = "android")]
                if !entry.uplink.admit(entry.tx.capacity(), data.len()) && !entry.tx.is_closed() {
                    continue;
                }
                match entry.tx.try_send(data) {''')

    # Try a single non-blocking write on the established socket. Only WouldBlock
    # or an unsupported transport falls back to the cancellable async write.
    for path, anchor, body in (
        ("meow-common/src/conn.rs", "pub trait ProxyPacketConn: Send + Sync {",
         "        let _ = (buf, addr);\n        None"),
        ("meow-proxy/src/direct.rs", "impl ProxyPacketConn for DirectPacketConn {",
         '''        let result = match self.bound {
            Some(_) => self.socket.try_send(buf),
            None => self.socket.try_send_to(buf, meow_common::canonical_socket_addr(*addr)),
        };
        match result {
            Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => None,
            other => Some(other.map_err(MeowError::Io)),
        }'''),
        ("meow-tunnel/src/udp.rs", "impl ProxyPacketConn for CountedPacketConn {",
         '''        let result = self.conn.minclash_try_write(buf, addr)?;
        if let Ok(n) = &result {
            self.stats.record_upload(&self.counters, *n as Int);
        }
        Some(result)'''),
    ):
        result = "Result" if path.startswith("meow-common") else "meow_common::Result"
        replace("crates/" + path, anchor, anchor + f'''
    #[cfg(target_os = "android")]
    fn minclash_try_write(&self, buf: &[u8], addr: &SocketAddr) -> Option<{result}<usize>> {{
{body}
    }}
''')
    replace(udp, "                        let write_result = tokio::select! {", '''                        #[cfg(target_os = "android")]
                        let (data, immediate) = {
                            // Amortize timer and select setup over a short run of
                            // successful, immediately writable raw datagrams.
                            // Never prefetch a second packet during a blocked write.
                            let mut current = data;
                            let mut remaining = 7;
                            loop {
                                grant.drained(rx.capacity());
                                if flush.is_flushed() { break 'flow Ok(()); }
                                let result = conn.minclash_try_write(&current, &dst_addr);
                                if !matches!(&result, Some(Ok(n)) if *n == current.len()) {
                                    if remaining < 7 {
                                        idle.as_mut().reset(next_deadline(udp_timeout));
                                    }
                                    break (current, result);
                                }
                                if remaining == 0 || !up_rx.is_empty() || up_rx.is_closed() || rx.is_closed() {
                                    break (current, result);
                                }
                                let Ok(next) = rx.try_recv() else { break (current, result); };
                                current = next;
                                remaining -= 1;
                            }
                        };
                        #[cfg(not(target_os = "android"))]
                        let immediate = None;
                        let write_result = if let Some(result) = immediate {
                            result
                        } else { tokio::select! {''')
    replace(udp, "                        };\n                        match write_result {",
            "                        }};\n                        match write_result {")


def apply_udp(tun, replace):
    udp = tun + "udp.rs"
    # Identify the actual transport, including DIRECT selected through a group.
    # Never infer datagram atomicity from the outer rule or a proxy name.
    raw_udp = "    fn minclash_raw_udp(&self) -> bool"
    for path, anchor, body in (
        ("meow-common/src/conn.rs", "pub trait ProxyPacketConn: Send + Sync {", "false"),
        ("meow-proxy/src/direct.rs", "impl ProxyPacketConn for DirectPacketConn {", "true"),
        ("meow-tunnel/src/udp.rs", "impl ProxyPacketConn for CountedPacketConn {", "self.conn.minclash_raw_udp()"),
    ):
        replace("crates/" + path, anchor, anchor + '\n    #[cfg(target_os = "android")]\n'
                + raw_udp + " { " + body + " }\n")
    for indent_size, exit_flow in ((16, "break 'flow"), (28, "break")):
        pad = " " * indent_size
        anchor = pad + 'Err(e) => {\n' + pad + '    ' + exit_flow + ' Err(format!("upstream write {dst_addr}: {e}"));'
        replace(udp, anchor, indent('''#[cfg(target_os = "android")]
Err(e) if super::android_udp::packet_error(conn.minclash_raw_udp(), &e) => {
    debug!("tun UDP: dropping failed datagram, keeping socket: {e}");
}''', pad) + "\n" + anchor)
    replace(udp, "    loop {\n        let packet = tokio::select! {\n            packet = incoming.next() => packet,", '''    #[cfg(target_os = "android")]
    let mut burst = super::android_udp::Burst::default();
    loop {
        #[cfg(target_os = "android")]
        let ready = burst.pop();
        #[cfg(not(target_os = "android"))]
        let ready: Option<(UdpPkt, ())> = None;
        // Already checked datagrams need no additional JoinSet poll. The
        // bounded burst ends before reading another socket-table snapshot.
        let (packet, checked) = if let Some((packet, owner)) = ready {
            (Some(packet), Some(owner))
        } else {
            let packet = tokio::select! {
            packet = incoming.next() => packet,''')
    replace(udp, "        };\n        let Some((data, src, dst)) = packet else {", '''            };
            (packet, None)
        };
        let Some((data, src, dst)) = packet else {''')
    replace(udp, "type FlowKey = (SocketAddr, SocketAddr);",
            "type FlowKey = (SocketAddr, SocketAddr, Option<u32>);")
    replace(udp, '''        if is_looping_dst(dst.ip(), tun_net) {
            debug!("tun UDP: dropping non-routable dst {dst} (from {src})");
            continue;
        }

''', "")
    replace(udp, "        if dns_hijack && dst.port() == 53 {", '''        let hijack = dns_hijack && dst.port() == 53;
        if !hijack && is_looping_dst(dst.ip(), tun_net) {
            debug!("tun UDP: dropping non-routable dst {dst} (from {src})");
            continue;
        }
        #[cfg(target_os = "android")]
        let flow_owner = {
            use super::{android_owner, android_webrtc};
            // Apply to every candidate, including packets on established UDP flows.
            let filter = android_webrtc::udp_candidate(dst.port(), &data);
            let owns_flow = !hijack && tunnel.inner().android_socket_ownership_enabled();
            if filter || owns_flow {
                let owner = if let Some(owner) = checked {
                    owner
                } else {
                    let endpoints = burst.drain_ready(src, dst, || incoming.next().now_or_never().flatten());
                    if endpoints.is_empty() {
                        burst.checked(android_owner::lookup(Network::Udp, src, dst).await)
                    } else {
                        burst.checked_batch(android_owner::lookup_udp(endpoints).await)
                    }
                };
                if filter && owner.and_then(|owner| android_owner::package_name(owner.uid))
                    .is_some_and(|package| android_webrtc::blocks_package(&package))
                {
                    continue;
                }
                owner.filter(|_| owns_flow)
            } else {
                None
            }
        };
        #[cfg(target_os = "android")]
        let uid = flow_owner.map(|owner| owner.uid);
        #[cfg(not(target_os = "android"))]
        let uid = None;
        if hijack {''')
    replace(udp, "        let key = (src, dst);", '''        #[cfg(target_os = "android")]
        if uid.is_none() && !meow_common::minclash_protection::policy().apps.is_empty() {
            continue;
        }
        let key = (src, dst, uid);
        #[cfg(target_os = "android")]
        let inode = flow_owner.and_then(|owner| owner.inode);
        let mut current_entry = flows.map.get_mut(&key);
        #[cfg(target_os = "android")]
        if let Some((old, task)) = current_entry.as_deref_mut().and_then(|entry| entry.android_socket.as_mut()) {
            if super::android_udp::replaced(old, inode) {
                // Stop the old relay instead of letting it drain queued writes.
                task.abort();
                flow_owners.remove(&task.id());
                current_entry = None;
                flows.remove(&key);
                debug!("tun UDP: application socket replaced, routing fresh flow");
            }
        }''')
    replace(udp, "struct FlowEntry {", '''struct FlowEntry {
    #[cfg(target_os = "android")]
    uplink: super::android_udp::Uplink,
    #[cfg(target_os = "android")]
    android_socket: Option<(Option<u64>, tokio::task::AbortHandle)>,''')
    for task, binding in (("Some(task_id)", "Some((inode, task))"), ("None", "None"), ("Some(id)", "None")):
        anchor = "task_id: " + task + ","
        pad = " " * (16 if task == "Some(task_id)" else 20)
        replace(udp, anchor, anchor + '\n' + pad + '#[cfg(target_os = "android")]\n'
                + pad + "android_socket: " + binding + ",\n" + pad + '#[cfg(target_os = "android")]\n'
                + pad + ("uplink," if task == "Some(task_id)" else "uplink: Default::default(),"))
    replace(udp, "    let (src, dst) = spec.key;", "    let (src, dst, _) = spec.key;")
    replace(udp, "        key: (src, dst),", "        key: (src, dst, uid),")
    replace(udp, "        in_name: in_name.into(),\n        ..Default::default()", '''        in_name: in_name.into(),
        uid,
        ..Default::default()''')
    replace(udp, "    // A named entry's `proxy`/`rule` override stamps before sniffing", '''    #[cfg(target_os = "android")]
    if !super::android_owner::apply(&mut metadata, uid) {
        return Err("MINCLASH_ORIGIN_UNKNOWN".into());
    }
    // A named entry's `proxy`/`rule` override stamps before sniffing''')
    for fixture in (
        "(src, dst),\n                FlowEntry",
        "(([10, 0, 0, 1], 10000).into(), ([8, 8, 8, 8], 53).into())",
        "(([10, 0, 0, 1], 10001).into(), ([8, 8, 8, 8], 53).into())",
        "([127, 0, 0, 1], port).into(),\n                    )",
    ):
        if fixture.startswith("(src"):
            replacement = fixture.replace("dst)", "dst, None)", 1)
        elif "\n" in fixture:
            replacement = fixture.replace("\n", "\n                        None,\n", 1)
        else:
            replacement = fixture[:-1] + ", None)"
        replace(udp, fixture, replacement)
    test_key = "(([10, 0, 0, 2], 12345).into(), ([192, 0, 2, 1], 443).into())"
    for prefix in ("key: ", "let key = "):
        replace(udp, prefix + test_key, prefix + test_key[:-1] + ", None)")


def apply_app_traffic(replace):
    stats = "crates/meow-tunnel/src/statistics.rs"
    replace(stats, "    pub fn active_connections(&self) -> Vec<ConnectionInfo> {", '''    #[cfg(target_os = "android")]
    pub fn minclash_outlets(&self, uid: u32) -> BTreeMap<String, String> {
        let mut outlets = BTreeMap::<String, String>::new();
        for entry in self.connections.iter() {
            let conn = entry.value();
            if conn.metadata.uid != Some(uid) { continue; }
            let Some(node) = conn.chains.first() else { continue };
            // The core emits fixed-width UTC RFC3339 timestamps at second precision.
            let start = conn.start.as_str();
            if outlets.get(node.as_ref()).is_none_or(|prev| prev.as_str() < start) {
                outlets.insert(node.to_string(), start.to_owned());
            }
        }
        outlets
    }

    pub fn active_connections(&self) -> Vec<ConnectionInfo> {''')
    replace(stats, "    proxy: Option<Arc<ProxyTraffic>>,\n    /// Where the traffic ledger", '''    proxy: Option<Arc<ProxyTraffic>>,
    #[cfg(target_os = "android")]
    minclash_app: Option<Arc<ProxyTraffic>>,
    /// Where the traffic ledger''')
    replace(stats, "        proxy: Option<Arc<ProxyTraffic>>,\n        metadata: &Metadata,\n        udp: bool,",
            '''        proxy: Option<Arc<ProxyTraffic>>,
        metadata: &Metadata,
        #[cfg(target_os = "android")] minclash_app: Option<Arc<ProxyTraffic>>,
        udp: bool,''')
    replace(stats, "            ledger,\n", '''            ledger,
            #[cfg(target_os = "android")]
            minclash_app,
''')
    initialize = "            proxy: None,"
    replace(stats, initialize, initialize + '''
            #[cfg(target_os = "android")]
            minclash_app: None,''')
    replace(stats, "    proxy_traffic: DashMap<Arc<str>, Arc<ProxyTraffic>>,", '''    proxy_traffic: DashMap<Arc<str>, Arc<ProxyTraffic>>,
    #[cfg(target_os = "android")]
    minclash_apps: Mutex<BTreeMap<i64, Arc<ProxyTraffic>>>,''')
    replace(stats, "            proxy_traffic: DashMap::new(),", '''            proxy_traffic: DashMap::new(),
            #[cfg(target_os = "android")]
            minclash_apps: Mutex::new(BTreeMap::from([(-1, Arc::new(ProxyTraffic::default()))])),''')
    for metadata, preceding in (("metadata", "proxy,\n            metadata,\n            true,"),
                                ("&metadata", "&metadata,\n            false,\n            || Some(self.route"),
                                ("metadata", "metadata,\n            false,\n            || route,")):
        argument = f"{metadata},\n"
        replacement = preceding.replace(argument, argument + f'''            #[cfg(target_os = "android")]
            self.minclash_app_counter({metadata}),
''')
        replace(stats, preceding, replacement)
    for direction in ("upload", "download"):
        record = f"        counters.{direction}.fetch_add(n, Ordering::Relaxed);"
        replace(stats, record, record + f'''
        #[cfg(target_os = "android")]
        if let Some(app) = &counters.minclash_app {{
            app.add_{direction}(n);
        }}''')
    replace(stats, "    pub fn proxy_counters(&self, proxy: &str) -> Option<Arc<ProxyTraffic>> {",
            '''    #[cfg(target_os = "android")]
    fn minclash_app_counter(&self, metadata: &Metadata) -> Option<Arc<ProxyTraffic>> {
        if metadata.conn_type != meow_common::ConnType::Tun {
            return None;
        }
        let uid = metadata.uid.filter(|uid| (1..=i32::MAX as u32).contains(uid)).map_or(-1, i64::from);
        let mut apps = self.minclash_apps.lock();
        if let Some(counter) = apps.get(&uid) {
            return Some(Arc::clone(counter));
        }
        if apps.len() > 512 {
            return apps.get(&-1).cloned();
        }
        Some(Arc::clone(apps.entry(uid).or_default()))
    }

    #[cfg(target_os = "android")]
    pub fn minclash_app_totals(&self) -> BTreeMap<i64, (Int, Int)> {
        self.minclash_apps.lock().iter().filter_map(|(&uid, counter)| {
            let totals = (counter.upload_bytes(), counter.download_bytes());
            (totals != (0, 0)).then_some((uid, totals))
        }).collect()
    }

    pub fn proxy_counters(&self, proxy: &str) -> Option<Arc<ProxyTraffic>> {''')


def apply_protection(plan, overlay, replace, tunnel):
    common = "crates/meow-common/src/"
    plan.add(common + "minclash_instance.rs", overlay / "minclash_instance.rs")
    plan.add(common + "minclash_protection.rs", overlay / "minclash_protection.rs")
    replace(common + "lib.rs", "pub mod process_lookup;", '''#[cfg(target_os = "android")]
pub mod minclash_instance;
#[cfg(target_os = "android")]
pub mod minclash_protection;
pub mod process_lookup;''')
    replace(common + "metadata.rs", "    pub internal: bool,", '''    pub internal: bool,
    #[cfg(target_os = "android")]
    #[serde(skip)]
    pub minclash_protected: bool,''')
    replace(common + "metadata.rs", "            internal: false,", '''            internal: false,
            #[cfg(target_os = "android")]
            minclash_protected: false,''')
    replace(common + "metadata.rs", "            internal: self.internal,", '''            internal: self.internal,
            #[cfg(target_os = "android")]
            minclash_protected: self.minclash_protected,''')
    replace(common + "socket_protect.rs",
            "async fn resolve_addrs_system(host: &str, port: u16) -> io::Result<Vec<SocketAddr>> {",
            '''async fn resolve_addrs_system(host: &str, port: u16) -> io::Result<Vec<SocketAddr>> {
    #[cfg(target_os = "android")]
    crate::minclash_protection::system_dns_blocked()?;''')

    replace(tunnel, "        let mut scratch = DecisionHits::default();", '''        #[cfg(target_os = "android")]
        if metadata.minclash_protected {
            let name = metadata.uid.and_then(|uid| meow_common::minclash_protection::policy().apps.get(&uid))?;
            let proxy = route.proxies.get(name.as_str())?;
            meow_common::minclash_protection::check_outbound(proxy.adapter_type(), metadata).ok()?;
            return Some(ResolvedTarget {
                adapter: Arc::clone(proxy) as Arc<dyn ProxyAdapter>,
                rule_name: SmolStr::new_static("MinClashProtection"),
                rule_payload: SmolStr::from(name.as_str()),
                route: Arc::clone(route),
            });
        }
        let mut scratch = DecisionHits::default();''')
    replace(tunnel, "    pub async fn resolve_proxy_lazy(&self, metadata: &mut Metadata) -> Option<ResolvedTarget> {",
            '''    pub async fn resolve_proxy_lazy(&self, metadata: &mut Metadata) -> Option<ResolvedTarget> {
        #[cfg(target_os = "android")]
        if metadata.minclash_protected {
            return self.resolve_proxy_flow(metadata).await;
        }''')

    proxy_parser = "crates/meow-config/src/proxy_parser.rs"
    for method, conn in (("dial_tcp", "ProxyConn"), ("dial_udp", "ProxyPacketConn")):
        signature = f"    async fn {method}(&self, metadata: &Metadata) -> Result<Box<dyn {conn}>> {{"
        wrapped = signature + "\n        " + ("// The node's resolved dialer opts"
                                               if method == "dial_tcp" else "meow_common::dialer_opts_scope(")
        guard = '''\n        #[cfg(target_os = "android")]
        meow_common::minclash_protection::check_outbound(self.adapter_type(), metadata)?;'''
        replace(proxy_parser, wrapped, signature + guard + wrapped[len(signature):])
        replace("crates/meow-proxy/src/direct.rs", signature, signature + guard)
        chained = signature + "\n        " + ("// `[dialer, inner]`:" if method == "dial_tcp"
                                               else "if !self.transparent {")
        replace("crates/meow-proxy/src/group/dialer_proxy.rs", chained, signature + guard + chained[len(signature):])
    replace("crates/meow-proxy/src/direct.rs",
            "            let addrs: Vec<SocketAddr> =\n                tokio::net::lookup_host(",
            '''            #[cfg(target_os = "android")]
            meow_common::minclash_protection::system_dns_blocked()?;
            let addrs: Vec<SocketAddr> =
                tokio::net::lookup_host(''')
    replace(proxy_parser, '    if let Some(v) = config.get("dns") {\n        let entries:', '''    let nameservers = config.get("dns");
    #[cfg(target_os = "android")]
    let nameservers = nameservers.filter(|_| meow_common::minclash_protection::policy().strict_dns.is_none());
    if let Some(v) = nameservers {
        let entries:''')

    # Mihomo's #DIRECT selects direct transport. For encrypted resolvers
    # meow interprets a fragment as TLS SNI, breaking certificate validation.
    # Normalize at the entry parser so policies and live reloads agree and
    # the original URLs remain intact for controller saves.
    replace("crates/meow-dns/src/upstream.rs", "        let mut head: Cow<'_, str> = Cow::Borrowed(s);", '''
        #[cfg(target_os = "android")]
        let s = if is_encrypted_form && s.ends_with("#DIRECT")
            && std::env::var("MINCLASH_MODULE_TRIAL").as_deref() == Ok("1")
        {
            s.strip_suffix("#DIRECT").unwrap_or(s)
        } else {
            s
        };
        let mut head: Cow<'_, str> = Cow::Borrowed(s);''')

    # Keep private nodes in their provider. Promoting them to top-level
    # proxies would expose them to include-all-proxies subscription groups.
    provider = "crates/meow-config/src/proxy_provider.rs"
    replace(provider, "enum Vehicle {\n    File(PathBuf),", '''enum Vehicle {
    Inline,
    File(PathBuf),''')
    replace(provider, '            t => return Err(format!("unknown proxy-provider type \'{t}\'")),', '''
            #[cfg(target_os = "android")]
            "inline" if crate::module_trial::enabled() => (Vehicle::Inline, "Inline"),
            t => return Err(format!("unknown proxy-provider type '{t}'")),''')
    replace(provider, "            Vehicle::File(path) => tokio::fs::read_to_string(path)", '''
            Vehicle::Inline => self.def.extra.get("payload")
                .map(|payload| (payload.0.to_string(), None))
                .ok_or_else(|| "inline proxy-provider requires a payload".to_owned()),
            Vehicle::File(path) => tokio::fs::read_to_string(path)''')
    replace(provider, "            Vehicle::File(_) => Err(e),", "            Vehicle::File(_) | Vehicle::Inline => Err(e),")
    replace(provider, "matches!(self.vehicle, Vehicle::File(_))",
            "matches!(self.vehicle, Vehicle::File(_) | Vehicle::Inline)")
    replace(provider, "if matches!(provider.vehicle, Vehicle::File(_)) {", "if provider.is_file_vehicle() {")
    replace(provider, "if strict && self.is_file_vehicle() {",
            "if (strict && self.is_file_vehicle()) || matches!(self.vehicle, Vehicle::Inline) {")

    dns_parser = "crates/meow-config/src/dns_parser.rs"
    replace(dns_parser, "    validate_node_policy_sources(raw)?;", '''    #[cfg(target_os = "android")]
    let protection = {
        let policy = meow_common::minclash_protection::policy();
        for target in policy.apps.values().chain(policy.strict_dns.iter().map(|dns| &dns.proxy)) {
            if !proxy_registry.contains_key(target.as_str()) {
                anyhow::bail!("protected proxy is missing: {target}");
            }
        }
        policy
    };
    validate_node_policy_sources(raw)?;''')
    replace(dns_parser, "    // The same `prefer-h3` rewrite for `nameserver-policy` values", '''    #[cfg(target_os = "android")]
    let (main_urls, direct_ns_urls) = if let Some(policy) = &protection.strict_dns {
        let through_proxy = |mut entries: Vec<NameServerEntry>| {
            for entry in &mut entries {
                entry.proxy = Some(policy.proxy.clone());
            }
            entries
        };
        (through_proxy(main_urls), through_proxy(direct_ns_urls))
    } else {
        (main_urls, direct_ns_urls)
    };

    // The same `prefer-h3` rewrite for `nameserver-policy` values''')
    replace(dns_parser, '''        Some(Arc::new(
            Resolver::new_with_bootstrap_with_proxies(
                proxy_ns_urls,''', '''        let resolver = Resolver::new_with_bootstrap_with_proxies(
                proxy_ns_urls,''')
    replace(dns_parser, '''            .map_err(|e| anyhow::anyhow!("proxy-server-nameserver: {e}"))?,
        ))
    };''', '''            .map_err(|e| anyhow::anyhow!("proxy-server-nameserver: {e}"))?;
        #[cfg(target_os = "android")]
        let resolver = if protection.strict_dns.as_ref().is_some_and(|policy| policy.bootstrap) {
            resolver.with_minclash_bootstrap()
        } else {
            resolver
        };
        Some(Arc::new(resolver))
    };''')

    resolver = "crates/meow-dns/src/resolver.rs"
    replace(resolver, "    direct: Option<Arc<Resolver>>,", '''    direct: Option<Arc<Resolver>>,
    #[cfg(target_os = "android")]
    minclash_bootstrap: bool,''')
    for initializer in ("            direct: None,\n        }\n    }",
                        "            direct: None,\n        })\n    }"):
        replace(resolver, initializer, initializer.replace("            direct: None,",
                '''            direct: None,
            #[cfg(target_os = "android")]
            minclash_bootstrap: false,'''))
    replace(resolver, "    /// Resolve `host` to every enabled address.", '''    #[cfg(target_os = "android")]
    pub fn with_minclash_bootstrap(mut self) -> Self {
        self.minclash_bootstrap = true;
        self
    }

    /// Resolve `host` to every enabled address.''')
    replace(resolver, "        if meow_common::socket_protect::in_dns_via_proxy_dial() {", '''        let in_proxy_dial = meow_common::socket_protect::in_dns_via_proxy_dial();
        #[cfg(target_os = "android")]
        let in_proxy_dial = in_proxy_dial && !self.minclash_bootstrap;
        if in_proxy_dial {''')
    replace(resolver, "            let mut ips: Vec<IpAddr> = tokio::net::lookup_host((host, 0u16))", '''            #[cfg(target_os = "android")]
            meow_common::minclash_protection::system_dns_blocked()?;
            let mut ips: Vec<IpAddr> = tokio::net::lookup_host((host, 0u16))''')
    replace("crates/meow-dns/src/client.rs", "            conn_type: ConnType::Inner,\n            host,",
            '''            conn_type: ConnType::Inner,
            #[cfg(target_os = "android")]
            minclash_protected: meow_common::minclash_protection::policy().strict_dns.is_some(),
            host,''')

def apply_private_dns(plan, overlay, tun):
    replace = plan.replace
    for name in ("private_dns.rs", "dns_scope.rs", "system_dns.rs"):
        plan.add(tun + name, overlay / name)
    replace(tun + "mod.rs", "mod android_owner;", 'mod android_owner;\n#[cfg(target_os = "android")]\nmod private_dns;')
    replace("crates/meow-config/src/raw.rs", "pub struct RawDns {", '''pub struct RawDns {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub minclash_private_apps: Option<Vec<String>>,''')
    resolver = "crates/meow-dns/src/resolver.rs"
    replace(resolver, "    minclash_bootstrap: bool,", '''    minclash_bootstrap: bool,
    #[cfg(target_os = "android")]
    pub private_apps: Option<Vec<String>>,''')
    for end in ("        }\n    }", "        })\n    }"):
        key = "            minclash_bootstrap: false,\n" + end
        replace(resolver, key, key.replace("false,", 'false,\n            #[cfg(target_os = "android")]\n            private_apps: None,'))
    key = "    let resolver = Arc::new(resolver);\n    Ok(DnsConfig {"
    replace("crates/meow-config/src/dns_parser.rs", key,
            '    #[cfg(target_os = "android")]\n    { resolver.private_apps = dns.minclash_private_apps.clone(); }\n' + key)
    replace(tun + "mod.rs", "mod private_dns;", '''mod private_dns;
#[cfg(target_os = "android")]
pub mod system_dns;''')
    main = "crates/meow-app/src/main.rs"
    replace(main, "    tunnel.spawn_background_tasks();", '''    tunnel.spawn_background_tasks();
    #[cfg(all(target_os = "android", feature = "listener-tun"))]
    meow_listener::tun::system_dns::start(tunnel.clone());''')
    client = "crates/meow-dns/src/client.rs"
    key = "    async fn query_parsed(&self, query: Query)"
    replace(client, key, '''    #[cfg(target_os = "android")]
    pub fn system_reply(bytes: &[u8]) -> Option<Vec<u8>> {
        let mut reply = Message::from_bytes(bytes).ok()?;
        for record in reply.answers.iter_mut().chain(&mut reply.authorities).chain(&mut reply.additionals) {
            record.ttl = 0;
        }
        reply.to_bytes().ok()
    }

    #[cfg(target_os = "android")]
    pub async fn private_wire(proxy: DnsProxy, wire: &[u8]) -> Option<Vec<u8>> {
        let request = Message::from_bytes(wire).ok()?;
        let [question] = request.queries.as_slice() else { return None };
        if request.metadata.message_type != MessageType::Query || request.metadata.op_code != OpCode::Query {
            return None;
        }
        let expected = ExpectedResponse { id: request.metadata.id, query: question.clone() };
        let client = Self::doh("1.1.1.1:443".parse().ok()?, "1.1.1.1", "/dns-query").with_proxy(proxy);
        let reply = tokio::time::timeout(Duration::from_secs(5), client.exchange(wire, &expected)).await.ok()?.ok()?;
        reply.to_bytes().ok()
    }

''' + key)
    for method in ("read_dns_frame<", "write_dns_frame<", "answer_wire("):
        key = "async fn " + method
        replace("crates/meow-dns/src/server.rs", key, "pub " + key)
    for spaces in (40, 36):
        pad = " " * spaces
        prefix = pad[:-4]
        invocation = "meow_dns::server::serve_tcp_stream(\n" + pad + "stream,\n" + pad + "tunnel.resolver_slot(),\n" + pad + "dns_budget,\n" + prefix + ")\n" + prefix + ".await"
        replace(tun + "mod.rs", prefix + "if let Err(e) = " + invocation,
                prefix + '#[cfg(not(target_os = "android"))]\n' + prefix + "let dns_result = " + invocation + ";\n"
                + prefix + '#[cfg(target_os = "android")]\n' + prefix
                + "let dns_result = private_dns::serve_tcp(stream, &tunnel, src, dst, dns_budget).await;\n"
                + prefix + "if let Err(e) = dns_result")
    key = "        if hijack {\n            let resolver = tunnel.resolver();"
    replace(tun + "udp.rs", key, key + '''
            #[cfg(target_os = "android")]
            if resolver.private_apps.is_some() {
                let owner = match checked.flatten() {
                    Some(owner) => Some(owner),
                    None => super::android_owner::lookup(Network::Udp, src, dst).await,
                };
                let uid = owner.map(|o| o.uid);
                if let Some(path) = super::private_dns::route(&tunnel, uid) {
                    let Ok(permit) = Arc::clone(&hijack_permits).try_acquire_owned() else {
                        note_hijack_drop(&hijack_dropped);
                        continue;
                    };
                    let reply_tx = reply_tx.clone();
                    let tunnel = tunnel.clone();
                    tasks.spawn(async move {
                        let _permit = permit;
                        if let Some(response) = super::private_dns::answer(&tunnel, path, &data).await {
                            let _ = reply_tx.try_send((response, dst, src));
                        }
                    });
                    continue;
                }
            }''')
