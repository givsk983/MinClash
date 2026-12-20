// Called by the supervisor on a default-route change. Keep the TUN, DNS
// listeners, other processes and sockets already on Wi-Fi intact.
#include <dirent.h>
#include <ifaddrs.h>
#include <arpa/inet.h>

#define CORE_MARK 0x1000000u  // android_root.rs BYPASS_MARK

static int cellular_name(const char *name) {
    return !strncmp(name, "rmnet", 5) || !strncmp(name, "ccmni", 5) ||
           !strncmp(name, "pdp", 3) || !strncmp(name, "wwan", 4);
}

static const void *address_bytes(const struct sockaddr *sa, size_t *length) {
    if (sa->sa_family == AF_INET) {
        *length = 4;
        return &((const struct sockaddr_in *)sa)->sin_addr;
    }
    if (sa->sa_family == AF_INET6) {
        const struct in6_addr *a = &((const struct sockaddr_in6 *)sa)->sin6_addr;
        if (IN6_IS_ADDR_V4MAPPED(a)) {
            *length = 4;
            return &a->s6_addr[12];
        }
        *length = 16;
        return a;
    }
    return NULL;
}

static int on_transport(int fd, const struct ifaddrs *list, int cellular) {
    struct sockaddr_storage local;
    socklen_t len = sizeof(local);
    if (getsockname(fd, (struct sockaddr *)&local, &len)) return 0;
    size_t size = 0;
    const void *addr = address_bytes((struct sockaddr *)&local, &size);
    if (!addr) return 0;
    int found = 0;
    for (; list; list = list->ifa_next) {
        if (!list->ifa_addr || !list->ifa_name) continue;
        size_t n = 0;
        const void *ip = address_bytes(list->ifa_addr, &n);
        if (!ip || n != size || memcmp(ip, addr, n)) continue;
        // Ambiguous address ownership must never tear down a healthy flow.
        if (cellular ? !cellular_name(list->ifa_name) : strncmp(list->ifa_name, "wlan", 4)) return 0;
        found = 1;
    }
    return found;
}

// Confirm the current physical route with the core's mark. UDP connect
// performs a local route lookup without actually sending a packet.
static int wifi_route(const struct ifaddrs *list, int family) {
    int fd = socket(family, SOCK_DGRAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return 0;
    unsigned mark = CORE_MARK;
    struct sockaddr_in v4 = {.sin_family = AF_INET, .sin_port = htons(443)};
    struct sockaddr_in6 v6 = {.sin6_family = AF_INET6, .sin6_port = htons(443)};
    inet_pton(AF_INET, "1.1.1.1", &v4.sin_addr);
    inet_pton(AF_INET6, "2606:4700:4700::1111", &v6.sin6_addr);
    int ok = !setsockopt(fd, SOL_SOCKET, SO_MARK, &mark, sizeof(mark)) &&
        !(family == AF_INET ? connect(fd, (struct sockaddr *)&v4, sizeof(v4))
                            : connect(fd, (struct sockaddr *)&v6, sizeof(v6))) &&
        on_transport(fd, list, 0);
    close(fd);
    return ok;
}

static int wifi_handoff(const char *pid) {
#if defined(__NR_pidfd_open) && defined(__NR_pidfd_getfd)
    char path[64], *end;
    long id = strtol(pid, &end, 10);
    if (*end || id <= 1 || id > INT32_MAX) return 1;
    int process = syscall(__NR_pidfd_open, (int)id, 0);
    if (process < 0) return 1;
    snprintf(path, sizeof(path), "/proc/%ld/fd", id);
    DIR *dir = opendir(path);
    struct ifaddrs *list = NULL;
    int result = 1;
    if (!dir || getifaddrs(&list)) goto done;
    if (!wifi_route(list, AF_INET) && !wifi_route(list, AF_INET6)) goto done;
    result = 0;
    struct dirent *entry;
    while ((entry = readdir(dir))) {
        long number = strtol(entry->d_name, &end, 10);
        if (*end || number < 0 || number > INT32_MAX) continue;
        // Pin the exact file description before checking its mark and source.
        int fd = syscall(__NR_pidfd_getfd, process, (int)number, 0);
        if (fd < 0) {
            if (errno == EBADF) continue;
            result = 1;
            break;
        }
        unsigned mark = 0;
        socklen_t len = sizeof(mark);
        struct sockaddr_storage peer;
        socklen_t plen = sizeof(peer);
        if (!getsockopt(fd, SOL_SOCKET, SO_MARK, &mark, &len) && (mark & CORE_MARK) &&
            !getpeername(fd, (struct sockaddr *)&peer, &plen) && on_transport(fd, list, 1)) {
            if (shutdown(fd, SHUT_RDWR) && errno != ENOTCONN) result = 1;
        }
        close(fd);
    }
done:
    if (list) freeifaddrs(list);
    if (dir) closedir(dir);
    close(process);
    return result;
#else
    (void)pid;
    return 1;
#endif
}
