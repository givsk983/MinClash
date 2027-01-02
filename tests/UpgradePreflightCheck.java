package io.minclash.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.*;
import java.util.zip.ZipFile;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Exercise the pre-install gate without a device or a real subscription. */
public final class UpgradePreflightCheck {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        for (String fields : List.of("stack: mips", "stack: null", "mtu: 1360",
                "stack: mips, include-uid: null, exclude-uid: ~", "stack: 'mips', mtu: 1280")) {
            byte[] profile = ("tun: {enable: true, " + fields + "}\r\nrules: ['MATCH,DIRECT']\r\n").getBytes(UTF_8);
            byte[] original = profile.clone();
            Profile.checkRustOnlyTun(profile);
            check(Arrays.equals(original, profile), "changed legal input");
        }
        for (String field : List.of("include-uid: []", "exclude-uid: 'null'", "include-package: null",
                "exclude-package: null", "include-package: [com.example.private]", "stack: Mips", "stack: mixed")) {
            byte[] profile = ("tun: {" + field + "}\n").getBytes(UTF_8);
            byte[] original = profile.clone();
            try {
                Profile.checkRustOnlyTun(profile);
                throw new AssertionError("accepted " + field);
            } catch (IOException problem) {
                String label = field.startsWith("stack:") ? "协议栈" : field.split(":")[0];
                check(problem.getMessage().contains(label) && !problem.getMessage().contains("com.example.private"),
                    "missing or unredacted diagnostic");
                check(Arrays.equals(original, profile), "changed rejected input");
            }
        }
        byte[] source = Profile.normalize("rules: ['MATCH,DIRECT']\n".getBytes(UTF_8));
        var apps = Map.of("com.example.chat", "DIRECT");
        var state = new RoutingStore.State(source, apps, "fixture", List.of());
        var mtu = new TunSettings(1360);
        var original = RoutingStore.render(state, mtu);
        for (int version : List.of(1, 2, 3)) {
            var json = RoutingStore.encodeState(state).put("version", version);
            // Apps before 4.7.0 saved apps that bypassed TUN in version 3. The list is ignored now.
            if (version == 3) json.put("bypassedApps", new org.json.JSONArray(List.of("com.example.game")));
            if (version < 2) json.remove("personalRules");
            var migrated = RoutingStore.decodeState(json);
            var saved = RoutingStore.decodeState(RoutingStore.encodeState(migrated));
            byte[] rendered = RoutingStore.render(saved, mtu);
            check(Arrays.equals(original, rendered) && apps.equals(saved.applications())
                && !new String(rendered, UTF_8).contains("com.example.game") && !new String(rendered, UTF_8).contains("stack"),
                "migration " + version);
            check(!RoutingStore.encodeState(saved).has("bypassedApps"), "saved state drops the retired bypass list");
            Profile.checkRustOnlyTun(rendered);
        }
        if (args.length == 3) verifyPackage(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]));
        System.out.println("PASS: Rust upgrade gate, diagnostics and v1-v3 profile migration");
    }

    static void verifyPackage(Path apk, Path outer, Path runtime) throws Exception {
        var props = new Properties();
        var digest = MessageDigest.getInstance("SHA-256");
        try (var zip = new ZipFile(apk.toFile())) {
            props.load(zip.getInputStream(zip.getEntry("assets/minclash-module.properties")));
            byte[] module = zip.getInputStream(zip.getEntry("assets/minclash-module.zip")).readAllBytes();
            check(Arrays.equals(module, Files.readAllBytes(outer)), "outer payload");
            String hash = new String(zip.getInputStream(zip.getEntry("assets/minclash-module.sha256")).readAllBytes(), UTF_8);
            check(hash.trim().equals(HexFormat.of().formatHex(digest.digest(module))), "outer digest");
        }
        var info = BundledModule.parseInfo(props);
        check(info.rustOnly() && info.split() && !info.splitTest() && info.valid(), "candidate type");
        check(Arrays.equals(BundledModule.runtimePayload(outer.toFile(), info.runtimeId()),
            Files.readAllBytes(runtime)), "runtime payload");
        var notes = ModuleReleaseNotes.parse(Files.readString(Path.of("app/res/raw/module_release_notes.json")));
        String prompt = notes.message(info, null);
        check(prompt.contains("运行组件 " + info.runtimeVersion() + " · 修订 " + info.runtimeRevision())
            && prompt.contains(info.runtimeId().substring(0, 12)) && !prompt.contains("暂不可用"), "release prompt");
        System.out.println("PASS: " + prompt);
    }
}
