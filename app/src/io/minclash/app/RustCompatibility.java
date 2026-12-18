package io.minclash.app;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/** Static checks for the Android Rust config loader. Only fixed labels enter diagnostics. */
final class RustCompatibility {
    static final class Conflict extends IOException {
        Conflict(String message) { super(message); }
    }

    static void checkOverrides(RoutingStore.State state) throws IOException {
        if (!state.bypassedApps().isEmpty()) {
            throw new Conflict("Rust 单内核不支持绕过 TUN。请在应用分流中清除旧绕过设置，普通直连仍可使用。");
        }
        state.dnsSettings().checkRustResolvers();
    }

    // module_trial::prepare checks comma/parenthesis-delimited tokens, including logical rules.
    private static boolean processPath(Node rules) {
        if (rules instanceof SequenceNode list) {
            for (Node entry : list.getValue()) {
                if (!(entry instanceof ScalarNode rule)) continue;
                for (String part : rule.getValue().split("[,(]")) {
                    if (part.trim().regionMatches(true, 0, "PROCESS-PATH", 0, 12)) return true;
                }
            }
        }
        return false;
    }

    private static String value(Node node) {
        return node instanceof ScalarNode scalar ? scalar.getValue() : "";
    }

    // Look through YAML merge aliases without following cycles or overriding explicit values.
    private static Node option(MappingNode node, String key, Set<Node> seen) {
        if (!seen.add(node)) return null;
        Node field = Profile.field(node, key);
        if (field != null) return field;
        Node merge = Profile.field(node, "<<");
        if (merge instanceof MappingNode parent) return option(parent, key, seen);
        if (merge instanceof SequenceNode parents) {
            for (Node item : parents.getValue()) {
                if (item instanceof MappingNode parent) {
                    Node inherited = option(parent, key, seen);
                    if (inherited != null) return inherited;
                }
            }
        }
        return null;
    }

    // meow-app's full feature set omits TrustTunnel. Lenient loading binds the
    // name to a failing adapter so references cannot fall through to DIRECT.
    private static final String PLACEHOLDER = "TrustTunnel";

    static String unsupported(MappingNode proxy) {
        String type = value(option(proxy, "type", new LinkedHashSet<>()));
        return switch (type.toLowerCase(Locale.ROOT)) {
            case "trusttunnel" -> PLACEHOLDER;
            case "tuic" -> "TUIC";
            case "ssr", "shadowsocksr" -> "SSR";
            case "hysteria", "hysteria1" -> "Hysteria 1";
            case "vmess" -> {
                Node network = option(proxy, "network", new LinkedHashSet<>());
                yield network != null && Tag.STR.equals(network.getTag())
                    && !List.of("tcp", "ws").contains(value(network)) ? "VMess（仅支持 tcp、ws）" : "";
            }
            default -> "";
        };
    }

    private static void collect(Node proxies, Set<String> problems) {
        if (proxies instanceof SequenceNode list) {
            for (Node item : list.getValue()) {
                if (item instanceof MappingNode proxy) {
                    String reason = unsupported(proxy);
                    if (!reason.isEmpty()) problems.add(reason);
                }
            }
        }
    }

    static String inspect(MappingNode root) throws Conflict {
        boolean path = processPath(Profile.field(root, "rules"));
        if (Profile.field(root, "sub-rules") instanceof MappingNode subs) {
            for (var entry : subs.getValue()) path |= processPath(entry.getValueNode());
        }
        if (path) throw new Conflict("Rust 单内核会拒绝含 PROCESS-PATH 系列规则的配置。请检查 rules 和 sub-rules，应用分流可改用包名。");

        boolean strict = "true".equalsIgnoreCase(value(Profile.field(root, "strict")));
        Set<String> staticNodes = new LinkedHashSet<>();
        collect(Profile.field(root, "proxies"), staticNodes);
        if (strict && !staticNodes.isEmpty()) {
            throw new Conflict("配置启用了 strict，Rust 单内核会拒绝含以下不兼容节点的配置：" + String.join("、", staticNodes) + "。");
        }
        boolean placeholder = staticNodes.remove(PLACEHOLDER);
        String notice = staticNodes.isEmpty() ? "" : "Rust 单内核将跳过不兼容节点：" + String.join("、", staticNodes)
            + "。引用它们的组或规则可能失效，请检查剩余出口。";
        Set<String> inline = new LinkedHashSet<>();
        if (Profile.field(root, "proxy-providers") instanceof MappingNode providers) {
            for (var entry : providers.getValue()) {
                if (entry.getValueNode() instanceof MappingNode provider && "inline".equals(value(Profile.field(provider, "type")))) {
                    collect(Profile.field(provider, "payload"), inline);
                }
            }
        }
        if (!strict) placeholder |= inline.remove(PLACEHOLDER);
        if (placeholder) notice += (notice.isEmpty() ? "" : "\n") + "此 Rust 模块不支持 TrustTunnel。保留的同名节点无法连接。";
        if (!inline.isEmpty()) notice += (notice.isEmpty() ? "" : "\n") + "内联提供者含不兼容节点：" + String.join("、", inline)
            + (strict ? "。未被过滤的这些节点会导致 strict 校验失败。" : "。解析时会跳过这些节点。");
        return notice;
    }

    private RustCompatibility() {}
}
