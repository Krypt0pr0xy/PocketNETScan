package app.pocketnetscan.stack

import app.pocketnetscan.net.IcmpResult
import app.pocketnetscan.net.Reply
import app.pocketnetscan.net.UdpEndpoint
import java.io.Closeable
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Raw Ethernet frames in and out: implemented by the USB drivers (and by test wires). */
interface FrameLink : Closeable {
    val mac: ByteArray
    /** Largest IP packet the link carries (normally 1500). */
    val mtu: Int get() = 1500
    fun send(frame: ByteArray)
    /** Next received frame or null after [timeoutMs]. */
    fun receive(timeoutMs: Int): ByteArray?
    fun setPromiscuous(on: Boolean) {}
}

/** IPv4 settings of one adapter. */
data class IpConfig(val ip: Long = 0, val prefix: Int = 24, val gateway: Long = 0, val dns: List<Long> = emptyList(), val domain: String = "") {
    val mask: Long get() = if (prefix == 0) 0 else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
    val broadcast: Long get() = (ip and mask) or (mask.inv() and 0xFFFFFFFFL)
    fun onLink(dst: Long) = ip != 0L && (dst and mask) == (ip and mask)
}

/**
 * PocketNETScan's own IPv4 stack on top of a [FrameLink]: Ethernet with optional 802.1Q tag, ARP,
 * IPv4 (fragmentation and reassembly), ICMP, UDP and TCP. One instance per USB adapter.
 */
class NetStack(val link: FrameLink, private val log: (String) -> Unit = {}) : Closeable {
    val mac: ByteArray = link.mac
    @Volatile var config = IpConfig()
    @Volatile var vlan = 0
    @Volatile var pcp = 0
    /** IP of another host that answered ARP for our own address (address conflict). */
    @Volatile var conflict: Pair<Long, String>? = null

    @Volatile private var running = true
    private val ipId = AtomicInteger((System.nanoTime() and 0x7FFF).toInt())
    private val rx = Thread({ rxLoop() }, "netstack-rx").apply { isDaemon = true }
    private val timer = Thread({ timerLoop() }, "netstack-timer").apply { isDaemon = true }

    // statistics
    val framesIn = AtomicInteger(); val framesOut = AtomicInteger()

    /** Every frame in both directions (capture, LLDP/CDP): frame, time in ms, outgoing. */
    val taps = CopyOnWriteArrayList<(ByteArray, Long, Boolean) -> Unit>()

    init { rx.start(); timer.start() }

    override fun close() {
        running = false
        tcp.values.forEach { it.abort() }
        try { link.close() } catch (_: Exception) {}
    }

    private fun rxLoop() {
        while (running) {
            val f = try { link.receive(500) } catch (e: Exception) { if (running) log("rx: ${e.message}"); null } ?: continue
            framesIn.incrementAndGet()
            val now = System.currentTimeMillis()
            for (t in taps) try { t(f, now, false) } catch (_: Exception) {}
            try { handle(f) } catch (e: Exception) { log("handle: $e") }
        }
    }

    private fun timerLoop() {
        while (running) {
            try { Thread.sleep(20) } catch (_: InterruptedException) { break }
            val now = System.currentTimeMillis()
            for (c in tcp.values) try { c.tick(now) } catch (e: Exception) { log("tcp tick: $e") }
            reassembly.entries.removeIf { now - it.value.started > 5000 }
            try { v6Tick(now) } catch (e: Exception) { log("v6: $e") }
        }
    }

    // ---------------- Ethernet out ----------------
    fun sendFrame(dst: ByteArray, type: Int, payload: ByteArray, tagged: Boolean = true) {
        val f = Eth.build(dst, mac, type, payload, if (tagged) vlan else 0, pcp)
        val now = System.currentTimeMillis()
        for (t in taps) try { t(f, now, true) } catch (_: Exception) {}
        framesOut.incrementAndGet()
        link.send(f)
    }

    private fun handle(f: ByteArray) {
        val e = Eth.parse(f) ?: return
        // with a VLAN set only its frames count; without one only untagged frames
        if (e.vlan != vlan) return
        if (!e.isBroadcast && !e.isMulticast && !e.dst.contentEquals(mac)) return
        when (e.type) {
            Eth.ARP -> Arp.parse(f, e.payload)?.let { onArp(it) }
            Eth.IPV4 -> Ip.parse(f, e.payload)?.let { onIp(it, e) }
            Eth.IPV6 -> Ip6.parse(f, e.payload)?.let { onIp6(it, e) }
        }
    }

    // ---------------- ARP ----------------
    private class ArpEntry(val mac: ByteArray, val time: Long)
    private val arpCache = ConcurrentHashMap<Long, ArpEntry>()
    private val arpWait = ConcurrentHashMap<Long, MutableList<LinkedBlockingQueue<ByteArray>>>()
    /** All ARP packets seen (ARP scan, conflict checks). */
    val arpListeners = CopyOnWriteArrayList<(Arp.Packet) -> Unit>()

    private fun onArp(a: Arp.Packet) {
        arpListeners.forEach { it(a) }
        val my = config.ip
        if (a.senderIp != 0L) {
            if (a.senderIp == my && my != 0L && !a.senderMac.contentEquals(mac)) conflict = my to B.macStr(a.senderMac)
            arpCache[a.senderIp] = ArpEntry(a.senderMac, System.currentTimeMillis())
            arpWait.remove(a.senderIp)?.forEach { it.offer(a.senderMac) }
        }
        if (a.op == Arp.REQUEST && my != 0L && a.targetIp == my) {
            sendFrame(a.senderMac, Eth.ARP, Arp.build(Arp.REPLY, mac, my, a.senderMac, a.senderIp))
        }
    }

    fun arpRequest(target: Long, senderIp: Long = config.ip) =
        sendFrame(Eth.BROADCAST, Eth.ARP, Arp.build(Arp.REQUEST, mac, senderIp, ByteArray(6), target))

