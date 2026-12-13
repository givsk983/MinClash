package io.minclash.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public final class AppRefreshCheck {
    public static void main(String[] args) {
        routingDraft();
        networkEvents();
        yamlSearch();
        System.out.println("PASS: routing drafts, changed outlets, network events and YAML search indices.");
    }

    private static void routingDraft() {
        var state = new RoutingStore.State(new byte[0], Map.of("a.test", "DIRECT"), "https://example.invalid/profile");
        var original = new RoutingStore.SavedProfile(state, -1);
        var draft = new AppRouting.Draft(original);
        draft.stage("a.test", new AppRouting.Choice("", false));
        draft.stage("b.test", new AppRouting.Choice("Group", false));
        var targets = List.of("DIRECT", "Group");
        require(draft.dirty() && draft.compatible(original, targets), "permission round trip");
        require(draft.includeMissing(List.of()).size() == 2, "invisible apps can still be edited");
        var unrelated = state.withApplications(Map.of("a.test", "DIRECT", "c.test", "Group"));
        require(draft.compatible(new RoutingStore.SavedProfile(unrelated, -1), targets), "unrelated edit");
        require(!draft.compatible(new RoutingStore.SavedProfile(state.withApplications(Map.of()), -1), targets),
            "same application changed in overlay");
        require(!draft.compatible(original, List.of("DIRECT")), "missing outlet");
        require(!draft.compatible(new RoutingStore.SavedProfile(state, 0), targets), "active profile changed");
        require(!draft.compatible(new RoutingStore.SavedProfile(state.withSource(new byte[0], "other"), -1), targets),
            "different subscription");
        draft.stage("a.test", new AppRouting.Choice("DIRECT", false));
        draft.stage("b.test", new AppRouting.Choice("", false));
        require(!draft.dirty(), "revert edits");
        draft.reapply = true;
        require(draft.dirty(), "explicit bypass reapplication is retained");
    }

    private static void networkEvents() {
        var events = new NetworkChanges<Integer, String>();
        events.properties(1, "wifi-v4");
        require(!events.available(1) && !events.properties(1, "wifi-v4"), "initial callback is not a handoff");
        require(events.properties(1, "wifi-dual"), "new address family triggers refresh");
        require(events.available(2) && !events.lost(1), "new uplink wins immediately");
        require(events.lost(2) && events.available(2), "loss and restoration on same network");
        require(events.available(1), "rapid switch back");
    }

    private static void yamlSearch() {
        var rules = new ArrayList<>(List.of("DOMAIN,EXAMPLE.org,Group", "MATCH,DIRECT"));
        var index = new YamlRuleIndex(rules);
        var first = index.filter("example").get(0);
        require(first.sourceIndex() == 0 && index.filter("").get(0) == first, "row reused");
        Collections.swap(rules, 0, 1);
        index.update(rules);
        require(index.filter("example").get(0).sourceIndex() == 1, "swap preserves edit target");
        rules.remove(1);
        rules.set(0, "MATCH,Group");
        index.update(rules);
        require(index.filter("example").isEmpty() && index.filter("group").size() == 1, "delete and edit");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
