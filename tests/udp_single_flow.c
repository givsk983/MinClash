// Android-only lab probe. Both endpoints are inside the trial's isolated network namespaces.
// Compile for aarch64-linux-android28 with the NDK. Run via android_module_trial.py --udp-bench.
#define _GNU_SOURCE
#include <arpa/inet.h>
#include <err.h>
#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <pthread.h>
#include <sched.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#define CHECK(expr) do { if ((expr) < 0) err(1, #expr); } while (0)
enum { SIZE = 1200, PORT = 43898 };
static char stat_path[64];

#ifdef UDP_SHORT_TRACE
#ifndef UDP_CHECK_ORDER
#define UDP_CHECK_ORDER
#endif
// Only the diagnostic run records individual timestamps and sequence gaps.
// The sender writes stamps, the receiver writes seen. Read both after join.
static int64_t stamps[150000];
static unsigned char seen[150000];

static void report_gaps(int tag, int sent, int64_t start, int rate) {
    for (int i = 0; i < sent;) {
        if (seen[i]) { i++; continue; }
        int first = i;
        while (i < sent && !seen[i]) i++;
        // Include the preceding 256 sends to catch a stall followed by a
        // burst. The schedule assigns the same deadline to each group of 16.
        int64_t peak = 0;
        for (int j = first > 256 ? first - 256 : 0; j < i; j++) {
            int64_t late = stamps[j] - start - (j & ~15) * 1000000000LL / rate;
            if (late > peak) peak = late;
        }
        printf("GAP tag=%d seq=%d n=%d ms=%lld late_us=%lld span_us=%lld\n",
               tag, first, i - first, (long long)((stamps[first] - start) / 1000000),
               (long long)(peak / 1000), (long long)((stamps[i - 1] - stamps[first]) / 1000));
    }
}
#endif

static int64_t now(void) {
    struct timespec t;
    CHECK(clock_gettime(CLOCK_MONOTONIC, &t));
    return (int64_t)t.tv_sec * 1000000000 + t.tv_nsec;
}

// Process utime + stime includes all threads and excludes the load generator.
static long long ticks(void) {
    char buf[4096];
    FILE *f = fopen(stat_path, "r");
    if (!f || !fgets(buf, sizeof(buf), f)) err(1, "core stat");
    fclose(f);
    char *p = strrchr(buf, ')');
    if (!p) errx(1, "bad stat");
    char *rest = p + 1;
    char *token = strtok_r(rest, " ", &rest);
    for (int i = 3; i < 13 && token; i++) token = strtok_r(NULL, " ", &rest);
    if (!token) errx(1, "short stat");
    long long user, system;
    if (sscanf(rest, "%lld %lld", &user, &system) != 2) errx(1, "bad CPU time");
    return user + system;
}

static int udp(void) {
    int fd = socket(AF_INET, SOCK_DGRAM, 0);
    CHECK(fd);
    int size = 1024 * 1024;
    CHECK(setsockopt(fd, SOL_SOCKET, SO_RCVBUF, &size, sizeof(size)));
    return fd;
}

static void wait_packet(int fd) {
    struct pollfd p = {fd, POLLIN, 0};
    if (poll(&p, 1, 2500) != 1) errx(1, "handshake timed out");
}

struct stream {
    int fd, tag, received;
    int64_t end;
    // 10 us bins, clipping at 100 ms. Both sockets use this host's monotonic clock.
    unsigned bins[10001];
};

static unsigned percentile(const struct stream *s, unsigned pct) {
    unsigned rank = (s->received * pct + 99) / 100;
    for (unsigned i = 0; i < 10000; i++) {
        if (rank <= s->bins[i]) return i * 10;
        rank -= s->bins[i];
    }
    return 100000;
}

static void *receive(void *arg) {
    struct stream *s = arg;
    struct pollfd p = {s->fd, POLLIN, 0};
    unsigned char data[SIZE];
#ifdef UDP_CHECK_ORDER
    int last = -1;
#endif
    while (now() < s->end) {
        if (poll(&p, 1, 10) < 1) continue;
        ssize_t n = recv(s->fd, data, sizeof(data), 0);
        CHECK(n);
        if (n == SIZE && data[0] == s->tag) {
            int64_t sent;
            memcpy(&sent, data + 1, sizeof(sent));
            int64_t bin = (now() - sent) / 10000;
            if (bin < 0) errx(1, "invalid send timestamp");
#ifdef UDP_CHECK_ORDER
            // Gaps are allowed under load. Replaying a packet during a write
            // fallback would otherwise inflate throughput and hide a loss.
            int seq;
            memcpy(&seq, data + 1 + sizeof(sent), sizeof(seq));
            if (seq <= last) errx(1, "tag %d: duplicate or reordered packet %d after %d", s->tag, seq, last);
            last = seq;
#ifdef UDP_SHORT_TRACE
            if ((unsigned)seq >= sizeof(seen)) errx(1, "sequence outside sample");
            seen[seq] = 1;
#endif
#endif
            s->bins[bin < 10000 ? bin : 10000]++;
            s->received++;
        }
    }
    return NULL;
}

