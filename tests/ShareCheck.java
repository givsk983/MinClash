package io.minclash.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** With a path, also writes the rendered profile for the core on a device. */
public final class ShareCheck {
    private static final String FACTS = "state=stopped\nenabled=1\nprotection=1\nrevision=54\n";

    public static void main(String[] args) throws Exception {
        states();
        exclusions();
        updates();
        profile(args.length > 0 ? Path.of(args[0]) : null);
        System.out.println("PASS: share status, exclusions and the independent profile");
    }

    private static ShareStatus share(String lines) { return ShareStatus.parse("share=1\nshare_profile=1\n" + lines); }

    private static void states() {
        require(!ShareStatus.parse("hotspot=1\nrevision=54\n").available(), "a revision alone never advertises sharing");
        ShareStatus idle = ShareStatus.parse("share=1\nshare_profile=0\nshare_blocking=1\nshare_enabled=0\nshare_state=off\n");
        require(idle.available() && !idle.enabled() && idle.blocking() && idle.tone() == ShareStatus.Tone.NEUTRAL
            && idle.detail().contains("选择一份配置"), "unused");
        require(!ShareStatus.parse("share_enabled=1\nshare_state=active\n").enabled(), "an unsupported module cannot be on");
        ShareStatus active = share("share_enabled=1\nshare_state=active\nshare_guard=ready\nshare_devices=ap0,rndis0\nshare_core=812\n");
        require(active.active() && !active.broken() && active.tone() == ShareStatus.Tone.GOOD
            && active.devices().equals(List.of("ap0", "rndis0")) && active.core().equals("812"), "active");
        require(share("share_enabled=1\nshare_state=active_ipv4\n").detail().contains("IPv6 流量已阻止"), "IPv4 only");
        ShareStatus waiting = share("share_enabled=1\nshare_state=waiting\nshare_guard=waiting\nshare_devices=-\nshare_core=-\n");
        require(waiting.tone() == ShareStatus.Tone.WAITING && waiting.devices().isEmpty() && waiting.core().isEmpty(), "waiting");
        for (String reason : List.of("profile", "core", "session", "cleanup", "routes", "firewall", "address", "device",
                                     "bpf", "bpf_unknown", "offload")) {
            String lines = "share_enabled=1\nshare_state=error\nshare_reason=" + reason + "\nshare_guard=";
            ShareStatus closed = share(lines + "ready\n"), open = share("share_blocking=0\n" + lines + "off\n");
            require(closed.broken() && closed.tone() == ShareStatus.Tone.PROBLEM && closed.detail().contains("暂时断网"), reason);
            require(!open.blocking() && open.detail().contains("可能直接联网") && open.guardSummary().contains("真实地址"), reason + " open");
            require(!share(lines + "partial\n").detail().contains("断网"), "one family is not a promise");
        }
        ShareStatus odd = share("share_enabled=1\nshare_state=https://secret\nshare_reason=a b\nshare_guard=x\nshare_devices=a;b\nshare_core=0x1\n");
        require(odd.state().equals("error") && odd.reason().equals("none") && odd.guard().equals("unknown")
            && odd.devices().isEmpty() && odd.core().isEmpty() && !odd.detail().contains("secret"), "no arbitrary output");
        require(!ShareStatus.parse("share=1\nshare_blocking=0\nshare_enabled=0\n").blocking(), "the saved choice shows while off");
    }

    private static void exclusions() throws Exception {
        Module.Status on = Module.parseStatus(FACTS + "hotspot=1\nshare=1\nshare_enabled=1\n");
        require(on.sharing() && !on.hotspotEnabled && on.hotspotSummary().contains("不能同时使用"), "hotspot card explains itself");
        try { on.checkProtection(); throw new AssertionError("protection allowed"); }
        catch (java.io.IOException expected) { require(expected.getMessage().contains("独立网络共享"), "protection refusal"); }
        String live = "layout=split-v1\nstate=running\nenabled=1\nhealth=1\ncore_running=1\nsplit_live=1\n";
        require(!SplitActions.canApplyLive(Module.parseStatus(live + "share=1\nshare_enabled=1\n")), "no online switch while sharing");
        require(Module.commandFailure(Module.Command.SHARE_IMPORT, "MINCLASH_PROFILE_REJECTED") instanceof Module.ProfileFailure,
            "a rejected profile is explained");
        require(Module.commandFailure(Module.Command.SHARE_ON, "请先关闭热点共享代理，再开启独立网络共享。").getMessage()
            .equals("请先关闭热点共享代理，再开启独立网络共享。"), "module refusals are shown as they are");
    }

