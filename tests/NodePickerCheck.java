package io.minclash.app;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class NodePickerCheck {
    public static void main(String[] args) throws Exception {
        try {
            selectionIdentity();
            boundedBatch();
            burst();
            identity();
            sampling();
            cancelledResults();
            switchDuringBatch();
            individualDirect();
            System.out.println("PASS: node identity, favorites, 500 samples, bounded probes, cancellation, network handoff and stale results.");
        } finally {
            RoutingStore.WORKER.shutdownNow();
        }
    }

    private static void selectionIdentity() {
        List<String> names = List.of("slow", "fast", "failed", "unknown", "favorite", "DIRECT", "REJECT");
        Set<String> favorites = Set.of("favorite", "vanished");
        Map<String, Integer> delays = Map.of("slow", 800, "fast", 20, "failed", 0, "favorite", 400);
        List<Integer> sorted = NodeList.order(names, favorites, delays, true, false);
        require(sorted.equals(List.of(4, 1, 0, 3, 5, 6, 2)), "favorites first, successful RTTs, untested then failed");
        require(names.get(sorted.get(1)).equals("fast"), "click selects original fast node after reorder");
        require(NodeList.order(names, favorites, delays, false, false).equals(List.of(4, 0, 1, 2, 3, 5, 6)),
            "original order can be restored while preserving favorite pinning");
        List<Integer> filtered = NodeList.order(names, favorites, delays, true, true);
        require(!filtered.contains(2) && filtered.contains(3) && filtered.contains(5) && filtered.contains(6),
            "failure filtering retains untested and built-in outlets");
        require(names.get(filtered.get(1)).equals("fast"), "filtering does not shift selection identity");
        require(NodeList.order(List.of("a", "b"), Set.of(), Map.of("a", 0, "b", 0), true, true).isEmpty(),
            "all failures may be hidden without an invalid selectable row");
        String first = NodeList.favoritesKey("https://one.example/secret-token");
        require(first.equals(NodeList.favoritesKey("https://one.example/secret-token")), "same subscription retains favorites after refresh");
        require(!first.equals(NodeList.favoritesKey("https://two.example/secret-token"))
            && !first.equals(NodeList.favoritesKey("")) && !first.contains("secret-token"),
            "subscriptions and local profiles have separate favorite keys without exposing URLs");
    }

    private static void burst() throws Exception {
        RecordingPool pool = new RecordingPool();
        AtomicInteger changes = new AtomicInteger();
        var events = new ArrayList<NodeSampling.Sample>();
        var queue = new java.util.concurrent.ConcurrentLinkedQueue<Runnable>();
        var route = new NetworkChanges.Route(1, NetworkChanges.Transport.WIFI);
        var nodes = new java.util.LinkedHashMap<String, String>();
        for (int i = 0; i < 500; i++) nodes.put("proxy" + i, "digest" + i);
        var sampling = new NodeSampling(queue::add, 1, () -> 1, () -> route,
            () -> new NodeSampling.Core("session", true), verified -> nodes, events::add);
        try (NodeLatencyBatch batch = new NodeLatencyBatch(pool, name -> ProbeOutcome.delay(17),
                changes::incrementAndGet, sampling::begin)) {
            List<String> names = new ArrayList<>(nodes.keySet());
            require(batch.start(names), "large group starts");
            for (int i = 0; i < 3; i++) require(pool.finished.poll(2, TimeUnit.SECONDS) != null, "burst drained");
            require(changes.get() == 3, "before the UI consumes a snapshot, signal start, progress and finish only");
            var result = batch.snapshot();
            batch.snapshot();
            queue.forEach(Runnable::run);
            require(events.size() == 500 && events.stream().map(NodeSampling.Sample::digest).distinct().count() == 500
                && events.stream().map(NodeSampling.Sample::batch).distinct().count() == 1,
                "one independent completion per node despite merged progress and repeated snapshots");
            require(!result.running() && result.completed() == 500 && result.delays().size() == 500,
                "coalescing retains every measurement");
        }
    }

    private static Map<String, String> index(String yaml, String address, String local) throws Exception {
        var state = new RoutingStore.State(yaml.getBytes(java.nio.charset.StandardCharsets.UTF_8),
            Map.of(), address, List.of(), Set.of(), local, "", "");
        return NodeIdentity.index(state, new javax.crypto.spec.SecretKeySpec(new byte[32], "HmacSHA256"));
    }

    private static void identity() throws Exception {
        String node = "  - {name: HK, type: ss, server: host, port: 443, password: secret, opts: {path: /ws}}\n";
        String yaml = "proxies:\n" + node;
        String address = "https://example.org/sub?token=secret";
        String digest = index(yaml, address, "").get("HK");
        require(digest != null && !digest.contains("secret"), "only digest retained");
        require(index(yaml.replace("name: HK, type: ss", "type: ss, name: HK") + "rules: []\n", address, "")
            .get("HK").equals(digest), "map order and unrelated rules ignored");
        for (String changed : List.of(yaml.replace("host", "other"), yaml.replace("443", "444"),
                yaml.replace("/ws", "/other"), yaml.replace("HK", "JP"), yaml.replace("ss,", "vmess,")))
            require(!index(changed, address, "").containsValue(digest), "endpoint changes isolate samples");
        require(!index(yaml, address + "2", "").containsValue(digest)
            && !index(yaml, "", address).containsValue(digest)
            && !index(yaml, "", "a").equals(index(yaml, "", "b")), "profile namespaces isolated");
        String mixed = yaml + "proxy-providers: {dynamic: {}}\n";
        var state = new RoutingStore.State(mixed.getBytes(java.nio.charset.StandardCharsets.UTF_8), Map.of(), address);
        require(NodeIdentity.index(state, new javax.crypto.spec.SecretKeySpec(new byte[32], "HmacSHA256"), true)
            .equals(Map.of("HK", digest)), "verified static precedence keeps explicit nodes only");
        require(index(yaml, "", "").isEmpty(), "missing profile identity");
        for (String invalid : List.of(yaml + node, yaml + "proxy-groups:\n  - {name: HK, type: select}\n",
                yaml.replace("HK", "DIRECT"), yaml.replace("HK", Profile.PRIVATE_OUTLET),
                yaml.replace("port: 443", "dialer-proxy: X, port: 443"), yaml + "proxy-providers: {dynamic: {}}\n"))
            require(index(invalid, address, "").isEmpty(), "ambiguous or special nodes skipped");
    }

    private static void sampling() {
        var changes = new NetworkChanges<Integer, String>();
        var wifi = NetworkChanges.Transport.WIFI;
        var mobile = NetworkChanges.Transport.MOBILE;
        var unknown = NetworkChanges.Transport.UNKNOWN;
        require(NetworkChanges.Transport.classify(true, true, true, false, false) == unknown
            && NetworkChanges.Transport.classify(true, false, true, true, false) == unknown
            && NetworkChanges.Transport.classify(false, false, true, false, false) == unknown, "vpn, ambiguous or offline");
        var queue = new java.util.ArrayDeque<Runnable>();
        var samples = new ArrayList<NodeSampling.Sample>();
        var config = new AtomicInteger(7);
        var core = new java.util.concurrent.atomic.AtomicReference<>(new NodeSampling.Core("session", true));
        var sampling = new NodeSampling(queue::add, 7, config::get, changes::route, core::get,
            verified -> Map.of("HK", "digest"), samples::add);
        require(sampling.begin(false) == null, "unknown transport");
        changes.available(1);
        changes.transport(1, wifi);
        var event = new NodeLatencyBatch.Completion("HK", ProbeOutcome.delay(25), 100);
        var batch = sampling.begin(false);
        batch.accept(event);
        require(samples.isEmpty(), "delivery deferred");
        changes.available(1);
        changes.transport(1, wifi);
        changes.lost(2);
        queue.remove().run();
        require(samples.size() == 1 && samples.get(0).digest().equals("digest") && !samples.get(0).individual(),
            "initial callback and stale loss ignored");
        batch.accept(event);
        changes.available(2);
        changes.transport(2, mobile);
        changes.available(1);
        changes.transport(1, wifi);
        queue.remove().run();
        sampling.begin(true).accept(event);
        sampling.invalidate();
        queue.remove().run();
        sampling.begin(true).accept(event);
        config.incrementAndGet();
        queue.remove().run();
        config.set(7);
        sampling.begin(true).accept(event);
        core.set(new NodeSampling.Core("legacy", false));
        queue.remove().run();
        var single = sampling.begin(true);
        single.accept(new NodeLatencyBatch.Completion("group", ProbeOutcome.delay(20), 100));
        single.accept(new NodeLatencyBatch.Completion("HK", ProbeOutcome.UNKNOWN, 100));
        single.accept(new NodeLatencyBatch.Completion("HK", new ProbeOutcome(ProbeOutcome.Kind.FAILED, 0), 100));
        queue.forEach(Runnable::run);
        queue.clear();
        require(samples.size() == 1, "round trip, clear, config, restart, group and unknown outcomes discarded");
        single.accept(event);
        queue.remove().run();
        require(samples.size() == 2 && !samples.get(1).verified() && samples.get(1).individual(), "legacy success only");
        core.set(new NodeSampling.Core("verified", true));
        sampling.begin(true).accept(new NodeLatencyBatch.Completion("HK",
            new ProbeOutcome(ProbeOutcome.Kind.TIMEOUT, 0), 101));
        queue.remove().run();
        require(samples.size() == 3 && samples.get(2).outcome().kind() == ProbeOutcome.Kind.TIMEOUT,
            "verified failure is delivered");
        sampling.begin(true).accept(event);
        changes.lost(1);
        queue.remove().run();
        require(samples.size() == 3 && sampling.begin(true) == null, "offline results discarded");
    }

    private static void boundedBatch() throws Exception {
        RecordingPool pool = new RecordingPool();
        CountDownLatch entered = new CountDownLatch(3);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch finished = new CountDownLatch(1);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger maximum = new AtomicInteger();
        AtomicInteger calls = new AtomicInteger();
        NodeLatencyBatch[] current = new NodeLatencyBatch[1];
        current[0] = new NodeLatencyBatch(pool, name -> {
            calls.incrementAndGet();
            int count = active.incrementAndGet();
            maximum.accumulateAndGet(count, Math::max);
            entered.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("probe release timed out");
                if (name.equals("bad")) throw new IOException("unreachable");
                return 30;
            } finally { active.decrementAndGet(); }
        }, () -> {
            NodeLatencyBatch.Snapshot state = current[0].snapshot();
            if (!state.running() && state.completed() == 10) finished.countDown();
        });
        NodeLatencyBatch batch = current[0];
        try {
            List<String> names = new ArrayList<>(List.of("bad", "DIRECT", "REJECT", "REJECT-DROP", "PASS", "COMPATIBLE"));
            for (int i = 0; i < 9; i++) names.add("node-" + i);
            names.add("node-0");
            require(batch.start(names), "batch starts");
            require(entered.await(2, TimeUnit.SECONDS), "three probes can run concurrently");
            require(maximum.get() == 3 && pool.getQueue().isEmpty(), "bounded concurrency without per-node queued tasks");
            require(!batch.start(List.of("duplicate")), "repeated taps cannot start overlapping batches");
            require(batch.snapshot().total() == 10, "duplicate and built-in outlets excluded");
            require(RoutingStore.WORKER.submit(() -> "control-ready").get(1, TimeUnit.SECONDS).equals("control-ready"),
                "blocked latency probes leave the control queue available");
            release.countDown();
            require(finished.await(2, TimeUnit.SECONDS), "one probe failure does not stop the rest");
            require(calls.get() == 10 && maximum.get() <= 3, "each eligible node measured exactly once");
            require(batch.snapshot().delays().get("bad") == 0 && batch.snapshot().pending().isEmpty(),
                "failure is recorded and pending count drains");
        } finally {
            release.countDown();
            batch.close();
            require(pool.awaitTermination(2, TimeUnit.SECONDS), "closed picker releases its probe threads");
        }
        require(!batch.start(List.of("after-close")), "dismissed picker cannot restart probes");
    }

    private static void cancelledResults() throws Exception {
        RecordingPool pool = new RecordingPool();
        CountDownLatch oldEntered = new CountDownLatch(1);
        CountDownLatch releaseOld = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        var events = new java.util.concurrent.ConcurrentLinkedQueue<NodeLatencyBatch.Completion>();
        NodeLatencyBatch batch = new NodeLatencyBatch(pool, name -> {
            if (calls.incrementAndGet() == 1) {
                oldEntered.countDown();
                // Simulate a native/socket call that returns despite cancellation.
                boolean released = false;
                while (!released) {
                    try { released = releaseOld.await(3, TimeUnit.SECONDS); }
                    catch (InterruptedException ignored) { }
                }
                return ProbeOutcome.delay(900);
            }
            return ProbeOutcome.delay(25);
        }, () -> {}, individual -> events::add);
        try {
            batch.start(List.of("same"));
            require(oldEntered.await(2, TimeUnit.SECONDS), "old probe entered");
            batch.cancel();
            require(!batch.snapshot().running() && batch.snapshot().pending().isEmpty(), "stop clears pending state immediately");
            require(batch.start(List.of("same")), "a new measurement can start after stop");
            require(pool.finished.poll(2, TimeUnit.SECONDS) != null, "new probe completes while old call is blocked");
            require(batch.snapshot().delays().get("same") == 25, "new result is visible");
            releaseOld.countDown();
            require(pool.finished.poll(2, TimeUnit.SECONDS) != null, "old cancelled worker exits");
            require(batch.snapshot().completed() == 1 && batch.snapshot().delays().get("same") == 25,
                "late old result cannot overwrite or advance the new batch");
            require(events.size() == 1 && events.element().outcome().delayMs() == 25, "late result never delivered");
            require(!batch.start(List.of("DIRECT", "REJECT")), "built-in-only groups cannot begin an empty batch");
            require(batch.snapshot().delays().get("same") == 25, "empty batch preserves completed measurements");
            batch.networkChanged();
            require(batch.snapshot().delays().isEmpty() && batch.snapshot().total() == 0, "handoff clears old badges");
            require(batch.startOne("same") && pool.finished.poll(2, TimeUnit.SECONDS) != null,
                "no cooldown on new network");
        } finally {
            releaseOld.countDown();
            batch.close();
            require(pool.awaitTermination(2, TimeUnit.SECONDS), "cancelled worker is released");
        }
    }

    private static void switchDuringBatch() throws Exception {
        RecordingPool pool = new RecordingPool();
        var entered = new CountDownLatch(3);
        var release = new CountDownLatch(1);
        var events = new java.util.concurrent.ConcurrentLinkedQueue<NodeLatencyBatch.Completion>();
        var calls = new AtomicInteger();
        try (var batch = new NodeLatencyBatch(pool, name -> {
            calls.incrementAndGet();
            entered.countDown();
            try { release.await(3, TimeUnit.SECONDS); }
            catch (InterruptedException ignored) { }
            return ProbeOutcome.delay(900);
        }, () -> {}, individual -> events::add)) {
            batch.start(List.of("a", "b", "c", "d"));
            require(entered.await(2, TimeUnit.SECONDS), "handoff during three active calls");
            batch.networkChanged();
            release.countDown();
            for (int i = 0; i < 3; i++) require(pool.finished.poll(2, TimeUnit.SECONDS) != null, "handoff drains");
            require(calls.get() == 3 && events.isEmpty() && batch.snapshot().pending().isEmpty()
                && batch.snapshot().delays().isEmpty() && !batch.running(), "handoff rejects old calls and cancels remaining work");
        } finally { release.countDown(); }
    }

    private static final class RecordingPool extends ThreadPoolExecutor {
        final BlockingQueue<Runnable> finished = new LinkedBlockingQueue<>();
        RecordingPool() { super(3, 3, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>()); }
        @Override protected void afterExecute(Runnable runnable, Throwable failure) { finished.add(runnable); }
    }

    private static void individualDirect() throws Exception {
        RecordingPool pool = new RecordingPool();
        try (NodeLatencyBatch batch = new NodeLatencyBatch(pool, name -> 18, () -> {})) {
            require(batch.startOne("DIRECT"), "existing individual DIRECT latency test remains available");
            require(pool.finished.poll(2, TimeUnit.SECONDS) != null && batch.snapshot().delays().get("DIRECT") == 18,
                "individual DIRECT result is recorded");
            require(!batch.startOne("REJECT"), "reject outlets do not issue latency probes");
        }
        require(pool.awaitTermination(2, TimeUnit.SECONDS), "individual test releases threads");
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
