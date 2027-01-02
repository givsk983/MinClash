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
            tun: {stack: gvisor, mtu: 9000, auto-route: false, exclude-package: [com.example.game]}
            rules: ['MATCH,DIRECT']
            """.getBytes(StandardCharsets.UTF_8));
        RoutingStore.State state = new RoutingStore.State(source, Map.of(), "subscription", List.of());
        TunSettings custom = new TunSettings(1400);
        var saved = TunSettings.fromJson(new JSONObject("{\"stack\":\"mixed\",\"mtu\":1400}"));
        require(saved.equals(custom), "a stack saved by an older App is ignored and the MTU kept");
        require(TunSettings.fromJson(new JSONObject("{\"mtu\":1500}")).equals(TunSettings.DEFAULT), "MTU-only settings");
        Map<?, ?> defaults = tun(RoutingStore.render(state));
        byte[] configured = RoutingStore.render(state, custom);
        Map<?, ?> values = tun(configured);
        require(!defaults.containsKey("stack") && defaults.get("mtu").equals(1500), "untrusted input cannot override defaults or pick a stack");
        require(!values.containsKey("stack") && values.get("mtu").equals(1400), "custom MTU reaches the generated config");
        require(Boolean.TRUE.equals(values.get("auto-route")) && !values.containsKey("exclude-package"),
            "preserve other managed TUN fields; meow has no app exclusions");
        require(!tun(Profile.withTunSettings("tun: {enable: true, stack: mips, mtu: 1500}\n".getBytes(StandardCharsets.UTF_8), custom))
            .containsKey("stack"), "restaging drops a stack written by an older App");
        JSONObject running = new JSONObject("{\"tun\":{\"enable\":true,\"mtu\":1500}}");
        require(Controller.tunSettings(running).equals(TunSettings.DEFAULT), "meow reports MTU without a stack");
        require(Controller.tunSettings(new JSONObject("{\"tun\":{\"enable\":true,\"stack\":\"Mips\",\"mtu\":1500}}"))
            .equals(TunSettings.DEFAULT), "a reported stack is ignored");
        require(tun(RoutingStore.keepRuntimeTun(configured, running, custom)).equals(defaults),
            "hot reload leaves the running TUN on the old settings while the new values are staged");
        require(tun(configured).equals(values), "the persisted profile retains staged settings");
        TunSettings nextMtu = new TunSettings(1360);
        byte[] staged = RoutingStore.render(state, nextMtu);
        require(tun(RoutingStore.keepRuntimeTun(staged, running, nextMtu)).equals(defaults)
            && tun(staged).get("mtu").equals(1360), "staging only MTU must not change the live default MTU");
        JSONObject customRuntime = new JSONObject("{\"tun\":{\"enable\":true,\"mtu\":1400}}");
        require(tun(RoutingStore.keepRuntimeTun(RoutingStore.render(state), customRuntime, TunSettings.DEFAULT)).equals(values),
            "staging a reset must keep live custom settings");
        require(RoutingStore.keepRuntimeTun(configured, customRuntime, custom) == configured,
            "equal runtime and saved settings need no YAML rewrite");
        require(tun(RoutingStore.render(state.withSource(source, "new-subscription"), custom)).equals(values),
            "device settings survive changes to the source profile");
        try { TunSettings.fromJson(new JSONObject("{\"stack\":\"mips\",\"mtu\":1279}")); throw new AssertionError("invalid MTU"); }
        catch (IOException expected) { }
        try { TunSettings.fromJson(new JSONObject("{\"stack\":\"mips\"}")); throw new AssertionError("missing MTU"); }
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
        System.out.println("PASS: device TUN MTU, deferred hot reload, and provider metadata.");
    }

    private static Map<?, ?> tun(byte[] source) {
        Map<?, ?> config = new Yaml().load(new String(source, StandardCharsets.UTF_8));
        return (Map<?, ?>) config.get("tun");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
