cmake_minimum_required(VERSION 3.22.1)
project(pnsnative C)

# Native network code: ICMP now, the own USB-LAN drivers and IP stack in Phase 4.
add_library(pnsnative SHARED icmp.c icmp6.c jni.c)
target_compile_options(pnsnative PRIVATE -Wall -Wextra -Werror -O2)
target_link_libraries(pnsnative android log)
