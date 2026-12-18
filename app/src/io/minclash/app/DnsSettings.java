package io.minclash.app;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.json.JSONObject;

record DnsSettings(Mode mode, Choice ipv6, Choice sniffing, List<String> upstreams, List<String> nodeUpstreams,
                   List<String> exceptions, List<Entry> policies, List<Entry> hosts) {
    enum Mode {
        FOLLOW("", "跟随当前配置"), FAKE_IP("fake-ip", "Fake-IP"), REDIR_HOST("redir-host", "真实 IP");

        final String value;
        final String label;
        Mode(String value, String label) { this.value = value; this.label = label; }
    }

    enum Choice {
        FOLLOW("跟随当前配置"), ON("开启"), OFF("关闭");

        final String label;
        Choice(String label) { this.label = label; }
    }

    record Entry(String domain, String target) {}

    static final DnsSettings DEFAULT = new DnsSettings(Mode.FOLLOW, Choice.FOLLOW, Choice.FOLLOW,
        List.of(), List.of(), List.of(), List.of(), List.of());

    DnsSettings {
        upstreams = List.copyOf(upstreams);
        nodeUpstreams = List.copyOf(nodeUpstreams);
        exceptions = List.copyOf(exceptions);
        policies = List.copyOf(policies);
        hosts = List.copyOf(hosts);
    }

    boolean hasResolverOverrides() { return !upstreams.isEmpty() || !nodeUpstreams.isEmpty() || !policies.isEmpty(); }

    boolean hasSystem() {
        return upstreams.contains("system") || nodeUpstreams.contains("system")
            || policies.stream().anyMatch(entry -> entry.target.equals("system"));
    }

    DnsSettings withoutSystem() {
        if (!hasSystem()) return this;
        return new DnsSettings(mode, ipv6, sniffing, upstreams.stream().filter(s -> !s.equals("system")).collect(java.util.stream.Collectors.toList()),
            nodeUpstreams.stream().filter(s -> !s.equals("system")).collect(java.util.stream.Collectors.toList()), exceptions,
            policies.stream().filter(e -> !e.target.equals("system")).collect(java.util.stream.Collectors.toList()), hosts);
    }

    void checkRustResolvers() throws IOException {
        if (upstreams.contains("system")) throw systemError("常规 DNS 上游");
        if (nodeUpstreams.contains("system")) throw systemError("节点域名 DNS 上游");
        if (policies.stream().anyMatch(entry -> entry.target.equals("system"))) throw systemError("按域名选择 DNS");
    }

    private static IOException systemError(String label) {
        return new RustCompatibility.Conflict("「" + label + "」含 system。Rust 单内核会把它当作主机名，请在 DNS 高级设置中删除该项或填写实际地址。");
    }

    static DnsSettings parse(Mode mode, Choice ipv6, Choice sniffing, String upstreams, String nodeUpstreams,
                             String exceptions, String policies, String hosts) throws IOException {
        return new DnsSettings(mode, ipv6, sniffing,
            resolvers(upstreams, "常规 DNS 上游"), resolvers(nodeUpstreams, "节点域名 DNS 上游"),
            exceptions(exceptions), entries(policies, false), entries(hosts, true));
    }

    private static List<String> lines(String value, int limit, String label) throws IOException {
        if (value.length() > 16_384) throw new IOException(label + "内容过长。");
        List<String> lines = new ArrayList<>();
        for (String line : value.split("\\R")) if (!line.trim().isEmpty()) lines.add(line.trim());
        if (lines.size() > limit) throw new IOException(label + "最多 " + limit + " 项。");
        return lines;
    }

    private static List<String> resolvers(String value, String label) throws IOException {
        List<String> result = new ArrayList<>();
        for (String line : lines(value, 8, label)) {
            try {
                String server = resolver(line);
                if (!result.contains(server)) result.add(server);
            } catch (IOException invalid) {
                throw new IOException(label + "地址无效。请按提示每行填写一个地址。", invalid);
            }
        }
        return result;
    }

    private static String resolver(String value) throws IOException {
        if (value.equals("system")) return value;
        if (!value.contains("://")) return ipAddress(value);
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
            if (!Set.of("https", "tls", "quic", "tcp", "udp").contains(scheme) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null || uri.getRawQuery() != null
                || uri.getPort() == 0 || uri.getPort() > 65535) {
                throw new IllegalArgumentException();
            }
            if (!scheme.equals("https") && !uri.getPath().isEmpty()) throw new IllegalArgumentException();
            return value;
        } catch (IllegalArgumentException invalid) {
            throw new IOException("DNS 地址格式无效。", invalid);
        }
    }

    private static String ipAddress(String value) throws IOException {
        if (value.contains("/")) throw new IOException("此处需要单个 IP 地址。");
        String rule = value.contains(":") ? "IP-CIDR6" : "IP-CIDR";
        PersonalRules.create(rule, value, "DIRECT");
        return value;
    }

    private static String domain(String input, boolean suffixAllowed) throws IOException {
        boolean suffix = suffixAllowed && input.startsWith("+.");
        String name = PersonalRules.create("DOMAIN", suffix ? input.substring(2) : input, "DIRECT").value();
        return suffix ? "+." + name : name;
    }

    private static List<String> exceptions(String value) throws IOException {
        List<String> result = new ArrayList<>();
        for (String line : lines(value, 100, "Fake-IP 例外")) {
            try {
                String domain = domain(line, true);
                if (!result.contains(domain)) result.add(domain);
            } catch (IOException invalid) {
                throw new IOException("Fake-IP 例外请填写域名。匹配子域名时使用 +.example.com。", invalid);
            }
        }
        return result;
    }

    private static List<Entry> entries(String value, boolean hosts) throws IOException {
        String label = hosts ? "Hosts" : "按域名选择 DNS";
        List<Entry> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int lineNo = 0;
        for (String line : lines(value, 100, label)) {
            lineNo++;
            int split = line.indexOf('=');
            try {
                if (split < 0) throw new IOException();
                String name = domain(line.substring(0, split).trim(), !hosts);
                String target = line.substring(split + 1).trim();
                result.add(new Entry(name, hosts ? ipAddress(target) : resolver(target)));
                if (!seen.add(name)) throw new IOException("域名重复。");
            } catch (IOException invalid) {
                throw new IOException(label + "第 " + lineNo + " 项无效，请检查域名、地址和重复项。", invalid);
            }
        }
        return result;
    }

    static String entryText(List<Entry> entries) {
        return String.join("\n", entries.stream().map(e -> e.domain + " = " + e.target).collect(java.util.stream.Collectors.toList()));
    }

    JSONObject json() throws Exception {
        return new JSONObject().put("mode", mode.name()).put("ipv6", ipv6.name()).put("sniffing", sniffing.name())
            .put("upstreams", String.join("\n", upstreams)).put("nodeUpstreams", String.join("\n", nodeUpstreams))
            .put("exceptions", String.join("\n", exceptions)).put("policies", entryText(policies)).put("hosts", entryText(hosts));
    }

    static DnsSettings decode(JSONObject data) throws Exception {
        if (data == null) return DEFAULT;
        try {
            return parse(Mode.valueOf(data.getString("mode")), Choice.valueOf(data.getString("ipv6")),
                Choice.valueOf(data.getString("sniffing")), data.getString("upstreams"), data.getString("nodeUpstreams"),
                data.getString("exceptions"), data.getString("policies"), data.getString("hosts"));
        } catch (IllegalArgumentException invalid) {
            throw new IOException("DNS 高级设置无效。", invalid);
        }
    }
}
