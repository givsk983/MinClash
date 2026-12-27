package io.minclash.app;

import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

public final class LatencyOverviewCheck {
    public static void main(String[] args) throws Exception {
        JSONObject groups = new JSONObject("""
            {
              "Proxies":{"name":"Proxies","type":"Selector","now":"HK","all":["HK","DIRECT"]},
              "HK":{"name":"HK","type":"Selector","now":"香港 | 01","all":["香港 | 01"]},
              "GLOBAL":{"name":"GLOBAL","type":"Selector","now":"DIRECT","all":["DIRECT"]}
            }
            """);
        JSONArray array = new JSONArray().put(groups.get("HK")).put(groups.get("GLOBAL")).put(groups.get("Proxies"));
        List<Controller.Group> go = Controller.parseGroups(new JSONObject().put("proxies", array));
        List<Controller.Group> rust = Controller.parseGroups(new JSONObject().put("proxies", groups));
        require(go.equals(rust) && rust.size() == 3, "Go and Rust group lists differ");
        require("香港 | 01".equals(Controller.overview(Controller.Mode.RULE, rust).probeOutlet()), "nested outlet");
        require(Controller.overview(Controller.Mode.GLOBAL, rust).probeOutlet() == null, "GLOBAL selects DIRECT");
        require(Controller.overview(Controller.Mode.DIRECT, rust).probeOutlet() == null, "direct mode");
        require(Controller.parseGroups(new JSONObject("{\"proxies\":{}}")).isEmpty(), "empty map");
        JSONObject summary = new JSONObject("""
            {"mode":"rule","proxies":[
              {"name":"Proxies","type":"Selector","now":"HK","hidden":false},
              {"name":"HK","type":"Selector","now":"香港 | 01","hidden":false}],
             "uid":12345,"outlets":{"A":"2026-11-01T00:00:01Z","DIRECT":"2026-11-01T00:00:02Z"},
             "rx":4000000000,"tx":3}
            """);
        Controller.Summary compact = Controller.parseSummary(summary, 12345);
        require(compact.overview().equals(Controller.overview(Controller.Mode.RULE, rust)),
            "compact and legacy responses select the same leaf");
        require(compact.outlet().equals("直连 +1") && compact.counters().received() == 4000000000L,
            "latest distinct outlet and 64-bit TUN counters");
        try {
            Controller.parseSummary(summary, 112345);
            throw new AssertionError("cross-profile summary accepted");
        } catch (java.io.IOException expected) { }
        summary.remove("tx");
        Controller.Summary basic = Controller.parseSummary(summary, -1);
        require(basic.counters() == null && basic.outlet().isEmpty(), "skip missing counters and unrequested UID");
        require(LiveConnections.compactOutlet(new JSONObject("{\"Z\":\"2026\",\"A\":\"2026\"}")).equals("A +1"),
            "tie-breaking matches the full connection list");
        var a = new Controller.Group("A", "B", List.of(), false, false, false);
        var b = new Controller.Group("B", "A", List.of(), false, false, false);
        require(Controller.route(a, Controller.groupIndex(List.of(a, b))).equals(List.of("B")),
            "indexed groups stop at a cycle");
        require(NetworkCheck.CLOUDFLARE.expectedStatus == 200
            && NetworkCheck.CLOUDFLARE.endpoint.toString().equals("https://cdnjs.cloudflare.com/ajax/libs/jquery/3.7.1/jquery.min.js"),
            "unified-delay compatible Cloudflare endpoint");
        System.out.println("PASS: latency overview, nested Rust and Go groups, direct mode and Cloudflare target");
    }

    private static void require(boolean ok, String check) {
        if (!ok) throw new AssertionError(check);
    }
}
