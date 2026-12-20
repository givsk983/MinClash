#include <errno.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>
#ifdef __linux__
#include <linux/rtnetlink.h>
#include <sys/syscall.h>
#include "wifi-handoff.h"
#endif

#define REQUEST_TIMEOUT_MS 10000
#define MAX_RESPONSE_BYTES (16u * 1024u * 1024u)

static void fail(const char *operation) {
    perror(operation);
    exit(EXIT_FAILURE);
}

static int64_t monotonic_ms(void) {
    struct timespec ts;
    if (clock_gettime(CLOCK_MONOTONIC, &ts) != 0) fail("clock_gettime");
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

#ifdef __linux__
// A notification is only a hint. The supervisor re-reads both policy tables
// before changing TUN routes, including after a receive queue overflow.
static int network_event(int fd) {
    struct sockaddr_nl from = {0};
    socklen_t len = sizeof(from);
    union { struct nlmsghdr align; char data[16384]; } buf;
    ssize_t n = recvfrom(fd, buf.data, sizeof(buf.data), MSG_TRUNC,
                         (struct sockaddr *)&from, &len);
    if (n < 0) return errno == ENOBUFS ? 1 : (errno == EINTR || errno == EAGAIN ? 0 : -1);
    if (from.nl_pid != 0) return 0;
    if ((size_t)n > sizeof(buf.data)) return 1;
    for (struct nlmsghdr *h = &buf.align; NLMSG_OK(h, n); h = NLMSG_NEXT(h, n)) {
        switch (h->nlmsg_type) {
            case RTM_NEWROUTE: case RTM_DELROUTE:
                if (h->nlmsg_len >= NLMSG_LENGTH(sizeof(struct rtmsg)) &&
                    ((struct rtmsg *)NLMSG_DATA(h))->rtm_dst_len == 0) return 1;
                break;
            case RTM_NEWLINK: case RTM_DELLINK:
            case RTM_NEWADDR: case RTM_DELADDR:
            case RTM_NEWRULE: case RTM_DELRULE: case NLMSG_OVERRUN:
                return 1;
        }
    }
    return 0;
}

static int wait_network(const char *ms, const char *pid) {
    char *end;
    long timeout = strtol(ms, &end, 10);
    if (*end || timeout < 1 || timeout > 60000) return EXIT_FAILURE;
    long child = strtol(pid, &end, 10);
    if (!*pid || *end || child < 0 || child > INT32_MAX) return EXIT_FAILURE;
    int64_t deadline = monotonic_ms() + timeout;
    struct pollfd fds[2] = {{.fd = -1, .events = POLLIN}, {.fd = -1, .events = POLLIN}};
#ifdef SYS_pidfd_open
    if (child) {
        fds[1].fd = syscall(SYS_pidfd_open, child, 0);
        if (fds[1].fd < 0 && errno == ESRCH) return 3;
    }
#endif
    int fd = socket(AF_NETLINK, SOCK_RAW | SOCK_CLOEXEC | SOCK_NONBLOCK, NETLINK_ROUTE);
    if (fd >= 0) {
        struct sockaddr_nl addr = {.nl_family = AF_NETLINK,
            .nl_groups = RTMGRP_LINK | RTMGRP_IPV4_IFADDR | RTMGRP_IPV6_IFADDR |
                RTMGRP_IPV4_ROUTE | RTMGRP_IPV6_ROUTE | RTMGRP_IPV4_RULE |
                (1u << (RTNLGRP_IPV6_RULE - 1))};
        if (bind(fd, (struct sockaddr *)&addr, sizeof(addr)) == 0) fds[0].fd = fd;
    }
    // Both facilities are optional on Android. A denied subscription must
    // still observe the original timer, never cause a busy retry loop.
    for (;;) {
        int64_t left = deadline - monotonic_ms();
        if (left <= 0) return 0;
        int ready = poll(fds, 2, (int)left);
        if (ready < 0 && errno == EINTR) continue;
        if (ready < 0) return EXIT_FAILURE;
        if (!ready) return 0;
        if (fds[1].revents & (POLLIN | POLLHUP)) return 3;
        if (fds[1].revents) fds[1].fd = -1;
        if (fds[0].revents & (POLLIN | POLLERR)) {
            int changed = network_event(fd);
            if (changed > 0) return 2;
            if (changed < 0) fds[0].fd = -1;
        }
        if (fds[0].revents & (POLLHUP | POLLNVAL)) fds[0].fd = -1;
    }
}
#endif

static int remaining_ms(int64_t deadline) {
    int64_t left = deadline - monotonic_ms();
    if (left <= 0) {
        errno = ETIMEDOUT;
        fail("timeout");
    }
    return left > 60000 ? 60000 : (int)left;
}

static int keepalive_check(const char *mode) {
    int idle, interval;
    if (strcmp(mode, "conservative") == 0) { idle = 180; interval = 30; }
    else if (strcmp(mode, "balanced") == 0) { idle = 120; interval = 20; }
    else if (strcmp(mode, "aggressive") == 0) { idle = 60; interval = 15; }
    else return EXIT_FAILURE;
#if defined(SOCK_CLOEXEC) && defined(TCP_KEEPIDLE)
    int fd = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return EXIT_FAILURE;
    const int enabled = 1, count = 3;
    int result = setsockopt(fd, SOL_SOCKET, SO_KEEPALIVE, &enabled, sizeof(enabled)) == 0 &&
        setsockopt(fd, IPPROTO_TCP, TCP_KEEPIDLE, &idle, sizeof(idle)) == 0 &&
        setsockopt(fd, IPPROTO_TCP, TCP_KEEPINTVL, &interval, sizeof(interval)) == 0 &&
        setsockopt(fd, IPPROTO_TCP, TCP_KEEPCNT, &count, sizeof(count)) == 0;
    close(fd);
    return result ? EXIT_SUCCESS : EXIT_FAILURE;
#else
    (void)idle;
    (void)interval;
    return EXIT_FAILURE;
#endif
}

static int open_unix_nonblocking(void) {
#if defined(SOCK_CLOEXEC) && defined(SOCK_NONBLOCK)
    return socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC | SOCK_NONBLOCK, 0);
#else
    int fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (fd < 0) return -1;
    int flags = fcntl(fd, F_GETFL, 0);
    if (flags < 0 || fcntl(fd, F_SETFL, flags | O_NONBLOCK) < 0 ||
        fcntl(fd, F_SETFD, FD_CLOEXEC) < 0) {
        close(fd);
        return -1;
    }
    return fd;
#endif
}

