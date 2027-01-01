package io.minclash.app;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

public final class ExperimentalFeaturesCheck {
    public static void main(String[] args) throws Exception {
        // The switch now only covers app protection and strict DNS. Ordinary app rules never exclude apps from TUN.
        byte[] source = "dns: {enhanced-mode: fake-ip}\nrules: ['MATCH,DIRECT']\n".getBytes(StandardCharsets.UTF_8);
        Map<String, String> apps = Map.of("com.example.other", "DIRECT");
        List<PersonalRules.Rule> rules = List.of(PersonalRules.create("DOMAIN", "example.com", "REJECT"));
        String yaml = new String(Profile.withPersonalRules(source, apps, rules), StandardCharsets.UTF_8);
        if (yaml.contains("exclude-package") || yaml.contains("stack:") || !yaml.contains("enhanced-mode: fake-ip")
            || !yaml.contains("PROCESS-NAME,com.example.other,DIRECT") || !yaml.contains("DOMAIN,example.com,REJECT")) {
            throw new AssertionError("app rules keep the source DNS mode and never exclude apps from TUN");
        }
        if (!SettingsSearch.experimentalKeywords(true).contains("严格 DNS") || !SettingsSearch.experimentalKeywords(false).isEmpty()
            || SettingsSearch.experimentalKeywords(true).contains("绕过")) {
            throw new AssertionError("experimental search covers protection only");
        }
        if (BackupArchive.portableKey(ExperimentalFeatures.KEY)) throw new AssertionError("opt-in must remain local");
        System.out.println("PASS: experimental features cover protection only; app rules never exclude apps from TUN.");
    }
}
