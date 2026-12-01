// ICMPv6 echo over an unprivileged ping socket (SOCK_DGRAM/IPPROTO_ICMPV6), like icmp.c for IPv4.
// Router errors (time exceeded, unreachable, packet too big) come from the error queue (IPV6_RECVERR).
#define _GNU_SOURCE
#include "icmp.h"

#include <errno.h>
#include <time.h>
#include <linux/errqueue.h>
#include <netinet/in.h>
#include <netinet/icmp6.h>
#include <poll.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

#ifdef __ANDROID__
#include <android/multinetwork.h>
#endif

#ifndef IPV6_PMTUDISC_PROBE
#define IPV6_PMTUDISC_PROBE 3
#endif

static long long now6_us(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (long long)ts.tv_sec * 1000000LL + ts.tv_nsec / 1000;
}

static int open6(uint64_t net_handle, int use_net, int *err) {
    int fd = socket(AF_INET6, SOCK_DGRAM, IPPROTO_ICMPV6);
    if (fd < 0) { *err = errno; return -1; }
#ifdef __ANDROID__
    if (use_net && android_setsocknetwork((net_handle_t)net_handle, fd) != 0) { *err = errno; close(fd); return -1; }
#else
    (void)net_handle; (void)use_net;
#endif
    int on = 1;
    setsockopt(fd, IPPROTO_IPV6, IPV6_RECVERR, &on, sizeof(on));
    setsockopt(fd, IPPROTO_IPV6, IPV6_RECVHOPLIMIT, &on, sizeof(on));
    return fd;
}

static int send6(int fd, const uint8_t *dst, uint32_t scope, int payload, int seq) {
    unsigned char pkt[8 + ICMP_MAX_PAYLOAD];
    memset(pkt, 0, 8);
    pkt[0] = ICMP6_ECHO_REQUEST;
    pkt[6] = (unsigned char)(seq >> 8);
    pkt[7] = (unsigned char)seq;
    for (int i = 0; i < payload; i++) pkt[8 + i] = (unsigned char)(0x20 + i % 64);
    struct sockaddr_in6 to;
    memset(&to, 0, sizeof(to));
    to.sin6_family = AF_INET6;
    memcpy(&to.sin6_addr, dst, 16);
    to.sin6_scope_id = scope;
    return (int)sendto(fd, pkt, 8 + payload, 0, (struct sockaddr *)&to, sizeof(to));
}

static int seq6(const unsigned char *icmp, int len) { return len >= 8 ? (icmp[6] << 8) | icmp[7] : -1; }

