package app.pocketnetscan.stack

/** IPv6 packet layout and helpers for the own stack (addresses as 16-byte arrays). */
object Ip6 {
    const val HOP_BY_HOP = 0; const val ICMP6 = 58

    val ALL_NODES = addr("ff02::1")
    val ALL_ROUTERS = addr("ff02::2")
    val MLDV2_ROUTERS = addr("ff02::16")
    val UNSPECIFIED = ByteArray(16)

    /**
     * Parsed packet; [dataOff]/[dataLen] point behind a hop-by-hop header if there is one,
     * [next] is the upper protocol.
     */
    class Packet(val raw: ByteArray, val off: Int, val payloadLen: Int, val next: Int, val hops: Int, val src: ByteArray, val dst: ByteArray,
                 val dataOff: Int, val dataLen: Int)

    fun parse(b: ByteArray, o: Int): Packet? {
        if (b.size < o + 40 || (B.u8(b, o) shr 4) != 6) return null
        val plen = B.u16(b, o + 4)
        if (o + 40 + plen > b.size) return null
        var next = B.u8(b, o + 6)
        var d = o + 40
        if (next == HOP_BY_HOP) {
            if (plen < 8) return null
            next = B.u8(b, d)
            d += (B.u8(b, d + 1) + 1) * 8
            if (d > o + 40 + plen) return null
        }
        return Packet(b, o, plen, next, B.u8(b, o + 7), b.copyOfRange(o + 8, o + 24), b.copyOfRange(o + 24, o + 40), d, o + 40 + plen - d)
    }

    fun build(src: ByteArray, dst: ByteArray, next: Int, data: ByteArray, hops: Int = 64, ext: ByteArray? = null): ByteArray {
        val e = ext ?: ByteArray(0)
        val p = ByteArray(40 + e.size + data.size)
        p[0] = 0x60
        B.put16(p, 4, e.size + data.size)
        p[6] = (if (ext != null) HOP_BY_HOP else next).toByte()
        p[7] = hops.toByte()
        System.arraycopy(src, 0, p, 8, 16); System.arraycopy(dst, 0, p, 24, 16)
        System.arraycopy(e, 0, p, 40, e.size)
        System.arraycopy(data, 0, p, 40 + e.size, data.size)
        return p
    }

    /** Sum of the IPv6 pseudo header (RFC 8200 8.1). */
    fun pseudo(src: ByteArray, dst: ByteArray, len: Int, next: Int): Long {
        var s = 0L
        for (i in 0 until 16 step 2) { s += B.u16(src, i); s += B.u16(dst, i) }
        return s + (len.toLong() shr 16) + (len and 0xFFFF) + next
    }

    fun text(a: ByteArray): String = app.pocketnetscan.net.V6.text(a)
    fun addr(s: String): ByteArray = java.net.InetAddress.getByName(s).address
    fun isMulticast(a: ByteArray) = a[0] == 0xff.toByte()
    fun isLinkLocal(a: ByteArray) = a[0] == 0xfe.toByte() && (a[1].toInt() and 0xc0) == 0x80
    fun isUnspecified(a: ByteArray) = a.all { it == 0.toByte() }
    /** Link-local scope: link-local unicast or ff02:: multicast. */
    fun linkScope(a: ByteArray) = isLinkLocal(a) || (isMulticast(a) && (a[1].toInt() and 0x0f) == 2)

    /** Interface ID from the MAC (modified EUI-64, RFC 4291). */
    fun eui64(prefix: ByteArray, mac: ByteArray): ByteArray {
        val a = prefix.copyOf(16)
        a[8] = (mac[0].toInt() xor 0x02).toByte(); a[9] = mac[1]; a[10] = mac[2]
        a[11] = 0xff.toByte(); a[12] = 0xfe.toByte()
        a[13] = mac[3]; a[14] = mac[4]; a[15] = mac[5]
        return a
    }

    fun linkLocal(mac: ByteArray) = eui64(byteArrayOf(0xfe.toByte(), 0x80.toByte()), mac)

    /** ff02::1:ffXX:XXXX of an address (neighbour solicitations go there). */
    fun solicitedNode(a: ByteArray) = addr("ff02::1:ff00:0").also { it[13] = a[13]; it[14] = a[14]; it[15] = a[15] }

