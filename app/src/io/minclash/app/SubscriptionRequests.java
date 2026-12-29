package io.minclash.app;

import java.io.IOException;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Logger;

/** One HTTP exchange per subscription. Never retain completed profiles or log URLs. */
final class SubscriptionRequests {
    enum Origin { MANUAL, AUTO, USAGE, NAME, REMINDER }
    private static final Logger LOG = Logger.getLogger("MinClash.Subscription");
    private static final Map<String, SubscriptionRequests> active = new HashMap<>();
    // System.nanoTime() deadlines: a wall clock change must not shorten or extend a cooldown.
    private static final Map<String, Long> retryAt = new HashMap<>();
    // Parses Retry-After. Replaced only by checks that simulate a clock change.
    static java.util.function.LongSupplier wallClock = System::currentTimeMillis;

    private final String key;
    private final Origin origin;
    private final DownloadRequest network = new DownloadRequest();
    private final CompletableFuture<Subscription.Download> metadata = new CompletableFuture<>();
    private final CompletableFuture<Subscription.Download> profile = new CompletableFuture<>();
    private int readers;
    private boolean needProfile;

    private SubscriptionRequests(String key, Origin origin) {
        this.key = key;
        this.origin = origin;
    }

    static Subscription.Download get(String address, DownloadRequest caller, Origin origin) throws IOException {
        caller.check();
        String key = NodeList.favoritesKey(address);
        boolean full = origin == Origin.MANUAL || origin == Origin.AUTO;
        SubscriptionRequests transfer;
        synchronized (active) {
            long now = System.currentTimeMillis();
            long tick = System.nanoTime();
            retryAt.values().removeIf(until -> until - tick <= 0);
            Long until = retryAt.get(key);
            if (until != null) throw new Subscription.HttpFailure(429, seconds((until - tick + 999_999) / 1_000_000));
            transfer = active.get(key);
            if (transfer == null) {
                transfer = new SubscriptionRequests(key, origin);
                active.put(key, transfer);
                transfer.needProfile = full;
                transfer.start(address);
            } else {
                transfer.needProfile |= full;
                LOG.info("joined=" + origin + " source=" + transfer.origin + " time=" + now);
            }
            transfer.readers++;
        }
        try {
            return caller.await(full ? transfer.profile : transfer.metadata);
        } finally {
            transfer.leave();
        }
    }

    private void start(String address) {
        try {
            network.start(() -> Subscription.response(address, this, network)).whenComplete(this::finish);
        } catch (IOException error) {
            finish(null, error);
        }
    }

    // A header-only exchange can be upgraded until the decision to discard the body.
    boolean headers(Subscription.Download result) {
        synchronized (active) {
            if (!needProfile) active.remove(key, this);
            metadata.complete(result);
            return needProfile;
        }
    }

    private void finish(Subscription.Download result, Throwable failure) {
        synchronized (active) { active.remove(key, this); }
        if (failure != null) {
            metadata.completeExceptionally(failure);
            profile.completeExceptionally(failure);
        } else {
            profile.complete(result);
        }
        network.close();
    }

    private void leave() {
        synchronized (active) {
            if (--readers != 0) return;
            active.remove(key, this);
        }
        if (!profile.isDone() && (needProfile || !metadata.isDone())) network.cancel();
    }

    void received(int status) {
        LOG.info("source=" + origin + " time=" + System.currentTimeMillis() + " HTTP=" + status);
    }

    Subscription.HttpFailure limited(String header) {
        long now = wallClock.getAsLong();
        long until = boundedDeadline(header, now);
        if (until > now) {
            // At most one day, so the nanosecond offset cannot overflow.
            long due = System.nanoTime() + (until - now) * 1_000_000L;
            synchronized (active) { retryAt.merge(key, due, (a, b) -> a - b >= 0 ? a : b); }
        }
        return new Subscription.HttpFailure(429, until > now ? seconds(until - now) : 0);
    }

    private static long seconds(long millis) { return 1 + (millis - 1) / 1000; }

    static long boundedDeadline(String header, long now) {
        // Do not let a broken gateway pin this subscription for years.
        return Math.min(retryDeadline(header, now), now + 86_400_000L);
    }

    static long retryDeadline(String header, long now) {
        if (header == null) return 0;
        String value = header.trim();
        try {
            if (value.matches("[0-9]+")) {
                return Math.addExact(now, Math.multiplyExact(Long.parseLong(value), 1000L));
            }
            return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli();
        } catch (DateTimeParseException | NumberFormatException | ArithmeticException invalid) {
            return 0;
        }
    }
}