void icmp6_probe(const uint8_t *dst, uint32_t scope, int hops, int payload, int df, int timeout_ms, int seq,
                 uint64_t net_handle, int use_net, struct icmp6_result *r) {
    memset(r, 0, sizeof(*r));
    r->status = PNS_ERROR;
    if (payload < 0) payload = 0;
    if (payload > ICMP_MAX_PAYLOAD) payload = ICMP_MAX_PAYLOAD;
    int fd = open6(net_handle, use_net, &r->code);
    if (fd < 0) return;
    if (hops > 0) {
        setsockopt(fd, IPPROTO_IPV6, IPV6_UNICAST_HOPS, &hops, sizeof(hops));
        setsockopt(fd, IPPROTO_IPV6, IPV6_MULTICAST_HOPS, &hops, sizeof(hops));
    }
    // IPv6 routers never fragment; PROBE = do not fragment locally and ignore the cached path MTU
    int pmtu = df ? IPV6_PMTUDISC_PROBE : IPV6_PMTUDISC_DONT;
    setsockopt(fd, IPPROTO_IPV6, IPV6_MTU_DISCOVER, &pmtu, sizeof(pmtu));
    if (df) { int on = 1; setsockopt(fd, IPPROTO_IPV6, IPV6_DONTFRAG, &on, sizeof(on)); }

    long long t0 = now6_us();
    if (send6(fd, dst, scope, payload, seq) < 0) {
        r->code = errno;
        if (errno == EMSGSIZE) r->status = PNS_TOO_BIG_LOCAL;
        close(fd);
        return;
    }
    unsigned char buf[8 + ICMP_MAX_PAYLOAD + 64];
    unsigned char ctl[512];
    for (;;) {
        int left = timeout_ms - (int)((now6_us() - t0) / 1000);
        if (left <= 0) { r->status = PNS_TIMEOUT; break; }
        struct pollfd pfd = { fd, POLLIN, 0 };
        int pr = poll(&pfd, 1, left);
        if (pr == 0) { r->status = PNS_TIMEOUT; break; }
        if (pr < 0) { if (errno == EINTR) continue; r->code = errno; break; }

        struct sockaddr_in6 from;
        struct iovec iov = { buf, sizeof(buf) };
        struct msghdr msg;
        memset(&msg, 0, sizeof(msg));
        msg.msg_name = &from;
        msg.msg_namelen = sizeof(from);
        msg.msg_iov = &iov;
        msg.msg_iovlen = 1;
        msg.msg_control = ctl;
        msg.msg_controllen = sizeof(ctl);

        if (pfd.revents & POLLERR) {
            int n = (int)recvmsg(fd, &msg, MSG_ERRQUEUE | MSG_DONTWAIT);
            if (n < 0) continue;
            if (seq6(buf, n) != (seq & 0xffff)) continue;
            for (struct cmsghdr *c = CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c)) {
                if (c->cmsg_level != IPPROTO_IPV6 || c->cmsg_type != IPV6_RECVERR) continue;
                struct sock_extended_err *ee = (struct sock_extended_err *)CMSG_DATA(c);
                struct sockaddr_in6 *off = (struct sockaddr_in6 *)SO_EE_OFFENDER(ee);
                r->rtt_us = (int)(now6_us() - t0);
                if (off->sin6_family == AF_INET6) memcpy(r->from, &off->sin6_addr, 16);
                r->code = ee->ee_code;
                if (ee->ee_origin == SO_EE_ORIGIN_ICMP6) {
                    if (ee->ee_type == ICMP6_TIME_EXCEEDED) r->status = PNS_TTL_EXCEEDED;
                    else if (ee->ee_type == ICMP6_PACKET_TOO_BIG) { r->status = PNS_FRAG_NEEDED; r->mtu = (int)ee->ee_info; }
                    else r->status = PNS_UNREACH;
                } else if (ee->ee_origin == SO_EE_ORIGIN_LOCAL && ee->ee_errno == EMSGSIZE) {
                    r->status = PNS_TOO_BIG_LOCAL;
                    r->mtu = (int)ee->ee_info;
                } else {
                    r->status = (ee->ee_errno == EHOSTUNREACH || ee->ee_errno == ENETUNREACH) ? PNS_UNREACH : PNS_ERROR;
                    r->code = (int)ee->ee_errno;
                }
                close(fd);
                return;
            }
            continue;
        }
        int n = (int)recvmsg(fd, &msg, MSG_DONTWAIT);
        if (n < 0) continue;
        if (n < 8 || buf[0] != ICMP6_ECHO_REPLY || seq6(buf, n) != (seq & 0xffff)) continue;
        r->status = PNS_OK;
        r->rtt_us = (int)(now6_us() - t0);
        memcpy(r->from, &from.sin6_addr, 16);
        for (struct cmsghdr *c = CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c))
            if (c->cmsg_level == IPPROTO_IPV6 && c->cmsg_type == IPV6_HOPLIMIT) r->hops = *(int *)CMSG_DATA(c);
        break;
    }
    close(fd);
}

int icmp6_sweep(const uint8_t *dst, uint32_t scope, int timeout_ms, uint64_t net_handle, int use_net, uint8_t *out, int max) {
    int err = 0;
    int fd = open6(net_handle, use_net, &err);
    if (fd < 0) return -err;
    int hops = 1;
    setsockopt(fd, IPPROTO_IPV6, IPV6_MULTICAST_HOPS, &hops, sizeof(hops));
    int loop = 1;
    setsockopt(fd, IPPROTO_IPV6, IPV6_MULTICAST_LOOP, &loop, sizeof(loop));
    if (scope) setsockopt(fd, IPPROTO_IPV6, IPV6_MULTICAST_IF, &scope, sizeof(scope));
    int seq = (int)(now6_us() & 0x7fff);
    long long t0 = now6_us();
    if (send6(fd, dst, scope, 16, seq) < 0) { err = errno; close(fd); return -err; }
    int count = 0;
    unsigned char buf[2048];
    for (;;) {
        int left = timeout_ms - (int)((now6_us() - t0) / 1000);
        if (left <= 0 || count >= max) break;
        struct pollfd pfd = { fd, POLLIN, 0 };
        int pr = poll(&pfd, 1, left);
        if (pr == 0) break;
        if (pr < 0) { if (errno == EINTR) continue; break; }
        if (pfd.revents & POLLERR) { char eb[256]; recv(fd, eb, sizeof(eb), MSG_ERRQUEUE | MSG_DONTWAIT); continue; }
        struct sockaddr_in6 from;
        socklen_t fl = sizeof(from);
        int n = (int)recvfrom(fd, buf, sizeof(buf), MSG_DONTWAIT, (struct sockaddr *)&from, &fl);
        if (n < 8 || buf[0] != ICMP6_ECHO_REPLY || seq6(buf, n) != (seq & 0xffff)) continue;
        int dup = 0;
        for (int i = 0; i < count; i++) if (memcmp(out + i * 20, &from.sin6_addr, 16) == 0) dup = 1;
        if (dup) continue;
        uint8_t *rec = out + count * 20;
        memcpy(rec, &from.sin6_addr, 16);
        int us = (int)(now6_us() - t0);
        rec[16] = (uint8_t)(us >> 24); rec[17] = (uint8_t)(us >> 16); rec[18] = (uint8_t)(us >> 8); rec[19] = (uint8_t)us;
        count++;
    }
    close(fd);
    return count;
}
