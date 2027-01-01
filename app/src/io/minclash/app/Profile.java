package io.minclash.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Pattern;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

final class Profile {
    static final int MAX_BYTES = 2 * 1024 * 1024;
    static final String PRIVATE_OUTLET = "私人出口";
    static final class MissingRoutingTarget extends IOException {
        MissingRoutingTarget(String message) { super(message); }
    }
    static final class ProxyDnsConflict extends IOException {
        ProxyDnsConflict(String message) { super(message); }
    }

    private static final Pattern LOOPBACK_DNS = Pattern.compile(
        "(?i)^(?:[a-z][a-z0-9+.-]*://)?(?:localhost\\.?|127(?:\\.[0-9]{1,3}){3}|\\[(?:::1|0:0:0:0:0:0:0:1)\\])(?=[:/?#]|$)|^::1$");
    private static final List<String> DNS_UPSTREAMS = Arrays.asList("default-nameserver", "nameserver", "fallback",
        "proxy-server-nameserver", "direct-nameserver");
    private static final List<String> DNS_POLICIES = List.of("nameserver-policy", "proxy-server-nameserver-policy");
    private static final String CLOUDFLARE_DOH = "https://1.1.1.1/dns-query";
    private static final List<String> DIRECT_DNS = Arrays.asList(
        "https://223.5.5.5/dns-query#DIRECT", CLOUDFLARE_DOH + "#DIRECT");
    private static final Set<String> NON_PROXY_TYPES = new HashSet<>(Arrays.asList(
        "direct", "reject", "reject-drop", "dns", "pass", "compatible", "rematch"));
    private static final Set<String> MANAGED_FIELDS = new HashSet<>(Arrays.asList("port", "socks-port", "mixed-port",
        "redir-port", "tproxy-port", "listeners", "tunnels", "tuic-server", "iptables", "ebpf",
        "ss-config", "vmess-config", "tcptun-config", "udptun-config",
        "secret", "authentication", "bind-address", "routing-mark", "interface-name", "ntp"));

    private static final String MANAGED = String.format(Locale.ROOT, """
        allow-lan: false
        ipv6: true
        tun:
          enable: true
          device: minclash0
          mtu: %s
          auto-route: true
          auto-detect-interface: true
          auto-redirect: false
          strict-route: true
          inet6-address: ['fdfe:dcba:9876::1/126']
          iproute2-table-index: 20882
          iproute2-rule-index: 8800
          dns-hijack: ['any:53', 'tcp://any:53']
        """, TunSettings.DEFAULT.mtu());

    static final class TooLarge extends IOException {
        TooLarge() { super("配置文件最大为 2 MiB。"); }
    }