static void sample(int tx, int rx, int up, int rate, int seconds, int tag) {
    unsigned char data[SIZE] = {0};
    data[0] = tag;
    int sent = 0;
#ifdef UDP_SHORT_TRACE
    if (rate * seconds > (int)sizeof(seen) || (rate * seconds) % 16) errx(1, "invalid trace length");
    memset(seen, 0, sizeof(seen));
#endif
    const int64_t start = now() + 20000000, end = start + seconds * 1000000000LL;
    struct stream s = {.fd = rx, .tag = tag, .end = end + 150000000};
    pthread_t t;
    if (pthread_create(&t, NULL, receive, &s)) errx(1, "receiver");
    // Charge the brief lead-in and queue drain to the sending interval.
    // cpu_pct is process CPU seconds per offered second, 100% per core.
    long long before = ticks();
    while (now() < end && sent < rate * seconds) {
        // Pace in small bursts on a monotonic schedule, without waiting for replies.
        int64_t due = start + sent * 1000000000LL / rate;
        struct timespec ts = {due / 1000000000, due % 1000000000};
        if (due > now()) clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &ts, NULL);
        for (int i = 0; i < 16; i++) {
            int64_t stamp = now();
            memcpy(data + 1, &stamp, sizeof(stamp));
#ifdef UDP_CHECK_ORDER
            memcpy(data + 1 + sizeof(stamp), &sent, sizeof(sent));
#endif
#ifdef UDP_SHORT_TRACE
            stamps[sent] = stamp;
#endif
            CHECK(send(tx, data, sizeof(data), 0));
            sent++;
        }
    }
    if (pthread_join(t, NULL)) errx(1, "join");
    double cpu = (ticks() - before) * 1000.0 / sysconf(_SC_CLK_TCK);
    if (!s.received || s.received > sent) errx(1, "invalid receive count");
    if (sent < rate * seconds * 0.99) errx(1, "generator missed target rate");
    printf("UDP tag=%d dir=%s pps=%d sec=%d sent=%d recv=%d mbps=%.3f loss=%.3f cpu_ms=%.0f cpu_pct=%.2f us_per_pkt=%.3f p50_us=%u p95_us=%u p99_us=%u\n",
        tag, up ? "up" : "down", rate, seconds, sent, s.received, s.received * SIZE * 8e-6 / seconds,
        100.0 * (sent - s.received) / sent, cpu, cpu / (seconds * 10), cpu * 1000 / s.received,
        percentile(&s, 50), percentile(&s, 95), percentile(&s, 99));
#ifdef UDP_SHORT_TRACE
    report_gaps(tag, sent, start, rate);
#endif
    fflush(stdout);
}

int main(int argc, char **argv) {
    if (argc != 3 || atoi(argv[1]) <= 1 || atoi(argv[2]) <= 1) return 2;
    snprintf(stat_path, sizeof(stat_path), "/proc/%d/stat", atoi(argv[2]));
    int self = open("/proc/self/ns/net", O_RDONLY);
    CHECK(self);
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/ns/net", atoi(argv[1]));
    int peer = open(path, O_RDONLY);
    CHECK(peer);
    struct stat host, client, server;
    CHECK(stat("/proc/1/ns/net", &host));
    CHECK(fstat(self, &client));
    CHECK(fstat(peer, &server));
    if (host.st_ino == client.st_ino || host.st_ino == server.st_ino || client.st_ino == server.st_ino)
        errx(1, "requires two isolated namespaces");

    struct sockaddr_in dst = {.sin_family = AF_INET, .sin_port = htons(PORT)};
    inet_pton(AF_INET, "192.0.2.77", &dst.sin_addr);
    CHECK(setns(peer, CLONE_NEWNET));
    int b = udp();
    CHECK(bind(b, (void *)&dst, sizeof(dst)));
    CHECK(setns(self, CLONE_NEWNET));
    int a = udp();
    CHECK(connect(a, (void *)&dst, sizeof(dst)));
    CHECK(send(a, "!", 1, 0));
    wait_packet(b);
    struct sockaddr_in origin;
    socklen_t len = sizeof(origin);
    char c;
    CHECK(recvfrom(b, &c, 1, 0, (void *)&origin, &len));
    CHECK(connect(b, (void *)&origin, len));
    CHECK(send(b, "!", 1, 0));
    wait_packet(a);
    CHECK(recv(a, &c, 1, 0));

    int tag = 0;
#ifdef UDP_CONTROL_LOAD
    sample(a, b, 1, 10000, 3, ++tag);
#elif defined(UDP_SHORT_TRACE)
    sample(a, b, 1, 8000, 1, ++tag);
    for (int i = 0; i < 3; i++) sample(a, b, 1, 50000, 3, ++tag);
#elif defined(UDP_UPLINK)
    sample(a, b, 1, 8000, 1, ++tag);
#ifdef UDP_SUSTAINED
    sample(a, b, 1, 50000, 12, ++tag);
#else
    sample(a, b, 1, 50000, 3, ++tag);
#endif
    sample(a, b, 1, 100000, 12, ++tag);
#else
    for (int up = 1; up >= 0; up--) {
        int tx = up ? a : b, rx = up ? b : a;
        sample(tx, rx, up, 8000, 1, ++tag);
#ifdef UDP_SUSTAINED
        sample(tx, rx, up, 100000, 12, ++tag);
#else
        sample(tx, rx, up, 10000, 3, ++tag);
        sample(tx, rx, up, 50000, 3, ++tag);
        sample(tx, rx, up, 100000, 3, ++tag);
#endif
    }
#endif
    return 0;
}
