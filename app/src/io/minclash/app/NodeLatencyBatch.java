package io.minclash.app;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/** A picker owns its probes; cancellation invalidates even results from uninterruptible calls. */
final class NodeLatencyBatch implements AutoCloseable {
    interface Probe { int measure(String name) throws Exception; }
    interface Sampling { Consumer<Completion> begin(boolean individual); }
    interface Measurement { ProbeOutcome measure(String name) throws Exception; }
    record Completion(String name, ProbeOutcome outcome, long timeMs) {}
    record Snapshot(Map<String, Integer> delays, Set<String> pending, int completed, int total, boolean running) {}
    private static final int CONCURRENCY = 3;
    private final ExecutorService probes;
    private final Measurement probe;
    private final Sampling sampling;
    private final Runnable changed;
    private final Map<String, Integer> delays = new HashMap<>();
    private final Set<String> pending = new HashSet<>();
    private final List<Future<?>> workers = new ArrayList<>();
    private List<String> names = Collections.emptyList();
    private int next;
    private int completed;
    private int generation;
    private boolean running;
    private boolean progressPending;
    private boolean closed;

    NodeLatencyBatch(Probe probe, Runnable changed) {
        this(Executors.newFixedThreadPool(CONCURRENCY), probe, changed);
    }

    NodeLatencyBatch(ExecutorService probes, Probe probe, Runnable changed) {
        this(probes, name -> ProbeOutcome.delay(probe.measure(name)), changed, individual -> null);
    }

    NodeLatencyBatch(Measurement probe, Runnable changed, Sampling sampling) {
        this(Executors.newFixedThreadPool(CONCURRENCY), probe, changed, sampling);
    }

    NodeLatencyBatch(ExecutorService probes, Measurement probe, Runnable changed, Sampling sampling) {
        this.sampling = sampling;
        this.probes = probes;
        this.probe = probe;
        this.changed = changed;
    }

    synchronized boolean running() { return running; }

    synchronized Snapshot snapshot() {
        progressPending = false;
        return new Snapshot(Collections.unmodifiableMap(new HashMap<>(delays)),
            Collections.unmodifiableSet(new HashSet<>(pending)), completed, names.size(), running);
    }

    boolean start(List<String> requested) {
        return start(requested, false);
    }

    boolean startOne(String name) {
        return start(Collections.singletonList(name), true);
    }

    private boolean start(List<String> requested, boolean individual) {
        synchronized (this) {
            if (closed || running) return false;
            Set<String> unique = new LinkedHashSet<>();
            for (String name : requested) if (NodeList.testable(name) || individual && name.equals("DIRECT")) unique.add(name);
            if (unique.isEmpty()) return false;
            names = new ArrayList<>(unique);
            Consumer<Completion> receiver = sampling.begin(individual);
            int current = ++generation;
            next = 0;
            completed = 0;
            running = true;
            progressPending = false;
            pending.clear();
            pending.addAll(names);
            names.forEach(delays::remove);
            workers.clear();
            for (int i = 0; i < Math.min(CONCURRENCY, names.size()); i++) {
                workers.add(probes.submit(() -> work(current, receiver)));
            }
        }
        changed.run();
        return true;
    }

    private void work(int current, Consumer<Completion> receiver) {
        while (true) {
            String name;
            synchronized (this) {
                if (closed || current != generation || !running || next >= names.size()) return;
                name = names.get(next++);
            }
            ProbeOutcome outcome;
            try { outcome = probe.measure(name); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return; }
            catch (Exception failed) { outcome = ProbeOutcome.UNKNOWN; }
            Completion event;
            boolean notify;
            synchronized (this) {
                if (closed || current != generation) return;
                delays.put(name, outcome.delayMs());
                event = receiver == null || outcome.kind() == ProbeOutcome.Kind.UNKNOWN ? null
                    : new Completion(name, outcome, System.currentTimeMillis());
                pending.remove(name);
                completed++;
                // A queued UI snapshot will include subsequent results. Always signal
                // completion so the picker can flush immediately, even during a burst.
                if (completed == names.size()) running = false;
                notify = !running || !progressPending;
                progressPending = running;
            }
            if (event != null) receiver.accept(event);
            if (notify) changed.run();
        }
    }

    void cancel() { cancel(false); }

    void networkChanged() { cancel(true); }

    private void cancel(boolean reset) {
        synchronized (this) {
            ++generation;
            if (reset) {
                delays.clear();
                names = Collections.emptyList();
                completed = 0;
            }
            running = false;
            pending.clear();
            for (Future<?> worker : workers) worker.cancel(true);
            workers.clear();
        }
        changed.run();
    }

    @Override public void close() {
        synchronized (this) {
            closed = true;
        }
        cancel();
        probes.shutdownNow();
    }
}