    /** 33:33 + last 4 bytes. */
    fun multicastMac(a: ByteArray) = byteArrayOf(0x33, 0x33, a[12], a[13], a[14], a[15])

    /** First [bits] bits equal. */
    fun samePrefix(a: ByteArray, b: ByteArray, bits: Int): Boolean {
        for (i in 0 until bits) {
            val m = 0x80 ushr (i % 8)
            if ((a[i / 8].toInt() and m) != (b[i / 8].toInt() and m)) return false
        }
        return true
    }
}

/** ICMPv6 messages (with checksum). */
object Icmp6 {
    const val UNREACH = 1; const val TOO_BIG = 2; const val TIME_EXCEEDED = 3; const val ECHO = 128; const val ECHO_REPLY = 129
    const val MLD_QUERY = 130; const val RS = 133; const val RA = 134; const val NS = 135; const val NA = 136; const val MLD2_REPORT = 143

    fun build(src: ByteArray, dst: ByteArray, type: Int, code: Int, body: ByteArray): ByteArray {
        val p = ByteArray(4 + body.size)
        p[0] = type.toByte(); p[1] = code.toByte()
        System.arraycopy(body, 0, p, 4, body.size)
        B.put16(p, 2, B.checksum(p, 0, p.size, Ip6.pseudo(src, dst, p.size, Ip6.ICMP6)))
        return p
    }

    fun echo(src: ByteArray, dst: ByteArray, type: Int, id: Int, seq: Int, payload: ByteArray): ByteArray {
        val b = ByteArray(4 + payload.size)
        B.put16(b, 0, id); B.put16(b, 2, seq)
        System.arraycopy(payload, 0, b, 4, payload.size)
        return build(src, dst, type, 0, b)
    }

    /** Link-layer address option (1 = source, 2 = target). */
    private fun llOpt(type: Int, mac: ByteArray) = byteArrayOf(type.toByte(), 1) + mac

    fun ns(src: ByteArray, dst: ByteArray, target: ByteArray, mac: ByteArray?): ByteArray =
        build(src, dst, NS, 0, ByteArray(4) + target + (if (mac != null) llOpt(1, mac) else ByteArray(0)))

    fun na(src: ByteArray, dst: ByteArray, target: ByteArray, mac: ByteArray, solicited: Boolean): ByteArray {
        val flags = ByteArray(4); flags[0] = (if (solicited) 0x60 else 0x20).toByte()   // S + O
        return build(src, dst, NA, 0, flags + target + llOpt(2, mac))
    }

    fun rs(src: ByteArray, mac: ByteArray?): ByteArray =
        build(src, Ip6.ALL_ROUTERS, RS, 0, ByteArray(4) + (if (mac != null) llOpt(1, mac) else ByteArray(0)))

    /** MLDv2 report: join [groups] (so switches with MLD snooping forward them to us). */
    fun mldReport(src: ByteArray, groups: List<ByteArray>): ByteArray {
        val body = ByteArray(4 + groups.size * 20)
        B.put16(body, 2, groups.size)
        groups.forEachIndexed { i, g -> val o = 4 + i * 20; body[o] = 4 /* CHANGE_TO_EXCLUDE = join */; System.arraycopy(g, 0, body, o + 4, 16) }
        return build(src, Ip6.MLDV2_ROUTERS, MLD2_REPORT, 0, body)
    }

    /** Hop-by-hop header with router alert (MLD). */
    val ROUTER_ALERT = byteArrayOf(ICMP_NEXT, 0, 5, 2, 0, 0, 1, 0)
    private const val ICMP_NEXT: Byte = 58

    /** Options of an ND message from [o] to [end]: type → list of option bodies (offset, length in bytes). */
    fun options(b: ByteArray, o: Int, end: Int): List<Triple<Int, Int, Int>> {
        val out = ArrayList<Triple<Int, Int, Int>>()
        var p = o
        while (p + 2 <= end) {
            val len = B.u8(b, p + 1) * 8
            if (len == 0 || p + len > end) break
            out += Triple(B.u8(b, p), p, len)
            p += len
        }
        return out
    }
}