    /** Current ARP cache (IPv4 → MAC "aa:bb:…"). */
    fun arpTable(): Map<Long, String> = arpCache.mapValues { (_, e) -> e.mac.joinToString(":") { "%02x".format(it) } }

    /** MAC of an on-link address; null if nobody answers. */
    fun resolve(ip: Long, timeoutMs: Int = 1000, tries: Int = 3): ByteArray? {
        arpCache[ip]?.let { if (System.currentTimeMillis() - it.time < 60_000) return it.mac }
        val q = LinkedBlockingQueue<ByteArray>()
        arpWait.getOrPut(ip) { CopyOnWriteArrayList() }.add(q)
        repeat(tries) {
            arpRequest(ip)
            q.poll((timeoutMs / tries).toLong().coerceAtLeast(100), TimeUnit.MILLISECONDS)?.let { return it }
        }
        return null
    }

    /** Next hop MAC for a destination: broadcast, multicast, on-link host or the gateway. */
    private fun nextHop(dst: Long): ByteArray? {
        val c = config
        if (dst == 0xFFFFFFFFL || (c.ip != 0L && dst == c.broadcast)) return Eth.BROADCAST
        if ((dst shr 28) == 0xEL) return Eth.multicastMac(dst)
        val hop = if (c.onLink(dst) || c.gateway == 0L) dst else c.gateway
        return resolve(hop)
    }

    // ---------------- IPv4 ----------------
    class Unreachable(msg: String) : java.io.IOException(msg)

    /** Sends an IP packet; fragments it when larger than the MTU and DF is not set. */
    fun sendIp(dst: Long, proto: Int, data: ByteArray, ttl: Int = 64, df: Boolean = false, src: Long = config.ip) {
        val hop = nextHop(dst) ?: throw Unreachable("Keine ARP-Antwort für das Ziel oder Gateway")
        val id = ipId.incrementAndGet() and 0xFFFF
        val mtu = link.mtu
        if (20 + data.size <= mtu) { sendFrame(hop, Eth.IPV4, Ip.build(src, dst, proto, data, id, ttl, df)); return }
        if (df) throw MessageTooBig(mtu)
        val chunk = (mtu - 20) and 7.inv()
        var off = 0
        while (off < data.size) {
            val n = minOf(chunk, data.size - off)
            sendFrame(hop, Eth.IPV4, Ip.build(src, dst, proto, data.copyOfRange(off, off + n), id, ttl, false, off + n < data.size, off))
            off += n
        }
    }

    class MessageTooBig(val mtu: Int) : java.io.IOException("Paket größer als MTU $mtu")

    private class Frag(val started: Long) { val parts = sortedMapOf<Int, ByteArray>(); var total = -1 }
    private val reassembly = ConcurrentHashMap<String, Frag>()

    private fun onIp(p0: Ip.Packet, e: Eth.Frame) {
        val c = config
        val forUs = p0.dst == c.ip || p0.dst == 0xFFFFFFFFL || (c.ip != 0L && p0.dst == c.broadcast) || (p0.dst shr 28) == 0xEL ||
            (p0.proto == Ip.UDP && c.ip == 0L)   // DHCP before we have an address
        if (!forUs && !(p0.proto == Ip.UDP && B.u16(p0.raw, p0.dataOff + 2) == 68)) return
        if (p0.src != 0L) arpCache.putIfAbsent(p0.src, ArpEntry(e.src, System.currentTimeMillis()))
        val p = if (p0.mf || p0.fragOffset > 0) reassemble(p0) ?: return else p0
        when (p.proto) {
            Ip.ICMP -> onIcmp(p)
            Ip.UDP -> onUdp(p)
            Ip.TCP -> Tcp4.parse(p)?.let { onTcp(p, it) }
        }
    }

    private fun reassemble(p: Ip.Packet): Ip.Packet? {
        val key = "${p.src}/${p.id}/${p.proto}"
        val fr = reassembly.getOrPut(key) { Frag(System.currentTimeMillis()) }
        synchronized(fr) {
            fr.parts[p.fragOffset] = p.data()
            if (!p.mf) fr.total = p.fragOffset + p.dataLen
            if (fr.total < 0) return null
            var have = 0
            for ((o, d) in fr.parts) { if (o != have) return null; have += d.size }
            if (have < fr.total) return null
            reassembly.remove(key)
            val data = ByteArray(fr.total)
            for ((o, d) in fr.parts) System.arraycopy(d, 0, data, o, d.size)
            val whole = Ip.build(p.src, p.dst, p.proto, data, p.id, p.ttl)
            return Ip.parse(whole, 0)
        }
    }

    // ---------------- ICMP ----------------
    private class PingWait(val q: LinkedBlockingQueue<IcmpResult>, val sent: Long)
    private val pings = ConcurrentHashMap<Int, PingWait>()   // key: id << 16 | seq
    private val pingId = (System.nanoTime() and 0xFFFF).toInt()
    private val pingSeq = AtomicInteger()

