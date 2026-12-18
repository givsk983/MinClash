package io.minclash.app;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.Yaml;

public final class RustCompatibilityCheck {
    private static final String ADDRESS = "https://example.org/private-token";
    private static final String LIVE = "state=running\nenabled=1\nhealth=1\ncontrol=1\nvalidate=1\ncore_running=1\ntun4=1\ncontroller_ready=1\n";
    private static final String RUST = "rust_standalone=1\nrevision=44\n";
    private static final String SECRET = "DO-NOT-ECHO";
    private static final SubscriptionCatalog.Entry ENTRY = new SubscriptionCatalog.Entry("Example", ADDRESS);
    private static final List<String> cases = new ArrayList<>();

    public static void main(String[] args) throws Exception {
        Module.Status rust = Module.parseStatus(LIVE + RUST + "protection=1\n");
        Module.Status stopped = Module.parseStatus("state=stopped\nenabled=1\n" + RUST);
        Module.Status go = Module.parseStatus("state=stopped\nversion=1.3.2\nrevision=44\npending=1.3.2\npending_revision=44\n");
        Module.Status dual = Module.parseStatus(LIVE + "dual_core=1\ncore_backend=rust\npending=1.3.2\n");
        require(rust.supportsProtection() && !rust.supportsBypass() && !stopped.supportsBypass(), "installed marker while running and stopped");
        require(go.supportsBypass() && dual.supportsBypass() && go.dnsBackend() == Profile.DnsBackend.MIHOMO
            && dual.dnsBackend() == Profile.DnsBackend.DUAL, "pending upgrade and active backend do not identify a single-core install");
        require(!Module.parseStatus("state=missing\npending=1.3.2\n").supportsBypass(), "pending only");
        Module.Status sk = Module.parseStatus(LIVE + RUST + "app_managed=1\nprotection=1\n");
        require(!sk.supportsProtection() && !sk.supportsBypass() && !sk.protection, "SKRoot and stale protection flag");
        require(Module.parseStatus(LIVE + "app_managed=1\n").supportsBypass(), "SKRoot is independent of core type");
        rejects(sk::checkProtection, "不支持");
        rejects(Module.parseStatus(LIVE + "revision=44\nprotection=1\nhotspot_enabled=1\n")::checkProtection, "热点");
        rejects(() -> Module.parseStatus("state=stopped\nprotection_armed=1\n").checkHotspot(false), "互斥");
        rejects(() -> Module.parseStatus(LIVE + "protection_degraded=1\n").checkHotspot(false), "互斥");
        rejects(() -> rust.checkHotspot(true), "互斥");
        rust.checkHotspot(false);
        rust.checkProtection();
        require(new SettingsSearch("游戏直连").match("experimental", "", "", "", SettingsSearch.experimentalKeywords(false, true)) == null
            && new SettingsSearch("严格 DNS").match("experimental", "", "", "", SettingsSearch.experimentalKeywords(true, false)) == null
            && new SettingsSearch("绕过 TUN").match("experimental", "", "", "", SettingsSearch.experimentalKeywords(true, false)) != null,
            "capability-aware search");

        for (String name : List.of("TestGroup", "香港 + 50% / %20", "a+b?c", "東京 🚀")) {
            byte[] source = normalized("""
                proxies: [{name: Node, type: socks5, server: 192.0.2.2, port: 1080}]
                proxy-groups: [{name: '%s', type: select, proxies: [Node]}]
                rules: ['MATCH,DIRECT']
                """.formatted(name));
            RoutingStore.State original = new RoutingStore.State(source, Map.of(), ADDRESS).withProxyDns(name);
            RoutingStore.State saved = RoutingStore.decodeState(RoutingStore.encodeState(original));
            var data = new BackupArchive.Data(saved, List.of(ENTRY), Map.of(), 1, "4.5.8");
            var restored = BackupArchive.decode(BackupArchive.encode(data, new char[0]), new char[0]).state();
            byte[] output = render(restored, rust);
            byte[] legacy = render(saved, go);
            require(Arrays.equals(output, render(saved, stopped)) && Arrays.equals(source, saved.source()), "source unchanged and stable on stop");
            require(RoutingStore.needsDnsMigration(saved, TunSettings.DEFAULT, rust, legacy)
                && !RoutingStore.needsDnsMigration(saved, TunSettings.DEFAULT, rust, output)
                && RoutingStore.needsDnsMigration(saved, TunSettings.DEFAULT, go, output), "migrate old App output in either direction");
            rejects(() -> RoutingStore.needsDnsMigration(saved, TunSettings.DEFAULT, rust, source), "不一致");
            require(RoutingStore.canReload(rust, saved, saved.withApplications(Map.of("com.example.demo", "DIRECT")), output)
                && !RoutingStore.canReload(rust, saved, saved, legacy), "hot reload checks installed backend");
            Map<?, ?> dns = dns(output);
            require(dns.equals(dns(Profile.forLiveReload(output, "global", true))), "live packet retains DNS routing");
            require(dns.get("default-nameserver").equals(dns.get("proxy-server-nameserver")), "independent node bootstrap");
            for (String key : List.of("nameserver", "direct-nameserver")) {
                String url = first(dns, key);
                cases.add("proxy\t" + name + "\t" + url);
                require(URI.create(first(dns(legacy), key)).getFragment().equals(name), "Mihomo fragment decoding");
                String fallback = first(dns(render(saved, dual)), key);
                require(URI.create(fallback).getFragment().equals(name + "&h3=false"), "Mihomo dual-core fragment parameters");
                cases.add("dual\t" + name + "\t" + fallback);
            }
            if (name.equals("TestGroup")) cases.add("legacy\tTestGroup\t" + first(dns(legacy), "nameserver"));
            for (Object upstream : (List<?>) dns.get("proxy-server-nameserver")) {
                URI uri = URI.create(upstream.toString());
                require("DIRECT".equals(uri.getFragment()), "bootstrap must be explicit");
                cases.add("direct\t" + uri.getHost() + "\t" + uri);
            }
            var preview = SubscriptionPreview.compare(ENTRY, source, 1, false, saved, saved, null, rust.dnsBackend());
            require(!preview.proxyDnsConflict() && Arrays.equals(output, render(preview.rules(), rust)), "preview and restore agree");
        }

        var base = new RoutingStore.State(normalized("rules: ['MATCH,DIRECT']\n"), Map.of(), ADDRESS);
        var game = base.withBypassedApps(Set.of("com.example.game"));
        rejects(() -> render(game, stopped), "绕过");
        require(Profile.hasTunBypass(render(game, dual)) && !Profile.hasTunBypass(render(game.withBypassedApps(Set.of()), rust)), "legacy bypass and cleanup");
        require(new String(render(base.withApplications(Map.of("com.example.game", "DIRECT")), rust), StandardCharsets.UTF_8)
            .contains("PROCESS-NAME,com.example.game,DIRECT"), "ordinary direct remains available");
        for (int index = 0; index < 3; index++) {
            DnsSettings settings = DnsSettings.parse(DnsSettings.Mode.FAKE_IP, DnsSettings.Choice.ON, DnsSettings.Choice.FOLLOW,
                index == 0 ? "system\n1.1.1.1" : "1.1.1.1", index == 1 ? "system" : "", "",
                index == 2 ? "host.example = system" : "", "nas.example = 192.0.2.1");
            var old = RoutingStore.decodeState(RoutingStore.encodeState(base.withDnsSettings(settings)));
            rejects(() -> render(old, rust), "system");
            require(dns(render(old, go)).toString().contains("system"), "Go retains system");
            var archive = new BackupArchive.Data(game, List.of(ENTRY), Map.of(), 1, "4.5.8", List.of(old));
            var recovered = archive.withoutRustConflicts();
            require(archive.state().bypassedApps().size() == 1 && archive.inactiveProfiles().get(0).dnsSettings().hasSystem()
                && recovered.state().bypassedApps().isEmpty() && !recovered.inactiveProfiles().get(0).dnsSettings().hasSystem(),
                "user-requested backup cleanup preserves the original");
            DnsSettings cleaned = old.dnsSettings().withoutSystem();
            require(cleaned.hosts().equals(settings.hosts()) && cleaned.upstreams().equals(List.of("1.1.1.1"))
                && !dns(render(old.withDnsSettings(cleaned), rust)).toString().contains("system"), "surgical removal");
        }
        byte[] imported = normalized("dns: {proxy-server-nameserver-policy: {'+.example.org': [system]}, nameserver: [system]}\nrules: ['MATCH,DIRECT']\n");
        require(Profile.rustNotice(imported).contains("system") && first(dns(render(base.withSource(imported, ADDRESS), rust)), "nameserver").equals("system"),
            "warn but preserve subscription DNS");

        byte[] missing = normalized("proxies: [{name: DO-NOT-ECHO, type: trusttunnel}]\n");
        String placeholder = Profile.rustNotice(missing);
        require(placeholder.contains("无法连接") && !placeholder.contains("跳过") && !placeholder.contains(SECRET), "unavailable placeholder");
        String mixed = """
            proxies:
              - {name: DO-NOT-ECHO, type: tuic, server: private.example, password: private-token}
              - {name: b, type: ssr}
              - {name: c, type: hysteria}
              - {name: d, type: vmess, network: DO-NOT-ECHO}
              - {name: good, type: hysteria2, server: 192.0.2.2, port: 443, password: private-token}
            proxy-groups:
              - {name: BadGroup, type: select, proxies: [DO-NOT-ECHO]}
              - {name: Mixed, type: select, proxies: [good, DO-NOT-ECHO]}
              - {name: DirectMix, type: select, proxies: [good, DO-NOT-ECHO, DIRECT]}
            rules: ['MATCH,good']
            """;
        byte[] source = normalized(mixed);
        var stale = base.withProxyDns(SECRET);
        var preview = SubscriptionPreview.compare(ENTRY, source, 1, false, stale, stale, null, rust.dnsBackend());
        String notice = preview.compatibilityNotice();
        require(notice.contains("跳过") && notice.contains("TUIC") && notice.contains("SSR") && notice.contains("Hysteria 1")
            && notice.contains("VMess") && !notice.contains("Hysteria 2") && !notice.contains(SECRET) && !notice.contains("private"), "fixed redacted labels");
        require(preview.proxyDnsConflict() && preview.proxyDnsTargets().equals(List.of("Mixed", "good")), "no skipped leaf or empty group as DNS proxy");
        rejects(() -> render(preview.rules(), rust), "重新选择");
        render(preview.withRules(preview.rules().withProxyDns("good")).rules(), rust);
        require(SubscriptionPreview.compare(ENTRY, source, 1, false, stale, stale, null, go.dnsBackend()).compatibilityNotice().isEmpty(), "compatible backend");
        require(Profile.rustNotice(normalized("proxies: [{name: a, type: hysteria2}, {name: b, type: vmess, network: ws}, {name: c, type: vmess}]\n")).isEmpty(), "avoid false positives");
        require(Profile.rustNotice(normalized("proxy-providers: {p: {type: inline, payload: [{name: x, type: ssr}]}}\n")).contains("SSR"), "inline payload");
        rejects(() -> Profile.rustNotice(normalized("strict: true\n" + mixed)), "strict");
        rejects(() -> Profile.rustNotice(normalized("rules: ['AND,((PROCESS-PATH-REGEX,DO-NOT-ECHO)),DIRECT']\n")), "PROCESS-PATH");
        rejects(() -> Profile.rustNotice(normalized("sub-rules: {p: ['process-path,DO-NOT-ECHO,DIRECT']}\nrules: ['MATCH,DIRECT']\n")), "PROCESS-PATH");
        require(Profile.rustNotice(normalized("rules: ['DOMAIN,not-process-path.example,DIRECT']\n")).isEmpty(), "no substring match");
        Files.write(Path.of(args[0], "dns-cases.tsv"), cases, StandardCharsets.UTF_8);
        System.out.println("PASS: installed capabilities, migration, preview, restore, live DNS, legacy settings and redacted Rust compatibility.");
    }

    private static byte[] render(RoutingStore.State state, Module.Status status) throws IOException {
        return RoutingStore.render(state, TunSettings.DEFAULT, status);
    }
    private static byte[] normalized(String source) throws IOException { return Profile.normalize(source.getBytes(StandardCharsets.UTF_8)); }
    private static Map<?, ?> dns(byte[] input) { return (Map<?, ?>) ((Map<?, ?>) new Yaml().load(new String(input, StandardCharsets.UTF_8))).get("dns"); }
    private static String first(Map<?, ?> dns, String key) { return ((List<?>) dns.get(key)).get(0).toString(); }
    private interface Action { void run() throws Exception; }
    private static void rejects(Action action, String label) throws Exception {
        try { action.run(); throw new AssertionError("expected rejection: " + label); }
        catch (IOException expected) {
            require(expected.getMessage().contains(label) && !expected.getMessage().contains(SECRET)
                && !expected.getMessage().contains("private"), "redacted rejection for " + label);
        }
    }
    private static void require(boolean ok, String label) { if (!ok) throw new AssertionError(label); }
}
