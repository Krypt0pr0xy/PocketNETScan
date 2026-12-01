#!/bin/bash
# Builds a private test network and runs the command given as arguments in it.
# Uses new user/network/mount namespaces (unshare -Urnm): nothing on the machine is changed.
#   this host 10.1.0.2 --(MTU 1500)-- router 10.1.0.1 / 10.2.0.1 --(MTU 1400)-- server 10.2.0.2
#   IPv6:     2001:db8:1::2           router 2001:db8:1::1 / 2001:db8:2::1      server 2001:db8:2::2
# The router has no route to 10.3.0.0/16 and 2001:db8:3::/48 (-> "net unreachable").
exec unshare -Urnm --propagation private bash -c '
set -e
mkdir -p /run/netns 2>/dev/null || true
mount -t tmpfs none /run/netns
ip netns add rtr; ip netns add srv
nodad="sysctl -qw net.ipv6.conf.all.accept_dad=0 net.ipv6.conf.default.accept_dad=0"
$nodad; ip netns exec rtr $nodad; ip netns exec srv $nodad
ip link set lo up
ip link add c0 type veth peer name r0 netns rtr
ip netns exec rtr ip link add r1 type veth peer name s0 netns srv
ip addr add 10.1.0.2/24 dev c0; ip -6 addr add 2001:db8:1::2/64 dev c0 nodad; ip link set c0 up
ip route add default via 10.1.0.1; ip -6 route add default via 2001:db8:1::1
ip netns exec rtr sh -c "ip link set lo up; ip addr add 10.1.0.1/24 dev r0; ip addr add 10.2.0.1/24 dev r1
  ip -6 addr add 2001:db8:1::1/64 dev r0 nodad; ip -6 addr add 2001:db8:2::1/64 dev r1 nodad
  ip link set r0 up; ip link set r1 mtu 1400 up
  sysctl -qw net.ipv4.ip_forward=1 net.ipv6.conf.all.forwarding=1 net.ipv6.icmp.ratelimit=0"
ip netns exec srv sh -c "ip link set lo up; ip addr add 10.2.0.2/24 dev s0; ip -6 addr add 2001:db8:2::2/64 dev s0 nodad
  ip link set s0 mtu 1400 up; ip route add default via 10.2.0.1; ip -6 route add default via 2001:db8:2::1"
sysctl -qw net.ipv4.ping_group_range="0 0"   # allow ping sockets (IPv4 and IPv6) in this namespace
sleep 0.3
"$@"
' netns "$@"
