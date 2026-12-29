// Test fixture only. Inserts duplicate dns/forward rules without NLM_F_EXCL
// inside an isolated network namespace.
#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>
#include <linux/netlink.h>
#include <linux/rtnetlink.h>

struct rule_hdr {
    uint8_t family;
    uint8_t dst_len;
    uint8_t src_len;
    uint8_t tos;
    uint8_t table;
    uint8_t res1;
    uint8_t res2;
    uint8_t action;
    uint32_t flags;
};

static size_t append_attr(uint8_t *buf, size_t offset, uint16_t kind, const void *data, size_t len) {
    uint16_t attr_len = (uint16_t)(4 + len);
    memcpy(buf + offset, &attr_len, sizeof(attr_len));
    memcpy(buf + offset + 2, &kind, sizeof(kind));
    memcpy(buf + offset + 4, data, len);
    return offset + ((attr_len + 3u) & ~3u);
}

int main(int argc, char **argv) {
    if (argc != 4) {
        fprintf(stderr, "Usage: %s <-4|-6> <dns|forward> <count>\n", argv[0]);
        return 2;
    }
    uint8_t family = strcmp(argv[1], "-4") == 0 ? AF_INET :
                     strcmp(argv[1], "-6") == 0 ? AF_INET6 : 0;
    int is_dns = strcmp(argv[2], "dns") == 0;
    int is_forward = strcmp(argv[2], "forward") == 0;
    char *end = NULL;
    unsigned long count = strtoul(argv[3], &end, 10);
    if (!family || (!is_dns && !is_forward) || argv[3][0] == '\0' || !end || *end != '\0' || count > 64) {
        return 2;
    }
    if (count == 0) return 0;

    int fd = socket(AF_NETLINK, SOCK_RAW | SOCK_CLOEXEC, NETLINK_ROUTE);
    assert(fd >= 0);

    union {
        struct nlmsghdr hdr;
        uint8_t bytes[128];
    } msg;
    memset(&msg, 0, sizeof(msg));
    msg.hdr.nlmsg_type = RTM_NEWRULE;
    // Intentionally omit NLM_F_EXCL so the kernel inserts identical rules.
    msg.hdr.nlmsg_flags = NLM_F_REQUEST | NLM_F_ACK | NLM_F_CREATE;

    struct rule_hdr hdr;
    memset(&hdr, 0, sizeof(hdr));
    hdr.family = family;
    hdr.action = 2; // FR_ACT_GOTO
    hdr.flags = is_forward ? 2u : 0u; // FIB_RULE_INVERT
    memcpy(msg.bytes + NLMSG_HDRLEN, &hdr, sizeof(hdr));

    size_t offset = NLMSG_HDRLEN + sizeof(hdr);
    uint32_t priority = is_dns ? 8795u : 8799u;
    uint32_t target = 8810u;
    offset = append_attr(msg.bytes, offset, 6, &priority, sizeof(priority)); // FRA_PRIORITY
    offset = append_attr(msg.bytes, offset, 3, "lo", 3);                     // FRA_IIFNAME
    offset = append_attr(msg.bytes, offset, 4, &target, sizeof(target));     // FRA_GOTO
    if (is_dns) {
        uint32_t uid_range[2] = { 1052u, 1052u };
        offset = append_attr(msg.bytes, offset, 20, uid_range, sizeof(uid_range)); // FRA_UID_RANGE
    }
    msg.hdr.nlmsg_len = (uint32_t)offset;

    struct sockaddr_nl kernel;
    memset(&kernel, 0, sizeof(kernel));
    kernel.nl_family = AF_NETLINK;

    for (unsigned long i = 0; i < count; i++) {
        msg.hdr.nlmsg_seq = (uint32_t)(i + 1);
        ssize_t sent = sendto(fd, msg.bytes, offset, 0, (struct sockaddr *)&kernel, sizeof(kernel));
        assert(sent == (ssize_t)offset);
        union {
            struct nlmsghdr hdr;
            uint8_t bytes[256];
        } reply;
        ssize_t n = recv(fd, reply.bytes, sizeof(reply.bytes), 0);
        assert(n >= (ssize_t)(NLMSG_HDRLEN + sizeof(struct nlmsgerr)));
        assert(reply.hdr.nlmsg_type == NLMSG_ERROR && reply.hdr.nlmsg_seq == msg.hdr.nlmsg_seq);
        struct nlmsgerr err;
        memcpy(&err, reply.bytes + NLMSG_HDRLEN, sizeof(err));
        assert(err.error == 0);
    }
    close(fd);
    return 0;
}