    private fun onIcmp(p: Ip.Packet) {
        val b = p.raw; val o = p.dataOff
        if (p.dataLen < 8 || B.checksum(b, o, p.dataLen) != 0) return
        val type = B.u8(b, o)
        when (type) {
            Icmp4.ECHO -> if (p.dst == config.ip) {
                // answer pings to our address (lets others check the phone, e.g. from the switch)
                try { sendIp(p.src, Ip.ICMP, Icmp4.echo(Icmp4.ECHO_REPLY, B.u16(b, o + 4), B.u16(b, o + 6), b.copyOfRange(o + 8, o + p.dataLen))) }
                catch (_: Exception) {}
            }
            Icmp4.ECHO_REPLY -> {
                val w = pings.remove((B.u16(b, o + 4) shl 16) or B.u16(b, o + 6)) ?: return
                w.q.offer(IcmpResult(IcmpResult.Status.OK, ((System.nanoTime() - w.sent) / 1000).toInt(), p.src, ttl = p.ttl))
            }
            Icmp4.UNREACH, Icmp4.TIME_EXCEEDED -> {
                // inner header of our packet: for our echo, report to the waiting probe
                val inner = Ip.parseQuoted(b, o + 8, p.dataLen - 8) ?: return
                if (inner.proto != Ip.ICMP) { onIcmpError(p, inner, type, B.u8(b, o + 1)); return }
                val io = inner.dataOff
                if (B.u8(inner.raw, io) != Icmp4.ECHO) return
                val w = pings.remove((B.u16(inner.raw, io + 4) shl 16) or B.u16(inner.raw, io + 6)) ?: return
                val code = B.u8(b, o + 1)
                val rtt = ((System.nanoTime() - w.sent) / 1000).toInt()
                w.q.offer(when {
                    type == Icmp4.TIME_EXCEEDED -> IcmpResult(IcmpResult.Status.TTL_EXCEEDED, rtt, p.src, code)
                    code == 4 -> IcmpResult(IcmpResult.Status.FRAG_NEEDED, rtt, p.src, code, B.u16(b, o + 6))
                    else -> IcmpResult(IcmpResult.Status.UNREACH, rtt, p.src, code)
                })
            }
        }
    }

    /** ICMP errors about UDP/TCP packets (port unreachable → UDP endpoints may care). */
    private fun onIcmpError(p: Ip.Packet, inner: Ip.Packet, type: Int, code: Int) {
        if (inner.proto == Ip.TCP && type == Icmp4.UNREACH) {
            val sport = B.u16(inner.raw, inner.dataOff); val dport = B.u16(inner.raw, inner.dataOff + 2)
            tcp[TcpConn.key(sport, inner.dst, dport)]?.icmpError(code)
        }
    }