    private static void updates() throws Exception {
        long now = 1_800_000_000_000L, age = ShareProfile.MAX_AGE_MS;
        ShareProfile.Copy copy = new ShareProfile.Copy(ShareProfile.Kind.SUBSCRIPTION, "https://example.com/a", "名称", now, now, "aa", "bb", "", 0);
        ShareProfile.Copy failed = copy.failed("订阅请求超时", now + 5);
        require(ShareProfile.Copy.decode(copy.encode()).equals(copy) && ShareProfile.Copy.decode(failed.encode()).equals(failed), "record");
        for (String bad : List.of("", "{}", "{\"kind\":\"OTHER\"}")) require(ShareProfile.Copy.decode(bad) == null, "unreadable record");
        require(failed.checked() == now && failed.installed().equals("bb") && failed.same(copy), "a failure keeps the copy");
        require(!copy.due(now) && !copy.due(now + age - 1) && copy.due(now + age) && copy.due(now - 1), "due");
        require(!copy.follows("aa") && copy.follows("cc"), "only new saved content is followed");
        for (ShareProfile.Kind kind : List.of(ShareProfile.Kind.LOCAL, ShareProfile.Kind.FILE)) {
            ShareProfile.Copy local = new ShareProfile.Copy(kind, "", "x", now, 0, "", "bb", "", 0);
            require(!local.due(now + 9 * age) && !local.follows("cc") && !local.same(copy), "never updated by itself: " + kind);
        }
        RoutingStore.State one = new RoutingStore.State("a: 1\n".getBytes(StandardCharsets.UTF_8), Map.of(), "https://example.com/a");
        RoutingStore.State ruled = new RoutingStore.State(one.source(), Map.of("app.example", "DIRECT"), "https://example.com/a");
        require(ShareProfile.digest(one).equals(ShareProfile.digest(ruled)), "app rules are not new content");
        require(!ShareProfile.digest(one).equals(ShareProfile.digest(one.withMix(List.of(
            new SubscriptionMix.Part("MC0123456789abcdef", "b", one.source()))))), "a second subscription is content");
        String secret = "https://secret.example/token";
        for (Exception error : List.of(new java.io.IOException(secret), new IllegalStateException(secret), new ShareProfile.Removed()))
            require(!ShareUpdateJob.reason(error).contains("secret"), "a saved reason never holds an address");
        require(ShareUpdateJob.retryable(new DownloadRequest.Expired())
            && !ShareUpdateJob.retryable(new ShareProfile.Removed()), "retry only what can pass");

        Module.Status status = Module.parseStatus("version=1.3.12\nrevision=54\nrust_standalone=1\nstate=stopped\nenabled=1\n");
        String file = new String(RoutingStore.renderShare(ShareProfile.fileState(
            "\uFEFFproxies:\n  - {name: only, type: socks5, server: 192.0.2.1, port: 1080}\n".getBytes(StandardCharsets.UTF_8), "a.yaml"),
            status), StandardCharsets.UTF_8);
        for (String part : List.of("minclash1", "only", "MATCH")) require(file.contains(part), "missing in the file copy: " + part);
        try { ShareProfile.fileState("just text".getBytes(StandardCharsets.UTF_8), "a.txt"); throw new AssertionError("not a profile"); }
        catch (java.io.IOException expected) { }
    }

    private static void profile(Path output) throws Exception {
        String source = """
            proxies:
              - {name: one, type: socks5, server: 192.0.2.1, port: 1080}
              - {name: two, type: socks5, server: 192.0.2.2, port: 1080}
            proxy-groups:
              - {name: Proxies, type: select, proxies: [one, two]}
            dns: {enable: true, nameserver: ['https://1.1.1.1/dns-query']}
            profile: {store-selected: false}
            rules: ['DOMAIN,direct.example,DIRECT', 'MATCH,Proxies']
            """;
        RoutingStore.State state = new RoutingStore.State(source.getBytes(StandardCharsets.UTF_8),
            Map.of("app.example", "Proxies"), "https://example.com/a", List.of(), Set.of());
        Module.Status status = Module.parseStatus("version=1.3.12\nrevision=54\nrust_standalone=1\nstate=stopped\nenabled=1\n");
        String phone = new String(RoutingStore.render(state, TunSettings.DEFAULT, status), StandardCharsets.UTF_8);
        byte[] rendered = RoutingStore.renderShare(state, status);
        String share = new String(rendered, StandardCharsets.UTF_8);
        for (String own : List.of("minclash0", "fdfe:dcba:9876", "20882", "8800", "app.example"))
            require(phone.contains(own) && !share.contains(own), "still in the copy: " + own);
        for (String own : List.of("minclash1", "fdfe:dcba:9877::1/126", "20883", "8796", "store-selected: true", "direct.example"))
            require(share.contains(own), "missing in the copy: " + own);
        require(new String(state.source(), StandardCharsets.UTF_8).equals(source), "the source is untouched");
        if (output != null) Files.write(output, rendered);
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
}
