#!/bin/bash
# Test network for the own stack (StackKernelTest). Runs in new user/network/mount namespaces
# (unshare -Urnm): nothing on the machine changes. Frames of the "phone side" go over stdin/stdout.
#
#   own stack (JUnit) ==stdin/stdout== lab.py == v0 --veth-- v1 10.7.0.1/24 (Linux: router, DHCP, DNS, HTTP, LLDP)
#                                                                 r1 10.8.0.1 --veth MTU 1400-- s0 10.8.0.2 (server namespace)
# No route to 10.9.0.0/16 (-> "net unreachable").
# IPv6: v1 2001:db8:7::1/64 (router advertisements from lab.py), r1 2001:db8:8::1 -- s0 2001:db8:8::2; no route to 2001:db8:9::/48.
DIR="$(cd "$(dirname "$0")" && pwd)"
exec unshare -Urnm --propagation private bash -c '
set -e
mkdir -p /run/netns 2>/dev/null || true
mount -t tmpfs none /run/netns
sysctl -qw net.ipv6.conf.all.accept_dad=0 net.ipv6.conf.default.accept_dad=0
ip link set lo up
ip netns add srv
ip netns exec srv sysctl -qw net.ipv6.conf.all.accept_dad=0 net.ipv6.conf.default.accept_dad=0
ip link add v0 type veth peer name v1
ip link set v0 up
ip link set v1 up
ip addr add 10.7.0.1/24 dev v1
ip -6 addr add 2001:db8:7::1/64 dev v1 nodad
ip link add r1 type veth peer name s0 netns srv
ip addr add 10.8.0.1/24 dev r1
ip -6 addr add 2001:db8:8::1/64 dev r1 nodad
ip link set r1 mtu 1400 up
ip netns exec srv sh -c "ip link set lo up; ip addr add 10.8.0.2/24 dev s0; ip link set s0 mtu 1400 up; ip route add default via 10.8.0.1; ip -6 addr add 2001:db8:8::2/64 dev s0 nodad; ip -6 route add default via 2001:db8:8::1"
python3 -I "$(dirname "$0")/nocsum.py" v0 v1 r1
ip netns exec srv python3 -I "$(dirname "$0")/nocsum.py" s0
sysctl -qw net.ipv4.ip_forward=1
sysctl -qw net.ipv4.conf.all.send_redirects=0
sysctl -qw net.ipv6.conf.all.forwarding=1 net.ipv6.icmp.ratelimit=0
exec python3 -I "$0" v0 v1
' "$DIR/lab.py"
