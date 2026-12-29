package io.minclash.app;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.net.UnknownHostException;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import javax.net.ssl.SSLException;

final class Subscription {
    static final String PROXY_HINT = "如果该订阅需要代理，请先连接可用代理再重试。也可以下载 Clash / Mihomo YAML 后从本地导入。";

    static final class SecureRequired extends IOException {
        SecureRequired() { super("请使用服务商的 HTTPS 订阅链接，或下载 YAML 后从本地导入。已启用的配置可继续使用。"); }
    }

    static final class HttpFailure extends IOException {
        final int status;
        final boolean retryable;

        static String gatewayReason(int status) {
            return switch (status) {
                case 502 -> "订阅网关响应异常（HTTP 502）";
                case 503 -> "订阅服务暂不可用（HTTP 503）";
                case 504 -> "订阅网关超时（HTTP 504）";
                default -> null;
            };
        }

        HttpFailure(int status) {
            this(status, 0);
        }

        HttpFailure(int status, long waitSeconds) {
            super(status == 429 ? "订阅请求过于频繁（HTTP 429），" +
                (waitSeconds > 0 ? "请在 " + waitSeconds + " 秒后重试。" : "请稍后重试。")
                : gatewayReason(status) != null ? gatewayReason(status) + "，请稍后重试。"
                : "订阅服务器返回 HTTP " + status + "，请检查链接是否有效。");
            this.status = status;
            retryable = gatewayReason(status) != null && waitSeconds == 0;
        }
    }

    static final class ConfigFailure extends IOException {
        ConfigFailure(IOException cause) {
            super("无法导入订阅，请使用机场提供的 Clash / Mihomo YAML 链接。\n" + cause.getMessage(), cause);
        }
    }

    static final class TlsFailure extends IOException {
        TlsFailure() { super("订阅服务器的 TLS 连接失败。请检查手机时间、服务器证书和订阅链接。"); }
    }

    static final class NetworkFailure extends IOException {
        enum Kind { DNS, TIMEOUT, CONNECT }
        final Kind kind;

        private NetworkFailure(Kind kind, String reason) {
            super(reason + "\n\n" + PROXY_HINT);
            this.kind = kind;
        }
    }

    static String host(String address) throws IOException { return parse(null, address).getHost(); }

    static String secureHost(String address) throws IOException {
        return requireSecure(parse(null, address)).getHost();
    }

    static byte[] fetch(String address) throws IOException {
        return download(address).source();
    }

    record Download(byte[] source, SubscriptionUsage usage, String name) {}

    static Download download(String address) throws IOException {
        try (DownloadRequest request = new DownloadRequest()) { return download(address, request); }
    }

    static Download download(String address, DownloadRequest request) throws IOException {
        return download(address, request, SubscriptionRequests.Origin.MANUAL);
    }

    static Download download(String address, DownloadRequest request, SubscriptionRequests.Origin origin) throws IOException {
        try {
            return SubscriptionRequests.get(address, request, origin);
        } catch (HttpFailure failure) {
            // Scheduled updates own their retry budget. Reuse the manual request's
            // cancellation and deadline, and rejoin any concurrent transfer.
            if (origin != SubscriptionRequests.Origin.MANUAL || !failure.retryable) throw failure;
            return SubscriptionRequests.get(address, request, origin);
        }
    }

    static SubscriptionUsage usage(String address) throws IOException {
        try (DownloadRequest request = new DownloadRequest()) { return usage(address, request); }
    }

    static SubscriptionUsage usage(String address, DownloadRequest request) throws IOException {
        return SubscriptionRequests.get(address, request, SubscriptionRequests.Origin.USAGE).usage();
    }

    static String lookupName(String address, String host) {
        try (DownloadRequest request = new DownloadRequest(5_000)) {
            return SubscriptionRequests.get(address, request, SubscriptionRequests.Origin.NAME).name();
        } catch (IOException unavailable) {
            return host;
        }
    }

