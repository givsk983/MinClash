package io.minclash.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;

public final class SplitPayloadCheck {
    public static void main(String[] args) throws Exception {
        Path root = Path.of("build/split-test");
        byte[] runtime = Files.readAllBytes(root.resolve("runtime.zip"));
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(runtime));
        var properties = new java.util.Properties();
        try (var apk = new java.util.zip.ZipFile(root.resolve("MinClash.apk").toFile());
             var input = apk.getInputStream(apk.getEntry("assets/minclash-module.properties"))) {
            properties.load(input);
        }
        var info = BundledModule.parseInfo(properties);
        var notes = ModuleReleaseNotes.parse(Files.readString(Path.of("app/res/raw/module_release_notes.json")));
        String message = notes.message(info, null);
        if (!info.runtimeId().equals(hash) || !message.contains("轻量模块 1.3.3-test · 修订 45")
                || !message.contains("运行组件 1.3.2 · 修订 44") || !message.contains(hash.substring(0, 12))
                || message.contains("暂不可用")) throw new AssertionError("split metadata or notes mismatch");
        properties.remove("runtimeSha256");
        try {
            BundledModule.parseInfo(properties);
            throw new AssertionError("missing identity accepted");
        } catch (IOException expected) { /* incomplete split metadata */ }
        var archive = root.resolve("minclash-module.zip").toFile();
        if (!Arrays.equals(runtime, BundledModule.runtimePayload(archive, hash)))
            throw new AssertionError("embedded runtime mismatch");
        try {
            BundledModule.runtimePayload(archive, "0".repeat(64));
            throw new AssertionError("wrong digest accepted");
        } catch (IOException expected) {
            System.out.println("PASS: runtime extraction and digest mismatch");
        }
    }
}
