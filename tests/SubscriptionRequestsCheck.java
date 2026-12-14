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
        server.createContext("/unspecified", exchange -> {
            try (exchange) {
                unspecified.incrementAndGet();
                exchange.sendResponseHeaders(429, -1);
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
            require(SubscriptionRequests.retryDeadline("Wed, 21 Oct 2015 07:28:00 GMT", 0)
                == Instant.parse("2015-10-21T07:28:00Z").toEpochMilli(), "HTTP date");
            require(SubscriptionRequests.retryDeadline("999999999999999999", 1) == 0, "overflow");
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
