"""Services of the stack test network (see netlab.sh). Own minimal implementations, no downloads.

stdin/stdout carry Ethernet frames of interface argv[1] as [2-byte length][frame].
Interface argv[2] (10.7.0.1) offers DHCP, DNS, HTTP (8080), a sink (8081: returns the SHA-256 of
everything received) and a source (8082: sends 5 MB of a fixed pattern), and sends LLDP.
IPv6: router advertisements (M+O flags), DHCPv6 (2001:db8:7::100), DNS, HTTP/sink/source on 2001:db8:7::1
and a sink on 2001:db8:8::2 (server namespace, behind the MTU 1400 link).
"""
import hashlib, os, select, socket, struct, sys, threading, time

PHONE, LAN = sys.argv[1], sys.argv[2]
SRV = "10.7.0.1"
def log(*a): print(*a, file=sys.stderr, flush=True)

def ip4(s): return socket.inet_aton(s)

# ---------- DHCP ----------
def dhcp():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_BINDTODEVICE, LAN.encode())
    s.bind(("0.0.0.0", 67))
    while True:
        d, _ = s.recvfrom(2048)
        if len(d) < 240 or d[236:240] != b"\x63\x82\x53\x63": continue
        opts, p = {}, 240
        while p < len(d) and d[p] != 255:
            if d[p] == 0: p += 1; continue
            opts[d[p]] = d[p + 2:p + 2 + d[p + 1]]; p += 2 + d[p + 1]
        t = opts.get(53, b"\x00")[0]
        rt = {1: 2, 3: 5}.get(t)
        if not rt: continue
        r = bytearray(240)
        r[0], r[1], r[2] = 2, 1, 6
        r[4:8] = d[4:8]; r[10:12] = d[10:12]
        r[16:20] = ip4("10.7.0.100"); r[20:24] = ip4(SRV); r[28:44] = d[28:44]
        r[236:240] = b"\x63\x82\x53\x63"
        o = bytes([53, 1, rt]) + bytes([54, 4]) + ip4(SRV) + bytes([1, 4]) + ip4("255.255.255.0") + bytes([3, 4]) + ip4(SRV) \
            + bytes([6, 4]) + ip4(SRV) + bytes([51, 4]) + struct.pack(">I", 600) + bytes([15, 3]) + b"lab" + bytes([255])
        s.sendto(bytes(r) + o, ("255.255.255.255", 68))
        log("dhcp: answered", t)

# ---------- DNS ----------
NAMES = {"lab.test": SRV, "srv.lab.test": "10.8.0.2"}
NAMES6 = {"lab.test": "2001:db8:7::1", "v6.lab.test": "2001:db8:8::2"}
def dns(fam=socket.AF_INET, addr=SRV):
    s = socket.socket(fam, socket.SOCK_DGRAM)
    s.bind((addr, 53))
    while True:
        d, a = s.recvfrom(1024)
        p, labels = 12, []
        while d[p]: labels.append(d[p + 1:p + 1 + d[p]].decode()); p += 1 + d[p]
        qend = p + 5
        qtype = struct.unpack(">H", d[p + 1:p + 3])[0]
        name = ".".join(labels)
        ip = (NAMES6 if qtype == 28 else NAMES if qtype == 1 else {}).get(name)
        known = name in NAMES or name in NAMES6
        hdr = d[:2] + (b"\x85\x80" if known else b"\x85\x83") + b"\x00\x01" + (b"\x00\x01" if ip else b"\x00\x00") + b"\x00\x00\x00\x00"
        rd = (socket.inet_pton(socket.AF_INET6, ip) if qtype == 28 else ip4(ip)) if ip else b""
        ans = (b"\xc0\x0c" + struct.pack(">HHIH", qtype, 1, 60, len(rd)) + rd) if ip else b""
        s.sendto(hdr + d[12:qend] + ans, a)

def dns6(): dns(socket.AF_INET6, "2001:db8:7::1")

# ---------- DHCPv6 (stateful: address 2001:db8:7::100, DNS) ----------
def dhcp6():
    idx = socket.if_nametoindex(LAN)
    s = socket.socket(socket.AF_INET6, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("::", 547))
    s.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_JOIN_GROUP, socket.inet_pton(socket.AF_INET6, "ff02::1:2") + struct.pack("@I", idx))
    m = socket.socket(socket.AF_PACKET, socket.SOCK_RAW); m.bind((LAN, 0)); sid = b"\x00\x03\x00\x01" + m.getsockname()[4]; m.close()
    def opt(c, b): return struct.pack(">HH", c, len(b)) + b
    while True:
        d, a = s.recvfrom(2048)
        if len(d) < 4: continue
        opts, p = {}, 4
        while p + 4 <= len(d):
            c, n = struct.unpack(">HH", d[p:p + 4]); opts[c] = d[p + 4:p + 4 + n]; p += 4 + n
        rt = {1: 2, 3: 7, 5: 7, 11: 7}.get(d[0])
        if not rt or 1 not in opts: continue
        body = opt(1, opts[1]) + opt(2, sid) + opt(23, socket.inet_pton(socket.AF_INET6, "2001:db8:7::1"))
        if d[0] != 11 and 3 in opts:
            body += opt(3, opts[3][:4] + struct.pack(">II", 1800, 2880)
                        + opt(5, socket.inet_pton(socket.AF_INET6, "2001:db8:7::100") + struct.pack(">II", 3600, 7200)))
        s.sendto(bytes([rt]) + d[1:4] + body, a)
        log("dhcp6: answered", d[0])

