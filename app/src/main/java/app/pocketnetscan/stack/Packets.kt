package app.pocketnetscan.stack

/**
 * Byte helpers and packet layouts for the own network stack (Phase 4). Plain Kotlin: runs on the
 * PC in tests and could move to other platforms.
 */
object B {
    fun u8(b: ByteArray, o: Int) = b[o].toInt() and 255
    fun u16(b: ByteArray, o: Int) = (u8(b, o) shl 8) or u8(b, o + 1)
    fun u32(b: ByteArray, o: Int) = (u16(b, o).toLong() shl 16) or u16(b, o + 2).toLong()
    fun u16le(b: ByteArray, o: Int) = u8(b, o) or (u8(b, o + 1) shl 8)
    fun u32le(b: ByteArray, o: Int) = u16le(b, o).toLong() or (u16le(b, o + 2).toLong() shl 16)
    fun put16(b: ByteArray, o: Int, v: Int) { b[o] = (v shr 8).toByte(); b[o + 1] = v.toByte() }
    fun put32(b: ByteArray, o: Int, v: Long) { put16(b, o, (v shr 16).toInt()); put16(b, o + 2, v.toInt()) }
    fun put16le(b: ByteArray, o: Int, v: Int) { b[o] = v.toByte(); b[o + 1] = (v shr 8).toByte() }
    fun put32le(b: ByteArray, o: Int, v: Long) { put16le(b, o, v.toInt()); put16le(b, o + 2, (v shr 16).toInt()) }

    /** Internet checksum (RFC 1071) over [len] bytes, starting with a partial [sum]. */
    fun checksum(b: ByteArray, off: Int, len: Int, sum: Long = 0): Int {
        var s = sum
        var i = off
        val end = off + len
        while (i + 1 < end) { s += u16(b, i); i += 2 }
        if (i < end) s += u8(b, i) shl 8
        while (s shr 16 != 0L) s = (s and 0xFFFF) + (s shr 16)
        return (s.inv() and 0xFFFF).toInt()
    }

    /** Sum of the IPv4 pseudo header for TCP/UDP checksums. */
    fun pseudo(src: Long, dst: Long, proto: Int, len: Int): Long =
        (src shr 16) + (src and 0xFFFF) + (dst shr 16) + (dst and 0xFFFF) + proto + len

    fun mac(s: String): ByteArray = s.split(':', '-').map { it.toInt(16).toByte() }.toByteArray()
    fun macStr(b: ByteArray, o: Int = 0) = (0 until 6).joinToString(":") { "%02x".format(b[o + it]) }
    fun ip(b: ByteArray, o: Int) = u32(b, o)
}

/** Ethernet II frames. */
object Eth {
    const val IPV4 = 0x0800; const val ARP = 0x0806; const val VLAN = 0x8100; const val LLDP = 0x88CC; const val IPV6 = 0x86DD
    val BROADCAST = ByteArray(6) { -1 }

    /** Parsed Ethernet header: [type] is the EtherType after an optional VLAN tag, or the 802.3 length. */
    class Frame(val raw: ByteArray, val dst: ByteArray, val src: ByteArray, val vlan: Int, val type: Int, val payload: Int) {
        val isBroadcast get() = dst.all { it == (-1).toByte() }
        val isMulticast get() = dst[0].toInt() and 1 != 0
    }

    fun parse(f: ByteArray): Frame? {
        if (f.size < 14) return null
        var type = B.u16(f, 12)
        var vlan = 0
        var off = 14
        if (type == VLAN && f.size >= 18) { vlan = B.u16(f, 14) and 0x0FFF; type = B.u16(f, 16); off = 18 }
        return Frame(f, f.copyOfRange(0, 6), f.copyOfRange(6, 12), vlan, type, off)
    }

    fun build(dst: ByteArray, src: ByteArray, type: Int, payload: ByteArray, vlan: Int = 0, pcp: Int = 0): ByteArray {
        val hdr = if (vlan > 0) 18 else 14
        val f = ByteArray(maxOf(hdr + payload.size, 60))   // pad to the Ethernet minimum (without FCS)
        System.arraycopy(dst, 0, f, 0, 6)
        System.arraycopy(src, 0, f, 6, 6)
        if (vlan > 0) { B.put16(f, 12, VLAN); B.put16(f, 14, (pcp shl 13) or (vlan and 0xFFF)); B.put16(f, 16, type) }
        else B.put16(f, 12, type)
        System.arraycopy(payload, 0, f, hdr, payload.size)
        return f
    }

    /** Multicast MAC of an IPv4 group (01:00:5e + low 23 bits). */
    fun multicastMac(ip: Long) = byteArrayOf(1, 0, 0x5e, ((ip shr 16) and 0x7F).toByte(), (ip shr 8).toByte(), ip.toByte())
}

