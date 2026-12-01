package app.pocketnetscan.stack

import java.net.InetAddress

/** DHCP (RFC 2131/2132): packets, client and the "which DHCP servers answer?" test. */
object Dhcp {
    const val DISCOVER = 1; const val OFFER = 2; const val REQUEST = 3; const val DECLINE = 4; const val ACK = 5; const val NAK = 6; const val RELEASE = 7

    val typeNames = mapOf(1 to "DISCOVER", 2 to "OFFER", 3 to "REQUEST", 4 to "DECLINE", 5 to "ACK", 6 to "NAK", 7 to "RELEASE", 8 to "INFORM")

    /** Names of common options for the test display. */
    val optionNames = mapOf(1 to "Subnetzmaske", 3 to "Router", 6 to "DNS-Server", 12 to "Hostname", 15 to "Domäne", 28 to "Broadcast",
        42 to "NTP-Server", 43 to "Herstellerspezifisch", 44 to "WINS-Server", 51 to "Lease-Dauer", 53 to "Nachrichtentyp", 54 to "Server-ID",
        58 to "Erneuern (T1)", 59 to "Neu binden (T2)", 60 to "Hersteller-Klasse", 66 to "TFTP-Server", 67 to "Bootdatei", 119 to "Suchdomänen",
        121 to "Statische Routen", 138 to "CAPWAP-Controller", 150 to "TFTP-Server (Cisco)", 252 to "Proxy (WPAD)")

    class Packet(val op: Int, val xid: Long, val yiaddr: Long, val siaddr: Long, val chaddr: ByteArray, val options: Map<Int, ByteArray>,
                 val file: String = "") {
        val type: Int get() = options[53]?.getOrNull(0)?.toInt()?.and(255) ?: 0
        fun ip(opt: Int): Long? = options[opt]?.takeIf { it.size >= 4 }?.let { B.ip(it, 0) }
        fun ips(opt: Int): List<Long> = options[opt]?.let { o -> (0 until o.size / 4).map { B.ip(o, it * 4) } } ?: emptyList()
        fun u32(opt: Int): Long? = options[opt]?.takeIf { it.size >= 4 }?.let { B.u32(it, 0) }
        fun text(opt: Int): String? = options[opt]?.let { String(it, Charsets.UTF_8).trimEnd('\u0000') }
        val serverId: Long? get() = ip(54)
        val prefix: Int get() = ip(1)?.let { java.lang.Long.bitCount(it) } ?: 24
    }

    fun build(type: Int, xid: Long, mac: ByteArray, requested: Long = 0, server: Long = 0, ciaddr: Long = 0, hostname: String = "PocketNETScan"): ByteArray {
        val opts = java.io.ByteArrayOutputStream()
        fun opt(code: Int, data: ByteArray) { opts.write(code); opts.write(data.size); opts.write(data) }
        fun ip4(v: Long) = ByteArray(4).also { B.put32(it, 0, v) }
        opt(53, byteArrayOf(type.toByte()))
        opt(61, byteArrayOf(1) + mac)                              // client identifier
        if (requested != 0L) opt(50, ip4(requested))
        if (server != 0L) opt(54, ip4(server))
        opt(12, hostname.toByteArray())
        opt(55, intArrayOf(1, 3, 6, 15, 28, 42, 51, 54, 58, 59, 66, 67, 119, 121, 150, 252).map { it.toByte() }.toByteArray())   // parameter request list
        opt(57, byteArrayOf(0x05, 0xDC.toByte()))                  // max message size 1500
        opts.write(255)
        val p = ByteArray(240 + opts.size()).let { if (it.size < 300) ByteArray(300) else it }
        p[0] = 1; p[1] = 1; p[2] = 6
        B.put32(p, 4, xid)
        B.put16(p, 10, if (ciaddr == 0L) 0x8000 else 0)          // broadcast flag: we cannot receive unicast before we have the address
        B.put32(p, 12, ciaddr)
        System.arraycopy(mac, 0, p, 28, 6)
        B.put32(p, 236, 0x63825363)                                // magic cookie
        val o = opts.toByteArray()
        System.arraycopy(o, 0, p, 240, o.size)
        return p
    }

    fun parse(d: ByteArray): Packet? {
        if (d.size < 240 || B.u32(d, 236) != 0x63825363L) return null
        val opts = linkedMapOf<Int, ByteArray>()
        var p = 240
        while (p < d.size) {
            val code = B.u8(d, p)
            if (code == 255) break
            if (code == 0) { p++; continue }
            if (p + 1 >= d.size) break
            val len = B.u8(d, p + 1)
            if (p + 2 + len > d.size) break
            opts[code] = (opts[code] ?: ByteArray(0)) + d.copyOfRange(p + 2, p + 2 + len)   // long options may be split (RFC 3396)
            p += 2 + len
        }
        val file = String(d, 108, 128, Charsets.ISO_8859_1).trimEnd('\u0000')
        return Packet(B.u8(d, 0), B.u32(d, 4), B.ip(d, 16), B.ip(d, 20), d.copyOfRange(28, 34), opts, file)
    }