    static Download response(String address, SubscriptionRequests transfer, DownloadRequest request) throws IOException {
        URL url = requireSecure(parse(null, address));
        String host = url.getHost();
        Set<String> visited = new HashSet<>();
        for (int redirects = 0; redirects <= 5; redirects++) {
            request.check();
            if (!visited.add(url.toExternalForm())) throw new IOException("订阅服务器出现循环重定向，请检查服务商链接。");
            HttpURLConnection connection = (HttpURLConnection) (url.getProtocol().equals("http")
                ? url.openConnection(java.net.Proxy.NO_PROXY) : url.openConnection());
            try {
                request.attach(connection);
                connection.setConnectTimeout(request.socketTimeout());
                connection.setReadTimeout(request.socketTimeout());
                connection.setInstanceFollowRedirects(false);
                connection.setRequestProperty("User-Agent", "clash.meta/1.19.33");
                connection.setRequestProperty("Accept-Encoding", "gzip, identity");
                int status;
                try {
                    status = connection.getResponseCode();
                } catch (IOException error) {
                    request.check();
                    throw downloadError(error);
                }
                request.check();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    URL next;
                    try { next = parse(url, connection.getHeaderField("Location")); }
                    catch (IOException invalid) { throw new IOException("订阅服务器返回了无效的重定向地址。"); }
                    if (url.getProtocol().equals("https") && next.getProtocol().equals("http")) {
                        throw new IOException("订阅从 HTTPS 重定向到了 HTTP，请使用服务商提供的 HTTPS 链接。");
                    }
                    url = requireSecure(next);
                    continue;
                }
                transfer.received(status);
                if (status == 429) throw transfer.limited(connection.getHeaderField("Retry-After"));
                if (status != 200) {
                    long now = System.currentTimeMillis();
                    long until = SubscriptionRequests.retryDeadline(connection.getHeaderField("Retry-After"), now);
                    throw new HttpFailure(status, until > now ? 1 + (until - now - 1) / 1000 : 0);
                }
                SubscriptionUsage usage = SubscriptionUsage.parse(connection.getHeaderField("Subscription-Userinfo"), System.currentTimeMillis());
                String name = SubscriptionName.fromHeaders(connection.getHeaderField("Profile-Title"),
                    connection.getHeaderField("Content-Disposition"), host);
                Download metadata = new Download(null, usage, name);
                if (!transfer.headers(metadata)) return metadata;
                if (connection.getContentLengthLong() > Profile.MAX_BYTES) {
                    throw new IOException("订阅配置最大为 2 MiB。");
                }
                byte[] content;
                String encoding = connection.getContentEncoding();
                if (encoding != null && !encoding.equalsIgnoreCase("identity") && !encoding.equalsIgnoreCase("gzip")) {
                    throw new IOException("订阅使用了不支持的压缩格式，请使用 Clash / Mihomo 订阅链接。");
                }
                try (InputStream raw = connection.getInputStream();
                     InputStream input = "gzip".equalsIgnoreCase(encoding) ? new GZIPInputStream(raw) : raw) {
                    content = Profile.readLimited(new java.io.FilterInputStream(input) {
                        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                            request.check();
                            int count = super.read(bytes, offset, length);
                            request.check();
                            return count;
                        }
                    });
                } catch (Profile.TooLarge error) {
                    throw error;
                } catch (IOException error) {
                    request.check();
                    throw downloadError(error);
                }
                try {
                    byte[] source = Profile.normalize(content);
                    request.check();
                    return new Download(source, usage, name);
                } catch (IOException error) {
                    if (error instanceof DownloadRequest.Cancelled || error instanceof DownloadRequest.Expired) throw error;
                    throw new ConfigFailure(error);
                }
            } finally {
                request.detach(connection);
                connection.disconnect();
            }
        }
        throw new IOException("订阅链接重定向次数过多。");
    }

    private static URL parse(URL base, String address) throws IOException {
        if (address != null && !address.trim().isEmpty()) {
            try {
                URL url = new URL(base, address.trim());
                if ((url.getProtocol().equals("https") || url.getProtocol().equals("http"))
                    && !url.getHost().isEmpty() && url.getUserInfo() == null) return url;
            } catch (MalformedURLException ignored) {
                // Keep subscription tokens out of error messages.
            }
        }
        throw new IOException("请输入有效的 HTTP 或 HTTPS 订阅链接。");
    }

    private static URL requireSecure(URL url) throws IOException {
        if (url.getProtocol().equals("https") || url.getHost().equals("127.0.0.1")) return url;
        throw new SecureRequired();
    }

    private static IOException downloadError(IOException error) {
        if (error instanceof SSLException) {
            return new TlsFailure();
        }
        if (error instanceof UnknownHostException) return new NetworkFailure(NetworkFailure.Kind.DNS, "无法解析订阅服务器域名。请检查网络和 DNS。");
        if (error instanceof SocketTimeoutException) return new NetworkFailure(NetworkFailure.Kind.TIMEOUT, "下载订阅超时。请检查当前网络。");
        if (error instanceof SocketException) return new NetworkFailure(NetworkFailure.Kind.CONNECT, "无法连接订阅服务器或连接已中断。请检查当前网络，以及系统是否允许 MinClash 使用当前 Wi-Fi／移动数据。");
        return new IOException("无法读取订阅。请检查网络和订阅链接。");
    }

    private Subscription() {}
}
