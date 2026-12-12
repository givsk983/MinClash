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
        require(NetworkCheck.CLOUDFLARE.expectedStatus == 204
            && NetworkCheck.CLOUDFLARE.endpoint.toString().equals("https://cp.cloudflare.com/generate_204"),
            "unified-delay compatible Cloudflare endpoint");
        System.out.println("PASS: latency overview, nested Rust and Go groups, direct mode and Cloudflare target");
    }

    private static void require(boolean ok, String check) {
        if (!ok) throw new AssertionError(check);
    }
}
