"""Switches off TX checksum offload on the given interfaces (like `ethtool -K <if> tx off`).

veth leaves UDP/TCP checksums unfinished for the peer; a real network card always sends finished
ones. Without this the own stack would (rightly) drop the packets.
"""
import ctypes, fcntl, socket, struct, sys

s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
for name in sys.argv[1:]:
    buf = ctypes.create_string_buffer(struct.pack("II", 0x17, 0), 8)   # ETHTOOL_STXCSUM, off
    fcntl.ioctl(s.fileno(), 0x8946, struct.pack("16sP", name.encode(), ctypes.addressof(buf)))   # SIOCETHTOOL
