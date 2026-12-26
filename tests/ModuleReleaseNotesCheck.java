package io.minclash.app;

import java.nio.file.Files;
import java.nio.file.Path;

public final class ModuleReleaseNotesCheck {
    public static void main(String[] args) throws Exception {
        ModuleReleaseNotes notes = ModuleReleaseNotes.parse(
            Files.readString(Path.of("app/res/raw/module_release_notes.json")));
        String labRepair = "layout=split-v1\nbootstrapApi=1\ntest_bootstrap=1\nupdate_phase=repair\n";
        var observed = SplitStatus.parse(labRepair + "observed_revision=44\n", false);
        String hint = notes.runtimeLabel(observed, 49);
        require(hint.contains("1.3.2") && hint.contains("44") && !hint.contains("最新")
            && observed.functionalRevision() == 0, "repair hint cannot authorize an update");
        require(notes.runtimeLabel(SplitStatus.parse(labRepair, false), 49).contains("无法确认"),
            "do not guess running component from bootstrap version");
        BundledModule.Info bundled = new BundledModule.Info("0.1.6", 25, 15);
        String recent = notes.message(bundled, status("0.1.5", 14));
        require(recent.contains("当前模块 0.1.5 → 内置模块 0.1.6"), "shows upgrade versions");
        require(recent.contains("WebRTC") && !recent.contains("备用路由"), "one revision shows only its additions");

        String skipped = notes.message(bundled, status("0.1.2", 11));
        require(skipped.indexOf("WebRTC") < skipped.indexOf("备用路由")
            && skipped.indexOf("备用路由") < skipped.indexOf("0.1.4")
            && skipped.indexOf("0.1.4") < skipped.indexOf("0.1.3"), "skipped revisions shown newest first");
        require(!skipped.contains("轻量流量摘要"), "already installed changes excluded");

        String legacy = notes.message(bundled, status("0.0.2", 0));
        require(legacy.contains("地理规则数据") && !legacy.contains("提供 Android Root TUN"),
            "legacy metadata resolves to revision one");
        require(notes.message(bundled, null).equals(notes.message(bundled, status("0.1.6", 15))),
            "first install and current module show bundled release");
        require(notes.message(bundled, status("0.1.7", 16)).equals(notes.message(bundled, null)),
            "newer installed module does not show a downgrade as an update");
        require(notes.message(bundled, status("0.0.2", 0)).equals(notes.message(bundled,
            Module.parseStatus("state=stopped\nversion=0.0.2\ncontrol=1\npending=0.1.7\n"))),
            "notes always describe the bundled package, independent of a separately staged package");
        String scoped = notes.message(new BundledModule.Info("0.1.7", 26, 16), status("0.1.6", 15));
        require(scoped.contains("按应用规则") && !scoped.contains("规则、直连和全局模式"),
            "scoped WebRTC upgrade shows the change from the previous global option");
        String pending = notes.message(new BundledModule.Info("0.1.7", 26, 16),
            Module.parseStatus("state=missing\npending=0.1.6\npending_revision=15\n"));
        require(pending.contains("待生效模块 0.1.6 → 内置模块 0.1.7") && pending.contains("按应用规则"),
            "pre-reboot upgrade notes use the staged module, even on first install");
        require(notes.message(new BundledModule.Info("0.1.9", 28, 18), null).contains("暂不可用"),
            "unknown revisions do not show the preceding release's changes");
        BundledModule.Info standalone = new BundledModule.Info("1.2.3", 44, 34, true);
        String upgrade = notes.message(standalone, status("3.0.0", 31));
        require(upgrade.contains("功能修订 31 → 34"), "display the functional change independently of version labels");
        require(upgrade.contains("Rust 单内核") && upgrade.contains("无法回退到 Go")
            && upgrade.contains("仅双内核版支持 Go 回退"), "skipped releases distinguish dual-core fallback");
        require(ModuleReleaseNotes.EMPTY.message(standalone, null).contains("无法回退到 Go"),
            "the standalone warning is present even without release notes");
        require(!notes.message(new BundledModule.Info("1.2.3", 44, 34), status("3.0.0", 31)).contains("单内核"),
            "dual-core bundles do not show a standalone warning");
        String repair = notes.message(new BundledModule.Info("1.2.4", 45, 35, true), status("1.2.3", 34));
        require(repair.contains("当前模块 1.2.3 → 内置模块 1.2.4"), "Rust module upgrade keeps the 1.x series");
        require(repair.contains("#DIRECT") && repair.contains("私人出口") && !repair.contains("热点共享"),
            "revision 35 describes the Rust DNS and inline provider fixes only");
        String wifi = notes.message(new BundledModule.Info("1.2.5", 46, 36, true), status("3.1.3", 35));
        require(wifi.contains("Wi-Fi") && wifi.contains("SKRoot") && wifi.contains("35 → 36")
            && !wifi.contains("#DIRECT"), "revision 36 upgrades the historical 3.1.3 by functionality");
        String handoff = notes.message(new BundledModule.Info("1.2.6", 47, 37, true), status("1.2.5", 36));
        require(handoff.contains("IPv6") && handoff.contains("IPv4") && handoff.contains("36 → 37")
            && !handoff.contains("SKRoot"), "revision 37 only describes network recovery");
        String polling = notes.message(new BundledModule.Info("1.2.7", 48, 38, true), status("1.2.6", 37));
        require(polling.contains("UDP") && polling.contains("通知栏") && polling.contains("37 → 38")
            && !polling.contains("IPv6"), "revision 38 lists batching and compact polling");
        String standby = notes.message(new BundledModule.Info("1.2.8", 49, 39, true), status("1.2.7", 38));
        require(standby.contains("Wi-Fi") && standby.contains("待机蜂窝 IPv6") && standby.contains("38 → 39")
            && !standby.contains("UDP"), "revision 39 describes standby cellular isolation");
        String recovery = notes.message(new BundledModule.Info("1.2.9", 50, 40, true), status("1.2.8", 39));
        require(recovery.contains("监听系统路由") && recovery.contains("首次立即重试") && recovery.contains("39 → 40")
            && !recovery.contains("待机蜂窝"), "revision 40 describes event-driven recovery");
        String hotspotDns = notes.message(new BundledModule.Info("1.2.10", 51, 41, true), status("1.2.9", 40));
        require(hotspotDns.contains("IPv4 DNS") && hotspotDns.contains("40 → 41")
            && !hotspotDns.contains("监听系统路由"), "revision 41 describes hotspot DNS delivery");
        String compatibility = notes.message(new BundledModule.Info("1.3.0", 52, 42, true), status("1.2.9", 40));
        require(compatibility.contains("IPv4 DNS") && compatibility.contains("IPv6 NAT")
            && compatibility.contains("40 → 42"), "1.3.0 includes both hotspot fixes");
        String udp = notes.message(new BundledModule.Info("1.3.1", 53, 43, true), status("1.3.0", 42));
        require(udp.contains("直连 UDP") && udp.contains("套接字") && udp.contains("42 → 43")
            && udp.contains("无路由") && udp.contains("分别核对应用归属") && !udp.contains("热点"),
            "1.3.1 includes all pending UDP fixes in one revision");
        String uplink = notes.message(new BundledModule.Info("1.3.2", 54, 44, true), status("1.3.1", 43));
        require(uplink.contains("高速 UDP 上行") && uplink.contains("43 → 44") && !uplink.contains("分别核对应用归属"),
            "upload changes have an independent module revision");
        String direct = notes.message(new BundledModule.Info("1.3.4", 56, 46, true), status("1.3.3", 45));
        require(direct.contains("直连 TCP") && direct.contains("45 → 46") && !direct.contains("多订阅"),
            "1.3.4 describes only DIRECT recovery");
        String game = notes.message(new BundledModule.Info("1.3.5", 57, 47, true), status("1.3.4", 46));
        require(game.contains("直连 UDP") && game.contains("端口复用"), "UDP ingress fix in revision 47");
        require(game.contains("游戏加速兼容") && game.contains("46 → 47") && !game.contains("直连 TCP"), "game compatibility notes");
        System.out.println("PASS: module release notes, skipped revisions, legacy equivalence and fallback.");
    }

    private static Module.Status status(String version, int revision) throws Exception {
        return Module.parseStatus("state=stopped\ncontrol=1\nversion=" + version + "\nrevision=" + revision + "\n");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
