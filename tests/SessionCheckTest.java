package io.minclash.app;

import org.json.JSONObject;

public final class SessionCheckTest {
    public static void main(String[] args) throws Exception {
        JSONObject groups = new JSONObject("""
            {"a":{"type":"Selector","name":"组","all":["甲","乙"],"now":"乙"},
             "b":{"type":"URLTest","name":"自动","all":["甲","乙"],"now":"乙"},
             "c":{"type":"Selector","hidden":true,"name":"隐藏","all":["甲","乙"],"now":"甲"}}
            """);
        var captured = SessionCheck.selections(groups, null);
        if (captured.length() != 1 || !"乙".equals(captured.get("组"))) throw new AssertionError();
        groups.getJSONObject("a").put("now", "甲");
        if (!SessionCheck.selections(groups, captured).getString("组").equals("乙")) throw new AssertionError();
        captured.put("组", "失效");
        if (SessionCheck.selections(groups, captured).length() != 0) throw new AssertionError();
        JSONObject status = new JSONObject("""
            {"policy":{"strictDns":true,"apps":[]},"firewall":true,"binding":true,
            "corePolicy":true,"privateDNSConflict":false}
            """);
        if (!SessionCheck.protectedSession(status)) throw new AssertionError();
        for (String key : new String[]{"firewall","binding","corePolicy","privateDNSConflict"}) {
            boolean old = status.getBoolean(key);
            if (SessionCheck.protectedSession(status.put(key, !old))) throw new AssertionError(key);
            status.put(key, old);
        }
        System.out.println("PASS: manual selector filtering and strict DNS checks");
    }
}