/** ARP requests and replies (RFC 826). */
object Arp {
    const val REQUEST = 1; const val REPLY = 2

    class Packet(val op: Int, val senderMac: ByteArray, val senderIp: Long, val targetMac: ByteArray, val targetIp: Long)

    fun parse(b: ByteArray, o: Int): Packet? {
        if (b.size < o + 28 || B.u16(b, o) != 1 || B.u16(b, o + 2) != Eth.IPV4) return null
        return Packet(B.u16(b, o + 6), b.copyOfRange(o + 8, o + 14), B.ip(b, o + 14), b.copyOfRange(o + 18, o + 24), B.ip(b, o + 24))
    }

    fun build(op: Int, senderMac: ByteArray, senderIp: Long, targetMac: ByteArray, targetIp: Long): ByteArray {
        val p = ByteArray(28)
        B.put16(p, 0, 1); B.put16(p, 2, Eth.IPV4); p[4] = 6; p[5] = 4; B.put16(p, 6, op)
        System.arraycopy(senderMac, 0, p, 8, 6); B.put32(p, 14, senderIp)
        System.arraycopy(targetMac, 0, p, 18, 6); B.put32(p, 24, targetIp)
        return p
    }
}

/** IPv4 header (RFC 791). */
object Ip {
    const val ICMP = 1; const val TCP = 6; const val UDP = 17

    class Packet(val raw: ByteArray, val off: Int, val hdrLen: Int, val totalLen: Int, val id: Int, val df: Boolean, val mf: Boolean,
                 val fragOffset: Int, val ttl: Int, val proto: Int, val src: Long, val dst: Long) {
        val dataOff get() = off + hdrLen
        val dataLen get() = totalLen - hdrLen
        fun data() = raw.copyOfRange(dataOff, dataOff + dataLen)
    }

    fun parse(b: ByteArray, o: Int): Packet? {
        if (b.size < o + 20 || (B.u8(b, o) shr 4) != 4) return null
        val ihl = (B.u8(b, o) and 15) * 4
        val total = B.u16(b, o + 2)
        if (ihl < 20 || total < ihl || o + total > b.size) return null
        if (B.checksum(b, o, ihl) != 0) return null
        val flags = B.u16(b, o + 6)
        return Packet(b, o, ihl, total, B.u16(b, o + 4), flags and 0x4000 != 0, flags and 0x2000 != 0, (flags and 0x1FFF) * 8,
            B.u8(b, o + 8), B.u8(b, o + 9), B.ip(b, o + 12), B.ip(b, o + 16))
    }

    /**
     * Header quoted inside an ICMP error (header + first 8 bytes): no checksum or length check,
     * routers quote it with a changed TTL. [len] = bytes available.
     */
    fun parseQuoted(b: ByteArray, o: Int, len: Int): Packet? {
        if (len < 28 || (B.u8(b, o) shr 4) != 4) return null
        val ihl = (B.u8(b, o) and 15) * 4
        if (ihl < 20 || ihl + 8 > len) return null
        val flags = B.u16(b, o + 6)
        return Packet(b, o, ihl, minOf(B.u16(b, o + 2), len), B.u16(b, o + 4), flags and 0x4000 != 0, flags and 0x2000 != 0,
            (flags and 0x1FFF) * 8, B.u8(b, o + 8), B.u8(b, o + 9), B.ip(b, o + 12), B.ip(b, o + 16))
    }

    fun build(src: Long, dst: Long, proto: Int, data: ByteArray, id: Int, ttl: Int = 64, df: Boolean = false,
              mf: Boolean = false, fragOffset: Int = 0, tos: Int = 0): ByteArray {
        val p = ByteArray(20 + data.size)
        p[0] = 0x45; p[1] = tos.toByte(); B.put16(p, 2, p.size); B.put16(p, 4, id)
        B.put16(p, 6, (if (df) 0x4000 else 0) or (if (mf) 0x2000 else 0) or (fragOffset / 8))
        p[8] = ttl.toByte(); p[9] = proto.toByte(); B.put32(p, 12, src); B.put32(p, 16, dst)
        B.put16(p, 10, B.checksum(p, 0, 20))
        System.arraycopy(data, 0, p, 20, data.size)
        return p
    }
}

/** UDP datagrams over IPv4 and IPv6 (checksum with the matching pseudo header). */
object Udp4 {
    fun build(src: Long, dst: Long, sport: Int, dport: Int, data: ByteArray): ByteArray =
        make(sport, dport, data) { B.pseudo(src, dst, Ip.UDP, it) }

