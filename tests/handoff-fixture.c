// Test process only. The caller creates both addresses inside unshare -n.
// All TCP peers are this process's own loopback listeners.
#include <arpa/inet.h>
#include <assert.h>
#include <errno.h>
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

static void check(int fd, int alive) {
    ssize_t n = send(fd, "x", 1, MSG_NOSIGNAL);
    assert(alive ? n == 1 : n < 0 && errno == EPIPE);
}

int main(int argc, char **argv) {
    assert(argc == 2);
    int close4 = strchr(argv[1], '4') != NULL;
    int close6 = strchr(argv[1], '6') != NULL;
    // A different process owns an otherwise eligible connection.
    int sync[2];
    assert(socketpair(AF_UNIX, SOCK_STREAM, 0, sync) == 0);
    pid_t control = fork();
    assert(control >= 0);
    char byte;
    if (control == 0) {
        close(sync[0]);
        int untouched = client(close4 ? "192.0.2.1" : "2001:db8:1::1", 0x1000000);
        assert(write(sync[1], "r", 1) == 1);
        if (read(sync[1], &byte, 1) != 1) _exit(1);
        check(untouched, 1);
        _exit(0);
    }
    close(sync[1]);
    assert(read(sync[0], &byte, 1) == 1);
    int v4 = client("192.0.2.1", 0x1000000);
    int v6 = client("2001:db8:1::1", 0x1000000);
    int plain = client("192.0.2.1", 0);
    int wifi = client("198.51.100.1", 0x1000000);
    int other = client("203.0.113.1", 0x1000000);
    check(v4, 1);
    check(v6, 1);
    puts("ready");
    fflush(stdout);
    assert(getchar() == 'x');
    check(v4, !close4);
    check(v6, !close6);
    int late4 = client("192.0.2.1", 0x1000000);
    int late6 = client("2001:db8:1::1", 0x1000000);
    check(late4, 1);
    check(late6, 1);
    puts("late");
    fflush(stdout);
    assert(getchar() == 'x');
    check(late4, !close4);
    check(late6, !close6);
    check(plain, 1);
    check(wifi, 1);
    check(other, 1);
    assert(write(sync[0], "x", 1) == 1);
    int status;
    assert(waitpid(control, &status, 0) == control && WIFEXITED(status) && WEXITSTATUS(status) == 0);
    return 0;
}
