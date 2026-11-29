package io.minclash.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.yaml.snakeyaml.Yaml;

public final class DnsSettingsCheck {
    private static final String ADDRESS = "https://example.org/minclash.yaml";

    public static void main(String[] args) throws Exception {
        byte[] source = input("""
            dns:
              enhanced-mode: redir-host
              default-nameserver: [223.5.5.5]
              nameserver: [system]
              nameserver-policy:
                LAN.Example: 192.168.1.1
                '+.other.example': 223.5.5.5
            hosts: {old.example: 192.0.2.1}
            sniffer: {sniff: {}}
            rules: ['MATCH,DIRECT']
            """);
        DnsSettings advanced = DnsSettings.parse(DnsSettings.Mode.FAKE_IP, DnsSettings.Choice.ON, DnsSettings.Choice.ON,
            "https://223.5.5.5/dns-query\n1.1.1.1", "tls://1.1.1.1", "  +.例子.com. \n+.example.com",
            "lan.example = 192.168.1.53", "nas.example = 192.0.2.22");
        RoutingStore.State normal = new RoutingStore.State(source, Map.of(), ADDRESS);
        RoutingStore.State state = normal.withDnsSettings(advanced);
        byte[] rendered = RoutingStore.render(state);
        Map<?, ?> root = yaml(rendered);
        Map<?, ?> dns = (Map<?, ?>) root.get("dns");
        require(dns.get("ipv6").equals(true) && dns.get("enhanced-mode").equals("fake-ip"), "mode and IPv6 are applied");
        require(dns.get("nameserver").equals(advanced.upstreams()) && dns.get("proxy-server-nameserver").equals(advanced.nodeUpstreams()),
            "general and node resolvers have separate fields");
        require(dns.get("fake-ip-filter").equals(List.of("+.xn--fsqu00a.com", "+.example.com")), "exceptions are normalized");
        require(dns.get("nameserver-policy").equals(Map.of("lan.example", "192.168.1.53", "+.other.example", "223.5.5.5")),
            "domain policy overrides only the matching name and preserves other imported entries");
        require(root.get("hosts").equals(Map.of("old.example", "192.0.2.1", "nas.example", "192.0.2.22")) && dns.get("use-hosts").equals(true),
            "merge static mappings and make them available to the resolver");
        Map<?, ?> sniffer = (Map<?, ?>) root.get("sniffer");
        require(sniffer.get("enable").equals(true) && sniffer.get("override-destination").equals(false)
            && ((Map<?, ?>) sniffer.get("sniff")).keySet().equals(Set.of("HTTP", "TLS", "QUIC")), "safe defaults for sniffing");
        require(((Map<?, ?>) yaml(RoutingStore.render(state.withBypassedApps(Set.of("com.example.game")))).get("dns"))
            .get("enhanced-mode").equals("redir-host"), "TUN bypass still forces real IP");
        require(Arrays.equals(RoutingStore.render(normal), RoutingStore.render(state.withDnsSettings(DnsSettings.DEFAULT))), "default restores source values");
        require(state.withSource(source, ADDRESS).withApplications(Map.of()).dnsSettings().equals(advanced)
            && RoutingStore.decodeState(RoutingStore.encodeState(state)).dnsSettings().equals(advanced), "refresh and profile storage keep the settings");
        var data = new BackupArchive.Data(state, List.of(new SubscriptionCatalog.Entry("Test", ADDRESS)), Map.of(), 1, "0.3.9");
        require(BackupArchive.decode(BackupArchive.encode(data, new char[0]), new char[0]).state().dnsSettings().equals(advanced),
            "backup round trip retains custom DNS settings");
        require(RoutingStore.decodeState(RoutingStore.encodeState(normal)).dnsSettings().equals(DnsSettings.DEFAULT), "legacy state defaults");
        rejects(() -> RoutingStore.render(state.withProxyDns("SomeGroup")), "conflicting proxy DNS exit");
        require(!RoutingStore.canReload(Module.parseStatus("state=running\nenabled=1\ncontrol=1\nvalidate=1\nhealth=1\ncore_running=1\ntun4=1\ncontroller_ready=1\n"),
            normal, state, RoutingStore.render(normal)), "DNS changes use validated recreation");
        rejects(() -> DnsSettings.parse(DnsSettings.Mode.FOLLOW, DnsSettings.Choice.FOLLOW, DnsSettings.Choice.FOLLOW,
            "https://user@dns.example/dns-query", "", "", "", ""), "resolver URI user info");
        rejects(() -> DnsSettings.parse(DnsSettings.Mode.FOLLOW, DnsSettings.Choice.FOLLOW, DnsSettings.Choice.FOLLOW,
            "", "", "", "", "nas.example = 192.0.2.0/24"), "nonliteral hosts value");
        Files.write(Path.of(args[0], "advanced-dns.yaml"), rendered);
        System.out.println("PASS: DNS overlay, sniffing, bypass policy, original defaults, backup, and restart eligibility.");
    }

    private static byte[] input(String text) throws IOException { return Profile.normalize(text.getBytes(StandardCharsets.UTF_8)); }
    private static Map<?, ?> yaml(byte[] content) { return new Yaml().load(new String(content, StandardCharsets.UTF_8)); }
    private interface Checked { void run() throws Exception; }
    private static void rejects(Checked work, String label) throws Exception {
        try { work.run(); throw new AssertionError(label); }
        catch (IOException expected) { }
    }
    private static void require(boolean condition, String label) {
        if (!condition) throw new AssertionError(label);
    }
}