static void write_stdout(const char *buffer, size_t size, int64_t deadline) {
    size_t offset = 0;
    while (offset < size) {
        ssize_t written = write(STDOUT_FILENO, buffer + offset, size - offset);
        if (written < 0) {
            if (errno == EINTR) continue;
            if (errno == EAGAIN || errno == EWOULDBLOCK) {
                struct pollfd pfd = {.fd = STDOUT_FILENO, .events = POLLOUT};
                int ready = poll(&pfd, 1, remaining_ms(deadline));
                if (ready < 0 && errno != EINTR) fail("poll stdout");
                continue;
            }
            fail("write");
        }
        if (written == 0) {
            errno = EPIPE;
            fail("write");
        }
        offset += (size_t)written;
    }
}

int main(int argc, char **argv) {
    signal(SIGPIPE, SIG_IGN);
#ifdef __linux__
    if (argc == 4 && strcmp(argv[1], "--wait-network") == 0)
        return wait_network(argv[2], argv[3]);
    if (argc == 3 && strcmp(argv[1], "--wifi-handoff") == 0)
        return wifi_handoff(argv[2]);
#endif
    if (argc >= 2 && strcmp(argv[1], "--keepalive-check") == 0) {
        if (argc > 3) return EXIT_FAILURE;
        return keepalive_check(argc == 3 ? argv[2] : "balanced");
    }
    struct sockaddr_un address = {.sun_family = AF_UNIX};
    if (argc != 2 || argv[1][0] != '/' || strlen(argv[1]) >= sizeof(address.sun_path)) {
        fputs("Expected an absolute Unix socket path.\n", stderr);
        return EXIT_FAILURE;
    }
    memcpy(address.sun_path, argv[1], strlen(argv[1]) + 1);

    int fd = open_unix_nonblocking();
    if (fd < 0) fail("socket");
    int64_t deadline = monotonic_ms() + REQUEST_TIMEOUT_MS;

    if (connect(fd, (struct sockaddr *)&address, sizeof(address)) < 0) {
        if (errno != EINPROGRESS) fail("connect");
        for (;;) {
            struct pollfd pfd = {.fd = fd, .events = POLLOUT};
            int ready = poll(&pfd, 1, remaining_ms(deadline));
            if (ready < 0) {
                if (errno == EINTR) continue;
                fail("poll connect");
            }
            if (ready == 0) continue;
            int error = 0;
            socklen_t len = sizeof(error);
            if (getsockopt(fd, SOL_SOCKET, SO_ERROR, &error, &len) < 0) fail("getsockopt");
            if (error != 0) {
                errno = error;
                fail("connect");
            }
            break;
        }
    }

    char outbuf[8192];
    size_t out_len = 0, out_off = 0;
    int stdin_eof = 0;
    int sock_eof = 0;
    int write_closed = 0;
    size_t total_received = 0;

    while (!sock_eof) {
        struct pollfd fds[2];
        nfds_t nfds = 0;

        fds[nfds].fd = fd;
        fds[nfds].events = POLLIN | (!stdin_eof && out_off < out_len ? POLLOUT : 0);
        nfds++;

        int stdin_idx = -1;
        if (!stdin_eof && out_len == 0) {
            stdin_idx = (int)nfds;
            fds[nfds].fd = STDIN_FILENO;
            fds[nfds].events = POLLIN;
            nfds++;
        }

        int ready = poll(fds, nfds, remaining_ms(deadline));
        if (ready < 0) {
            if (errno == EINTR) continue;
            fail("poll");
        }
        if (ready == 0) continue;

        if (stdin_idx >= 0) {
            // Requests use HTTP framing (Content-Length for bodies) and
            // Connection: close. Keep the socket open until the response:
            // Hyper can cancel an in-flight request on a peer half-close.
            if (fds[stdin_idx].revents & POLLNVAL) {
                stdin_eof = 1;
            } else if (fds[stdin_idx].revents & (POLLIN | POLLHUP | POLLERR)) {
                ssize_t count = read(STDIN_FILENO, outbuf, sizeof(outbuf));
                if (count < 0) {
                    if (errno != EINTR && errno != EAGAIN && errno != EWOULDBLOCK) fail("read request");
                } else if (count == 0) {
                    stdin_eof = 1;
                } else {
                    out_off = 0;
                    out_len = (size_t)count;
                }
            }
        }

        if (!stdin_eof && out_off < out_len && (fds[0].revents & POLLOUT)) {
            ssize_t written = write(fd, outbuf + out_off, out_len - out_off);
            if (written < 0) {
                if (errno == EPIPE || errno == ECONNRESET) {
                    write_closed = 1;
                    stdin_eof = 1;
                    out_off = 0;
                    out_len = 0;
                } else if (errno != EINTR && errno != EAGAIN && errno != EWOULDBLOCK) {
                    fail("write request");
                }
            } else if (written == 0) {
                write_closed = 1;
                stdin_eof = 1;
                out_off = 0;
                out_len = 0;
            } else {
                out_off += (size_t)written;
                if (out_off == out_len) {
                    out_off = 0;
                    out_len = 0;
                }
            }
        }

        if (fds[0].revents & (POLLIN | POLLHUP | POLLERR)) {
            char inbuf[8192];
            for (;;) {
                ssize_t count = read(fd, inbuf, sizeof(inbuf));
                if (count < 0) {
                    if (errno == EINTR) continue;
                    if (errno == EAGAIN || errno == EWOULDBLOCK) break;
                    fail("read response");
                }
                if (count == 0) {
                    sock_eof = 1;
                    break;
                }
                if ((size_t)count > MAX_RESPONSE_BYTES - total_received) {
                    errno = EMSGSIZE;
                    fail("response limit");
                }
                total_received += (size_t)count;
                write_stdout(inbuf, (size_t)count, deadline);
            }
        }
    }

    close(fd);
    if (write_closed && total_received == 0) {
        errno = EPIPE;
        fail("write request");
    }
    return EXIT_SUCCESS;
}
