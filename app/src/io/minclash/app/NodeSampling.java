package io.minclash.app;

import java.security.SecureRandom;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

/** One picker, one immutable profile index. Only the serial worker touches the index and sink. */
final class NodeSampling {
    record Core(String session, boolean verified) {}
    record Sample(String digest, NetworkChanges.Transport transport, String target, long batch, boolean individual,
                  boolean verified, long timeMs, ProbeOutcome outcome) {}
    private static final AtomicLong batches = new AtomicLong();
    // Never run YAML work on a probe thread, even if a very large batch saturates the queue.
    private static final Executor worker = new ThreadPoolExecutor(0, 1, 10, TimeUnit.SECONDS,
        new ArrayBlockingQueue<>(4096), new ThreadPoolExecutor.DiscardPolicy());
    private static final class ProcessKey {
        static final SecretKey key = generate();
        private static SecretKey generate() {
            byte[] bytes = new byte[32];
            new SecureRandom().nextBytes(bytes);
            return new SecretKeySpec(bytes, "HmacSHA256");
        }
    }

    private final Executor queue;
    private final int config;
    private final IntSupplier generation;
    private final Supplier<NetworkChanges.Route> network;
    private final Supplier<Core> core;
    interface IndexLoader { Map<String, String> load(boolean staticFirst) throws Exception; }
    private final IndexLoader load;
    private boolean staticFirst;
    private final Consumer<Sample> sink;
    private final AtomicLong epoch = new AtomicLong();
    private Map<String, String> index;

    static NodeSampling picker(android.content.Context context, int config, Supplier<NetworkChanges.Route> network,
                               Supplier<Core> core, Consumer<Sample> sink) {
        return new NodeSampling(worker, config, () -> RoutingStore.generation(context), network, core,
            verified -> NodeIdentity.index(new RoutingStore(context).read(), ProcessKey.key, verified), sink);
    }

    NodeSampling(Executor queue, int config, IntSupplier generation, Supplier<NetworkChanges.Route> network,
                 Supplier<Core> core, IndexLoader load, Consumer<Sample> sink) {
        this.queue = queue;
        this.config = config;
        this.generation = generation;
        this.network = network;
        this.core = core;
        this.load = load;
        this.sink = sink;
    }

    void invalidate() { epoch.incrementAndGet(); }

    private boolean current(long token, NetworkChanges.Route route, Core active) {
        // Route identity also distinguishes two observer lifetimes with the same generation number.
        return token == epoch.get() && route == network.get() && active.equals(core.get())
            && config == generation.getAsInt();
    }

    Consumer<NodeLatencyBatch.Completion> begin(boolean individual) {
        NetworkChanges.Route route = network.get();
        Core active = core.get();
        if (active == null || route == null || route.transport() == NetworkChanges.Transport.UNKNOWN) return null;
        long token = epoch.get();
        long id = batches.incrementAndGet();
        return event -> {
            if (event.outcome().kind() == ProbeOutcome.Kind.UNKNOWN
                || (!active.verified() && event.outcome().kind() != ProbeOutcome.Kind.SUCCESS)) return;
            queue.execute(() -> {
                if (!current(token, route, active)) return;
                if (index == null || staticFirst != active.verified()) {
                    staticFirst = active.verified();
                    try { index = load.load(staticFirst); }
                    catch (Exception unavailable) { index = Map.of(); }
                    if (!current(token, route, active)) return;
                }
                String digest = index.get(event.name());
                if (digest == null) return;
                sink.accept(new Sample(digest, route.transport(), "google-204-v1", id, individual, active.verified(),
                    event.timeMs(), event.outcome()));
            });
        };
    }
}
