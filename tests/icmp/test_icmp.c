// Host test of app/src/main/cpp/icmp.c with real ICMP in an isolated test network.
// Run through tests/run_all.sh (no root and no change to the system needed).
#include <arpa/inet.h>
#include <stdio.h>
#include <stdlib.h>
#include "../../app/src/main/cpp/icmp.h"

static int fails = 0;
static const char *names[] = {"OK", "TTL_EXCEEDED", "UNREACH", "TIMEOUT", "FRAG_NEEDED", "TOO_BIG_LOCAL", "ERROR"};

static uint32_t ip(const char *s) { return ntohl(inet_addr(s)); }
static const char *fmt(uint32_t a) { struct in_addr x = { htonl(a) }; return inet_ntoa(x); }

static void check(const char *what, int cond, struct icmp_result *r) {
    printf("%-40s %s  status=%s rtt=%d us from=%s code=%d mtu=%d ttl=%d\n", what, cond ? "ok  " : "FAIL",
           names[r->status], r->rtt_us, fmt(r->from), r->code, r->mtu, r->ttl);
    if (!cond) fails++;
}

// Runs inside the test network built by tests/icmp/netns.sh:
//   this host 10.1.0.2 --(MTU 1500)-- router 10.1.0.1 / 10.2.0.1 --(MTU 1400)-- server 10.2.0.2
int main(void) {
    struct icmp_result r;
    uint32_t srv = ip("10.2.0.2"), rtr = ip("10.1.0.1");

    icmp_probe(ip("127.0.0.1"), 0, 56, 0, 1000, 1, 0, 0, &r);
    check("echo 127.0.0.1", r.status == PNS_OK && r.from == ip("127.0.0.1") && r.ttl == 64, &r);

    icmp_probe(srv, 0, 56, 0, 1000, 2, 0, 0, &r);
    check("echo server behind router (ttl 63)", r.status == PNS_OK && r.from == srv && r.ttl == 63, &r);

    icmp_probe(srv, 1, 56, 0, 1000, 3, 0, 0, &r);
    check("ttl 1 -> router: time exceeded", r.status == PNS_TTL_EXCEEDED && r.from == rtr, &r);

    icmp_probe(srv, 2, 56, 0, 1000, 4, 0, 0, &r);
    check("ttl 2 -> server answers", r.status == PNS_OK && r.from == srv, &r);

    icmp_probe(srv, 0, 1400 - 28, 1, 1000, 5, 0, 0, &r);
    check("DF 1400 bytes -> fits path MTU", r.status == PNS_OK, &r);

    icmp_probe(srv, 0, 1401 - 28, 1, 1000, 6, 0, 0, &r);
    check("DF 1401 bytes -> frag needed, MTU 1400", r.status == PNS_FRAG_NEEDED && r.mtu == 1400 && r.from == rtr, &r);

    icmp_probe(srv, 0, 2000, 1, 1000, 7, 0, 0, &r);
    check("DF 2028 bytes -> too big for own link", r.status == PNS_TOO_BIG_LOCAL, &r);

    icmp_probe(srv, 0, 2000, 0, 1000, 8, 0, 0, &r);
    check("2028 bytes without DF -> fragmented, answer", r.status == PNS_OK, &r);

    icmp_probe(ip("10.3.0.1"), 0, 56, 0, 1000, 9, 0, 0, &r);
    check("no route at router -> net unreachable", r.status == PNS_UNREACH && r.from == rtr && r.code == 0, &r);

    icmp_probe(ip("10.1.0.77"), 0, 56, 0, 600, 10, 0, 0, &r);
    check("nobody at 10.1.0.77 -> timeout", r.status == PNS_TIMEOUT, &r);

    printf(fails ? "icmp: %d FAILED\n" : "icmp: all passed\n", fails);
    return fails ? 1 : 0;
}