# ---------- TCP services ----------
PAGE = b"<html><head><title>Lab Switch</title></head><body>ok</body></html>"
def serve(port, handler, addr=SRV, netns=None):
    def run():
        if netns:   # this thread only: the listening socket lives in the server namespace
            with open("/run/netns/" + netns) as f: os.setns(f.fileno(), os.CLONE_NEWNET)
        fam = socket.AF_INET6 if ":" in addr else socket.AF_INET
        s = socket.socket(fam); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); s.bind((addr, port)); s.listen(8)
        while True:
            c, _ = s.accept()
            threading.Thread(target=lambda: (handler(c), c.close()), daemon=True).start()
    threading.Thread(target=run, daemon=True).start()

def http(c):
    c.recv(4096)
    c.sendall(b"HTTP/1.1 200 OK\r\nServer: LabHTTP/1.0\r\nContent-Type: text/html\r\nContent-Length: %d\r\nConnection: close\r\n\r\n" % len(PAGE) + PAGE)

def sink(c):
    h, n = hashlib.sha256(), 0
    while True:
        b = c.recv(65536)
        if not b: break
        h.update(b); n += len(b)
    c.sendall(h.hexdigest().encode())
    log("sink: received", n)

def source(c):
    block = bytes(range(256)) * 256
    for _ in range(80): c.sendall(block)   # 80 * 64 KiB = 5 MiB
    c.shutdown(socket.SHUT_WR)

# ---------- LLDP ----------
def lldp():
    s = socket.socket(socket.AF_PACKET, socket.SOCK_RAW); s.bind((LAN, 0))
    m = s.getsockname()[4]   # MAC of the interface (/sys is not remounted in the namespace)
    def tlv(t, v): return struct.pack(">H", (t << 9) | len(v)) + v
    body = tlv(1, b"\x04" + m) + tlv(2, b"\x05" + b"ge-0/0/12") + tlv(3, b"\x00\x78") + tlv(5, b"lab-switch") \
        + tlv(127, b"\x00\x80\xc2\x01\x00\x2a") + tlv(0, b"")
    frame = bytes.fromhex("0180c200000e") + m + b"\x88\xcc" + body
    while True:
        s.send(frame); time.sleep(0.5)

# ---------- IPv6 router advertisements (Linux routes, but only radvd would advertise) ----------
def ra():
    idx = socket.if_nametoindex(LAN)
    s = socket.socket(socket.AF_INET6, socket.SOCK_RAW, socket.IPPROTO_ICMPV6)   # kernel computes the checksum
    s.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_MULTICAST_HOPS, 255)
    s.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_MULTICAST_IF, idx)
    m = socket.socket(socket.AF_PACKET, socket.SOCK_RAW); m.bind((LAN, 0)); mac = m.getsockname()[4]; m.close()
    msg = struct.pack(">BBHBBHII", 134, 0, 0, 64, 0xC0, 1800, 0, 0) \
        + struct.pack(">BB", 1, 1) + mac \
        + struct.pack(">BBHI", 5, 1, 0, 1500) \
        + struct.pack(">BBBBIII", 3, 4, 64, 0xC0, 86400, 14400, 0) + socket.inet_pton(socket.AF_INET6, "2001:db8:7::") \
        + struct.pack(">BBHI", 25, 3, 0, 1800) + socket.inet_pton(socket.AF_INET6, "2001:db8:7::1")
    while True:
        try: s.sendto(msg, ("ff02::1", 0, 0, idx))
        except OSError as e: log("ra:", e)
        time.sleep(0.5)

# ---------- bridge: phone side <-> stdin/stdout ----------
def bridge():
    s = socket.socket(socket.AF_PACKET, socket.SOCK_RAW, socket.htons(3)); s.bind((PHONE, 0))
    out = sys.stdout.buffer
    def from_jvm():
        inp = sys.stdin.buffer
        while True:
            h = inp.read(2)
            if len(h) < 2: os._exit(0)
            n = struct.unpack(">H", h)[0]
            s.send(inp.read(n))
    threading.Thread(target=from_jvm, daemon=True).start()
    while True:
        f, addr = s.recvfrom(65535)
        if addr[2] == socket.PACKET_OUTGOING: continue
        out.write(struct.pack(">H", len(f)) + f); out.flush()

for t in (dhcp, dns, dns6, dhcp6, lldp, ra):
    threading.Thread(target=t, daemon=True).start()
for a in (SRV, "2001:db8:7::1"):
    serve(8080, http, a); serve(8081, sink, a); serve(8082, source, a)
serve(8081, sink, "2001:db8:8::2", "srv")
log("lab ready")
bridge()
