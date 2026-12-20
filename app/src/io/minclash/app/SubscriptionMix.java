package io.minclash.app;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.nodes.*;
import static io.minclash.app.Profile.field;

/** Immutable last validated snapshots. Only the primary contributes policy and global settings. */
final class SubscriptionMix {
    record Part(String id, String name, byte[] source) {
        Part { source = source.clone(); }
    }
    private static final Set<String> BUILTIN = Set.of("DIRECT","REJECT","REJECT-DROP","PASS","COMPATIBLE");
    static String id(String address) { return "MC" + NodeList.favoritesKey(address).substring("node_favorites_".length(), "node_favorites_".length()+16); }
    static String scope(String value) {
        return value != null && value.length() > 20 && value.startsWith("::",18)
            && value.substring(0,18).matches("MC[0-9a-f]{16}") ? value.substring(0,18) : "";
    }
    static String original(String value) { return scope(value).isEmpty() ? value : value.substring(20); }
    private static volatile Map<String,String> labels = Map.of();
    private static volatile Map<String,String> favorites = Map.of();
    static String favoritesKey(String scope,String primary) { return favorites.getOrDefault(scope,primary); }
    static String targetLabel(String value) {
        if (value.isEmpty() || BUILTIN.contains(value)) return Controller.outletLabel(value);
        return scope(value).isEmpty() && labels.containsKey("") ? title("")+" · "+value : label(value);
    }
    static void publish(List<Part> parts) {
        favorites = Map.of();
        Map<String,String> names = new HashMap<>();
        for (Part part : parts) names.put(part.id, part.name);
        labels = Map.copyOf(names);
    }
    static void catalog(SubscriptionCatalog.Snapshot catalog) {
        Map<String,String> names = new HashMap<>();
        Map<String,String> keys = new HashMap<>();
        Map<String,Integer> counts = new HashMap<>();
        for (var entry : catalog.entries()) counts.merge(entry.name(),1,Integer::sum);
        for (var entry : catalog.entries()) {
            String key = id(entry.address());
            String title = entry.name() + (counts.get(entry.name()) > 1 ? " · "+key.substring(2,8) : "");
            keys.put(key,NodeList.favoritesKey(entry.address()));
            names.put(key,title);
            if (entry.address().equals(catalog.activeAddress())) names.put("",title);
        }
        labels = Map.copyOf(names);
        favorites = Map.copyOf(keys);
    }
    static String title(String key) { return key.isEmpty() ? labels.getOrDefault("", "主订阅") : labels.getOrDefault(key, "订阅 " + key.substring(2,8)); }
    static String label(String value) {
        String key = scope(value);
        return key.isEmpty() ? value : title(key) + " · " + original(value);
    }
    static List<Part> read(JSONObject object) throws Exception {
        List<Part> parts = new ArrayList<>();
        if (object.has("mix")) {
            JSONArray list = object.getJSONArray("mix");
            for (int i=0; i<list.length(); i++) {
                JSONObject p = list.getJSONObject(i);
                String key = p.getString("id");
                if (!key.matches("MC[0-9a-f]{16}")) throw new IOException("混用订阅标识无效");
                parts.add(new Part(key,p.getString("name"),p.getString("source").getBytes(StandardCharsets.UTF_8)));
            }
        }
        return List.copyOf(parts);
    }
    static void write(JSONObject object,List<Part> parts) throws Exception {
        if (parts.isEmpty()) return;
        JSONArray list = new JSONArray();
        for (Part p : parts) list.put(new JSONObject().put("id",p.id).put("name",p.name)
            .put("source",new String(p.source,StandardCharsets.UTF_8)));
        object.put("mix",list);
    }

