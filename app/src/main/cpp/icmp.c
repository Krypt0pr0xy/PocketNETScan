// ICMP echo over an unprivileged "ping socket" (SOCK_DGRAM/IPPROTO_ICMP), no root needed.
// Errors from routers (TTL exceeded, unreachable, fragmentation needed) arrive only in the
// socket's error queue (IP_RECVERR + recvmsg MSG_ERRQUEUE), which Java cannot read: that is
// why ping, traceroute and the MTU test live here. Plain C, also built on the PC for tests.
#include "icmp.h"

#include <errno.h>
#include <time.h>  // before linux/errqueue.h, which needs struct timespec
#include <linux/errqueue.h>
#include <netinet/in.h>
#include <netinet/ip_icmp.h>
#include <poll.h>
#include <string.h>
#include <sys/socket.h>
#include <unistd.h>

#ifdef __ANDROID__
#include <android/multinetwork.h>
#endif

static long long now_us(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (long long)ts.tv_sec * 1000000LL + ts.tv_nsec / 1000;
}

static unsigned short checksum(const unsigned char *p, int n) {
    unsigned long sum = 0;
    for (; n > 1; n -= 2, p += 2) sum += (p[0] << 8) | p[1];
    if (n) sum += p[0] << 8;
    while (sum >> 16) sum = (sum & 0xffff) + (sum >> 16);
    return (unsigned short)~sum;
}

static int seq_of(const unsigned char *icmp, int len) {
    return len >= 8 ? (icmp[6] << 8) | icmp[7] : -1;
}

void icmp_probe(uint32_t dst, int ttl, int payload, int df, int timeout_ms, int seq,
                uint64_t net_handle, int use_net, struct icmp_result *r) {
    memset(r, 0, sizeof(*r));
    r->status = PNS_ERROR;
    if (payload < 0) payload = 0;
    if (payload > ICMP_MAX_PAYLOAD) payload = ICMP_MAX_PAYLOAD;

    int fd = socket(AF_INET, SOCK_DGRAM, IPPROTO_ICMP);
    if (fd < 0) { r->code = errno; return; }
#ifdef __ANDROID__
    if (use_net && android_setsocknetwork((net_handle_t)net_handle, fd) != 0) { r->code = errno; close(fd); return; }
#else
    (void)net_handle; (void)use_net;
#endif
    int on = 1;
    setsockopt(fd, IPPROTO_IP, IP_RECVERR, &on, sizeof(on));
    setsockopt(fd, IPPROTO_IP, IP_RECVTTL, &on, sizeof(on));
    if (ttl > 0) setsockopt(fd, IPPROTO_IP, IP_TTL, &ttl, sizeof(ttl));
    // PROBE: set DF but ignore the cached path MTU, so the MTU test really asks the path
    int pmtu = df ? IP_PMTUDISC_PROBE : IP_PMTUDISC_DONT;
    setsockopt(fd, IPPROTO_IP, IP_MTU_DISCOVER, &pmtu, sizeof(pmtu));

    unsigned char pkt[8 + ICMP_MAX_PAYLOAD];  // on the stack: probes run in parallel threads
    unsigned char *p = pkt;
    memset(p, 0, 8);
    p[0] = ICMP_ECHO;
    p[6] = (unsigned char)(seq >> 8);
    p[7] = (unsigned char)seq;
    for (int i = 0; i < payload; i++) p[8 + i] = (unsigned char)(0x20 + i % 64);
    unsigned short ck = checksum(p, 8 + payload);  // the kernel recomputes it, harmless
    p[2] = (unsigned char)(ck >> 8);
    p[3] = (unsigned char)ck;

    struct sockaddr_in to;
    memset(&to, 0, sizeof(to));
    to.sin_family = AF_INET;
    to.sin_addr.s_addr = htonl(dst);

    long long t0 = now_us();
    if (sendto(fd, p, 8 + payload, 0, (struct sockaddr *)&to, sizeof(to)) < 0) {
        r->code = errno;
        if (errno == EMSGSIZE) r->status = PNS_TOO_BIG_LOCAL;
        close(fd);
        return;
    }

    unsigned char buf[8 + ICMP_MAX_PAYLOAD + 64];
    unsigned char ctl[512];
    for (;;) {
        int left = timeout_ms - (int)((now_us() - t0) / 1000);
        if (left <= 0) { r->status = PNS_TIMEOUT; break; }
        struct pollfd pfd = { fd, POLLIN, 0 };
        int pr = poll(&pfd, 1, left);
        if (pr == 0) { r->status = PNS_TIMEOUT; break; }
        if (pr < 0) { if (errno == EINTR) continue; r->code = errno; break; }

        struct sockaddr_in from;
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
            int n = recvmsg(fd, &msg, MSG_ERRQUEUE | MSG_DONTWAIT);
            if (n < 0) continue;
            if (seq_of(buf, n) != (seq & 0xffff)) continue;  // error for an older probe
            for (struct cmsghdr *c = CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c)) {
                if (c->cmsg_level != IPPROTO_IP || c->cmsg_type != IP_RECVERR) continue;
                struct sock_extended_err *ee = (struct sock_extended_err *)CMSG_DATA(c);
                struct sockaddr_in *off = (struct sockaddr_in *)SO_EE_OFFENDER(ee);
                r->rtt_us = (int)(now_us() - t0);
                r->from = off->sin_family == AF_INET ? ntohl(off->sin_addr.s_addr) : 0;
                r->code = ee->ee_code;
                if (ee->ee_origin == SO_EE_ORIGIN_ICMP) {
                    if (ee->ee_type == ICMP_TIME_EXCEEDED) r->status = PNS_TTL_EXCEEDED;
                    else if (ee->ee_type == ICMP_DEST_UNREACH && ee->ee_code == ICMP_FRAG_NEEDED) {
                        r->status = PNS_FRAG_NEEDED;
                        r->mtu = (int)ee->ee_info;
                    } else r->status = PNS_UNREACH;
                } else if (ee->ee_origin == SO_EE_ORIGIN_LOCAL && ee->ee_errno == EMSGSIZE) {
                    r->status = PNS_TOO_BIG_LOCAL;
                    r->mtu = (int)ee->ee_info;
                } else {
                    r->status = PNS_ERROR;
                    r->code = (int)ee->ee_errno;
                }
                close(fd);
                return;
            }
            continue;
        }

        int n = recvmsg(fd, &msg, MSG_DONTWAIT);
        if (n < 0) continue;  // an error is pending: the next poll reports POLLERR
        if (n < 8 || buf[0] != ICMP_ECHOREPLY || seq_of(buf, n) != (seq & 0xffff)) continue;
        r->status = PNS_OK;
        r->rtt_us = (int)(now_us() - t0);
        r->from = ntohl(from.sin_addr.s_addr);
        for (struct cmsghdr *c = CMSG_FIRSTHDR(&msg); c; c = CMSG_NXTHDR(&msg, c))
            if (c->cmsg_level == IPPROTO_IP && c->cmsg_type == IP_TTL) r->ttl = *(int *)CMSG_DATA(c);
        break;
    }
    close(fd);
}
