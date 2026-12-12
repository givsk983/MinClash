package io.minclash.app;

import java.util.List;
import org.json.JSONObject;

public final class ProfileIndexCheck {
    public static void main(String[] args) throws Exception {
        JSONObject root = new JSONObject("""
            {"subscription":"https://sub.example/a", "privateNodesEnabled":true, "privateNodes":"nodes",
             "inactiveProfiles":[{"subscription":"https://sub.example/b"},
                {"localId":"B","localName":"本地 B","subscription":""}]}
            """);
        var remote = RoutingStore.profileIndex(root, "legacy");
        require(remote.activeAddress().equals("https://sub.example/a") && remote.privateNodes().enabled()
            && remote.privateNodes().hasNodes(), "active subscription metadata");
        require(remote.locals().equals(List.of(new RoutingStore.LocalProfile("B", "本地 B", false))),
            "list only local entries");
        root.put("subscription", "").put("localId", "A").put("localName", "本地 A");
        var local = RoutingStore.profileIndex(root, "legacy");
        require(local.activeAddress().isEmpty() && local.privateNodes() == null && local.locals().size() == 2
            && local.locals().get(0).active() && !local.locals().get(1).active(), "active local first");
        require(remote.locals().size() == 1 && remote.privateNodes().enabled(), "no alias to original JSON");
        try {
            local.locals().clear();
            throw new AssertionError("mutable profile index");
        } catch (UnsupportedOperationException expected) { }
        require(RoutingStore.profileIndex(new JSONObject(), "legacy").activeAddress().equals("legacy"),
            "legacy address fallback");
        System.out.println("PASS: immutable catalog metadata, active local, private nodes and legacy address.");
    }

    private static void require(boolean ok, String check) {
        if (!ok) throw new AssertionError(check);
    }
}
