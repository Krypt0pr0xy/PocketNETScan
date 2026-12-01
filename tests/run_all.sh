#!/bin/bash
# Tests on the PC that need real sockets outside the JVM. JUnit: ./gradlew :app:testDebugUnitTest
# Usage: tests/run_all.sh
set -e
cd "$(dirname "$0")/.."
OUT=build/tests
mkdir -p $OUT

echo "== icmp: ping, traceroute, MTU (app/src/main/cpp/icmp.c) in a private test network"
gcc -O2 -Wall -Wextra -Werror -o $OUT/test_icmp tests/icmp/test_icmp.c app/src/main/cpp/icmp.c
tests/icmp/netns.sh $OUT/test_icmp

echo "== icmp6: ping, traceroute, MTU, neighbours over IPv6 (app/src/main/cpp/icmp6.c)"
gcc -O2 -Wall -Wextra -Werror -o $OUT/test_icmp6 tests/icmp/test_icmp6.c app/src/main/cpp/icmp6.c
tests/icmp/netns.sh $OUT/test_icmp6

echo "== all host tests passed"