    private final Yaml yaml = new Yaml();
    private final List<Node> nodes = new ArrayList<>(), groups = new ArrayList<>();
    private final List<NodeTuple> providers = new ArrayList<>();
    private static String text(Node n) throws IOException {
        if (n instanceof ScalarNode s && !s.getValue().trim().isEmpty()) return s.getValue();
        throw new IOException("混用需要明确的节点、代理组和提供者名称");
    }
    private static List<Node> list(MappingNode root,String key) throws IOException {
        Node n = field(root,key);
        if (n == null || Tag.NULL.equals(n.getTag())) return List.of();
        if (n instanceof SequenceNode seq) return seq.getValue();
        throw new IOException("混用无法解析列表 " + key);
    }
    private void put(MappingNode m,String key,Object value) {
        Profile.setField(m,yaml,key,value instanceof Node node ? node : yaml.represent(value));
    }
    private static boolean flag(MappingNode m,String key) throws IOException {
        Node n = field(m,key);
        if (n == null) return false;
        if (!Tag.BOOL.equals(n.getTag())) throw new IOException("混用需要布尔开关 " + key);
        return Set.of("true","yes","on").contains(text(n).toLowerCase(Locale.ROOT));
    }
    private static String resolve(String name,String prefix,Set<String> names) throws IOException {
        if (BUILTIN.contains(name)) return name;
        if (!names.contains(name)) throw new IOException("引用了本订阅之外或不存在的节点或代理组「"+name+"」");
        return prefix+name;
    }
    private void references(MappingNode m,String prefix,Set<String> names) throws IOException {
        for (String key : List.of("dialer-proxy","proxy","empty-fallback")) {
            if (field(m,key) != null) put(m,key,resolve(text(field(m,key)),prefix,names));
        }
    }
    private void add(MappingNode root,String prefix) throws IOException {
        List<Node> local = list(root,"proxies"), selectors = list(root,"proxy-groups");
        Set<String> names = new HashSet<>(), leaves = new TreeSet<>(), feeds = new TreeSet<>();
        for (List<Node> entries : List.of(local,selectors)) for (Node n : entries) {
            if (!(n instanceof MappingNode m)) throw new IOException("节点或组格式无效");
            String name = text(field(m,"name"));
            if (!names.add(name) || !scope(name).isEmpty() || BUILTIN.contains(name) || name.equals("GLOBAL"))
                throw new IOException("混用时名称重复或保留「"+name+"」");
            if (entries == local) leaves.add(name);
        }
        Node source = field(root,"proxy-providers");
        if (source != null && !(source instanceof MappingNode)) throw new IOException("提供者格式无效");
        if (source instanceof MappingNode map) for (NodeTuple t : map.getValue()) {
            String name = text(t.getKeyNode());
            if (!feeds.add(name) || !scope(name).isEmpty() || !(t.getValueNode() instanceof MappingNode feed))
                throw new IOException("提供者重复或无效「"+name+"」");
            if (!prefix.isEmpty()) {
                String type = text(field(feed,"type"));
                if (type.equals("http")) put(feed,"path","./providers/"+prefix.substring(0,18)+"-"+NodeList.favoritesKey(name)+".yaml");
                else if (!type.equals("inline")) throw new IOException("辅助订阅无法隔离本地提供者「"+name+"」");
                if (field(feed,"override") instanceof MappingNode override) {
                    for (var pair : override.getValue()) if (!text(pair.getKeyNode()).equals("dialer-proxy"))
                        throw new IOException("辅助提供者仅支持 override.dialer-proxy「"+name+"」");
                    references(override,prefix,names);
                } else if (field(feed,"override") != null) throw new IOException("提供者 override 格式错误「"+name+"」");
                references(feed,prefix,names);
            }
            providers.add(new NodeTuple(yaml.represent(prefix+name),feed));
        }
        for (Node n : local) {
            MappingNode m = (MappingNode)n;
            put(m,"name",prefix+text(field(m,"name")));
            references(m,prefix,names);
            nodes.add(m);
        }
        for (Node n : selectors) {
            MappingNode m = (MappingNode)n;
            put(m,"name",prefix+text(field(m,"name")));
            references(m,prefix,names);
            List<String> members = new ArrayList<>(), use = new ArrayList<>();
            boolean all = flag(m,"include-all");
            // Normalization creates an include-all selector for nodes-only feeds.
            // Rust otherwise reads include-all as providers only.
            if (flag(m,"include-all-proxies") || all && feeds.isEmpty() && list(m,"proxies").isEmpty()) {
                for (String leaf : leaves) members.add(prefix+leaf);
            }
            for (Node member : list(m,"proxies")) members.add(resolve(text(member),prefix,names));
            if (all || flag(m,"include-all-providers")) {
                for (String feed : feeds) use.add(prefix+feed);
            } else for (Node ref : list(m,"use")) {
                if (!feeds.contains(text(ref))) throw new IOException("提供者不存在「"+text(ref)+"」");
                use.add(prefix+text(ref));
            }
            if (members.isEmpty() && use.isEmpty()) throw new IOException("代理组没有本订阅成员「"+text(field(m,"name"))+"」");
            for (String key : List.of("include-all","include-all-proxies","include-all-providers"))
                if (field(m,key)!=null) put(m,key,false);
            put(m,"proxies",members);
            put(m,"use",use);
            groups.add(m);
        }
    }
    static byte[] combine(RoutingStore.State state) throws IOException {
        if (state.mix().isEmpty()) return state.source();
        if (state.subscription()==null || state.subscription().isEmpty()) throw new IOException("请选择主订阅");
        SubscriptionMix mix = new SubscriptionMix();
        MappingNode root = Profile.routingRoot(state.source());
        mix.add(root,"");
        Set<String> seen = new HashSet<>(Set.of(id(state.subscription())));
        for (Part part : state.mix()) {
            if (!seen.add(part.id)) throw new IOException("参与混用的订阅重复");
            try { mix.add(Profile.routingRoot(part.source),part.id+"::"); }
            catch (IOException error) { throw new IOException(part.name+" · "+error.getMessage(),error); }
        }
        mix.put(root,"proxies",new SequenceNode(Tag.SEQ,mix.nodes,org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK));
        mix.put(root,"proxy-groups",new SequenceNode(Tag.SEQ,mix.groups,org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK));
        mix.put(root,"proxy-providers",new MappingNode(Tag.MAP,mix.providers,org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK));
        StringWriter out = new StringWriter();
        mix.yaml.serialize(root,out);
        byte[] result = out.toString().getBytes(StandardCharsets.UTF_8);
        if (result.length > Profile.MAX_BYTES) throw new Profile.TooLarge();
        return result;
    }
}
