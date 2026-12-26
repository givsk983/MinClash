package io.minclash.app;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;

public final class LiveConnectionsCheck {
    public static void main(String[] args) throws Exception {
        JSONObject snapshot = new JSONObject("""
            {"connections":[
              {"metadata":{"process":"com.example.app:worker","host":"app.example","destinationPort":"443"},
               "chains":["node","US","Main"],"rule":"ProcessName","rulePayload":"com.example.app"},
              {"metadata":{"uid":12345,"destinationIP":"2001:db8::1","destinationPort":"443"},"chains":["DIRECT"]},
              {"metadata":{"process":"com.example.application","host":"unrelated.example","uid":12346}},
              {"metadata":{"host":"unknown.example","uid":0}}
            ]}
            """);
        String details = LiveConnections.describe(snapshot, "com.example.app", 12345);
        require(details.contains("2 条") && details.contains("app.example:443")
            && details.contains("ProcessName · com.example.app") && details.contains("Main → US → node"), "rule and route order");
        require(details.contains("[2001:db8::1]:443") && details.contains("直连"), "unique UID and IPv6");
        require(!details.contains("unrelated.example") && !details.contains("unknown.example"), "unrelated traffic excluded");
        require(!LiveConnections.describe(snapshot, "com.example.app", -1).contains("2001:db8::1"), "no UID attribution for shared UID");
        require(LiveConnections.describe(new JSONObject("{\"connections\":null}"), "com.example.app", -1).contains("没有"), "empty snapshot");
        JSONObject active = new JSONObject("""
            {"connections":[
              {"metadata":{"process":"com.example.app:worker"},"chains":["Singapore","SG","Main"],"start":"2026-11-18T10:00:00.1Z"},
              {"metadata":{"process":"com.example.app"},"chains":["Singapore","SG"],"start":"2026-11-18T10:00:00.2Z"},
              {"metadata":{"uid":12345},"chains":["DIRECT"],"start":"2026-11-18T10:00:00Z"},
              {"metadata":{"process":"com.example.application","uid":12346},"chains":["Global"],"start":"2026-11-18T10:00:01Z"},
              {"metadata":{"process":"com.example.app"},"chains":[null],"start":"2026-11-18T10:00:02Z"}
            ]}
            """);
        require(LiveConnections.activeOutlet(active, "com.example.app", 12345).equals("Singapore +1"),
            "latest app outlet, counting distinct adapters rather than connections");
        require(LiveConnections.activeOutlet(active, "com.example.app", -1).equals("Singapore"),
            "shared UID cannot attribute the unidentified direct connection");
        require(LiveConnections.activeOutlet(active, "com.example.application", 12346).equals("Global"),
            "switching apps uses the new app's outlet");
        require(LiveConnections.activeOutlet(active, "com.example.untracked", -1).isEmpty(), "unattributed app fallback");
        require(LiveConnections.activeOutlet(new JSONObject("{\"connections\":null}"), "com.example.app", 12345).isEmpty(),
            "idle app fallback");
        JSONObject profiles = new JSONObject("""
            {"connections":[
              {"metadata":{"process":"com.example.app:worker","uid":12345,"host":"mine.example"},"chains":["Mine"]},
              {"metadata":{"process":"com.example.app","uid":112345,"host":"other.example"},"chains":["Other"]},
              {"metadata":{"process":"com.example.app:worker","uid":112345},"chains":["OtherWorker"]},
              {"metadata":{"uid":12345},"chains":["Shared"]}
            ]}
            """);
        for (boolean unique : new boolean[] {true, false}) {
            var id = new LiveConnections.AppIdentity(12345, unique);
            String view = LiveConnections.describe(profiles, "com.example.app", id);
            require(view.contains("mine.example") && !view.contains("other.example"), "exclude another profile");
            require(LiveConnections.activeOutlet(profiles, "com.example.app", id).equals(unique ? "Mine +1" : "Mine"),
                "exclude cross-profile outlets and require process for shared UIDs");
        }
        JSONObject beforeAndAfter = new JSONObject("""
            {"connections":[
              {"id":"00000000-0000-0000-0000-000000000001","start":"2026-11-18T10:00:00Z","metadata":{"process":"com.example.app:worker","uid":12345}},
              {"id":"00000000-0000-0000-0000-000000000002","start":"2026-11-18T10:00:00Z","metadata":{"uid":12345}},
              {"id":"00000000-0000-0000-0000-000000000003","start":"2026-11-18T10:00:00Z","metadata":{"process":"com.example.app","uid":112345}},
              {"id":"00000000-0000-0000-0000-000000000004","start":"2026-11-18T10:00:01Z","metadata":{"process":"com.example.app","uid":12345}},
              {"id":"00000000-0000-0000-0000-000000000005","metadata":{"process":"com.example.app","uid":12345}},
              {"id":"invalid","start":"2026-11-18T10:00:00Z","metadata":{"uid":12345}},
              {"id":"00000000-0000-0000-0000-000000000006","start":"2026-11-18T10:00:00Z","metadata":{"process":"com.example.game:service","uid":12346}},
              {"id":"00000000-0000-0000-0000-000000000007","start":"2026-11-18T10:00:00Z","metadata":{"process":"com.example.shared:service","uid":12345}},
              {"id":"00000000-0000-0000-0000-000000000008","start":"2026-11-18T10:00:02Z","metadata":{"process":"com.example.game","uid":12346}},
              {"id":"00000000-0000-0000-0000-000000000009","start":"2026-11-18T10:00:00Z","metadata":{"process":"com.example.other","uid":12347}}
            ]}
            """);
        Instant cutoff = Instant.parse("2026-11-18T10:00:01Z");
        Set<String> owned = Set.of("00000000-0000-0000-0000-000000000001");
        Map<String, LiveConnections.AppIdentity> shared = Map.of("com.example.app", new LiveConnections.AppIdentity(12345, false));
        require(LiveConnections.olderConnectionIds(beforeAndAfter, shared, cutoff).equals(Map.of("com.example.app", owned)),
            "shared UID requires a matching process and the current profile's UID");
        Instant saved = cutoff.plusMillis(350);
        require(LiveConnections.olderConnectionIds(beforeAndAfter, shared, saved).equals(Map.of("com.example.app", owned)),
            "a whole-second start in the save second could belong to a new connection");
        JSONObject precise = new JSONObject(beforeAndAfter.toString());
        precise.getJSONArray("connections").getJSONObject(3).put("start", saved.minusNanos(1).toString());
        require(LiveConnections.olderConnectionIds(precise, shared, saved).equals(Map.of("com.example.app",
            Set.of("00000000-0000-0000-0000-000000000001", "00000000-0000-0000-0000-000000000004"))),
            "a precise start before the save in the same second is an old connection");
        precise.getJSONArray("connections").getJSONObject(3).put("start", saved.toString());
        require(LiveConnections.olderConnectionIds(precise, shared, saved).equals(Map.of("com.example.app", owned)),
            "a precise start at the save time is not an old connection");
        JSONObject uniqueSnapshot = new JSONObject(beforeAndAfter.toString());
        uniqueSnapshot.getJSONArray("connections").remove(7); // The UID is shared in the batch fixture below.
        Map<String, LiveConnections.AppIdentity> single = Map.of("com.example.app", new LiveConnections.AppIdentity(12345, true));
        require(LiveConnections.olderConnectionIds(uniqueSnapshot, single, cutoff).equals(Map.of("com.example.app",
            Set.of("00000000-0000-0000-0000-000000000001", "00000000-0000-0000-0000-000000000002"))),
            "unique UID can attribute one without a reported process name");
        Map<String, LiveConnections.AppIdentity> selected = Map.of(
            "com.example.app", new LiveConnections.AppIdentity(12345, false),
            "com.example.shared", new LiveConnections.AppIdentity(12345, false),
            "com.example.game", new LiveConnections.AppIdentity(12346, true),
            "com.example.idle", new LiveConnections.AppIdentity(12348, true));
        require(LiveConnections.olderConnectionIds(beforeAndAfter, selected, cutoff).equals(Map.of(
            "com.example.app", owned,
            "com.example.shared", Set.of("00000000-0000-0000-0000-000000000007"),
            "com.example.game", Set.of("00000000-0000-0000-0000-000000000006"))),
            "a single batch excludes unselected, new, ambiguous, and invalid connections");
        var app = new AppRouting.Entry("App", "com.example.app", "", true, false, true);
        var game = new AppRouting.Entry("Game", "com.example.game", "", true, false, true);
        var idle = new AppRouting.Entry("Idle", "com.example.idle", "", true, false, true);
        var items = List.of(app, game, idle);
        var multiple = LiveConnections.inspectDisconnect(items, selected, beforeAndAfter, saved);
        require(multiple.apps().equals(List.of(new LiveConnections.DisconnectApp(app, 1),
            new LiveConnections.DisconnectApp(game, 1))), "offer only changed apps with confirmed old connections");
        var one = LiveConnections.inspectDisconnect(List.of(idle, game), selected, beforeAndAfter, saved);
        require(one.apps().equals(List.of(new LiveConnections.DisconnectApp(game, 1))), "one eligible app needs no list");
        var empty = new JSONObject("{\"connections\":null}");
        var none = LiveConnections.inspectDisconnect(items, selected, empty, saved);
        require(none.apps().isEmpty() && !none.uncertain(), "empty snapshot is a known zero");
        require(LiveConnections.inspectDisconnect(items, shared, empty, saved).uncertain(), "unresolved identity is unknown");
        JSONObject ambiguous = new JSONObject("""
            {"connections":[{"id":"00000000-0000-0000-0000-000000000002","start":"2026-11-18T10:00:00Z",
            "metadata":{"uid":12345}}]}
            """);
        var unresolved = LiveConnections.inspectDisconnect(List.of(app), shared, ambiguous, saved);
        require(unresolved.apps().isEmpty() && unresolved.uncertain(), "ambiguous shared UID is not a known zero");
        ambiguous.getJSONArray("connections").getJSONObject(0).put("start", cutoff.toString());
        var sameSecond = LiveConnections.inspectDisconnect(List.of(app), single, ambiguous, saved);
        require(sameSecond.apps().isEmpty() && sameSecond.uncertain(), "ambiguous start time is not a known zero");
        ambiguous.getJSONArray("connections").getJSONObject(0).put("start", saved.plusSeconds(1).toString());
        var newer = LiveConnections.inspectDisconnect(List.of(app), single, ambiguous, saved);
        require(newer.apps().isEmpty() && !newer.uncertain(), "new connections alone never prompt disconnection");
        try {
            LiveConnections.describe(new JSONObject("{\"connections\":{}}"), "com.example.app", -1);
            throw new AssertionError("invalid snapshot accepted");
        } catch (IOException expected) { }
        System.out.println("PASS: live connection attribution, old connection filtering and uncertain snapshots.");
    }

    private static void require(boolean condition, String name) {
        if (!condition) throw new AssertionError(name);
    }
}