    static byte[] readLimited(InputStream input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (bytes.size() + count > MAX_BYTES) throw new TooLarge();
            bytes.write(buffer, 0, count);
        }
        return bytes.toByteArray();
    }

    static byte[] normalize(InputStream input) throws IOException {
        return normalize(readLimited(input));
    }

    static byte[] normalize(byte[] content) throws IOException {
        return normalize(content, false).source();
    }

    static LocalYaml prepareLocalYaml(byte[] content) throws IOException {
        return normalize(content, true);
    }

    private static LocalYaml normalize(byte[] content, boolean localImport) throws IOException {
        if (content.length > MAX_BYTES) throw new TooLarge();
        String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
        if (source.startsWith("\uFEFF")) source = source.substring(1);
        Yaml yaml = new Yaml(routingOptions());
        try {
            Node parsed = yaml.compose(new StringReader(source));
            if (!(parsed instanceof MappingNode root)) throw new IOException("请选择完整的 Mihomo YAML 配置。");
            GroupChange change = normalizeRoot(root, yaml, localImport);
            StringWriter output = new StringWriter();
            yaml.serialize(root, output);
            byte[] normalized = output.toString().getBytes(StandardCharsets.UTF_8);
            if (normalized.length > MAX_BYTES && change != null) return normalize(content, false);
            if (normalized.length > MAX_BYTES) throw new IOException("应用 TUN 设置后，配置超过 2 MiB。");
            return new LocalYaml(normalized, change);
        } catch (MarkedYAMLException error) {
            int line = error.getProblemMark() == null ? 0 : error.getProblemMark().getLine() + 1;
            throw new IOException(line > 0 ? "YAML 格式有误，请检查第 " + line + " 行。" : "YAML 格式有误。", error);
        } catch (YAMLException error) {
            throw new IOException("无法读取 YAML 配置。", error);
        }
    }

    private static GroupChange normalizeRoot(MappingNode root, Yaml yaml, boolean localImport) throws IOException {
        Set<String> keys = keysOf(root);
        if (!keys.contains("rules") && !keys.contains("proxies") && !keys.contains("proxy-providers")) {
            throw new IOException("配置至少需要 rules、proxies 或 proxy-providers 中的一项。");
        }
        List<NodeTuple> fields = root.getValue();
        GroupChange change = localImport ? completeMainGroup(root, yaml) : null;
        if (change == null && !keys.contains("rules") && !keys.contains("proxy-groups")) addDefaultGroup(yaml, fields);
        fields.removeIf(tuple -> {
            String key = keyOf(tuple);
            return MANAGED_FIELDS.contains(key) || key.startsWith("external-") ||
                key.equals("allow-lan") || key.equals("ipv6") || key.equals("tun");
        });
        fields.addAll(((MappingNode) yaml.compose(new StringReader(MANAGED))).getValue());

        Node dns = field(root, "dns");
        if (dns != null && !Tag.NULL.equals(dns.getTag()) && !(dns instanceof MappingNode)) {
            throw new IOException("配置中的 dns 必须是映射。");
        }
        MappingNode managedDns = (MappingNode) yaml.compose(new StringReader("enable: true\n"));
        if (dns instanceof MappingNode importedDns) {
            keysOf(importedDns);
            for (NodeTuple tuple : importedDns.getValue()) {
                String key = keyOf(tuple);
                if (!key.equals("enable") && !key.equals("listen")) managedDns.getValue().add(tuple);
            }
        }
        fields.removeIf(tuple -> keyOf(tuple).equals("dns"));
        fields.add(new NodeTuple(yaml.represent("dns"), managedDns));
        return change;
    }

    static byte[] renderState(RoutingStore.State state, TunSettings tun) throws IOException {
        RustCompatibility.checkOverrides(state);
        if ((!state.privateNodes().isEmpty() || state.privateNodesEnabled())
            && (state.subscription() == null || state.subscription().isEmpty())) {
            throw new IOException("私人节点需保存到一份订阅。");
        }
        byte[] source = SubscriptionMix.combine(state);
        if (source.length > MAX_BYTES) throw new TooLarge();
        String yamlText = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(source)).toString();
        if (yamlText.startsWith("\uFEFF")) yamlText = yamlText.substring(1);
        Yaml yaml = new Yaml(routingOptions());
        try {
            Node parsed = yaml.compose(new StringReader(yamlText));
            if (!(parsed instanceof MappingNode root)) throw new IOException("请选择完整的 Mihomo YAML 配置。");
            keysOf(root);
            applyPrivateNodes(root, yaml, state.privateNodes(), state.privateNodesEnabled());
            normalizeRoot(root, yaml, false);
            repairDnsNode(root, yaml);
            applyPersonalRules(root, yaml, state.applications(), state.rules());
            if (!state.proxyDnsTarget().isEmpty() && state.dnsSettings().hasResolverOverrides()) {
                throw new ProxyDnsConflict("请先将「DNS 查询出口」改为跟随原配置，再保存自定义 DNS 上游或按域名解析设置。");
            }
            applyAdvancedDns(root, yaml, state.dnsSettings());
            RustCompatibility.inspect(root);
            if (!state.proxyDnsTarget().isEmpty()) applyProxyDns(root, yaml, state.proxyDnsTarget());
            if (field(root, "dns") instanceof MappingNode dns) {
                String key = "minclash-private-apps";
                dns.getValue().removeIf(tuple -> key.equals(keyOf(tuple)));
                if (state.privateDns()) {
                    for (Node node : privateNodeList(state.privateNodes()).getValue()) {
                        MappingNode proxy = (MappingNode) node;
                        String host = text(field(proxy, "server"));
                        if (!numericServer(host) || field(proxy, "dialer-proxy") != null)
                            throw new IOException("私人出口 DNS 需要所有私人节点使用 IP 地址，且不使用链式代理。");
                    }
                    List<String> apps = new ArrayList<>();
                    new TreeMap<>(state.applications()).forEach((name, target) -> {
                        if (PRIVATE_OUTLET.equals(target)) apps.add(name);
                    });
                    setField(dns, yaml, key, yaml.represent(apps));
                }
            } else if (state.privateDns()) throw new IOException("当前配置未提供 DNS。");
            // normalizeRoot already installed the defaults in a freshly rendered profile.
            if (!tun.equals(TunSettings.DEFAULT)) applyTunSettings(root, yaml, tun);
            StringWriter output = new StringWriter();
            yaml.serialize(root, output);
            byte[] rendered = output.toString().getBytes(StandardCharsets.UTF_8);
            if (rendered.length > MAX_BYTES) throw new TooLarge();
            return rendered;
        } catch (MarkedYAMLException error) {
            int line = error.getProblemMark() == null ? 0 : error.getProblemMark().getLine() + 1;
            throw new IOException(line > 0 ? "YAML 格式有误，请检查第 " + line + " 行。" : "YAML 格式有误。", error);
        } catch (YAMLException error) {
            throw new IOException("无法读取 YAML 配置。", error);
        }
    }

    static boolean usesLoopbackProxyDns(byte[] content) throws IOException {
        if (!(field(routingRoot(content), "dns") instanceof MappingNode dns)) return false;
        if (!(field(dns, "proxy-server-nameserver") instanceof SequenceNode resolvers)) return false;
        return resolvers.getValue().stream().anyMatch(Profile::isLoopbackDns);
    }

    // Check the profile that will be loaded on boot, including staged TUN settings.
    // Profiles written for the retired Go module may still exclude apps from TUN or pick another stack.
    static void checkRustOnlyTun(byte[] content) throws IOException {
        if (!(field(routingRoot(content), "tun") instanceof MappingNode tun)) {
            throw new IOException("当前配置缺少 TUN 设置，请先重新应用配置。");
        }
        // The managed loader rejects even empty package selectors. Do not
        // silently drop routing constraints when upgrading a staged profile.
        for (String key : List.of("include-uid", "exclude-uid", "include-package", "exclude-package")) {
            Node selector = field(tun, key);
            // meow treats null optional UID fields as absent. Package keys
            // belong to its extra fields and are rejected even when null.
            if (selector != null && !(key.endsWith("-uid") && Tag.NULL.equals(selector.getTag()))) {
                throw new IOException("当前配置含有旧版的 TUN 应用排除（" + key
                    + "），新内核无法加载。请先在 App 中重新应用一次配置，例如更新订阅。");
            }
        }
        // meow runs a single stack. The module accepts the old default name, nothing else.
        Node configuredStack = field(tun, "stack");
        if (configuredStack != null && !Tag.NULL.equals(configuredStack.getTag())
                && (!(configuredStack instanceof ScalarNode stack) || !"mips".equals(stack.getValue()))) {
            throw new IOException("当前配置指定了旧版的 TUN 协议栈，新内核无法加载。请先在 App 中重新应用一次配置，例如更新订阅。");
        }
    }

    /** Values that the core of independent sharing accepts and that no phone session uses. */
    static byte[] forShare(byte[] rendered) throws IOException {
        MappingNode root = routingRoot(rendered);
        Yaml yaml = new Yaml();
        applyTunSettings(root, yaml, TunSettings.DEFAULT);
        MappingNode tun = (MappingNode) field(root, "tun");
        setField(tun, yaml, "device", yaml.represent("minclash1"));
        setField(tun, yaml, "inet6-address", yaml.represent(List.of("fdfe:dcba:9877::1/126")));
        setField(tun, yaml, "iproute2-table-index", yaml.represent(20883));
        setField(tun, yaml, "iproute2-rule-index", yaml.represent(8796));
        // Its core restarts with every hotspot and is the only place that keeps the choices.
        if (!(field(root, "profile") instanceof MappingNode)) setField(root, yaml, "profile", yaml.represent(Map.of()));
        setField((MappingNode) field(root, "profile"), yaml, "store-selected", yaml.represent(true));
        StringWriter output = new StringWriter();
        yaml.serialize(root, output);
        byte[] result = output.toString().getBytes(StandardCharsets.UTF_8);
        if (result.length > MAX_BYTES) throw new TooLarge();
        return result;
    }

    static byte[] withTunSettings(byte[] content, TunSettings settings) throws IOException {
        MappingNode root = routingRoot(content);
        Yaml yaml = new Yaml();
        // The saved profile may contain non-default settings staged for the next start.
        applyTunSettings(root, yaml, settings);
        StringWriter output = new StringWriter();
        yaml.serialize(root, output);
        byte[] updated = output.toString().getBytes(StandardCharsets.UTF_8);
        if (updated.length > MAX_BYTES) throw new TooLarge();
        return updated;
    }

    private static void applyTunSettings(MappingNode root, Yaml yaml, TunSettings settings) throws IOException {
        if (!(field(root, "tun") instanceof MappingNode tun)) throw new IOException("生成的配置缺少 TUN 设置。");
        // A staged profile from an older App may still name a stack. meow has only one.
        tun.getValue().removeIf(tuple -> "stack".equals(keyOf(tuple)));
        setField(tun, yaml, "mtu", yaml.represent(settings.mtu()));
    }

    private static void applyAdvancedDns(MappingNode root, Yaml yaml, DnsSettings settings) throws IOException {
        if (settings.equals(DnsSettings.DEFAULT)) return;
        if (!(field(root, "dns") instanceof MappingNode dns)) throw new IOException("生成的配置缺少 DNS 设置。");
        if (settings.mode() != DnsSettings.Mode.FOLLOW) {
            setField(dns, yaml, "enhanced-mode", yaml.represent(settings.mode().value));
        }
        if (settings.ipv6() != DnsSettings.Choice.FOLLOW) {
            setField(dns, yaml, "ipv6", yaml.represent(settings.ipv6() == DnsSettings.Choice.ON));
        }
        if (!settings.upstreams().isEmpty()) setField(dns, yaml, "nameserver", yaml.represent(settings.upstreams()));
        if (!settings.nodeUpstreams().isEmpty()) setField(dns, yaml, "proxy-server-nameserver", yaml.represent(settings.nodeUpstreams()));
        if (!settings.exceptions().isEmpty()) {
            setField(dns, yaml, "fake-ip-filter-mode", yaml.represent("blacklist"));
            setField(dns, yaml, "fake-ip-filter", yaml.represent(settings.exceptions()));
        }
        setDomainOverrides(dns, yaml, "nameserver-policy", settings.policies());
        if (!settings.hosts().isEmpty()) {
            setDomainOverrides(root, yaml, "hosts", settings.hosts());
            setField(dns, yaml, "use-hosts", yaml.represent(true));
        }
        if (settings.sniffing() != DnsSettings.Choice.FOLLOW) {
            MappingNode sniffer = field(root, "sniffer") instanceof MappingNode existing ? existing
                : (MappingNode) yaml.represent(new LinkedHashMap<>());
            boolean enabled = settings.sniffing() == DnsSettings.Choice.ON;
            setField(sniffer, yaml, "enable", yaml.represent(enabled));
            Node sniff = field(sniffer, "sniff");
            boolean missingTypes = emptyField(sniff) || sniff instanceof MappingNode types && types.getValue().isEmpty();
            if (enabled && missingTypes && emptyField(field(sniffer, "sniffing"))) {
                var protocols = new LinkedHashMap<String, Object>();
                protocols.put("HTTP", Map.of("ports", List.of(80, "8080-8880")));
                protocols.put("TLS", Map.of("ports", List.of(443, 8443)));
                protocols.put("QUIC", Map.of("ports", List.of(443, 8443)));
                setField(sniffer, yaml, "sniff", yaml.represent(protocols));
                setField(sniffer, yaml, "override-destination", yaml.represent(false));
            }
            setField(root, yaml, "sniffer", sniffer);
        }
    }

    private static void setDomainOverrides(MappingNode parent, Yaml yaml, String key, List<DnsSettings.Entry> entries) {
        if (entries.isEmpty()) return;
        List<NodeTuple> values = new ArrayList<>();
        Set<String> overridden = new HashSet<>();
        for (DnsSettings.Entry entry : entries) {
            overridden.add(entry.domain());
            values.add(new NodeTuple(yaml.represent(entry.domain()), yaml.represent(entry.target())));
        }
        if (field(parent, key) instanceof MappingNode existing) {
            for (NodeTuple tuple : existing.getValue()) {
                if (!overridden.contains(keyOf(tuple).toLowerCase(Locale.ROOT))) values.add(tuple);
            }
        }
        setField(parent, yaml, key, new MappingNode(Tag.MAP, values, org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK));
    }

    static boolean canUseProxyDns(byte[] content) throws IOException {
        if (content.length > MAX_BYTES) throw new TooLarge();
        return canUseProxyDns(field(routingRoot(content), "dns"));
    }

    private static boolean canUseProxyDns(Node configured) throws IOException {
        if (configured == null || Tag.NULL.equals(configured.getTag())) return true;
        if (!(configured instanceof MappingNode dns)) return false;
        keysOf(dns);
        for (String upstream : DNS_UPSTREAMS) {
            if (!emptyField(field(dns, upstream))) return false;
        }
        for (String policy : DNS_POLICIES) {
            Node value = field(dns, policy);
            if (value != null && !Tag.NULL.equals(value.getTag())
                && !(value instanceof MappingNode mapping && mapping.getValue().isEmpty())) return false;
        }
        return true;
    }

    static List<String> availableProxyDnsTargets(byte[] content) throws IOException {
        if (content.length > MAX_BYTES) throw new TooLarge();
        MappingNode root = routingRoot(content);
        return canUseProxyDns(field(root, "dns")) ? proxyDnsTargets(root) : List.of();
    }

    // Apply to the effective configuration. The subscription remains the source of truth.
    static byte[] withProxyDns(byte[] content, String target) throws IOException {
        if (content.length > MAX_BYTES) throw new TooLarge();
        MappingNode root = routingRoot(content);
        Yaml yaml = new Yaml();
        applyProxyDns(root, yaml, target);
        StringWriter output = new StringWriter();
        yaml.serialize(root, output);
        byte[] updated = output.toString().getBytes(StandardCharsets.UTF_8);
        if (updated.length > MAX_BYTES) throw new TooLarge();
        return updated;
    }

    private static void applyProxyDns(MappingNode root, Yaml yaml, String target) throws IOException {
        Node configured = field(root, "dns");
        if (!canUseProxyDns(configured)) throw new ProxyDnsConflict("当前配置已指定 DNS 上游或解析规则，不能开启 DNS 经代理。");
        if (!safeProxyDnsName(target) || !proxyDnsTargets(root).contains(target)) {
            throw new ProxyDnsConflict("DNS 代理出口已不可用，请重新选择有效的代理节点或组。");
        }
        MappingNode dns = configured instanceof MappingNode mapping
            ? new MappingNode(Tag.MAP, new ArrayList<>(mapping.getValue()), mapping.getFlowStyle())
            : (MappingNode) yaml.represent(new LinkedHashMap<>());
        // Encode one value, never the whole URL. meow treats '+' literally and '#' as TLS SNI.
        String encoded = URLEncoder.encode(target, StandardCharsets.UTF_8.name()).replace("+", "%20");
        List<String> resolver = List.of(CLOUDFLARE_DOH + "?proxy=" + encoded);
        setField(dns, yaml, "enable", yaml.represent(true));
        setField(dns, yaml, "prefer-h3", yaml.represent(false));
        setField(dns, yaml, "nameserver", yaml.represent(resolver));
        setField(dns, yaml, "direct-nameserver", yaml.represent(resolver));
        setField(dns, yaml, "default-nameserver", yaml.represent(DIRECT_DNS));
        setField(dns, yaml, "proxy-server-nameserver", yaml.represent(DIRECT_DNS));
        setField(root, yaml, "dns", dns);
    }

    /** Whether an installed profile is exactly what the App generated, also when an older App wrote it. */
    static boolean generatedMatches(byte[] installed, byte[] expected) throws IOException {
        if (installed == null) return false;
        if (Arrays.equals(installed, expected)) return true;
        // Apps before 4.7.0 also wrote the old default "stack: mips". meow reads it as its only stack.
        byte[] current = withoutLegacyStack(installed);
        return current != installed && Arrays.equals(current, expected);
    }

    private static byte[] withoutLegacyStack(byte[] content) {
        MappingNode root;
        try { root = routingRoot(content); }
        catch (IOException invalid) { return content; }
        if (!(field(root, "tun") instanceof MappingNode tun) || !(field(tun, "stack") instanceof ScalarNode stack)
            || !"mips".equals(stack.getValue())) return content;
        tun.getValue().removeIf(tuple -> "stack".equals(keyOf(tuple)));
        StringWriter output = new StringWriter();
        new Yaml().serialize(root, output);
        return output.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** Rewrite a DNS outlet that Apps before 4.7.0 generated for the Go core into meow's form. */
    static byte[] withoutLegacyProxyDns(byte[] content, String target) throws IOException {
        if (content == null || !safeProxyDnsName(target)) return content;
        MappingNode root = routingRoot(content);
        if (!(field(root, "dns") instanceof MappingNode dns)) return content;
        String encoded = URLEncoder.encode(target, StandardCharsets.UTF_8.name()).replace("+", "%20");
        List<String> go = List.of(CLOUDFLARE_DOH + "#" + encoded);
        List<String> dual = List.of(CLOUDFLARE_DOH + "#" + encoded + "&h3=false");
        List<String> nameservers = scalarList(field(dns, "nameserver"));
        if (!(go.equals(nameservers) || dual.equals(nameservers)) || !nameservers.equals(scalarList(field(dns, "direct-nameserver")))) {
            return content;
        }
        Yaml yaml = new Yaml();
        List<String> resolver = List.of(CLOUDFLARE_DOH + "?proxy=" + encoded);
        setField(dns, yaml, "nameserver", yaml.represent(resolver));
        setField(dns, yaml, "direct-nameserver", yaml.represent(resolver));
        StringWriter output = new StringWriter();
        yaml.serialize(root, output);
        return output.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static List<String> scalarList(Node node) {
        if (!(node instanceof SequenceNode sequence)) return List.of();
        List<String> values = new ArrayList<>();
        for (Node item : sequence.getValue()) {
            if (!(item instanceof ScalarNode scalar)) return List.of();
            values.add(scalar.getValue());
        }
        return values;
    }

    static byte[] repairDns(byte[] content) throws IOException {
        MappingNode root = routingRoot(content);
        Yaml yaml = new Yaml();
        if (!repairDnsNode(root, yaml)) return content;
        StringWriter output = new StringWriter();
        yaml.serialize(root, output);
        byte[] repaired = output.toString().getBytes(StandardCharsets.UTF_8);
        if (repaired.length > MAX_BYTES) throw new TooLarge();
        return repaired;
    }

    private static boolean repairDnsNode(MappingNode root, Yaml yaml) {
        if (!(field(root, "dns") instanceof MappingNode dns)) return false;
        boolean changed = replaceLoopbackDns(dns, DNS_UPSTREAMS, yaml);
        if (field(dns, "proxy-server-nameserver-policy") instanceof MappingNode policy) {
            changed |= replaceLoopbackDns(policy, null, yaml);
        }
        return changed;
    }

    private static boolean replaceLoopbackDns(MappingNode mapping, List<String> fields, Yaml yaml) {
        boolean changed = false;
        List<NodeTuple> entries = mapping.getValue();
        for (int index = 0; index < entries.size(); index++) {
            NodeTuple tuple = entries.get(index);
            if (fields != null && !fields.contains(keyOf(tuple))) continue;
            Node value = tuple.getValueNode();
            boolean loopbackOnly = value instanceof SequenceNode list
                ? !list.getValue().isEmpty() && list.getValue().stream().allMatch(Profile::isLoopbackDns)
                : fields == null && isLoopbackDns(value);
            if (!loopbackOnly) continue;
            entries.set(index, new NodeTuple(tuple.getKeyNode(), yaml.represent(DIRECT_DNS)));
            changed = true;
        }
        return changed;
    }

    private static boolean isLoopbackDns(Node node) {
        return node instanceof ScalarNode resolver && Tag.STR.equals(resolver.getTag())
            && LOOPBACK_DNS.matcher(resolver.getValue().trim()).find();
    }

    private static void addDefaultGroup(Yaml yaml, List<NodeTuple> fields) {
        Set<String> proxyNames = new HashSet<>();
        for (NodeTuple tuple : fields) {
            if (!keyOf(tuple).equals("proxies") || !(tuple.getValueNode() instanceof SequenceNode proxies)) continue;
            for (Node node : proxies.getValue()) {
                if (!(node instanceof MappingNode proxy)) continue;
                for (NodeTuple field : proxy.getValue()) {
                    if (field.getKeyNode() instanceof ScalarNode key && key.getValue().equals("name")
                        && field.getValueNode() instanceof ScalarNode name) proxyNames.add(name.getValue());
                }
            }
        }
        String group = "MinClash";
        for (int suffix = 2; proxyNames.contains(group); suffix++) group = "MinClash " + suffix;
        String defaults = String.format(java.util.Locale.ROOT, """
            proxy-groups:
              - name: %s
                type: select
                include-all: true
            rules:
              - MATCH,%s
            """, group, group);
        fields.addAll(((MappingNode) yaml.compose(new StringReader(defaults))).getValue());
    }

    static List<String> routingTargets(byte[] content) throws IOException {
        return routingTargets(routingRoot(content));
    }

    private static List<String> routingTargets(MappingNode root) {
        Set<String> names = new LinkedHashSet<>();
        names.add("DIRECT");
        names.addAll(namedEntries(field(root, "proxy-groups")).keySet());
        return new ArrayList<>(names);
    }

    static String normalizePrivateNodes(String input) throws IOException {
        if (input.trim().isEmpty()) return "";
        SequenceNode nodes = privateNodeList(input);
        StringWriter output = new StringWriter();
        new Yaml().serialize(nodes, output);
        return output.toString();
    }

    private static boolean numericServer(String host) {
        if (host.contains(":") && host.matches("[0-9a-fA-F:.]+")) {
            try { return java.net.URI.create("https://[" + host + "]/").getHost() != null; }
            catch (IllegalArgumentException invalid) { return false; }
        }
        String[] parts = host.split("\\.", -1);
        if (parts.length != 4) return false;
        for (String part : parts)
            if (!part.matches("0|[1-9][0-9]{0,2}") || Integer.parseInt(part) > 255) return false;
        return true;
    }

    private static SequenceNode privateNodeList(String input) throws IOException {
        if (input.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) throw new TooLarge();
        try {
            Node parsed = new Yaml(routingOptions()).compose(new StringReader(input));
            if (parsed instanceof MappingNode mapping) {
                Node wrapped = field(mapping, "proxies");
                if (wrapped != null) {
                    if (mapping.getValue().size() != 1) throw new IOException("请只粘贴 YAML 中的 proxies 节点列表。");
                    parsed = wrapped;
                } else {
                    parsed = new SequenceNode(Tag.SEQ, List.of(mapping), org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK);
                }
            }
            if (!(parsed instanceof SequenceNode nodes) || nodes.getValue().isEmpty()) {
                throw new IOException("请粘贴单个 Mihomo 节点或非空的 proxies 列表。");
            }
            Set<String> names = new HashSet<>(List.of(PRIVATE_OUTLET, "DIRECT", "REJECT", "REJECT-DROP",
                "COMPATIBLE", "PASS", "PASS-RULE", "GLOBAL"));
            int index = 0;
            for (Node node : nodes.getValue()) {
                index++;
                if (!(node instanceof MappingNode proxy) || !isProxyNode(proxy)) {
                    throw new IOException("第 " + index + " 个私人节点缺少有效的代理类型。");
                }
                keysOf(proxy);
                String name = text(field(proxy, "name"));
                if (name.trim().isEmpty() || name.contains("\n") || name.contains("\r") || !names.add(name)) {
                    throw new IOException("第 " + index + " 个私人节点的名称为空、重复或为保留名称。");
                }
            }
            return nodes;
        } catch (MarkedYAMLException error) {
            int line = error.getProblemMark() == null ? 0 : error.getProblemMark().getLine() + 1;
            throw new IOException(line > 0 ? "私人节点 YAML 第 " + line + " 行格式有误。" : "私人节点 YAML 格式有误。");
        } catch (YAMLException error) {
            throw new IOException("无法读取私人节点 YAML。");
        }
    }

    static byte[] withPrivateNodes(byte[] source, String input, boolean enabled) throws IOException {
        if (input.isEmpty()) return source;
        MappingNode root = routingRoot(source);
        Yaml yaml = new Yaml();
        applyPrivateNodes(root, yaml, input, enabled);
        StringWriter output = new StringWriter();
        yaml.serialize(root, output);
        byte[] merged = output.toString().getBytes(StandardCharsets.UTF_8);
        if (merged.length > MAX_BYTES) throw new TooLarge();
        return merged;
    }

    private static void applyPrivateNodes(MappingNode root, Yaml yaml, String input, boolean enabled) throws IOException {
        if (input.isEmpty()) return;
        Node existingGroups = field(root, "proxy-groups");
        if (!emptyField(existingGroups) && !(existingGroups instanceof SequenceNode)) {
            throw new IOException("订阅的代理组格式有误。");
        }
        Map<String, MappingNode> groupNames = namedEntries(existingGroups);
        Set<String> proxyNames = namedEntries(field(root, "proxies")).keySet();
        if (groupNames.containsKey(PRIVATE_OUTLET) || proxyNames.contains(PRIVATE_OUTLET)) {
            throw new IOException("订阅已使用「私人出口」这个名称，无法合并私人节点。");
        }

        List<Node> groups = new ArrayList<>();
        if (existingGroups instanceof SequenceNode list) groups.addAll(list.getValue());
        Map<String, Object> selector = new LinkedHashMap<>();
        selector.put("name", PRIVATE_OUTLET);
        selector.put("type", "select");
        selector.put("empty-fallback", "REJECT");
        if (enabled) {
            String provider = addPrivateProvider(root, yaml, privateNodeList(input), groupNames.keySet(), groups);
            selector.put("use", List.of(provider));
        } else {
            // Keep existing app and domain rules valid without falling back to a public exit.
            selector.put("hidden", true);
            selector.put("proxies", List.of("REJECT"));
        }
        groups.add(yaml.represent(selector));
        setField(root, yaml, "proxy-groups", new SequenceNode(Tag.SEQ, groups, org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK));
    }

    static String privateProviderName(byte[] source) throws IOException {
        MappingNode root = routingRoot(source);
        return privateProviderName(providerNames(field(root, "proxy-providers")), namedEntries(field(root, "proxy-groups")).keySet());
    }

    private static String privateProviderName(Set<String> providers, Set<String> groups) {
        String name = "minclash-private-nodes";
        while (providers.contains(name) || groups.contains(name)) name += "-local";
        return name;
    }

    private static String addPrivateProvider(MappingNode root, Yaml yaml, SequenceNode nodes,
                                             Set<String> groupNames, List<Node> groups) throws IOException {
        Node existingProviders = field(root, "proxy-providers");
        if (!emptyField(existingProviders) && !(existingProviders instanceof MappingNode)) {
            throw new IOException("订阅的代理集合格式有误。");
        }
        Set<String> providerNames = providerNames(existingProviders);
        String provider = privateProviderName(providerNames, groupNames);
        List<String> originalProviders = new ArrayList<>(providerNames);
        Collections.sort(originalProviders);
        for (int index = 0; index < groups.size(); index++) {
            if (!(groups.get(index) instanceof MappingNode group)) continue;
            boolean all = enabled(group, "include-all");
            if (!all && !enabled(group, "include-all-providers")) continue;
            // Expand only the original providers so automatic subscription groups never select private nodes.
            MappingNode isolated = new MappingNode(Tag.MAP, new ArrayList<>(group.getValue()), group.getFlowStyle());
            if (all) {
                setField(isolated, yaml, "include-all", yaml.represent(false));
                setField(isolated, yaml, "include-all-proxies", yaml.represent(true));
            }
            setField(isolated, yaml, "include-all-providers", yaml.represent(false));
            setField(isolated, yaml, "use", yaml.represent(originalProviders));
            groups.set(index, isolated);
        }

        MappingNode inline = (MappingNode) yaml.represent(Map.of("type", "inline"));
        setField(inline, yaml, "payload", nodes);
        List<NodeTuple> providers = new ArrayList<>();
        if (existingProviders instanceof MappingNode mapping) providers.addAll(mapping.getValue());
        providers.add(new NodeTuple(yaml.represent(provider), inline));
        setField(root, yaml, "proxy-providers", new MappingNode(Tag.MAP, providers, org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK));
        return provider;
    }

    static List<String> proxyDnsTargets(byte[] content) throws IOException {
        if (content.length > MAX_BYTES) throw new TooLarge();
        return proxyDnsTargets(routingRoot(content));
    }

    private static List<String> proxyDnsTargets(MappingNode root) {
        Map<String, MappingNode> groups = namedEntries(field(root, "proxy-groups"));
        Map<String, MappingNode> nodes = namedEntries(field(root, "proxies"));
        Set<String> providers = providerNames(field(root, "proxy-providers"));
        Set<String> remoteNodes = new LinkedHashSet<>();
        Set<String> rejects = new HashSet<>(List.of("REJECT", "REJECT-DROP"));
        Set<String> skipped = new HashSet<>();
        nodes.forEach((name, node) -> {
            if (!RustCompatibility.unsupported(node).isEmpty()) skipped.add(name);
            else if (isProxyNode(node)) remoteNodes.add(name);
            if ("reject".equalsIgnoreCase(text(field(node, "type")))) rejects.add(name);
        });
        boolean hasDirectNode = nodes.keySet().stream().anyMatch(name -> !remoteNodes.contains(name) && !rejects.contains(name) && !skipped.contains(name));
        List<String> targets = new ArrayList<>();
        groups.forEach((name, group) -> {
            if (safeProxyDnsName(name) && routesToProxy(group, groups, remoteNodes, providers)
                && keepsProxyDnsOffDirect(group, groups, remoteNodes, rejects, providers, skipped, hasDirectNode)) {
                targets.add(name);
            }
        });
        remoteNodes.stream().filter(Profile::safeProxyDnsName).forEach(targets::add);
        return List.copyOf(targets);
    }

    // The ordinary DNS dialer accepts a group selecting DIRECT, including its default
    // COMPATIBLE fallback. Offer only groups without a known path to direct DNS.
    private static boolean keepsProxyDnsOffDirect(MappingNode group, Map<String, MappingNode> groups,
                                                  Set<String> nodes, Set<String> rejects, Set<String> providers,
                                                  Set<String> skipped, boolean hasDirectNode) {
        ArrayDeque<MappingNode> pending = new ArrayDeque<>();
        Set<MappingNode> visited = new HashSet<>();
        pending.add(group);
        while (!pending.isEmpty()) {
            MappingNode current = pending.remove();
            if (!visited.add(current)) continue;
            boolean all = enabled(current, "include-all");
            boolean allNodes = all || enabled(current, "include-all-proxies");
            boolean usesProviders = !emptyField(field(current, "use"))
                || !providers.isEmpty() && (all || enabled(current, "include-all-providers"));
            String excluded = text(field(current, "exclude-type"));
            if (usesProviders || allNodes && hasDirectNode) {
                if (Arrays.stream(excluded.split("\\|")).noneMatch("Direct"::equalsIgnoreCase)) return false;
            }
            if (usesProviders || !excluded.isEmpty() || !text(field(current, "exclude-filter")).isEmpty()
                || allNodes && (nodes.isEmpty() || !text(field(current, "filter")).isEmpty())) {
                String fallback = text(field(current, "empty-fallback"));
                if (!nodes.contains(fallback) && !rejects.contains(fallback)) return false;
            }
            if (field(current, "proxies") instanceof SequenceNode members) {
                for (Node member : members.getValue()) {
                    String name = text(member);
                    // Lenient Rust loading drops these members. They cannot make an empty
                    // group eligible, and must not disqualify a valid mixed group either.
                    if (nodes.contains(name) || rejects.contains(name) || skipped.contains(name)) continue;
                    MappingNode nested = groups.get(name);
                    if (nested == null) return false;
                    pending.add(nested);
                }
            }
        }
        return true;
    }

    private static boolean safeProxyDnsName(String name) {
        return safeAliasName(name) && name.chars().anyMatch(c -> !Character.isWhitespace(c) && !Character.isSpaceChar(c))
            && name.chars().noneMatch(Character::isISOControl) && !name.equalsIgnoreCase("RULES") && !name.contains("=");
    }

    static List<String> protectionAliasTargets(byte[] content, String alias) throws IOException {
        if (content.length > MAX_BYTES) throw new TooLarge();
        return protectionAliasTargets(routingRoot(content), alias);
    }

    static byte[] withProtectionAlias(byte[] content, String alias, String target) throws IOException {
        return withProtectionAlias(content, alias, target, content);
    }

    static byte[] withProtectionAlias(byte[] content, String alias, String target, byte[] effective) throws IOException {
        if (content.length > MAX_BYTES || effective.length > MAX_BYTES) throw new TooLarge();
        MappingNode root = routingRoot(content);
        // Validate against the applied groups and write the alias into the subscription source.
        MappingNode candidate = content == effective ? root : routingRoot(effective);
        if (!safeAliasName(target) || !protectionAliasTargets(candidate, alias).contains(target)) {
            throw new IOException("请选择新配置中可用的代理组作为防泄漏出口。");
        }
        Yaml yaml = new Yaml();
        Map<String, Object> selector = new LinkedHashMap<>();
        selector.put("name", alias);
        selector.put("type", "select");
        selector.put("hidden", true);
        selector.put("proxies", List.of(target));
        selector.put("empty-fallback", "REJECT");
        List<Node> groups = new ArrayList<>();
        var style = org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK;
        if (field(root, "proxy-groups") instanceof SequenceNode configured) {
            groups.addAll(configured.getValue());
            style = configured.getFlowStyle();
        }
        groups.add(yaml.represent(selector));
        setField(root, yaml, "proxy-groups", new SequenceNode(Tag.SEQ, groups, style));
        StringWriter output = new StringWriter();
        yaml.serialize(root, output);
        byte[] updated = output.toString().getBytes(StandardCharsets.UTF_8);
        if (updated.length > MAX_BYTES) throw new TooLarge();
        return updated;
    }

    private static List<String> protectionAliasTargets(MappingNode root, String alias) throws IOException {
        if (!safeAliasName(alias)) throw new IOException("防泄漏出口名称无效。");
        if (!(field(root, "proxy-groups") instanceof SequenceNode configured)) {
            return List.of();
        }
        Map<String, MappingNode> groups = namedEntries(configured);
        Map<String, MappingNode> nodes = namedEntries(field(root, "proxies"));
        Set<String> providers = providerNames(field(root, "proxy-providers"));
        if (groups.containsKey(alias) || nodes.containsKey(alias) || providers.contains(alias)
            || providerNames(field(root, "rule-providers")).contains(alias)) {
            throw new IOException("防泄漏出口名称与新配置中的现有名称冲突。");
        }
        Set<String> remoteNodes = new HashSet<>();
        nodes.forEach((name, node) -> { if (isProxyNode(node)) remoteNodes.add(name); });
        Set<String> dependents = aliasDependents(groups, alias);
        List<String> targets = new ArrayList<>();
        groups.forEach((name, group) -> {
            if (safeAliasName(name) && !dependents.contains(name) && routesToProxy(group, groups, remoteNodes, providers)) {
                targets.add(name);
            }
        });
        return List.copyOf(targets);
    }

    private static boolean safeAliasName(String name) {
        return ProtectionPolicy.safeTarget(name) && !name.equalsIgnoreCase("PASS-RULE") && !name.equalsIgnoreCase("default");
    }

    private static Set<String> providerNames(Node node) {
        Set<String> names = new HashSet<>();
        if (node instanceof MappingNode providers) {
            for (NodeTuple entry : providers.getValue()) if (entry.getKeyNode() instanceof ScalarNode key) names.add(key.getValue());
        }
        return names;
    }

    private static Set<String> aliasDependents(Map<String, MappingNode> groups, String alias) {
        Map<String, List<String>> parents = new LinkedHashMap<>();
        groups.forEach((name, group) -> {
            if (field(group, "proxies") instanceof SequenceNode members) {
                for (Node member : members.getValue()) {
                    parents.computeIfAbsent(text(member), unused -> new ArrayList<>()).add(name);
                }
            }
        });
        Set<String> dependents = new HashSet<>();
        ArrayDeque<String> pending = new ArrayDeque<>();
        pending.add(alias);
        while (!pending.isEmpty()) {
            String name = pending.remove();
            if (dependents.add(name)) pending.addAll(parents.getOrDefault(name, List.of()));
        }
        return dependents;
    }

    enum GroupUpdate { CREATED, FILLED, NONE }

    record GroupChange(String name, int nodes, int providers, GroupUpdate update, boolean addedCatchAll) {}
    record LocalYaml(byte[] source, GroupChange group) {
        String addedGroup() { return group == null || group.update() == GroupUpdate.NONE ? "" : group.name(); }
        boolean addedCatchAll() { return group != null && group.addedCatchAll(); }
    }

    private static GroupChange completeMainGroup(MappingNode root, Yaml yaml) {
        Node configuredGroups = field(root, "proxy-groups");
        if (configuredGroups != null && !Tag.NULL.equals(configuredGroups.getTag()) && !(configuredGroups instanceof SequenceNode)) return null;
        Map<String, MappingNode> groups = namedEntries(configuredGroups);
        Map.Entry<String, MappingNode> primary = groups.entrySet().stream()
            .filter(entry -> ProxyGroupSection.isProxies(entry.getKey())).findFirst().orElse(null);
        if (primary == null) {
            for (Map.Entry<String, MappingNode> entry : groups.entrySet()) {
                if (ProxyGroupSection.isGlobal(entry.getKey()) || ProxyGroupSection.of(entry.getKey()) != ProxyGroupSection.MAIN) continue;
                if (hasGroupMembers(entry.getValue())) {
                    primary = entry;
                    break;
                }
                if (primary == null) primary = entry;
            }
        }
        boolean populated = primary != null && hasGroupMembers(primary.getValue());
        if (populated && !canAddCatchAll(root, primary.getKey())) return null;

        Map<String, MappingNode> declared = namedEntries(field(root, "proxies"));
        List<String> nodes = new ArrayList<>();
        for (Map.Entry<String, MappingNode> node : declared.entrySet()) {
            if (!node.getKey().trim().isEmpty() && isProxyNode(node.getValue())) nodes.add(node.getKey());
        }
        List<String> providers = new ArrayList<>();
        if (field(root, "proxy-providers") instanceof MappingNode providerMap) {
            for (NodeTuple entry : providerMap.getValue()) {
                String key = text(entry.getKeyNode());
                if (!key.trim().isEmpty() && entry.getValueNode() instanceof MappingNode) providers.add(key);
            }
        }
        if (nodes.isEmpty() && providers.isEmpty()) return null;
        if (populated) {
            if (!routesToProxy(primary.getValue(), groups, new HashSet<>(nodes), new HashSet<>(providers))) return null;
            addCatchAll(root, yaml, primary.getKey());
            return new GroupChange(primary.getKey(), 0, 0, GroupUpdate.NONE, true);
        }

        String name = primary == null ? unusedGroupName(declared.keySet(), providers, groups.keySet()) : primary.getKey();
        List<Node> entries = configuredGroups instanceof SequenceNode list ? new ArrayList<>(list.getValue()) : new ArrayList<>();
        List<NodeTuple> settings = primary == null ? new ArrayList<>() : new ArrayList<>(primary.getValue().getValue());
        MappingNode group = new MappingNode(Tag.MAP, settings, org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK);
        if (primary == null) setField(group, yaml, "name", yaml.represent(name));
        if (emptyField(field(group, "type"))) setField(group, yaml, "type", yaml.represent("select"));
        if (!nodes.isEmpty()) setField(group, yaml, "proxies", yaml.represent(nodes));
        if (!providers.isEmpty()) {
            setField(group, yaml, "use", yaml.represent(providers));
            String excluded = text(field(group, "exclude-type"));
            String specials = "Direct|Reject|RejectDrop|Dns|Pass|Compatible|Rematch";
            setField(group, yaml, "exclude-type", yaml.represent(excluded.isEmpty() ? specials : excluded + "|" + specials));
            if (emptyField(field(group, "empty-fallback"))) setField(group, yaml, "empty-fallback", yaml.represent("REJECT"));
        }
        if (primary == null) entries.add(group);
        else entries.set(entries.indexOf(primary.getValue()), group);
        setField(root, yaml, "proxy-groups", new SequenceNode(Tag.SEQ, entries, org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK));

        boolean catchAll = canAddCatchAll(root, name);
        if (catchAll) addCatchAll(root, yaml, name);
        return new GroupChange(name, nodes.size(), providers.size(), primary == null ? GroupUpdate.CREATED : GroupUpdate.FILLED, catchAll);
    }

    private static boolean canAddCatchAll(MappingNode root, String name) {
        Node mode = field(root, "mode");
        return field(root, "rules") == null && name.matches("[^\\r\\n,]+")
            && (mode == null || "rule".equalsIgnoreCase(text(mode)));
    }

    private static void addCatchAll(MappingNode root, Yaml yaml, String name) {
        setField(root, yaml, "rules", yaml.represent(Collections.singletonList("MATCH," + name)));
    }

    private static boolean routesToProxy(MappingNode primary, Map<String, MappingNode> groups, Set<String> nodes, Set<String> providers) {
        ArrayDeque<MappingNode> pending = new ArrayDeque<>();
        Set<MappingNode> visited = new HashSet<>();
        pending.add(primary);
        while (!pending.isEmpty()) {
            MappingNode group = pending.remove();
            if (!visited.add(group)) continue;
            boolean all = enabled(group, "include-all");
            if (!nodes.isEmpty() && (all || enabled(group, "include-all-proxies"))) return true;
            if (!providers.isEmpty() && (all || enabled(group, "include-all-providers"))) return true;
            if (field(group, "use") instanceof SequenceNode use
                && use.getValue().stream().map(Profile::text).anyMatch(providers::contains)) return true;
            if (field(group, "proxies") instanceof SequenceNode members) {
                for (Node member : members.getValue()) {
                    String name = text(member);
                    if (nodes.contains(name)) return true;
                    MappingNode nested = groups.get(name);
                    if (nested != null) pending.add(nested);
                }
            }
        }
        return false;
    }

    private static String unusedGroupName(Set<String> nodes, List<String> providers, Set<String> groups) {
        Set<String> occupied = new HashSet<>();
        for (String node : nodes) occupied.add(node.toLowerCase(Locale.ROOT));
        for (String provider : providers) occupied.add(provider.toLowerCase(Locale.ROOT));
        for (String group : groups) occupied.add(group.toLowerCase(Locale.ROOT));
        String name = "PROXIES";
        for (int suffix = 1; occupied.contains(name.toLowerCase(Locale.ROOT)); suffix++) {
            name = suffix == 1 ? "MinClash" : "MinClash " + suffix;
        }
        return name;
    }

    private static boolean hasGroupMembers(MappingNode group) {
        return !emptyField(field(group, "proxies")) || !emptyField(field(group, "use"))
            || enabled(group, "include-all") || enabled(group, "include-all-proxies") || enabled(group, "include-all-providers");
    }

    private static boolean emptyField(Node node) {
        return node == null || Tag.NULL.equals(node.getTag()) || (node instanceof SequenceNode sequence && sequence.getValue().isEmpty());
    }

    static void setField(MappingNode map, Yaml yaml, String key, Node value) {
        List<NodeTuple> fields = map.getValue();
        for (int i = 0; i < fields.size(); i++) {
            NodeTuple field = fields.get(i);
            if (field.getKeyNode() instanceof ScalarNode scalar && scalar.getValue().equals(key)) {
                fields.set(i, new NodeTuple(scalar, value));
                return;
            }
        }
        fields.add(new NodeTuple(yaml.represent(key), value));
    }

    private static boolean isProxyNode(MappingNode node) {
        if (node == null) return false;
        String type = text(field(node, "type")).trim().toLowerCase(Locale.ROOT);
        return !type.isEmpty() && !NON_PROXY_TYPES.contains(type);
    }

    private static String text(Node node) {
        return node instanceof ScalarNode scalar && Tag.STR.equals(scalar.getTag()) ? scalar.getValue() : "";
    }

    record PreviewGroup(Set<String> members, boolean allNodes, boolean providerNodes) {}
    record PreviewLayout(Set<String> nodes, Map<String, PreviewGroup> groups, boolean hasProviders) {}

    static String rustNotice(byte[] content) throws IOException {
        MappingNode root = routingRoot(content);
        String warning = RustCompatibility.inspect(root);
        if (field(root, "dns") instanceof MappingNode dns) {
            boolean system = DNS_UPSTREAMS.stream().anyMatch(name -> usesSystem(field(dns, name)));
            for (String key : DNS_POLICIES) {
                if (field(dns, key) instanceof MappingNode policy) {
                    system |= policy.getValue().stream().anyMatch(entry -> usesSystem(entry.getValueNode()));
                }
            }
            if (system) warning += (warning.isEmpty() ? "" : "\n")
                + "原配置含 system 上游。Rust 单内核会把它当作主机名，无法调用系统 DNS。请检查原配置或手动覆盖相关上游。";
        }
        return warning;
    }

    private static boolean usesSystem(Node node) {
        return node instanceof SequenceNode list ? list.getValue().stream().anyMatch(item -> "system".equals(text(item).trim()))
            : "system".equals(text(node).trim());
    }

    static PreviewLayout previewLayout(byte[] content) throws IOException {
        MappingNode root = routingRoot(content);
        Set<String> nodes = namedEntries(field(root, "proxies")).keySet();
        boolean hasProviders = field(root, "proxy-providers") instanceof MappingNode providers && !providers.getValue().isEmpty();
        Map<String, PreviewGroup> groups = new TreeMap<>();
        namedEntries(field(root, "proxy-groups")).forEach((name, group) -> {
            Set<String> members = new HashSet<>();
            if (field(group, "proxies") instanceof SequenceNode list) {
                for (Node node : list.getValue()) if (node instanceof ScalarNode member) members.add(member.getValue());
            }
            boolean all = enabled(group, "include-all");
            boolean usesProviders = field(group, "use") instanceof SequenceNode use && !use.getValue().isEmpty();
            groups.put(name, new PreviewGroup(members, all || enabled(group, "include-all-proxies"),
                usesProviders || hasProviders && (all || enabled(group, "include-all-providers"))));
        });
        return new PreviewLayout(nodes, groups, hasProviders);
    }

    private static Map<String, MappingNode> namedEntries(Node nodeList) {
        Map<String, MappingNode> entries = new LinkedHashMap<>();
        if (nodeList instanceof SequenceNode sequence) {
            for (Node node : sequence.getValue()) {
                if (node instanceof MappingNode item && field(item, "name") instanceof ScalarNode name) {
                    entries.put(name.getValue(), item);
                }
            }
        }
        return entries;
    }

    private static boolean enabled(MappingNode mapping, String key) {
        if (!(field(mapping, key) instanceof ScalarNode flag)) return false;
        if (Tag.INT.equals(flag.getTag())) return !flag.getValue().replace("_", "").matches("[+-]?(?:0[xXoObB])?0+");
        return switch (flag.getValue().toLowerCase(Locale.ROOT)) {
            case "true", "yes", "on", "y" -> true;
            default -> false;
        };
    }

    static List<String> yamlRules(byte[] source) throws IOException {
        Node value = field(routingRoot(source), "rules");
        if (value == null || Tag.NULL.equals(value.getTag())) return List.of();
        if (!(value instanceof SequenceNode entries)) throw new IOException("配置中的 rules 必须是规则列表。");
        List<String> rules = new ArrayList<>();
        for (Node entry : entries.getValue()) {
            if (!(entry instanceof ScalarNode rule) || !Tag.STR.equals(rule.getTag())) {
                throw new IOException("配置中第 " + (rules.size() + 1) + " 条 YAML 规则必须是文本。");
            }
            rules.add(rule.getValue());
        }
        return rules;
    }

    static byte[] withYamlRules(byte[] source, List<String> rules) throws IOException {
        MappingNode root = routingRoot(source);
        Yaml yaml = new Yaml();
        List<Node> entries = new ArrayList<>(rules.size());
        for (String rule : rules) entries.add(yaml.represent(rule));
        setField(root, yaml, "rules", new SequenceNode(Tag.SEQ, entries, org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK));
        StringWriter output = new StringWriter();
        yaml.serialize(root, output);
        byte[] updated = output.toString().getBytes(StandardCharsets.UTF_8);
        if (updated.length > MAX_BYTES) throw new TooLarge();
        return updated;
    }

    // Always merge into the saved subscription source, never into an earlier merged profile.
    static byte[] withAppRules(byte[] source, Map<String, String> applications) throws IOException {
        return withPersonalRules(source, applications, java.util.Collections.emptyList());
    }

    static byte[] withPersonalRules(byte[] source, Map<String, String> applications, List<PersonalRules.Rule> personal) throws IOException {
        byte[] base = repairDns(normalize(source));
        if (applications.isEmpty() && personal.isEmpty()) return base;
        Yaml yaml = new Yaml();
        MappingNode root = routingRoot(base);
        applyPersonalRules(root, yaml, applications, personal);
        StringWriter output = new StringWriter();
        yaml.serialize(root, output);
        byte[] result = output.toString().getBytes(StandardCharsets.UTF_8);
        if (result.length > MAX_BYTES) throw new IOException("合并应用规则后，配置超过 2 MiB。");
        return result;
    }

    private static void applyPersonalRules(MappingNode root, Yaml yaml, Map<String, String> applications,
                                           List<PersonalRules.Rule> personal) throws IOException {
        if (applications.isEmpty() && personal.isEmpty()) return;
        Set<String> targets = new HashSet<>(routingTargets(root));
        List<String> lost = new ArrayList<>();
        applications.forEach((app,target) -> {
            if (!targets.contains(target) && !SubscriptionMix.scope(target).isEmpty())
                lost.add(app + " → " + SubscriptionMix.label(target));
        });
        for (var rule : personal) if (!targets.contains(rule.target()) && !SubscriptionMix.scope(rule.target()).isEmpty())
            lost.add(rule.value() + " → " + SubscriptionMix.label(rule.target()));
        if (!lost.isEmpty()) throw new MissingRoutingTarget("以下分流出口将失效，请先重新选择。\n" + String.join("\n",lost));
        List<Node> rules = new ArrayList<>();
        for (Map.Entry<String, String> entry : new TreeMap<>(applications).entrySet()) {
            if (!entry.getKey().matches("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)*")) {
                throw new IOException("应用包名无效：" + entry.getKey());
            }
            if (!targets.contains(entry.getValue())) {
                throw new MissingRoutingTarget("应用 " + entry.getKey() + " 指定的代理组「" + entry.getValue()
                    + "」已不存在。请为这份配置重新选择应用分流出口。");
            }
            if (!entry.getValue().matches("[^\\r\\n,]+")) {
                throw new MissingRoutingTarget("应用分流出口名称不能包含逗号或换行，请重新选择。");
            }
            rules.add(yaml.represent("PROCESS-NAME," + entry.getKey() + "," + entry.getValue()));
        }
        Set<String> unique = new HashSet<>();
        if (personal.size() > 2000) throw new IOException("自定义规则最多 2000 条。");
        for (PersonalRules.Rule saved : personal) {
            PersonalRules.Rule rule = PersonalRules.create(saved.type(), saved.value(), saved.target());
            if (!targets.contains(rule.target()) && !rule.target().equals("REJECT")) {
                throw new MissingRoutingTarget("自定义规则「" + rule.value() + "」指定的出口已不存在，请先调整自定义分流。");
            }
            if (!unique.add(rule.type() + "," + rule.value())) throw new IOException("有重复的自定义规则。");
            rules.add(yaml.represent(rule.line()));
        }
        for (NodeTuple tuple : root.getValue()) {
            if (!keyOf(tuple).equals("rules")) continue;
            // An empty `rules:` is YAML null. Treat it like `rules: []`.
            if (Tag.NULL.equals(tuple.getValueNode().getTag())) continue;
            if (!(tuple.getValueNode() instanceof SequenceNode imported)) {
                throw new IOException("配置中的 rules 必须是规则列表。");
            }
            rules.addAll(imported.getValue());
        }
        root.getValue().removeIf(tuple -> keyOf(tuple).equals("rules") || !applications.isEmpty() && keyOf(tuple).equals("find-process-mode"));
        if (!applications.isEmpty()) root.getValue().add(new NodeTuple(yaml.represent("find-process-mode"), yaml.represent("always")));
        root.getValue().add(new NodeTuple(yaml.represent("rules"), new SequenceNode(Tag.SEQ, rules,
            org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK)));
    }

    // Only the live copy carries session overrides; keep the saved subscription source unchanged.
    static byte[] forLiveReload(byte[] content, String mode, boolean identifyProcesses) throws IOException {
        List<String> modes = Arrays.asList("rule", "global", "direct");
        if (!modes.contains(mode)) throw new IOException("无法读取当前代理模式。");
        MappingNode root = routingRoot(content);
        // Overriding a session field must not hide an invalid persistent value (for example
        // removing the last app rule exposes the source's original find-process-mode).
        validateLiveField(root, "mode", modes);
        validateLiveField(root, "find-process-mode", Arrays.asList("strict", "always", "off"));
        Yaml yaml = new Yaml();
        root.getValue().removeIf(tuple -> keyOf(tuple).equals("mode")
            || identifyProcesses && keyOf(tuple).equals("find-process-mode"));
        root.getValue().add(new NodeTuple(yaml.represent("mode"), yaml.represent(mode)));
        if (identifyProcesses) root.getValue().add(new NodeTuple(yaml.represent("find-process-mode"), yaml.represent("always")));
        StringWriter output = new StringWriter();
        yaml.serialize(root, output);
        byte[] result = output.toString().getBytes(StandardCharsets.UTF_8);
        if (result.length > MAX_BYTES) throw new TooLarge();
        return result;
    }

    private static void validateLiveField(MappingNode root, String name, List<String> values) throws IOException {
        Node node = field(root, name);
        if (node == null || Tag.NULL.equals(node.getTag())) return;
        if (!(node instanceof ScalarNode scalar) || !Tag.STR.equals(scalar.getTag())
            || !values.contains(scalar.getValue().toLowerCase(Locale.ROOT))) {
            throw new IOException("配置中的 " + name + " 无效，请先修正源配置。");
        }
    }

    private static LoaderOptions routingOptions() {
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(50);
        options.setMergeOnCompose(true);
        options.setNestingDepthLimit(40);
        options.setCodePointLimit(MAX_BYTES);
        return options;
    }

    static MappingNode routingRoot(byte[] content) throws IOException {
        try {
            Node parsed = new Yaml(routingOptions()).compose(new StringReader(new String(content, StandardCharsets.UTF_8)));
            if (!(parsed instanceof MappingNode root)) throw new IOException("无法读取当前配置。");
            keysOf(root);
            return root;
        } catch (YAMLException error) {
            throw new IOException("无法读取当前配置的分流规则。", error);
        }
    }

    private static Set<String> keysOf(MappingNode node) throws IOException {
        Set<String> keys = new HashSet<>();
        for (NodeTuple tuple : node.getValue()) {
            if (!(tuple.getKeyNode() instanceof ScalarNode key) || !Tag.STR.equals(key.getTag())) {
                throw new IOException("配置顶层和 dns 只接受文本键。");
            }
            if (!keys.add(key.getValue())) throw new IOException("配置键重复，检查顶层和 dns 设置。");
        }
        return keys;
    }

    private static String keyOf(NodeTuple tuple) {
        return ((ScalarNode) tuple.getKeyNode()).getValue();
    }

    static Node field(MappingNode mapping, String name) {
        for (NodeTuple tuple : mapping.getValue()) {
            if (tuple.getKeyNode() instanceof ScalarNode key && key.getValue().equals(name)) return tuple.getValueNode();
        }
        return null;
    }

    private Profile() {}
}
