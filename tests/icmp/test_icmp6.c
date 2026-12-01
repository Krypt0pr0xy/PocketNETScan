// Host test of app/src/main/cpp/icmp6.c with real ICMPv6 in the isolated test network of netns.sh.
#include <arpa/inet.h>
#include <net/if.h>
#include <stdio.h>
#include <string.h>
#include "../../app/src/main/cpp/icmp.h"

static int fails = 0;
static const char *names[] = {"OK", "TTL_EXCEEDED", "UNREACH", "TIMEOUT", "FRAG_NEEDED", "TOO_BIG_LOCAL", "ERROR"};

static void a6(const char *s, uint8_t *o) { inet_pton(AF_INET6, s, o); }
static int is(const uint8_t *a, const char *s) { uint8_t b[16]; a6(s, b); return memcmp(a, b, 16) == 0; }

static void check(const char *what, int cond, struct icmp6_result *r) {
    char t[64]; inet_ntop(AF_INET6, r->from, t, sizeof(t));
    printf("%-44s %s  status=%s rtt=%d us from=%s code=%d mtu=%d hops=%d\n", what, cond ? "ok  " : "FAIL",
           names[r->status], r->rtt_us, t, r->code, r->mtu, r->hops);
    if (!cond) fails++;
}

int main(void) {
    struct icmp6_result r;
    uint8_t lo[16], srv[16], far[16], none[16], all[16];
    a6("::1", lo); a6("2001:db8:2::2", srv); a6("2001:db8:3::1", far); a6("2001:db8:1::77", none); a6("ff02::1", all);

    icmp6_probe(lo, 0, 0, 56, 0, 1000, 1, 0, 0, &r);
    check("echo ::1", r.status == PNS_OK && is(r.from, "::1") && r.hops == 64, &r);

    icmp6_probe(srv, 0, 0, 56, 0, 3000, 100, 0, 0, &r);   // warm-up: neighbour discovery in the fresh network
    icmp6_probe(srv, 0, 0, 56, 0, 1000, 2, 0, 0, &r);
    check("echo server behind router (hops 63)", r.status == PNS_OK && is(r.from, "2001:db8:2::2") && r.hops == 63, &r);

    icmp6_probe(srv, 0, 1, 56, 0, 1000, 3, 0, 0, &r);
    check("hop limit 1 -> router: time exceeded", r.status == PNS_TTL_EXCEEDED && is(r.from, "2001:db8:1::1"), &r);

    icmp6_probe(srv, 0, 0, 1400 - 48, 1, 1000, 4, 0, 0, &r);
    check("1400 bytes -> fits path MTU", r.status == PNS_OK, &r);

    icmp6_probe(srv, 0, 0, 1401 - 48, 1, 1000, 5, 0, 0, &r);
    check("1401 bytes -> packet too big, MTU 1400", r.status == PNS_FRAG_NEEDED && r.mtu == 1400 && is(r.from, "2001:db8:1::1"), &r);

    icmp6_probe(srv, 0, 0, 2000, 1, 1000, 6, 0, 0, &r);
    check("2048 bytes -> too big for own link", r.status == PNS_TOO_BIG_LOCAL, &r);

    icmp6_probe(far, 0, 0, 56, 0, 1000, 7, 0, 0, &r);
    check("no route at router -> unreachable", r.status == PNS_UNREACH && is(r.from, "2001:db8:1::1"), &r);

    icmp6_probe(none, 0, 0, 56, 0, 1500, 8, 0, 0, &r);
    check("nobody at 2001:db8:1::77 -> no answer", r.status == PNS_TIMEOUT || r.status == PNS_UNREACH, &r);

    uint8_t out[64 * 20];
    int n = icmp6_sweep(all, if_nametoindex("c0"), 800, 0, 0, out, 64);
    int router = 0;
    for (int i = 0; i < n; i++) {
        char t[64]; inet_ntop(AF_INET6, out + i * 20, t, sizeof(t));
        printf("    ff02::1 answer: %s\n", t);
        if (strncmp(t, "fe80:", 5) == 0) router++;
    }
    printf("%-44s %s  %d answers\n", "sweep ff02::1 on c0 finds the router", n >= 1 && router >= 1 ? "ok  " : "FAIL", n);
    if (!(n >= 1 && router >= 1)) fails++;

    printf(fails ? "icmp6: %d FAILED\n" : "icmp6: all passed\n", fails);
    return fails ? 1 : 0;
}