    /** UDP over IPv6 (checksum is mandatory there). */
    fun build6(src: ByteArray, dst: ByteArray, sport: Int, dport: Int, data: ByteArray): ByteArray =
        make(sport, dport, data) { Ip6.pseudo(src, dst, it, Ip.UDP) }

    private inline fun make(sport: Int, dport: Int, data: ByteArray, pseudo: (Int) -> Long): ByteArray {
        val u = ByteArray(8 + data.size)
        B.put16(u, 0, sport); B.put16(u, 2, dport); B.put16(u, 4, u.size)
        System.arraycopy(data, 0, u, 8, data.size)
        var c = B.checksum(u, 0, u.size, pseudo(u.size))
        if (c == 0) c = 0xFFFF
        B.put16(u, 6, c)
        return u
    }
}

/** ICMPv4 echo and error messages. */
object Icmp4 {
    const val ECHO_REPLY = 0; const val UNREACH = 3; const val ECHO = 8; const val TIME_EXCEEDED = 11

    fun echo(type: Int, id: Int, seq: Int, payload: ByteArray): ByteArray {
        val p = ByteArray(8 + payload.size)
        p[0] = type.toByte(); B.put16(p, 4, id); B.put16(p, 6, seq)
        System.arraycopy(payload, 0, p, 8, payload.size)
        B.put16(p, 2, B.checksum(p, 0, p.size))
        return p
    }
}

/** TCP segment layout. */
object Tcp4 {
    const val FIN = 1; const val SYN = 2; const val RST = 4; const val PSH = 8; const val ACK = 16

    class Seg(val sport: Int, val dport: Int, val seq: Long, val ack: Long, val flags: Int, val window: Int, val mss: Int,
              val data: ByteArray) {
        fun has(f: Int) = flags and f != 0
    }

    fun parse(ip: Ip.Packet): Seg? =
        if (ip.dataLen < 20) null else parse(ip.raw, ip.dataOff, ip.dataLen, B.pseudo(ip.src, ip.dst, Ip.TCP, ip.dataLen))

    fun parse6(ip: Ip6.Packet): Seg? =
        if (ip.dataLen < 20) null else parse(ip.raw, ip.dataOff, ip.dataLen, Ip6.pseudo(ip.src, ip.dst, ip.dataLen, Ip.TCP))

    private fun parse(b: ByteArray, o: Int, dataLen: Int, pseudo: Long): Seg? {
        if (B.checksum(b, o, dataLen, pseudo) != 0) return null
        val hl = (B.u8(b, o + 12) shr 4) * 4
        if (hl < 20 || hl > dataLen) return null
        var mss = 0
        var p = o + 20
        while (p < o + hl) {
            val kind = B.u8(b, p)
            if (kind == 0) break
            if (kind == 1) { p++; continue }
            val len = B.u8(b, p + 1)
            if (len < 2) break
            if (kind == 2 && len == 4) mss = B.u16(b, p + 2)
            p += len
        }
        return Seg(B.u16(b, o), B.u16(b, o + 2), B.u32(b, o + 4), B.u32(b, o + 8), B.u8(b, o + 13), B.u16(b, o + 14), mss,
            b.copyOfRange(o + hl, o + dataLen))
    }

    fun build(src: Long, dst: Long, sport: Int, dport: Int, seq: Long, ack: Long, flags: Int, window: Int, data: ByteArray, mss: Int = 0): ByteArray =
        make(sport, dport, seq, ack, flags, window, data, mss) { B.pseudo(src, dst, Ip.TCP, it) }

    fun build6(src: ByteArray, dst: ByteArray, sport: Int, dport: Int, seq: Long, ack: Long, flags: Int, window: Int, data: ByteArray, mss: Int = 0): ByteArray =
        make(sport, dport, seq, ack, flags, window, data, mss) { Ip6.pseudo(src, dst, it, Ip.TCP) }

    private inline fun make(sport: Int, dport: Int, seq: Long, ack: Long, flags: Int, window: Int, data: ByteArray, mss: Int, pseudo: (Int) -> Long): ByteArray {
        val hl = if (mss > 0) 24 else 20
        val t = ByteArray(hl + data.size)
        B.put16(t, 0, sport); B.put16(t, 2, dport); B.put32(t, 4, seq and 0xFFFFFFFFL); B.put32(t, 8, ack and 0xFFFFFFFFL)
        t[12] = ((hl / 4) shl 4).toByte(); t[13] = flags.toByte(); B.put16(t, 14, window.coerceIn(0, 65535))
        if (mss > 0) { t[20] = 2; t[21] = 4; B.put16(t, 22, mss) }
        System.arraycopy(data, 0, t, hl, data.size)
        B.put16(t, 16, B.checksum(t, 0, t.size, pseudo(t.size)))
        return t
    }
}
