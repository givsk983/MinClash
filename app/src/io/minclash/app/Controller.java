package io.minclash.app;

import android.net.Uri;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class Controller {
    enum Mode {
        RULE("规则", Module.Command.MODE_RULE),
        GLOBAL("全局", Module.Command.MODE_GLOBAL),
        DIRECT("直连", Module.Command.MODE_DIRECT);

        final String label;
        final Module.Command command;

        Mode(String label, Module.Command command) {
            this.label = label;
            this.command = command;
        }
    }

    record Group(String name, String current, List<String> options, boolean automatic, boolean selectable, boolean hidden) {}
    record Groups(List<Group> values) {}
    record Snapshot(Mode mode, String node, List<Group> groups) {}
    record Overview(Mode mode, String node, String probeOutlet) {}
    record Summary(Overview overview, String outlet, Module.TunCounters counters) {}

    static Summary summary(int uid, boolean counters) throws Exception {
        String path = "/minclash/overview?counters=" + (counters ? "1" : "0") + (uid > 0 ? "&uid=" + uid : "");
        return parseSummary(new JSONObject(probe(path)), uid);
    }

    static Summary parseSummary(JSONObject response, int uid) throws Exception {
        Mode mode = Mode.valueOf(response.getString("mode").toUpperCase(Locale.ROOT));
        JSONArray proxies = response.getJSONArray("proxies");
        List<Group> groups = new ArrayList<>(proxies.length());
        for (int i = 0; i < proxies.length(); i++) {
            JSONObject group = proxies.getJSONObject(i);
            String type = group.getString("type");
            groups.add(new Group(group.getString("name"), group.getString("now"), List.of(),
                type.equals("URLTest") || type.equals("Fallback"), false, group.optBoolean("hidden")));
        }
        groups.sort(Comparator.comparing(Group::name, String.CASE_INSENSITIVE_ORDER));
        String outlet = "";
        if (uid > 0) {
            if (response.getLong("uid") != uid) throw new IOException("应用身份已变化。");
            outlet = LiveConnections.compactOutlet(response.getJSONObject("outlets"));
        }
        long rx = response.optLong("rx", -1), tx = response.optLong("tx", -1);
        return new Summary(overview(mode, groups), outlet, rx >= 0 && tx >= 0 ? new Module.TunCounters(rx, tx) : null);
    }

    static Overview overview(Module.Status status) throws Exception {
        if (status.runtime.compactOverview()) {
            try { return summary(-1, false).overview(); }
            catch (Exception unavailable) { /* A core replacement can change available endpoints. */ }
        }
        return overview();
    }

    static Mode mode() throws Exception {
        return mode(false);
    }

    static Mode mode(boolean probe) throws Exception {
        JSONObject config = new JSONObject(probe ? probe("/configs") : request("GET", "/configs", ""));
        return Mode.valueOf(config.getString("mode").toUpperCase(Locale.ROOT));
    }

    static Groups groups() throws Exception { return new Groups(selectable(readGroups())); }

    static JSONObject runtimeSettings() throws Exception { return new JSONObject(request("GET", "/configs", "")); }

    static TunSettings tunSettings() throws Exception {
        return tunSettings(runtimeSettings());
    }

    static TunSettings tunSettings(JSONObject runtime) throws IOException {
        JSONObject tun = runtime.optJSONObject("tun");
        if (tun == null || !tun.optBoolean("enable")) throw new IOException("内核尚未报告生效的 TUN 设置。");
        return TunSettings.fromJson(tun);
    }

    static List<MihomoProviders.Provider> providers(MihomoProviders.Kind kind) throws Exception {
        return MihomoProviders.parse(kind, new JSONObject(probe(kind.path)));
    }

    static void updateProvider(MihomoProviders.Provider provider) throws Exception {
        request("PUT", provider.kind().path + "/" + Uri.encode(provider.name()), "");
    }

    static JSONObject trafficStatistics(boolean details) throws Exception {
        return trafficStatistics(details, false);
    }

    static JSONObject trafficStatistics(boolean details, boolean apps) throws Exception {
        String path = details ? "/minclash/statistics?details=1" : "/minclash/statistics";
        if (apps) path += details ? "&apps=1" : "?apps=1";
        return new JSONObject(probe(path));
    }

    /** Resident memory and the part the system moved to zram; VmRSS alone drops whenever pages are swapped out (M25). */
    record CoreMemory(long resident, long swapped) {
        long total() { return Math.addExact(resident, swapped); }

        /** Parses the "VmRSS VmSwap" KiB pair printed by {@link #MEMORY_AWK}. */
        static CoreMemory parse(String value) {
            if (value == null || !value.matches("[0-9]{1,15} [0-9]{1,15}")) return null;
            String[] kib = value.split(" ");
            long resident = Long.parseLong(kib[0]);
            return resident > 0 ? new CoreMemory(Math.multiplyExact(resident, 1024L), Math.multiplyExact(Long.parseLong(kib[1]), 1024L)) : null;
        }
    }

    static final String MEMORY_AWK = "awk '$1 == \"VmRSS:\" {rss = $2} $1 == \"VmSwap:\" {swap = $2} END {if (rss != \"\") print rss, (swap == \"\" ? 0 : swap)}'";

    static CoreMemory coreMemory() throws Exception {
        return CoreMemory.parse(Module.runRoot(Module.RUNTIME_DIR + """
            read -r pid stamp boot < /data/adb/minclash/core.pid || exit 1
            case "$pid" in ''|*[!0-9]*) exit 1 ;; esac
            case "$(readlink /proc/$pid/exe)" in
                "$RUNDIR/bin/meow") ;;
                *) exit 1 ;;
            esac
            [ "$(cat /proc/sys/kernel/random/boot_id)" = "$boot" ] || exit 1
            actual=$(sed 's/.*) //' /proc/$pid/stat | awk '{print $20}')
            [ "$actual" = "$stamp" ] || exit 1
            """ + MEMORY_AWK + " /proc/$pid/status\n", Module.Command.API, null, 5).trim());
    }

    static JSONObject connections() throws Exception { return new JSONObject(probe("/connections")); }

    static void closeConnection(String id) throws Exception {
        if (!ConnectionSnapshot.validId(id)) throw new IOException("连接标识无效，请刷新列表。");
        request("DELETE", "/connections/" + Uri.encode(id), "", false, true);
    }

    static boolean identifiesAllProcesses() throws Exception {
        return new JSONObject(probe("/configs")).optString("find-process-mode").equalsIgnoreCase("always");
    }

    static void identifyProcessesForSession() throws Exception {
        request("PATCH", "/configs", "{\"find-process-mode\":\"always\"}");
    }

    static List<Group> selectable(List<Group> groups) {
        List<Group> visible = new ArrayList<>();
        boolean privatePaused = groups.stream().anyMatch(group -> group.hidden() && group.name().equals(Profile.PRIVATE_OUTLET));
        for (Group group : groups) {
            if (!group.selectable()) continue;
            if (privatePaused && group.options().contains(Profile.PRIVATE_OUTLET)) {
                List<String> options = new ArrayList<>(group.options());
                options.removeIf(Profile.PRIVATE_OUTLET::equals);
                if (!options.isEmpty()) visible.add(new Group(group.name(), group.current(), options, group.automatic(), true, false));
            } else visible.add(group);
        }
        return visible;
    }

    private static List<Group> readGroups() throws Exception {
        return readGroups(false);
    }

    private static List<Group> readGroups(boolean probe) throws Exception {
        return parseGroups(new JSONObject(probe ? probe("/group") : request("GET", "/group", "")));
    }

    static List<Group> parseGroups(JSONObject response) throws JSONException {
        // meow returns the groups keyed by name. Accept the array form of the Clash API as well.
        JSONArray proxies = response.optJSONArray("proxies");
        if (proxies == null) {
            JSONObject byName = response.getJSONObject("proxies");
            proxies = new JSONArray();
            for (Iterator<String> keys = byName.keys(); keys.hasNext();) {
                proxies.put(byName.getJSONObject(keys.next()));
            }
        }
        List<Group> groups = new ArrayList<>();
        for (int i = 0; i < proxies.length(); i++) {
            JSONObject proxy = proxies.getJSONObject(i);
            String name = proxy.getString("name");
            String type = proxy.getString("type");
            boolean automatic = type.equals("URLTest") || type.equals("Fallback");
            JSONArray all = proxy.optJSONArray("all");
            if (all == null) continue;
            List<String> options = new ArrayList<>();
            for (int j = 0; j < all.length(); j++) options.add(all.getString(j));
            boolean hidden = proxy.optBoolean("hidden");
            boolean selectable = (automatic || type.equals("Selector")) && !hidden && !options.isEmpty();
            groups.add(new Group(name, proxy.optString("now"), options, automatic, selectable, hidden));
        }
        groups.sort(Comparator.comparing(Group::name, String.CASE_INSENSITIVE_ORDER));
        return groups;
    }

    static String primaryNode(Mode mode) throws Exception {
        if (mode == Mode.DIRECT) return "直连";
        return primaryNode(mode, readGroups());
    }

    static Snapshot snapshot() throws Exception {
        Mode mode = mode();
        if (mode == Mode.DIRECT) return new Snapshot(mode, "直连", java.util.Collections.emptyList());
        List<Group> groups;
        try { groups = readGroups(); }
        catch (Exception error) { return new Snapshot(mode, "节点暂不可用", java.util.Collections.emptyList()); }
        List<Group> visible = selectable(groups);
        if (mode == Mode.RULE) visible.removeIf(group -> ProxyGroupSection.isGlobal(group.name()));
        Group primary = primaryGroup(mode, visible);
        if (primary != null) {
            visible.remove(primary);
            visible.add(0, primary);
        }
        return new Snapshot(mode, primaryNode(mode, groups), visible);
    }

    private static String primaryNode(Mode mode, List<Group> groups) {
        return overview(mode, groups).node();
    }

    static Overview overview(Mode mode, List<Group> groups) {
        if (mode == Mode.DIRECT) return new Overview(mode, "直连", null);
        Group primary = primaryGroup(mode, groups);
        if (primary == null) return new Overview(mode, "未找到主代理", null);
        List<String> chain = route(primary, groups);
        if (chain.isEmpty()) return new Overview(mode, "尚未选择", null);
        String outlet = chain.get(chain.size() - 1);
        String probeOutlet = switch (outlet) {
            case "DIRECT", "REJECT", "REJECT-DROP" -> null;
            default -> probeOutlet(chain, outlet);
        };
        return new Overview(mode, outletLabel(outlet), probeOutlet);
    }

    enum OutletState { DIRECT_MODE, NO_GROUP, NO_SELECTION, DIRECT, REJECTED, HTTPS_OK, HTTPS_FAILED }
    record OutletProbe(OutletState state, int delay) {}

    static OutletProbe testPrimaryOutlet(Mode mode) throws Exception {
        if (mode == Mode.DIRECT) return new OutletProbe(OutletState.DIRECT_MODE, 0);
        List<Group> groups = readGroups();
        Group primary = primaryGroup(mode, groups);
        if (primary == null) return new OutletProbe(OutletState.NO_GROUP, 0);
        List<String> route = route(primary, groups);
        if (route.isEmpty()) return new OutletProbe(OutletState.NO_SELECTION, 0);
        String outlet = route.get(route.size() - 1);
        if (outlet.equals("DIRECT")) return new OutletProbe(OutletState.DIRECT, 0);
        if (outlet.equals("REJECT") || outlet.equals("REJECT-DROP")) return new OutletProbe(OutletState.REJECTED, 0);
        int delay = testDelay(probeOutlet(route, outlet), NetworkCheck.GOOGLE);
        return new OutletProbe(delay > 0 ? OutletState.HTTPS_OK : OutletState.HTTPS_FAILED, delay);
    }

    static int testDelay(String outlet, NetworkCheck target) throws Exception {
        return testDelay(outlet, "", target);
    }

    static int testDelay(String outlet, String provider, NetworkCheck target) throws Exception {
        try { return new JSONObject(probe(delayPath(outlet, provider, target))).getInt("delay"); }
        catch (IOException error) { return 0; }
    }

    static ProbeOutcome measureDelay(String outlet, String provider, NetworkCheck target, boolean verified) throws Exception {
        String path = delayPath(outlet, provider, target);
        try { return ProbeOutcome.parse(exchange("GET", path, "", true), verified && provider.isEmpty()); }
        catch (IOException error) { return ProbeOutcome.UNKNOWN; }
    }

    private static String delayPath(String outlet, String provider, NetworkCheck target) {
        return delayPath(outlet, provider, target, 3500);
    }

    static ProbeOutcome overviewDelay(String outlet, NetworkCheck target, boolean retry) {
        try {
            String path = delayPath(outlet, "", target, retry ? 7500 : 3500) + "&method=" + target.method;
            return ProbeOutcome.parse(exchange("GET", path, "", true), true);
        } catch (Exception unavailable) {
            return ProbeOutcome.UNKNOWN;
        }
    }

    private static String delayPath(String outlet, String provider, NetworkCheck target, int timeoutMs) {
        String node = Uri.encode(outlet);
        String path = provider.isEmpty() ? "/proxies/" + node + "/delay"
            : "/providers/proxies/" + Uri.encode(provider) + "/" + node + "/healthcheck";
        return path + "?timeout=" + timeoutMs + "&expected=" + target.expectedStatus + "&url=" + Uri.encode(target.endpoint.toString());
    }

    static String probeOutlet(List<String> route, String outlet) {
        // The group is addressable by the controller even when its selected inline node is not.
        return route.contains(Profile.PRIVATE_OUTLET) ? Profile.PRIVATE_OUTLET : outlet;
    }

    static Overview overview() throws Exception {
        Mode mode = mode(true);
        if (mode == Mode.DIRECT) return overview(mode, List.of());
        try { return overview(mode, readGroups(true)); }
        catch (Exception error) { return new Overview(mode, "暂不可用", null); }
    }

    static Group primaryGroup(Mode mode, List<Group> groups) {
        Group primary = groups.stream().filter(group -> !group.hidden() && SubscriptionMix.scope(group.name()).isEmpty()).filter(group -> mode == Mode.GLOBAL
            ? ProxyGroupSection.isGlobal(group.name()) : ProxyGroupSection.isProxies(group.name())).findFirst().orElse(null);
        if (primary == null && mode != Mode.GLOBAL) {
            primary = groups.stream().filter(group -> !group.hidden() && SubscriptionMix.scope(group.name()).isEmpty() && ProxyGroupSection.of(group.name()) == ProxyGroupSection.MAIN
                && !ProxyGroupSection.isGlobal(group.name())).min(Comparator.comparing(Group::automatic)).orElse(null);
        }
        return primary;
    }

    static Map<String, Group> groupIndex(List<Group> groups) {
        Map<String, Group> byName = new HashMap<>();
        for (Group group : groups) byName.putIfAbsent(group.name(), group);
        return byName;
    }

    static List<String> route(Group group, List<Group> groups) {
        return route(group, groupIndex(groups));
    }

    static List<String> route(Group group, Map<String, Group> groups) {
        List<String> route = new ArrayList<>();
        Set<String> visited = new HashSet<>();
        visited.add(group.name());
        String current = group.current();
        while (!current.isEmpty() && visited.add(current)) {
            route.add(current);
            Group next = groups.get(current);
            if (next == null) break;
            current = next.current();
        }
        return route;
    }

    static String outletLabel(String name) {
        return switch (name) {
            case "DIRECT" -> "直连";
            case "REJECT", "REJECT-DROP" -> "拒绝连接";
            default -> SubscriptionMix.label(name);
        };
    }

    static void select(String group, String proxy) throws Exception {
        String path = "/proxies/" + Uri.encode(group);
        if (proxy == null) request("DELETE", path, "");
        else request("PUT", path, new JSONObject().put("name", proxy).toString());
    }

    static void restoreSelections(List<Group> previous) throws Exception {
        if (previous.isEmpty()) return;
        Groups ready = groups();
        for (Group old : previous) {
            if (old.automatic() || old.current().isEmpty()) continue;
            for (Group current : ready.values()) {
                if (current.name().equals(old.name()) && current.options().contains(old.current())
                    && !current.current().equals(old.current())) select(old.name(), old.current());
            }
        }
    }

    private static String request(String method, String path, String body) throws Exception {
        return request(method, path, body, false);
    }

    private static String probe(String path) throws Exception {
        return request("GET", path, "", true);
    }

    private static String request(String method, String path, String body, boolean probe) throws Exception {
        return request(method, path, body, probe, false);
    }

    private static String request(String method, String path, String body, boolean probe, boolean missingOkay) throws Exception {
        return ControlResponse.body(exchange(method, path, body, probe), missingOkay);
    }

    static byte[] packet(String method, String path, String body) {
        String request = method + " " + path + " HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n"
            + "Content-Type: application/json\r\nContent-Length: " + body.getBytes(StandardCharsets.UTF_8).length
            + "\r\n\r\n" + body;
        return request.getBytes(StandardCharsets.UTF_8);
    }

    private static String exchange(String method, String path, String body, boolean probe) throws Exception {
        byte[] payload = packet(method, path, body);
        // Read-only probes can outlive a core restart and must not hold the module's action lock.
        return probe ? Module.runRoot(Module.RUNTIME_DIR + "exec $RUNDIR/bin/socket-request /data/adb/minclash/control.sock",
            Module.Command.API, payload, 10) : Module.run(Module.Command.API, payload);
    }

    private Controller() {}
}
