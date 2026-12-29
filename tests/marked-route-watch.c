// Android root lab only. No datagrams are sent. A fresh UDP connect asks
// the kernel for a route with the same bypass bit as the TUN dialer.
#include <arpa/inet.h>
#include <errno.h>
#include <stdio.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

static long long millis(clockid_t id) {
    struct timespec t;
    if (clock_gettime(id, &t)) return -1;
    return t.tv_sec * 1000LL + t.tv_nsec / 1000000;
}

static int probe(int family) {
    int fd = socket(family, SOCK_DGRAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    unsigned mark = 0;
    socklen_t len = sizeof(mark);
    int result = -1;
    if (getsockopt(fd, SOL_SOCKET, SO_MARK, &mark, &len)) goto done;
    mark |= 0x1000000;
    if (setsockopt(fd, SOL_SOCKET, SO_MARK, &mark, sizeof(mark))) goto done;
    if (family == AF_INET) {
        struct sockaddr_in a = {.sin_family = AF_INET, .sin_port = htons(443)};
        if (inet_pton(family, "1.1.1.1", &a.sin_addr) != 1) goto done;
        result = connect(fd, (struct sockaddr *)&a, sizeof(a)) ? errno : 0;
    } else {
        struct sockaddr_in6 a = {.sin6_family = AF_INET6, .sin6_port = htons(443)};
        if (inet_pton(family, "2606:4700:4700::1111", &a.sin6_addr) != 1) goto done;
        result = connect(fd, (struct sockaddr *)&a, sizeof(a)) ? errno : 0;
    }
done:
    close(fd);
    return result;
}

int main(void) {
    long long start = millis(CLOCK_BOOTTIME), last = start, gap = 0;
    int prev4 = -1, prev6 = -1;
    for (int i = 0; i < 1200; i++) {
        long long now = millis(CLOCK_BOOTTIME);
        if (now - start >= 5000) break;
        if (now - last > gap) gap = now - last;
        int v4 = probe(AF_INET), v6 = probe(AF_INET6);
        if (v4 < 0 || v6 < 0) return 2;
        if (v4 != prev4 || v6 != prev6) {
            printf("marked_change prev_ms=%lld boot_ms=%lld epoch_ms=%lld errno4=%d errno6=%d\n",
                   last, now, millis(CLOCK_REALTIME), v4, v6);
            prev4 = v4;
            prev6 = v6;
        }
        last = now;
        usleep(5000);
    }
    printf("marked_watch max_gap_ms=%lld\n", gap);
    return prev4 == 0 ? 0 : 3;
}
