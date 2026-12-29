package io.minclash.app;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

public final class SubscriptionRequestsCheck {
    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var pool = Executors.newCachedThreadPool();
        server.setExecutor(pool);
        var downloads = new AtomicInteger();
        var limited = new AtomicInteger();
        var unspecified = new AtomicInteger();
        var headers = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var joined = new CountDownLatch(1);
        var log = Logger.getLogger("MinClash.Subscription");
        Handler observer = new Handler() {
            public void publish(LogRecord record) {
                if (record.getMessage().contains("joined=AUTO")) joined.countDown();
            }
            public void flush() {}
            public void close() {}
        };
        log.addHandler(observer);
        server.createContext("/share", exchange -> {
            try (exchange) {
                downloads.incrementAndGet();
                byte[] body = "rules: ['MATCH,DIRECT']\n".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Subscription-Userinfo", "total=345");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body[0]);
                exchange.getResponseBody().flush();
                headers.countDown();
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException stop) { return; }
                exchange.getResponseBody().write(body, 1, body.length - 1);
            }
        });
        server.createContext("/limit", exchange -> {
            try (exchange) {
                limited.incrementAndGet();
                exchange.getResponseHeaders().set("Retry-After", "60");
                exchange.sendResponseHeaders(429, -1);
            }
        });
        server.createContext("/huge", exchange -> {
            try (exchange) { exchange.sendResponseHeaders(200, Profile.MAX_BYTES + 1L); }
            catch (java.io.IOException ignored) {}
        });
        var rolled = new AtomicInteger();
        server.createContext("/rolled", exchange -> {
            try (exchange) {
                rolled.incrementAndGet();
                exchange.getResponseHeaders().set("Retry-After", "60");
                exchange.sendResponseHeaders(429, -1);
            }
        });
        server.createContext("/unspecified", exchange -> {
            try (exchange) {
                unspecified.incrementAndGet();
                exchange.sendResponseHeaders(429, -1);
            }
        });
        var hits = new java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>();
        server.createContext("/gateway/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                int count = hits.computeIfAbsent(path, k -> new AtomicInteger()).incrementAndGet();
                int status = Integer.parseInt(path.substring(path.length() - 3));
                if (path.contains("recover") && count == 2) status = 200;
                if (path.contains("busy")) exchange.getResponseHeaders().set("Retry-After", "60");
                byte[] body = (status == 200 ? "rules: ['MATCH,DIRECT']\n" : "<html>gateway error</html>")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        try (var manual = new DownloadRequest(); var auto = new DownloadRequest()) {
            String url = base + "/share?secret=never-log";
            var first = pool.submit(() -> {
                try { Subscription.download(url, manual); return false; }
                catch (DownloadRequest.Cancelled expected) { return true; }
            });
            require(headers.await(3, TimeUnit.SECONDS), "no headers");
            require(Subscription.usage(url).total() == 345, "usage must not wait for body");
            var other = pool.submit(() -> Subscription.download(url, auto, SubscriptionRequests.Origin.AUTO));
            require(joined.await(2, TimeUnit.SECONDS), "auto did not join");
            manual.cancel();
            require(first.get(2, TimeUnit.SECONDS), "manual cancellation");
            release.countDown();
            require(other.get(2, TimeUnit.SECONDS).source().length > 0, "remaining subscriber lost body");
            require(downloads.get() == 1, "duplicate GET");
            for (int code : new int[]{502, 503, 504}) {
                String path = "/gateway/recover" + code;
                require(Subscription.download(base + path).source().length > 0 && hits.get(path).get() == 2, path);
            }
            for (String suffix : new String[]{"504", "busy503", "403", "auto504", "usage504"}) {
                String path = "/gateway/" + suffix;
                try (var request = new DownloadRequest()) {
                    if (suffix.startsWith("auto")) Subscription.download(base + path, request, SubscriptionRequests.Origin.AUTO);
                    else if (suffix.startsWith("usage")) Subscription.usage(base + path, request);
                    else Subscription.download(base + path, request);
                    throw new AssertionError("error page accepted");
                } catch (Subscription.HttpFailure failure) {
                    require(hits.get(path).get() == (suffix.equals("504") ? 2 : 1), path);
                    require(failure.retryable == suffix.endsWith("504"), "retry eligibility " + path);
                    require(suffix.endsWith(String.valueOf(failure.status)), "lost HTTP status");
                }
            }
            for (String path : new String[]{"/limit", "/unspecified"}) {
                for (int i = 0; i < 2; i++) {
                    try {
                        if (i == 0) Subscription.download(base + path);
                        else Subscription.usage(base + path);
                        throw new AssertionError("429 ignored");
                    } catch (Subscription.HttpFailure failure) {
                        require(failure.status == 429 && !failure.getMessage().contains("链接"), "misleading message");
                    }
                }
            }
            require(limited.get() == 1 && unspecified.get() == 2, "incorrect Retry-After scope");
            try {
                Subscription.download(base + "/huge");
                throw new AssertionError("oversized Content-Length accepted");
            } catch (Profile.TooLarge expected) {
                // Reported as "订阅配置超过 2 MiB", not as a network error.
            }
            // The cooldown follows elapsed time, not the wall clock: rolling the
            // clock back neither extends it, nor does moving it forward end it.
            long real = System.currentTimeMillis();
            for (long shift : new long[]{0, -3_600_000L, 120_000L}) {
                SubscriptionRequests.wallClock = () -> System.currentTimeMillis() + shift;
                try {
                    Subscription.usage(base + "/rolled");
                    throw new AssertionError("429 ignored after clock shift " + shift);
                } catch (Subscription.HttpFailure failure) {
                    require(failure.status == 429, "status after clock shift");
                    var wait = java.util.regex.Pattern.compile("在 ([0-9]+) 秒").matcher(failure.getMessage());
                    require(wait.find() && Long.parseLong(wait.group(1)) <= 60, "cooldown extended: " + failure.getMessage());
                }
            }
            SubscriptionRequests.wallClock = System::currentTimeMillis;
            require(rolled.get() == 1, "clock shift reopened a cooling subscription");
            require(System.currentTimeMillis() - real < 30_000, "clock checks too slow");
            require(SubscriptionRequests.retryDeadline("Wed, 21 Oct 2015 07:28:00 GMT", 0)
                == Instant.parse("2015-10-21T07:28:00Z").toEpochMilli(), "HTTP date");
            require(SubscriptionRequests.retryDeadline("999999999999999999", 1) == 0, "overflow");
            require(SubscriptionRequests.boundedDeadline("999999999", 1) == 86_400_001L, "bounded backoff");
            require(SubscriptionRequests.boundedDeadline("60", 1) == 60_001L, "normal backoff");
            require(SubscriptionRequests.retryDeadline("invalid", 1) == 0, "malformed header");
            System.out.println("PASS: shared GET, independent cancellation, usage during download, scoped HTTP 429.");
        } finally {
            release.countDown();
            log.removeHandler(observer);
            server.stop(0);
            pool.shutdownNow();
        }
    }
}
