package io.minclash.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

public final class ProfileDiagnosticsCheck {
    private static final String REJECTED = "MINCLASH_PROFILE_REJECTED";
    private static final String SECRET = "https://private.example/api?token=secret password: hunter2 "
        + "203.0.113.51 9bc54394-ff90-4e39-87ec-1641e97fe5a0 私人节点";

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static Module.ProfileFailure failure(Module.Command cmd, String status, String log) {
        IOException error = Module.commandFailure(cmd, status + "\n" + ProfileDiagnostics.SEPARATOR + log);
        if (!(error instanceof Module.ProfileFailure f)) throw new AssertionError(error);
        String feedback = f.description("4.5.9", SECRET, 36);
        require(feedback.contains("当前模块 未知") && feedback.contains("4.5.9") && feedback.contains("API 36"), "version safety");
        for (String value : SECRET.split(" ")) require(!feedback.contains(value), "sensitive data in feedback");
        return f;
    }

    public static void main(String[] args) throws Exception {
        String tun = "Error: MinClash Rust trial requires the default App TUN routing policy and stack";
        for (Module.Command cmd : new Module.Command[]{Module.Command.VALIDATE, Module.Command.IMPORT, Module.Command.REPLACE_PROFILE}) {
            var item = failure(cmd, REJECTED, tun);
            require(!item.starting && item.getMessage().contains("mips") && item.code.equals("TUN_POLICY"), "routing");
            var typed = failure(cmd, REJECTED, "warning: missing port\n\u001b[31mError:\u001b[0m invalid config\n"
                + "Caused by:\n  proxies[7]: invalid uuid '" + SECRET + "' at line 53 column 9\nMINCLASH_NO_ROOT");
            String text = typed.description("4.5.9", "1.3.2", 36);
            for (String expected : new String[]{"uuid", "53 行", "9 列", "proxies[7]", "1.3.2", "FIELD"})
                require(text.contains(expected), text);
            require(!SubscriptionUpdateStatus.applyFailure(typed).contains("uuid"), "no details persisted");
            require(Module.commandFailure(cmd, "MINCLASH_PROFILE_REPLACE_STALE" + ProfileDiagnostics.SEPARATOR + tun)
                instanceof Module.ProfileUnchanged, "transaction conflict remains distinct");
            require(failure(cmd, "MINCLASH_PROFILE_TIMEOUT", tun).getMessage().contains("超时"), "timeout");
            require(failure(cmd, "MINCLASH_PROFILE_GEODATA", tun).getMessage().contains("地理"), "geodata");
            require(failure(cmd, "MINCLASH_PROFILE_NO_TIMEOUT", tun).getMessage().contains("timeout"), "timeout utility");
        }
        var start = failure(Module.Command.START, ProfileDiagnostics.RUST_START, tun);
        require(Module.commandFailure(Module.Command.IMPORT, (REJECTED + ProfileDiagnostics.SEPARATOR + tun).replace("\n", "\r\n"))
            .getMessage().contains("mips"), "CRLF status and log separator");
        require(start.starting && start.title().contains("启动") && start.getMessage().contains("mips"), "start preflight");
        require(failure(Module.Command.START, ProfileDiagnostics.RUST_START, "").code.equals("RUST_START"), "no false diagnosis");
        require(!(Module.commandFailure(Module.Command.START,"Root access required.") instanceof Module.ProfileFailure), "unrelated failure");
        require(Module.commandFailure(Module.Command.IMPORT,"other failure" + ProfileDiagnostics.SEPARATOR + SECRET)
            .getMessage().equals("other failure"), "unrecognized status must discard log");
        for (String[] sample : new String[][] {
            {"PROFILE_REJECTED", "WARN missing server\nError: " + SECRET + "\nWARN permission denied"},
            {"PROFILE_NO_DETAIL", "INFO server has no valid proxies or providers"},
            {"PROFILE_REJECTED", "Error: " + SECRET}, {"PROFILE_NO_DETAIL", ""},
            {"RESOURCE_HTTP", "WARN permission denied\nERROR meow-rs stopped with an error error=rule-provider 'info group': fetching " + SECRET + ": HTTP 504"},
            {"RESOURCE_NETWORK", "Error: proxy-provider 'x': connection timed out"},
            {"RESOURCE_HTTP", "2026-12-28T00:01:02Z ERROR proxy-provider 'x'\n  caused by: HTTP 504\n  response parse error: " + SECRET},
            {"PROVIDER_CONTENT", "Error: subscription missing 'proxies' key; found keys: " + SECRET},
            {"PROVIDER_SOURCE", "Error: http provider '" + SECRET + "' requires a 'url'"},
            {"RULE_PAYLOAD", "Error: rule-set yaml missing 'payload' key"},
            {"RULE_DOMAIN", "ERROR meow: meow-rs stopped with an error error=rules: 'DOMAIN-SUFFIX,smartdns" + SECRET + ".com,主组' has a dead domain payload — it can never match a normalized host (strict mode)"},
            {"RULE_DOMAIN", "Error: sub-rules 'blk': 'DOMAIN,,REJECT' has an empty payload — `rule_host()` is empty on host-less flows (strict mode)"},
            {"RULE_DOMAIN", "Error: rules: 'DOMAIN-KEYWORD,,REJECT' has an empty DOMAIN-KEYWORD payload — `contains(\"\")` is always true (strict mode)"},
            {"RULE_DOMAIN", "Error: rules: 'DOMAIN-REGEX,,REJECT' has an empty DOMAIN-REGEX payload — the zero-width pattern matches every flow (strict mode)"},
            {"CIDR", "Error: dns.fake-ip-range6 '" + SECRET + "' is not a valid IPv6 CIDR"},
            {"CYCLE", "Error: proxy 'x': dialer-proxy points to itself"},
            {"TUN_ROUTE", "Error: tun.exclude-uid: Android Root TUN delegates policy to its supervisor"},
            {"YAML", "Error: provider YAML is malformed: " + SECRET},
            {"PROCESS_PATH", "Error: MinClash Rust trial identifies Android apps by package and UID, without process paths"},
            {"INLINE_PROVIDER", "Error: inline proxy-provider '" + SECRET + "' needs a non-empty list of nodes"},
            {"PROXY_REFERENCE", "Error: group '私人节点' references unknown proxy '" + SECRET + "'"},
            {"EMPTY_GROUP", "Error: group '私人节点' has no valid proxies or providers"},
            {"RULE_SET", "Error: nameserver-policy: not found rule-set: foo"},
            {"PROXY_TYPE", "level=fatal msg=\"proxy 2: unsupported proxy type: " + SECRET + "\""},
            {"CORE_LIBRARY", "CANNOT LINK EXECUTABLE: " + SECRET},
            {"YAML", "yaml: line 88: did not find expected key"},
            {"DNS_SERVER", "Error: failed to parse nameserver '" + SECRET + "'"},
            {"FIELD", "Error: missing field 'password' at line 11 column 2"}
        }) require(failure(Module.Command.IMPORT, REJECTED, sample[1]).code.equals(sample[0]), sample[0]);
        if (args.length == 1) testCapture(args[0]);
        System.out.println("PASS: profile errors, Rust preflight, location, private data and status precedence.");
    }

