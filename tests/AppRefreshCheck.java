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
        statusPolling();
        routingInventory();
        System.out.println("PASS: routing drafts, changed outlets, network events, YAML search indices, status polling"
            + " and app list reuse.");
    }

    private static void routingDraft() {
        var state = new RoutingStore.State(new byte[0], Map.of("a.test", "DIRECT"), "https://example.invalid/profile");
        var original = new RoutingStore.SavedProfile(state, -1);
        var draft = new AppRouting.Draft(original);
        draft.stage("a.test", new AppRouting.Choice(""));
        draft.stage("b.test", new AppRouting.Choice("Group"));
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
        draft.stage("a.test", new AppRouting.Choice("DIRECT"));
        draft.stage("b.test", new AppRouting.Choice(""));
        require(!draft.dirty(), "revert edits");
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

    private static void statusPolling() {
        long read = 80_000;
        require(StatusPolling.reusable(true, read, read) && StatusPolling.reusable(true, read, read + 8_700 + 1_250),
            "a tap on the overview reuses the status it shows: one 8 s pace, the read, a cached snapshot");
        require(!StatusPolling.reusable(true, read, read + StatusPolling.REUSE_MS), "an older status is read again");
        require(!StatusPolling.reusable(false, read, read) && !StatusPolling.reusable(true, Long.MIN_VALUE, read),
            "no status, or one of unknown age, is read again");
        require(!StatusPolling.reusable(true, read, read - 1), "a read time after now is not trusted");
        long tap = 50_000, until = tap + StatusPolling.STARTUP_WINDOW_MS;
        long early = tap + 1_000, late = tap + StatusPolling.STARTUP_FAST_MS;
        require(StatusPolling.delay(Module.Phase.STARTING, early, until, false, true) == StatusPolling.STARTUP_DELAY_MS,
            "a start from the App follows starting closely");
        require(StatusPolling.delay(Module.Phase.STARTING, early, until, true, false) == StatusPolling.STARTUP_DELAY_MS,
            "startup pace wins over the fast pace and other pages");
        require(StatusPolling.delay(Module.Phase.STARTING, late - 1, until, false, true) == StatusPolling.STARTUP_DELAY_MS,
            "close pace until the fast period ends");
        require(StatusPolling.delay(Module.Phase.STARTING, late, until, false, true) == StatusPolling.STARTUP_SLOW_DELAY_MS,
            "a slow start is read once a second");
        require(StatusPolling.delay(Module.Phase.STARTING, until - 1, until, false, false) == StatusPolling.STARTUP_SLOW_DELAY_MS,
            "once a second until the window ends");
        require(StatusPolling.delay(Module.Phase.STARTING, until, until, false, true) == 4000, "window ends");
        require(StatusPolling.delay(Module.Phase.STARTING, until, until, true, true) == 1000, "fast pace after the window");
        require(StatusPolling.delay(Module.Phase.STARTING, early, 0, false, true) == 4000, "start from elsewhere");
        for (Module.Phase phase : Module.Phase.values()) {
            if (phase == Module.Phase.STARTING) continue;
            require(!StatusPolling.followsStartup(phase, early, until), "only starting is followed: " + phase);
            require(StatusPolling.delay(phase, early, until, true, true) == 1000, "fast pace kept: " + phase);
        }
        require(StatusPolling.delay(Module.Phase.RETRYING, early, until, false, true) == 4000, "retrying pace");
        require(StatusPolling.delay(Module.Phase.DEGRADED, early, until, false, true) == 4000, "degraded pace");
        require(StatusPolling.delay(Module.Phase.WAITING_NETWORK, early, until, false, true) == 8000, "waiting network");
        require(StatusPolling.delay(Module.Phase.RUNNING, early, until, false, true) == 8000, "overview pace");
        require(StatusPolling.delay(Module.Phase.RUNNING, early, until, false, false) == 20_000, "other pages");
    }

    private static void routingInventory() {
        var apps = List.of(new AppRouting.Entry("示例", "a.test", "", true, false, true));
        long made = 1_000, life = AppRouting.Loader.UNCHECKED_LIFETIME_MS;
        var listed = new AppRouting.Loader.Inventory(apps, false, false, false, made, 3, 42, false);
        var sinceBoot = new AppRouting.Loader.Inventory(apps, false, false, false, made, 3, 0, false);
        require(!AppRouting.Loader.reusable(null, 3, false, made, false), "nothing listed yet");
        for (var checked : List.of(listed, sinceBoot)) {
            require(checked.checked() && AppRouting.Loader.reusable(checked, 3, false, made + 24 * 3_600_000L, false),
                "a checked list outlives the old one-minute limit while no package changes");
            require(!AppRouting.Loader.reusable(checked, 3, false, made, true), "an installed, removed or updated app rereads");
        }
        require(!AppRouting.Loader.reusable(listed, 4, false, made, false), "permission or manual refresh rereads");
        require(!AppRouting.Loader.reusable(listed, 3, true, made, false), "choosing Root rereads");
        // Each list differs from the checked one in exactly one field.
        var root = new AppRouting.Loader.Inventory(apps, true, false, true, made, 3, 42, false);
        var empty = new AppRouting.Loader.Inventory(List.of(), false, true, false, made, 3, 42, false);
        var unknown = new AppRouting.Loader.Inventory(apps, false, false, false, made, 3, -1, false);
        var restricted = new AppRouting.Loader.Inventory(apps, false, false, false, made, 3, 42, true);
        for (var unchecked : List.of(root, empty, unknown, restricted)) {
            boolean viaRoot = unchecked.allowRoot();
            require(!unchecked.checked(), "the package sequence cannot vouch for " + unchecked);
            require(AppRouting.Loader.reusable(unchecked, 3, viaRoot, made + life - 1, false),
                "an unchecked list still opens from memory within its short lifetime");
            require(!AppRouting.Loader.reusable(unchecked, 3, viaRoot, made + life, false),
                "and expires after it even without reported changes");
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
