#pragma once
#include <stdint.h>

#define ICMP_MAX_PAYLOAD 9000

// result status; the numbers are mirrored in Icmp.kt
enum {
    PNS_OK = 0,              // echo reply from the target
    PNS_TTL_EXCEEDED = 1,    // a router on the way (traceroute hop)
    PNS_UNREACH = 2,         // destination/host/port unreachable (code = ICMP code)
    PNS_TIMEOUT = 3,
    PNS_FRAG_NEEDED = 4,  // DF set and a router needs a smaller packet (mtu = next-hop MTU)
    PNS_TOO_BIG_LOCAL = 5,   // larger than the phone's own interface MTU (mtu if known)
    PNS_ERROR = 6,           // socket error (code = errno)
};

struct icmp_result {
    int status;
    int rtt_us;
    uint32_t from;  // IPv4 of the answering host, host byte order
    int code;
    int mtu;
    int ttl;        // TTL of the echo reply (hints at the OS: 64 Linux/macOS, 128 Windows, 255 network gear)
};

// dst in host byte order. net_handle/use_net: Android network to send through (Network.getNetworkHandle()).
void icmp_probe(uint32_t dst, int ttl, int payload, int df, int timeout_ms, int seq,
                uint64_t net_handle, int use_net, struct icmp_result *r);

// ---- IPv6 (ICMPv6 ping socket) ----
struct icmp6_result {
    int status;          // same PNS_* values; PNS_FRAG_NEEDED = "packet too big"
    int rtt_us;
    uint8_t from[16];    // answering host (target or router)
    int code;
    int mtu;
    int hops;            // hop limit of the echo reply
};

// dst: 16 bytes. scope: interface index for link-local/multicast (0 = none). hops 0 = default.
void icmp6_probe(const uint8_t *dst, uint32_t scope, int hops, int payload, int df, int timeout_ms, int seq,
                 uint64_t net_handle, int use_net, struct icmp6_result *r);

// One echo to a (multicast) address, collects every answering host until timeout_ms.
// out: max records of 20 bytes (16 address + 4 rtt_us big endian). Returns the count, < 0 = -errno.
int icmp6_sweep(const uint8_t *dst, uint32_t scope, int timeout_ms, uint64_t net_handle, int use_net, uint8_t *out, int max);