    // An optional local sh checks the exact wrapper with a fake module and no Root or device.
    private static void testCapture(String shell) throws Exception {
        Path dir = Files.createTempDirectory("profile-diagnostics-");
        Path log = dir.resolve("core.log");
        try {
            String action = "read -r line; echo \"$line\" >> core.log; echo MINCLASH_PROFILE_REJECTED >&2; exit 17";
            String expected = REJECTED + "\n" + ProfileDiagnostics.SEPARATOR + "new\n";
            require(run(shell, dir, action, 17).equals(expected), "first log and stdin");
            Files.writeString(log, "old secret error\n");
            require(run(shell, dir, action, 17).equals(expected), "only appended log");
            require(run(shell, dir, "echo response; exit 0", 0).equals("response\n"), "unchanged success");
            require(run(shell, dir, "exit 3", 3).isEmpty(), "no stale errors");
            require(run(shell, dir, "mv core.log prior; echo shorter > core.log; exit 4", 4).isEmpty(), "rotated log");
            System.out.println("PASS: shell stdin, status, fresh log, previous log isolation and rotation.");
        } finally {
            Files.deleteIfExists(dir.resolve("check.sh"));
            Files.deleteIfExists(log);
            Files.deleteIfExists(dir.resolve("prior"));
            Files.delete(dir);
        }
    }

    private static String run(String shell, Path dir, String action, int expected) throws Exception {
        String script = ProfileDiagnostics.capture(action).replace("/system/bin/", "").replace("/data/adb/minclash/core.log", "core.log");
        Files.writeString(dir.resolve("check.sh"), "PATH=/usr/bin:/bin:$PATH\n" + script);
        Process process = new ProcessBuilder(shell, "check.sh")
            .directory(dir.toFile()).redirectErrorStream(true).start();
        try (var stdin = process.getOutputStream()) { stdin.write("new\n".getBytes(StandardCharsets.UTF_8)); }
        String result = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        require(process.waitFor() == expected, result);
        return result;
    }
}
