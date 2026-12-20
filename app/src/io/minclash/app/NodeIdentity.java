package io.minclash.app;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/** Index only explicit endpoints. Never retain credentials or the profile in a sample. */
final class NodeIdentity {
    static Map<String, String> index(RoutingStore.State state, SecretKey key) throws Exception {
        return index(state, key, false);
    }

    static Map<String, String> index(RoutingStore.State state, SecretKey key, boolean staticFirst) throws Exception {
        if (state == null) return Map.of();
        String address = state.subscription();
        boolean local = address == null || address.isEmpty();
        String id = local ? state.localId() : address;
        if (id == null || id.trim().isEmpty()) return Map.of();
        MappingNode root = Profile.routingRoot(SubscriptionMix.combine(state));
        if (!(Profile.field(root, "proxies") instanceof SequenceNode proxies)) return Map.of();
        // Rust find_proxy checks static proxies first. On other cores a dynamic
        // provider may shadow a static declaration with the same name.
        Node providers = Profile.field(root, "proxy-providers");
        if (!staticFirst && providers != null && (!(providers instanceof MappingNode map) || !map.getValue().isEmpty())) return Map.of();
        Set<String> excluded = new HashSet<>(Set.of(Profile.PRIVATE_OUTLET, "GLOBAL"));
        if (Profile.field(root, "proxy-groups") instanceof SequenceNode groups) {
            for (Node group : groups.getValue())
                if (group instanceof MappingNode mapping) excluded.add(value(mapping, "name"));
        }
        Map<String, String> result = new HashMap<>();
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(key);
        for (Node entry : proxies.getValue()) {
            if (!(entry instanceof MappingNode proxy)) continue;
            String name = value(proxy, "name");
            if (name.trim().isEmpty() || !NodeList.testable(name)) continue;
            if (!excluded.add(name)) {
                result.remove(name);
                continue;
            }
            String type = value(proxy, "type").trim().toLowerCase(java.util.Locale.ROOT);
            if (type.isEmpty() || type.equals("direct") || type.equals("reject") || type.equals("pass")
                || value(proxy, "server").trim().isEmpty() || Profile.field(proxy, "dialer-proxy") != null
                || Profile.field(proxy, "proxy") != null || Profile.field(proxy, "detour") != null) continue;
            try {
                int port = Integer.parseInt(value(proxy, "port"));
                if (port < 1 || port > 65535) continue;
                mac.reset();
                put(mac, local ? "local/v1" : "subscription/v1");
                put(mac, id);
                put(mac, "proxies");
                encode(mac, proxy, new HashSet<>());
                result.put(name, Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal()));
            } catch (IllegalArgumentException ambiguous) { /* skip invalid or recursive entries */ }
        }
        return java.util.Collections.unmodifiableMap(result);
    }

    private static String value(MappingNode node, String key) {
        Node field = Profile.field(node, key);
        return field instanceof ScalarNode scalar && !Tag.NULL.equals(scalar.getTag()) ? scalar.getValue() : "";
    }

    // Encode the entire declaration so new protocol options cannot silently share
    // history. Map order is immaterial, sequence order and scalar types are not.
    private static void encode(Mac mac, Node node, Set<Node> seen) {
        if (!seen.add(node)) throw new IllegalArgumentException();
        put(mac, node.getTag().getValue());
        if (node instanceof ScalarNode scalar) {
            put(mac, scalar.getValue());
        } else if (node instanceof SequenceNode sequence) {
            put(mac, Integer.toString(sequence.getValue().size()));
            for (Node child : sequence.getValue()) encode(mac, child, seen);
        } else if (node instanceof MappingNode mapping) {
            Map<String, Node> fields = new TreeMap<>();
            for (var tuple : mapping.getValue()) {
                if (!(tuple.getKeyNode() instanceof ScalarNode key) || !Tag.STR.equals(key.getTag())
                    || fields.put(key.getValue(), tuple.getValueNode()) != null) throw new IllegalArgumentException();
            }
            put(mac, Integer.toString(fields.size()));
            fields.forEach((field, child) -> {
                put(mac, field);
                encode(mac, child, seen);
            });
        } else throw new IllegalArgumentException();
    }

    private static void put(Mac mac, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        for (int shift = 24; shift >= 0; shift -= 8) mac.update((byte) (bytes.length >>> shift));
        mac.update(bytes);
    }

    private NodeIdentity() {}
}
