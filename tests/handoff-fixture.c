// Test process only. The caller creates both addresses inside unshare -n.
// All TCP peers are this process's own loopback listeners.
#include <arpa/inet.h>
#include <assert.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/wait.h>
#include <unistd.h>

static int client(const char *source, unsigned mark) {
    int family = strchr(source, ':') ? AF_INET6 : AF_INET;
    int server = socket(family, SOCK_STREAM | SOCK_CLOEXEC, 0);
    int fd = socket(family, SOCK_STREAM | SOCK_CLOEXEC, 0);
    struct sockaddr_storage addr = { .ss_family = family };
    void *ip = family == AF_INET ? (void *)&((struct sockaddr_in *)&addr)->sin_addr
                                : (void *)&((struct sockaddr_in6 *)&addr)->sin6_addr;
    socklen_t size = family == AF_INET ? sizeof(struct sockaddr_in) : sizeof(struct sockaddr_in6);
    assert(inet_pton(family, source, ip) == 1);
    assert(bind(fd, (struct sockaddr *)&addr, size) == 0);
    assert(inet_pton(family, family == AF_INET ? "127.0.0.1" : "::1", ip) == 1);
    assert(bind(server, (struct sockaddr *)&addr, size) == 0);
    assert(listen(server, 1) == 0);
    assert(getsockname(server, (struct sockaddr *)&addr, &size) == 0);
    assert(connect(fd, (struct sockaddr *)&addr, size) == 0);
    assert(accept4(server, NULL, NULL, SOCK_CLOEXEC) >= 0);
    assert(setsockopt(fd, SOL_SOCKET, SO_MARK, &mark, sizeof(mark)) == 0);
    return fd;
}

int main(void) {
    int v4 = client("192.0.2.1", 0x1000000);
    int v6 = client("2001:db8:1::1", 0x1000000);
    int plain = client("192.0.2.1", 0);
    int wifi = client("198.51.100.1", 0x1000000);
    puts("ready");
    fflush(stdout);
    assert(getchar() == 'x');
    assert(send(v4, "x", 1, MSG_NOSIGNAL) < 0);
    assert(send(v6, "x", 1, MSG_NOSIGNAL) == 1);
    assert(send(plain, "x", 1, MSG_NOSIGNAL) == 1);
    assert(send(wifi, "x", 1, MSG_NOSIGNAL) == 1);
    return 0;
}