    /** One echo request; blocks up to [timeoutMs]. */
    fun ping(dst: Long, ttl: Int = 64, payload: Int = 56, df: Boolean = false, timeoutMs: Int = 1000): IcmpResult {
        val seq = pingSeq.incrementAndGet() and 0xFFFF
        val w = PingWait(LinkedBlockingQueue(), System.nanoTime())
        val key = (pingId shl 16) or seq
        pings[key] = w
        try {
            sendIp(dst, Ip.ICMP, Icmp4.echo(Icmp4.ECHO, pingId, seq, ByteArray(payload) { (0x20 + it % 64).toByte() }), ttl, df)
        } catch (e: MessageTooBig) {
            pings.remove(key); return IcmpResult(IcmpResult.Status.TOO_BIG_LOCAL, mtu = e.mtu)
        } catch (e: Unreachable) {
            pings.remove(key); return IcmpResult(IcmpResult.Status.UNREACH, code = 1)
        }
        return w.q.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS) ?: run { pings.remove(key); IcmpResult(IcmpResult.Status.TIMEOUT) }
    }

    // ---------------- UDP ----------------
    /** Receivers per local UDP port; a port can be shared (DHCP client and DHCP test both use 68). */
    private val udpPorts = ConcurrentHashMap<Int, CopyOnWriteArrayList<LinkedBlockingQueue<Reply>>>()
    private val nextPort = AtomicInteger(49152 + (System.nanoTime() % 8000).toInt())

    private fun freePort(): Int {
        repeat(20000) {
            val p = 49152 + (nextPort.incrementAndGet() and 0x3FFF)
            if (!udpPorts.containsKey(p) && tcp.keys.none { it.startsWith("$p/") } && !listeners.containsKey(p)) return p
        }
        throw java.io.IOException("Keine freien Ports")
    }

    private fun onUdp(p: Ip.Packet) {
        val b = p.raw; val o = p.dataOff
        if (p.dataLen < 8) return
        val dport = B.u16(b, o + 2)
        val len = B.u16(b, o + 4)
        if (len < 8 || len > p.dataLen) return
        val ck = B.u16(b, o + 6)
        if (ck != 0 && B.checksum(b, o, len, B.pseudo(p.src, p.dst, Ip.UDP, len)) != 0) return
        val qs = udpPorts[dport] ?: return
        val r = Reply(addr(p.src), b.copyOfRange(o + 8, o + len), B.u16(b, o))
        qs.forEach { it.offer(r) }
    }

    /** UDP socket on this stack; [port] 0 = any free port. A fixed port may be opened several times (all get every datagram). */
    fun udp(port: Int = 0): UdpEndpoint {
        val lp = if (port == 0) freePort() else port
        val q = LinkedBlockingQueue<Reply>()
        udpPorts.computeIfAbsent(lp) { CopyOnWriteArrayList() }.add(q)
        return object : UdpEndpoint {
            override val localPort = lp
            override fun send(to: InetAddress, port: Int, data: ByteArray) {
                if (to is java.net.Inet6Address) {
                    val d = to.address; val s = source6(d)
                    sendIp6(d, Udp4.build6(s, d, lp, port, data), 64, s, Ip.UDP)
                    return
                }
                val dst = ip(to)
                // DHCP before an address: source 0.0.0.0
                sendIp(dst, Ip.UDP, Udp4.build(config.ip, dst, lp, port, data))
            }
            override fun receive(timeoutMs: Int): Reply? = q.poll(timeoutMs.toLong().coerceAtLeast(1), TimeUnit.MILLISECONDS)
            override fun close() { udpPorts.computeIfPresent(lp) { _, l -> l.remove(q); if (l.isEmpty()) null else l } }
        }
    }

    // ---------------- TCP ----------------
    internal val tcp = ConcurrentHashMap<String, TcpConn>()
    internal val listeners = ConcurrentHashMap<Int, LinkedBlockingQueue<TcpConn>>()
    /** Half-open probes of the SYN port scan: key local port → answer (true = SYN-ACK, false = RST). */
    private val synProbes = ConcurrentHashMap<String, LinkedBlockingQueue<Boolean>>()

    internal fun sendTcp(dst: Long, seg: ByteArray) = sendIp(dst, Ip.TCP, seg)

    private fun onTcp(p: Ip.Packet, s: Tcp4.Seg) {
        if (p.dst != config.ip) return
        synProbes["${s.dport}/${p.src}/${s.sport}"]?.let { q ->
            if (s.has(Tcp4.SYN) && s.has(Tcp4.ACK)) {
                q.offer(true)
                // close the half-open connection right away
                sendTcp(p.src, Tcp4.build(config.ip, p.src, s.dport, s.sport, s.ack, 0, Tcp4.RST, 0, ByteArray(0)))
            } else if (s.has(Tcp4.RST)) q.offer(false)
            return
        }
        val c = tcp[TcpConn.key(s.dport, p.src, s.sport)]
        if (c != null) { c.onSegment(s); return }
        val l = listeners[s.dport]
        if (l != null && s.has(Tcp4.SYN) && !s.has(Tcp4.ACK)) {
            val conn = TcpConn(this, s.dport, p.src, s.sport)
            tcp[conn.key] = conn
            conn.passiveOpen(s) { l.offer(conn) }
            return
        }
        if (!s.has(Tcp4.RST)) {
            // nobody here: reset (like a closed port)
            val ack = s.seq + s.data.size + (if (s.has(Tcp4.SYN)) 1 else 0) + (if (s.has(Tcp4.FIN)) 1 else 0)
            val seq = if (s.has(Tcp4.ACK)) s.ack else 0
            try { sendTcp(p.src, Tcp4.build(config.ip, p.src, s.dport, s.sport, seq, ack, Tcp4.RST or Tcp4.ACK, 0, ByteArray(0))) } catch (_: Exception) {}
        }
    }

    /** Active open; blocks until established. Throws ConnectException ("refused") or SocketTimeoutException. */
    fun connect(dst: Long, port: Int, timeoutMs: Int): TcpConn {
        val c = TcpConn(this, freePort(), dst, port)
        tcp[c.key] = c
        try { c.activeOpen(timeoutMs) } catch (e: Exception) { tcp.remove(c.key); throw e }
        return c
    }

    internal fun remove(c: TcpConn) { tcp.remove(c.key, c) }

    fun listen(port: Int): LinkedBlockingQueue<TcpConn> {
        val q = LinkedBlockingQueue<TcpConn>()
        if (listeners.putIfAbsent(port, q) != null) throw java.io.IOException("Port $port belegt")
        return q
    }

    fun unlisten(port: Int) { listeners.remove(port) }

    /**
     * SYN ("half-open") probe: open = SYN-ACK, closed = RST, null = no answer (filtered).
     * Faster than a full connect and leaves no connection in the target's logs.
     */
    fun synProbe(dst: Long, port: Int, timeoutMs: Int): Boolean? {
        val lp = freePort()
        val key = "$lp/$dst/$port"
        val q = LinkedBlockingQueue<Boolean>()
        synProbes[key] = q
        try {
            val seq = (System.nanoTime() and 0xFFFFFFFL)
            try { sendTcp(dst, Tcp4.build(config.ip, dst, lp, port, seq, 0, Tcp4.SYN, 65535, ByteArray(0), mss = link.mtu - 40)) }
            catch (_: Unreachable) { return null }   // nobody answers ARP: same as filtered
            return q.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
        } finally { synProbes.remove(key) }
    }

    // ---------------- IPv6 (ICMPv6, NDP, SLAAC, DHCPv6, UDP, TCP; no fragments) ----------------
    /** What the stack learned about IPv6 on this link (router advertisements). */
    data class V6Info(val linkLocal: String, val addresses: List<String>, val router: String, val routerMac: String, val onLink: List<String>,
                      val dns: List<String>, val mtu: Int, val managed: Boolean, val other: Boolean, val raSeen: Long, val conflict: String,
                      /** DHCPv6 result: "" (not used), addr:<a>, dns, nodns, noserver, noaddr:<server text>, err:<message>. */
                      val dhcp6: String = "")

    @Volatile var v6Enabled = true
    val linkLocal6: ByteArray = Ip6.linkLocal(mac)
    private class Addr6(val a: ByteArray, val len: Int, @Volatile var validUntil: Long)
    private val addrs6 = CopyOnWriteArrayList<Addr6>()
    private val onLink6 = CopyOnWriteArrayList<Addr6>()
    @Volatile private var router6: ByteArray? = null
    @Volatile private var routerUntil = 0L
    @Volatile private var dns6: List<ByteArray> = emptyList()
    @Volatile private var mtu6 = 0
    @Volatile private var raFlags = 0
    @Volatile private var raSeen = 0L
    @Volatile private var conflict6 = ""
    @Volatile private var lastRs = 0L
    @Volatile private var rsCount = 0

    private class Nb(val mac: ByteArray, val time: Long)
    private val ndCache = ConcurrentHashMap<String, Nb>()
    private val ndWait = ConcurrentHashMap<String, MutableList<LinkedBlockingQueue<ByteArray>>>()
    private fun key6(a: ByteArray) = a.joinToString("") { "%02x".format(it) }
    private fun until(sec: Long) = if (sec >= 0xFFFFFFFFL) Long.MAX_VALUE else System.currentTimeMillis() + sec * 1000

    /** DNS servers from router advertisements (and DHCPv6). */
    fun dns6(): List<ByteArray> = (dns6 + dhcp6Dns).distinctBy { key6(it) }

    fun v6Info(): V6Info {
        val now = System.currentTimeMillis()
        val r = router6?.takeIf { now < routerUntil }
        return V6Info(Ip6.text(linkLocal6), addrs6.filter { now < it.validUntil }.map { "${Ip6.text(it.a)}/${it.len}" },
            r?.let { Ip6.text(it) } ?: "", r?.let { ndCache[key6(it)]?.mac?.let { m -> B.macStr(m) } } ?: "",
            onLink6.filter { now < it.validUntil }.map { "${Ip6.text(it.a)}/${it.len}" }, dns6().map { Ip6.text(it) }, mtu6,
            raFlags and 0x80 != 0, raFlags and 0x40 != 0, raSeen, conflict6, dhcp6State)
    }

    /** Forget everything learned (new VLAN): asks the routers again. */
    fun resetV6() {
        addrs6.clear(); onLink6.clear(); router6 = null; dns6 = emptyList(); mtu6 = 0; raFlags = 0; raSeen = 0
        rsCount = 0; lastRs = 0; ndCache.clear(); conflict6 = ""; pmtu6.clear()
        dhcp6Dns = emptyList(); dhcp6State = ""; dhcp6Next = 0
    }

    private fun mine6(a: ByteArray) = a.contentEquals(linkLocal6) || addrs6.any { it.a.contentEquals(a) }
    private fun forUs6(dst: ByteArray) = mine6(dst) || dst.contentEquals(Ip6.ALL_NODES) ||
        dst.contentEquals(Ip6.solicitedNode(linkLocal6)) || addrs6.any { Ip6.solicitedNode(it.a).contentEquals(dst) }

    /** Source address for [dst]: link-local inside the link, else a global address. */
    fun source6(dst: ByteArray): ByteArray {
        if (Ip6.linkScope(dst)) return linkLocal6
        val now = System.currentTimeMillis()
        return addrs6.firstOrNull { now < it.validUntil }?.a ?: linkLocal6
    }

    private fun sendIp6To(dstMac: ByteArray, src: ByteArray, dst: ByteArray, icmp: ByteArray, hops: Int, ext: ByteArray? = null) =
        sendFrame(dstMac, Eth.IPV6, Ip6.build(src, dst, Ip6.ICMP6, icmp, hops, ext))

    /** Tells switches with MLD snooping which multicast groups we need (neighbour discovery). */
    private fun joinGroups() {
        val groups = (listOf(linkLocal6) + addrs6.map { it.a }).map { Ip6.solicitedNode(it) }.distinctBy { key6(it) }
        sendIp6To(Ip6.multicastMac(Ip6.MLDV2_ROUTERS), linkLocal6, Ip6.MLDV2_ROUTERS, Icmp6.mldReport(linkLocal6, groups), 1, Icmp6.ROUTER_ALERT)
    }

    private fun v6Tick(now: Long) {
        if (!v6Enabled) return
        if (raSeen == 0L && now - lastRs > (if (rsCount < 3) 4000 else 60_000)) {
            if (rsCount == 0) joinGroups()
            lastRs = now; rsCount++
            sendIp6To(Ip6.multicastMac(Ip6.ALL_ROUTERS), linkLocal6, Ip6.ALL_ROUTERS, Icmp6.rs(linkLocal6, mac), 255)
        }
        addrs6.removeIf { now > it.validUntil }
        onLink6.removeIf { now > it.validUntil }
        // M flag: address by DHCPv6, O flag: only DNS by DHCPv6
        if (raSeen != 0L && raFlags and 0xC0 != 0 && !dhcp6Running && now >= dhcp6Next) {
            dhcp6Running = true
            val stateful = raFlags and 0x80 != 0
            Thread({ runDhcp6(stateful) }, "dhcp6").apply { isDaemon = true }.start()
        }
    }

    // ---------------- DHCPv6 client ----------------
    @Volatile private var dhcp6Running = false
    @Volatile private var dhcp6Next = 0L
    @Volatile private var dhcp6State = ""
    @Volatile private var dhcp6Dns: List<ByteArray> = emptyList()

    private fun runDhcp6(stateful: Boolean) {
        try {
            val u = udp(Dhcp6.CLIENT_PORT)
            try { if (stateful) dhcp6Address(u) else dhcp6Info(u) } finally { u.close() }
        } catch (e: Exception) {
            dhcp6State = "err:${e.message}"; dhcp6Next = System.currentTimeMillis() + 60_000
        } finally { dhcp6Running = false }
    }

    /** Sends [msg] to all DHCPv6 servers (3 tries) and waits for an answer of a [want] type. */
    private fun dhcp6Exchange(u: app.pocketnetscan.net.UdpEndpoint, xid: Int, msg: ByteArray, want: Int): Dhcp6.Msg? {
        val to = InetAddress.getByAddress(Dhcp6.ALL_SERVERS)
        val duid = Dhcp6.duid(mac)
        for (attempt in 1..3) {
            u.send(to, Dhcp6.SERVER_PORT, msg)
            val end = System.currentTimeMillis() + 1000L * attempt
            while (true) {
                val left = (end - System.currentTimeMillis()).toInt()
                if (left <= 0) break
                val r = u.receive(left) ?: break
                val m = Dhcp6.parse(r.data) ?: continue
                if (m.xid == xid && m.type == want && m.clientId?.contentEquals(duid) != false) return m
            }
        }
        return null
    }

    private fun xid6() = (System.nanoTime() and 0xFFFFFF).toInt()

    private fun dhcp6Address(u: app.pocketnetscan.net.UdpEndpoint) {
        val now0 = System.currentTimeMillis()
        val x1 = xid6()
        val adv = dhcp6Exchange(u, x1, Dhcp6.build(Dhcp6.SOLICIT, x1, mac, Dhcp6.iaNa()), Dhcp6.ADVERTISE)
        if (adv?.serverId == null) { dhcp6State = "noserver"; dhcp6Next = now0 + 60_000; return }
        val x2 = xid6()
        val rep = dhcp6Exchange(u, x2, Dhcp6.build(Dhcp6.REQUEST, x2, mac, Dhcp6.opt(Dhcp6.OPT_SERVERID, adv.serverId), Dhcp6.iaNa(adv.address)), Dhcp6.REPLY)
        val a = rep?.address
        if (rep == null || a == null || rep.status != 0 || rep.valid == 0L) {
            dhcp6State = "noaddr:" + (rep?.statusText ?: "")
            dhcp6Next = now0 + 60_000; return
        }
        if (rep.dns.isNotEmpty()) dhcp6Dns = rep.dns
        val old = addrs6.firstOrNull { it.a.contentEquals(a) }
        if (old != null) old.validUntil = until(rep.valid)
        else {
            addrs6 += Addr6(a, 128, until(rep.valid))
            val sn = Ip6.solicitedNode(a)
            sendIp6To(Ip6.multicastMac(sn), Ip6.UNSPECIFIED, sn, Icmp6.ns(Ip6.UNSPECIFIED, sn, a, null), 255)
            joinGroups()
        }
        dhcp6State = "addr:${Ip6.text(a)}"
        val renew = rep.t1.takeIf { it in 1..0xFFFFFFFEL } ?: (rep.valid / 2).coerceIn(60, 86_400)
        dhcp6Next = now0 + renew * 1000
    }

    private fun dhcp6Info(u: app.pocketnetscan.net.UdpEndpoint) {
        val x = xid6()
        val rep = dhcp6Exchange(u, x, Dhcp6.build(Dhcp6.INFO_REQUEST, x, mac), Dhcp6.REPLY)
        if (rep == null) { dhcp6State = "noserver"; dhcp6Next = System.currentTimeMillis() + 60_000; return }
        dhcp6Dns = rep.dns
        dhcp6State = if (rep.dns.isEmpty()) "nodns" else "dns"
        dhcp6Next = System.currentTimeMillis() + 3_600_000
    }

    private fun onIp6(p: Ip6.Packet, e: Eth.Frame) {
        if (!v6Enabled || !forUs6(p.dst)) return
        when (p.next) {
            Ip.UDP -> { onUdp6(p); return }
            Ip.TCP -> { if (mine6(p.dst)) Tcp4.parse6(p)?.let { onTcp6(p, it) }; return }
            Ip6.ICMP6 -> {}
            else -> return
        }
        val b = p.raw; val o = p.dataOff; val n = p.dataLen
        if (n < 4 || B.checksum(b, o, n, Ip6.pseudo(p.src, p.dst, n, Ip6.ICMP6)) != 0) return
        val now = System.currentTimeMillis()
        when (B.u8(b, o)) {
            Icmp6.ECHO -> if (n >= 8) {
                val src = if (mine6(p.dst)) p.dst else source6(p.src)
                try { sendIp6(p.src, Icmp6.echo(src, p.src, Icmp6.ECHO_REPLY, B.u16(b, o + 4), B.u16(b, o + 6), b.copyOfRange(o + 8, o + n)), src = src) }
                catch (_: Exception) {}
            }
            Icmp6.ECHO_REPLY -> if (n >= 8) {
                val key = (B.u16(b, o + 4) shl 16) or B.u16(b, o + 6)
                val sw = sweeps6[key]
                if (sw != null) sw.offer(p.src to ((System.nanoTime() - sweepStart.getOrDefault(key, 0L)) / 1000).toInt())
                else pings6.remove(key)?.let { w -> w.q.offer(IcmpResult(IcmpResult.Status.OK, ((System.nanoTime() - w.sent) / 1000).toInt(), ttl = p.hops, from6 = Ip6.text(p.src))) }
            }
            Icmp6.UNREACH, Icmp6.TOO_BIG, Icmp6.TIME_EXCEEDED -> {
                val io = o + 8   // our packet, quoted
                if (n >= 8 + 40) {
                    val qdst = b.copyOfRange(io + 24, io + 40)
                    if (B.u8(b, o) == Icmp6.TOO_BIG) pmtu6[key6(qdst)] = B.u32(b, o + 4).toInt().coerceAtLeast(1280)
                    if (B.u8(b, io + 6) == Ip.TCP && n >= 8 + 44) {
                        val c = tcp[TcpConn.key6(B.u16(b, io + 40), qdst, B.u16(b, io + 42))] ?: return
                        when (B.u8(b, o)) {
                            Icmp6.TOO_BIG -> c.pmtu(pathMtu6(qdst))
                            Icmp6.UNREACH -> c.icmpError(B.u8(b, o + 1))
                        }
                        return
                    }
                }
                if (n < 8 + 48 || B.u8(b, io + 6) != Ip6.ICMP6 || B.u8(b, io + 40) != Icmp6.ECHO) return
                val w = pings6.remove((B.u16(b, io + 44) shl 16) or B.u16(b, io + 46)) ?: return
                val rtt = ((System.nanoTime() - w.sent) / 1000).toInt()
                val code = B.u8(b, o + 1); val from = Ip6.text(p.src)
                w.q.offer(when (B.u8(b, o)) {
                    Icmp6.TIME_EXCEEDED -> IcmpResult(IcmpResult.Status.TTL_EXCEEDED, rtt, code = code, from6 = from)
                    Icmp6.TOO_BIG -> IcmpResult(IcmpResult.Status.FRAG_NEEDED, rtt, code = code, mtu = B.u32(b, o + 4).toInt(), from6 = from)
                    else -> IcmpResult(IcmpResult.Status.UNREACH, rtt, code = code, from6 = from)
                })
            }
            Icmp6.NS -> if (n >= 24) {
                val target = b.copyOfRange(o + 8, o + 24)
                var srcMac: ByteArray? = null
                for ((t, po, _) in Icmp6.options(b, o + 24, o + n)) if (t == 1) srcMac = b.copyOfRange(po + 2, po + 8)
                val dad = Ip6.isUnspecified(p.src)
                if (!dad && srcMac != null) ndCache[key6(p.src)] = Nb(srcMac, now)
                if (mine6(target)) {
                    if (dad) sendIp6To(Ip6.multicastMac(Ip6.ALL_NODES), target, Ip6.ALL_NODES, Icmp6.na(target, Ip6.ALL_NODES, target, mac, false), 255)
                    else sendIp6To(srcMac ?: e.src, target, p.src, Icmp6.na(target, p.src, target, mac, true), 255)
                }
            }
            Icmp6.NA -> if (n >= 24) {
                val target = b.copyOfRange(o + 8, o + 24)
                var m = e.src
                for ((t, po, _) in Icmp6.options(b, o + 24, o + n)) if (t == 2) m = b.copyOfRange(po + 2, po + 8)
                if (mine6(target) && !m.contentEquals(mac)) conflict6 = "${Ip6.text(target)} wird auch von ${B.macStr(m)} benutzt"
                ndCache[key6(target)] = Nb(m, now)
                ndWait.remove(key6(target))?.forEach { it.offer(m) }
            }
            Icmp6.RA -> if (n >= 16 && Ip6.isLinkLocal(p.src) && p.hops == 255) onRa(p, now)
            Icmp6.MLD_QUERY -> joinGroups()
        }
    }

    private fun onRa(p: Ip6.Packet, now: Long) {
        val b = p.raw; val o = p.dataOff
        raFlags = B.u8(b, o + 5); raSeen = now
        val life = B.u16(b, o + 6)
        var newAddr = false
        for ((t, po, len) in Icmp6.options(b, o + 16, o + p.dataLen)) when (t) {
            1 -> ndCache[key6(p.src)] = Nb(b.copyOfRange(po + 2, po + 8), now)
            5 -> if (len >= 8) mtu6 = B.u32(b, po + 4).toInt()
            3 -> if (len >= 32) {
                val plen = B.u8(b, po + 2); val fl = B.u8(b, po + 3); val valid = B.u32(b, po + 4)
                val pref = b.copyOfRange(po + 16, po + 32)
                if (fl and 0x80 != 0) {
                    onLink6.removeIf { it.len == plen && Ip6.samePrefix(it.a, pref, plen) }
                    if (valid > 0) onLink6 += Addr6(pref, plen, until(valid))
                }
                if (fl and 0x40 != 0 && plen == 64 && !Ip6.isLinkLocal(pref)) {
                    val a = Ip6.eui64(pref, mac)
                    val old = addrs6.firstOrNull { it.a.contentEquals(a) }
                    when {
                        valid == 0L -> old?.let { addrs6.remove(it) }
                        old != null -> old.validUntil = until(valid)
                        else -> {
                            addrs6 += Addr6(a, 64, until(valid)); newAddr = true
                            // duplicate address detection: anyone else answering means a conflict
                            val sn = Ip6.solicitedNode(a)
                            sendIp6To(Ip6.multicastMac(sn), Ip6.UNSPECIFIED, sn, Icmp6.ns(Ip6.UNSPECIFIED, sn, a, null), 255)
                        }
                    }
                }
            }
            25 -> if (len >= 24) dns6 = (0 until (len - 8) / 16).map { b.copyOfRange(po + 8 + it * 16, po + 24 + it * 16) }
        }
        if (life == 0) { if (router6?.contentEquals(p.src) == true) router6 = null }
        else { router6 = p.src; routerUntil = now + life * 1000L }
        if (newAddr) joinGroups()
    }

    private fun nextHop6(dst: ByteArray): ByteArray? {
        if (Ip6.isMulticast(dst)) return Ip6.multicastMac(dst)
        val now = System.currentTimeMillis()
        val onLink = Ip6.isLinkLocal(dst) || onLink6.any { now < it.validUntil && Ip6.samePrefix(it.a, dst, it.len) }
        val hop = if (onLink) dst else router6?.takeIf { now < routerUntil } ?: throw Unreachable("Kein IPv6-Router im Netz")
        return resolve6(hop)
    }

    /** MAC of an on-link IPv6 neighbour (neighbour solicitation); null if nobody answers. */
    fun resolve6(a: ByteArray, timeoutMs: Int = 1000, tries: Int = 3): ByteArray? {
        val k = key6(a)
        ndCache[k]?.let { if (System.currentTimeMillis() - it.time < 60_000) return it.mac }
        val q = LinkedBlockingQueue<ByteArray>()
        ndWait.getOrPut(k) { CopyOnWriteArrayList() }.add(q)
        val sn = Ip6.solicitedNode(a)
        val src = if (Ip6.isLinkLocal(a)) linkLocal6 else source6(a)
        repeat(tries) {
            sendIp6To(Ip6.multicastMac(sn), src, sn, Icmp6.ns(src, sn, a, mac), 255)
            q.poll((timeoutMs / tries).toLong().coerceAtLeast(100), TimeUnit.MILLISECONDS)?.let { return it }
        }
        return null
    }

    /** Sends an IPv6 packet (no fragmentation: IPv6 routers never fragment, the sender must not exceed the MTU). */
    fun sendIp6(dst: ByteArray, data: ByteArray, hops: Int = 64, src: ByteArray = source6(dst), next: Int = Ip6.ICMP6) {
        val hop = nextHop6(dst) ?: throw Unreachable("Keine Antwort auf die Nachbar-Anfrage (NDP)")
        val pkt = Ip6.build(src, dst, next, data, hops)
        if (pkt.size > link.mtu) throw MessageTooBig(link.mtu)
        sendFrame(hop, Eth.IPV6, pkt)
    }

    /** Path MTU learned from "packet too big" per destination. */
    private val pmtu6 = ConcurrentHashMap<String, Int>()

    /** MTU towards [dst]: link, router advertisement and "packet too big" answers. */
    fun pathMtu6(dst: ByteArray): Int =
        minOf(link.mtu, mtu6.takeIf { it >= 1280 } ?: link.mtu, pmtu6[key6(dst)] ?: Int.MAX_VALUE)

    private fun onUdp6(p: Ip6.Packet) {
        val b = p.raw; val o = p.dataOff
        if (p.dataLen < 8) return
        val len = B.u16(b, o + 4)
        if (len < 8 || len > p.dataLen) return
        if (B.checksum(b, o, len, Ip6.pseudo(p.src, p.dst, len, Ip.UDP)) != 0) return
        val qs = udpPorts[B.u16(b, o + 2)] ?: return
        val r = Reply(InetAddress.getByAddress(p.src), b.copyOfRange(o + 8, o + len), B.u16(b, o))
        qs.forEach { it.offer(r) }
    }

    internal fun sendTcp6(dst: ByteArray, src: ByteArray, seg: ByteArray) = sendIp6(dst, seg, 64, src, Ip.TCP)

    private fun onTcp6(p: Ip6.Packet, s: Tcp4.Seg) {
        val c = tcp[TcpConn.key6(s.dport, p.src, s.sport)]
        if (c != null) { c.onSegment(s); return }
        val l = listeners[s.dport]
        if (l != null && s.has(Tcp4.SYN) && !s.has(Tcp4.ACK)) {
            val conn = TcpConn(this, s.dport, 0, s.sport, p.src, p.dst)
            tcp[conn.key] = conn
            conn.passiveOpen(s) { l.offer(conn) }
            return
        }
        if (!s.has(Tcp4.RST)) {
            val ack = s.seq + s.data.size + (if (s.has(Tcp4.SYN)) 1 else 0) + (if (s.has(Tcp4.FIN)) 1 else 0)
            val seq = if (s.has(Tcp4.ACK)) s.ack else 0
            try { sendTcp6(p.src, p.dst, Tcp4.build6(p.dst, p.src, s.dport, s.sport, seq, ack, Tcp4.RST or Tcp4.ACK, 0, ByteArray(0))) } catch (_: Exception) {}
        }
    }

    /** TCP over IPv6; blocks until established. */
    fun connect6(dst: ByteArray, port: Int, timeoutMs: Int): TcpConn {
        val src = source6(dst)
        if (Ip6.isLinkLocal(src) && !Ip6.isLinkLocal(dst) && onLink6.none { Ip6.samePrefix(it.a, dst, it.len) })
            throw java.net.NoRouteToHostException("Keine IPv6-Adresse am eigenen Adapter (kein Router-Angebot)")
        try { nextHop6(dst) ?: throw java.net.NoRouteToHostException("Keine Antwort auf die Nachbar-Anfrage (NDP)") }
        catch (e: Unreachable) { throw java.net.NoRouteToHostException(e.message) }
        val c = TcpConn(this, freePort(), 0, port, dst, src)
        tcp[c.key] = c
        try { c.activeOpen(timeoutMs) } catch (e: Exception) { tcp.remove(c.key); throw e }
        return c
    }

    private val pings6 = ConcurrentHashMap<Int, PingWait>()
    private val sweeps6 = ConcurrentHashMap<Int, LinkedBlockingQueue<Pair<ByteArray, Int>>>()
    private val sweepStart = ConcurrentHashMap<Int, Long>()

    /** One ICMPv6 echo; blocks up to [timeoutMs]. [df] is implied (IPv6 is never fragmented on the way). */
    fun ping6(dst: ByteArray, hops: Int = 64, payload: Int = 56, timeoutMs: Int = 1000): IcmpResult {
        val seq = pingSeq.incrementAndGet() and 0xFFFF
        val key = (pingId shl 16) or seq
        val w = PingWait(LinkedBlockingQueue(), System.nanoTime())
        pings6[key] = w
        try {
            val src = source6(dst)
            sendIp6(dst, Icmp6.echo(src, dst, Icmp6.ECHO, pingId, seq, ByteArray(payload) { (0x20 + it % 64).toByte() }), hops, src)
        } catch (e: MessageTooBig) {
            pings6.remove(key); return IcmpResult(IcmpResult.Status.TOO_BIG_LOCAL, mtu = e.mtu)
        } catch (e: Unreachable) {
            pings6.remove(key); return IcmpResult(IcmpResult.Status.UNREACH, code = if (e.message?.contains("Router") == true) 0 else 3)
        }
        return w.q.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS) ?: run { pings6.remove(key); IcmpResult(IcmpResult.Status.TIMEOUT) }
    }

    /** Echo to a multicast group (ff02::1 = all nodes): every answering host with its time in µs. */
    fun sweep6(group: ByteArray, timeoutMs: Int = 1500): List<Pair<ByteArray, Int>> {
        val seq = pingSeq.incrementAndGet() and 0xFFFF
        val key = (pingId shl 16) or seq
        val q = LinkedBlockingQueue<Pair<ByteArray, Int>>()
        sweeps6[key] = q; sweepStart[key] = System.nanoTime()
        try {
            sendIp6To(Ip6.multicastMac(group), linkLocal6, group, Icmp6.echo(linkLocal6, group, Icmp6.ECHO, pingId, seq, ByteArray(16)), 1)
            val out = LinkedHashMap<String, Pair<ByteArray, Int>>()
            val end = System.currentTimeMillis() + timeoutMs
            while (true) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) break
                val r = q.poll(left, TimeUnit.MILLISECONDS) ?: break
                out.putIfAbsent(key6(r.first), r)
            }
            return out.values.toList()
        } finally { sweeps6.remove(key); sweepStart.remove(key) }
    }

    companion object {
        fun addr(ip: Long): InetAddress = InetAddress.getByAddress(byteArrayOf((ip shr 24).toByte(), (ip shr 16).toByte(), (ip shr 8).toByte(), ip.toByte()))
        fun ip(a: InetAddress): Long = a.address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 255) }
    }
}
