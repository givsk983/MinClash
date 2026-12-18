package io.minclash.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;
import org.yaml.snakeyaml.Yaml;

public final class TunSettingsCheck {
    public static void main(String[] args) throws Exception {
        byte[] source = Profile.normalize("""
            tun: {stack: gvisor, mtu: 9000, auto-route: false}
            rules: ['MATCH,DIRECT']
            """.getBytes(StandardCharsets.UTF_8));
        RoutingStore.State state = new RoutingStore.State(source, Map.of(), "subscription", List.of(), Set.of("com.example.game"));
        TunSettings custom = new TunSettings("mixed", 1400);
        for (String phase : List.of("state=stopped\n", "state=running\ncore_running=1\n", "state=stopped\napp_managed=1\n")) {
            String installed = phase + "version=1.3.2\nrevision=44\nprofile=1\nenabled=1\n";
            var rust = Module.parseStatus(installed + "rust_standalone=1\n");
            var compatible = Module.parseStatus(installed + "pending=1.3.2\npending_revision=44\n");
            require(TunSettings.stacksFor(rust).equals(List.of("mips")), "Rust-only choices must not depend on TUN state");
            require(TunSettings.stacksFor(compatible).equals(List.of("mips", "mixed", "system", "gvisor")),
                "a pending upgrade and matching version numbers do not restrict the installed compatible module");
            var saved = TunSettings.fromJson(new JSONObject("{\"stack\":\"mixed\",\"mtu\":1400}"));
            require(saved.equals(custom), "opening settings must not rewrite legacy choices");
            var repaired = new TunSettings(TunSettings.stacksFor(rust).get(0), saved.mtu());
            require(repaired.equals(new TunSettings("mips", 1400)), "explicit save repairs stack without losing MTU");
        }
        Map<?, ?> defaults = tun(RoutingStore.render(state));
        byte[] configured = RoutingStore.render(state, custom);
        Map<?, ?> values = tun(configured);
        require(defaults.get("stack").equals("mips") && defaults.get("mtu").equals(1500), "untrusted input cannot override defaults");
        require(values.get("stack").equals("mixed") && values.get("mtu").equals(1400), "custom choices reach the generated config");
        require(values.get("exclude-package").equals(List.of("com.example.game")) && Boolean.TRUE.equals(values.get("auto-route")),
            "preserve other managed TUN fields and app exclusions");
        JSONObject running = new JSONObject("{\"tun\":{\"enable\":true,\"stack\":\"Mips\",\"mtu\":1500}}");
        require(Controller.tunSettings(running).equals(TunSettings.DEFAULT), "Mihomo uses display case in runtime settings");
        require(tun(RoutingStore.keepRuntimeTun(configured, running, custom)).equals(defaults),
            "hot reload leaves the running TUN on the old settings while the new values are staged");
        require(tun(configured).equals(values), "the persisted profile retains staged settings");
        TunSettings nextMtu = new TunSettings("mips", 1360);
        byte[] staged = RoutingStore.render(state, nextMtu);
        require(tun(RoutingStore.keepRuntimeTun(staged, running, nextMtu)).equals(defaults)
            && tun(staged).get("mtu").equals(1360), "staging only MTU must not change the live default MTU");
        JSONObject customRuntime = new JSONObject("{\"tun\":{\"enable\":true,\"stack\":\"Mixed\",\"mtu\":1400}}");
        require(tun(RoutingStore.keepRuntimeTun(RoutingStore.render(state), customRuntime, TunSettings.DEFAULT)).equals(values),
            "staging a reset must keep live custom settings");
        require(RoutingStore.keepRuntimeTun(configured, customRuntime, custom) == configured,
            "equal runtime and saved settings need no YAML rewrite");
        require(tun(RoutingStore.render(state.withSource(source, "new-subscription"), custom)).equals(values),
            "device settings survive changes to the source profile");
        try { TunSettings.fromJson(new JSONObject("{\"stack\":\"mips\",\"mtu\":1279}")); throw new AssertionError("invalid MTU"); }
        catch (IOException expected) { }

        var rules = MihomoProviders.parse(MihomoProviders.Kind.RULES, new JSONObject("""
            {"providers":{"域名规则":{"vehicleType":"HTTP","ruleCount":42,"updatedAt":"2026-11-29T11:00:00+08:00"},
             "empty":{"vehicleType":"Inline","ruleCount":0,"updatedAt":"0001-01-01T00:00:00Z"}}}
            """));
        require(!rules.get(0).canUpdate() && rules.get(0).count() == 0 && rules.get(0).updatedAt() == null, "inline provider status");
        require(rules.get(1).canUpdate() && rules.get(1).count() == 42 && rules.get(1).updatedAt().toString().equals("2026-11-29T03:00:00Z"),
            "remote provider count, update capability and timestamp");
        var proxies = MihomoProviders.parse(MihomoProviders.Kind.PROXIES, new JSONObject("""
            {"providers":{"default":{"vehicleType":"Compatible","proxies":[{}]},"file":{"vehicleType":"File","proxies":[{},{}]}}}
            """));
        require(proxies.size() == 1 && proxies.get(0).canUpdate() && proxies.get(0).count() == 2,
            "hide generated compatible groups and count provider nodes");
        System.out.println("PASS: device TUN settings, deferred hot reload, and Mihomo provider metadata.");
    }

    private static Map<?, ?> tun(byte[] source) {
        Map<?, ?> config = new Yaml().load(new String(source, StandardCharsets.UTF_8));
        return (Map<?, ?>) config.get("tun");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