    /** Readable value of an option for the test display. */
    fun describe(code: Int, v: ByteArray): String = when (code) {
        1, 3, 6, 28, 42, 44, 54, 150 -> (0 until v.size / 4).joinToString(", ") { ipStr(B.ip(v, it * 4)) }
        51, 58, 59 -> if (v.size >= 4) duration(B.u32(v, 0)) else ""
        53 -> typeNames[v.getOrNull(0)?.toInt() ?: 0] ?: "?"
        12, 15, 60, 66, 67, 252 -> String(v, Charsets.UTF_8).trimEnd('\u0000')
        119 -> try { app.pocketnetscan.net.Dns.readName(v + byteArrayOf(0), 0).first } catch (_: Exception) { hex(v) }
        else -> if (v.all { it in 32..126 }) String(v) else hex(v)
    }

    fun hex(v: ByteArray) = v.joinToString(" ") { "%02x".format(it) }
    fun ipStr(v: Long) = "${(v shr 24) and 255}.${(v shr 16) and 255}.${(v shr 8) and 255}.${v and 255}"
    fun duration(s: Long): String = when {
        s == 0xFFFFFFFFL -> "unbegrenzt"
        s >= 86400 -> "%d T %d h".format(s / 86400, (s % 86400) / 3600)
        s >= 3600 -> "%d h %d min".format(s / 3600, (s % 3600) / 60)
        else -> "$s s"
    }

    private val bcast: InetAddress = InetAddress.getByName("255.255.255.255")

    /** Collects all OFFERs to one DISCOVER (several servers = possibly a rogue DHCP server). Does not take an address. */
    fun test(stack: NetStack, waitMs: Long = 4000): List<Packet> {
        val xid = System.nanoTime() and 0xFFFFFFFFL
        val u = stack.udp(68)
        try {
            val out = mutableListOf<Packet>()
            u.send(bcast, 67, build(DISCOVER, xid, stack.mac))
            val end = System.currentTimeMillis() + waitMs
            var resent = false
            while (true) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) break
                if (!resent && left < waitMs / 2 && out.isEmpty()) { u.send(bcast, 67, build(DISCOVER, xid, stack.mac)); resent = true }
                val r = u.receive(minOf(left, 500).toInt()) ?: continue
                val p = parse(r.data) ?: continue
                if (p.op == 2 && p.xid == xid && p.type == OFFER && out.none { it.serverId == p.serverId && it.yiaddr == p.yiaddr }) out += p
            }
            return out
        } finally { u.close() }
    }

    data class Lease(val config: IpConfig, val server: Long, val leaseSec: Long, val obtained: Long, val ack: Packet)

    /** Full exchange DISCOVER → OFFER → REQUEST → ACK; null if no server answers. Configures nothing itself. */
    fun obtain(stack: NetStack, timeoutMs: Long = 10_000, previous: Long = 0): Lease? {
        val xid = System.nanoTime() and 0xFFFFFFFFL
        val u = stack.udp(68)
        try {
            val end = System.currentTimeMillis() + timeoutMs
            var offer: Packet? = null
            var nextSend = 0L
            while (offer == null) {
                val now = System.currentTimeMillis()
                if (now > end) return null
                if (now >= nextSend) { u.send(bcast, 67, build(DISCOVER, xid, stack.mac, previous)); nextSend = now + 2000 }
                val r = u.receive(500) ?: continue
                val p = parse(r.data) ?: continue
                if (p.op == 2 && p.xid == xid && p.type == OFFER && p.chaddr.contentEquals(stack.mac)) offer = p
            }
            val server = offer.serverId ?: 0
            nextSend = 0
            while (true) {
                val now = System.currentTimeMillis()
                if (now > end) return null
                if (now >= nextSend) { u.send(bcast, 67, build(REQUEST, xid, stack.mac, offer.yiaddr, server)); nextSend = now + 2000 }
                val r = u.receive(500) ?: continue
                val p = parse(r.data) ?: continue
                if (p.op != 2 || p.xid != xid) continue
                if (p.type == NAK) return null
                if (p.type == ACK) {
                    val cfg = IpConfig(p.yiaddr, p.prefix, p.ips(3).firstOrNull() ?: 0, p.ips(6), p.text(15) ?: "")
                    return Lease(cfg, server, p.u32(51) ?: 3600, System.currentTimeMillis(), p)
                }
            }
        } finally { u.close() }
    }

    /** Gives the address back (on stop). */
    fun release(stack: NetStack, lease: Lease) {
        try {
            val u = stack.udp(68)
            u.send(NetStack.addr(lease.server), 67, build(RELEASE, System.nanoTime() and 0xFFFFFFFFL, stack.mac, server = lease.server, ciaddr = lease.config.ip))
            u.close()
        } catch (_: Exception) {}
    }
}
