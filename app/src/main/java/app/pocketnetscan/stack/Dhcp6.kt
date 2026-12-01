package app.pocketnetscan.stack

/** DHCPv6 messages (RFC 8415): just what a client needs for an address (IA_NA) and DNS servers. */
object Dhcp6 {
    const val CLIENT_PORT = 546; const val SERVER_PORT = 547
    const val SOLICIT = 1; const val ADVERTISE = 2; const val REQUEST = 3; const val RENEW = 5; const val REPLY = 7; const val INFO_REQUEST = 11
    const val OPT_CLIENTID = 1; const val OPT_SERVERID = 2; const val OPT_IA_NA = 3; const val OPT_IAADDR = 5; const val OPT_ORO = 6
    const val OPT_ELAPSED = 8; const val OPT_STATUS = 13; const val OPT_DNS = 23; const val OPT_DOMAINS = 24
    val ALL_SERVERS = Ip6.addr("ff02::1:2")

    /** DUID-LL from the MAC. */
    fun duid(mac: ByteArray) = byteArrayOf(0, 3, 0, 1) + mac

    fun opt(code: Int, body: ByteArray): ByteArray {
        val o = ByteArray(4 + body.size)
        B.put16(o, 0, code); B.put16(o, 2, body.size)
        System.arraycopy(body, 0, o, 4, body.size)
        return o
    }

    private fun u16(v: Int) = ByteArray(2).also { B.put16(it, 0, v) }
    private fun u32(v: Long) = ByteArray(4).also { B.put32(it, 0, v) }

    /** IA_NA with IAID 1; [addr] asks for (or renews) that address. */
    fun iaNa(addr: ByteArray? = null) = opt(OPT_IA_NA, u32(1) + u32(0) + u32(0) +
        (if (addr != null) opt(OPT_IAADDR, addr + u32(0) + u32(0)) else ByteArray(0)))

    fun build(type: Int, xid: Int, mac: ByteArray, vararg opts: ByteArray): ByteArray {
        var m = byteArrayOf(type.toByte(), (xid shr 16).toByte(), (xid shr 8).toByte(), xid.toByte())
        m += opt(OPT_CLIENTID, duid(mac)) + opt(OPT_ELAPSED, u16(0)) + opt(OPT_ORO, u16(OPT_DNS) + u16(OPT_DOMAINS))
        for (o in opts) m += o
        return m
    }

    /** Parsed server message. */
    class Msg(val type: Int, val xid: Int, val serverId: ByteArray?, val clientId: ByteArray?, val address: ByteArray?,
              val preferred: Long, val valid: Long, val t1: Long, val t2: Long, val dns: List<ByteArray>, val status: Int, val statusText: String)

    fun parse(b: ByteArray): Msg? {
        if (b.size < 4) return null
        var serverId: ByteArray? = null; var clientId: ByteArray? = null; var addr: ByteArray? = null
        var pref = 0L; var valid = 0L; var t1 = 0L; var t2 = 0L; var status = 0; var statusText = ""
        val dns = ArrayList<ByteArray>()
        fun walk(o0: Int, end: Int, inIa: Boolean) {
            var o = o0
            while (o + 4 <= end) {
                val code = B.u16(b, o); val len = B.u16(b, o + 2); val d = o + 4
                if (d + len > end) return
                when (code) {
                    OPT_SERVERID -> serverId = b.copyOfRange(d, d + len)
                    OPT_CLIENTID -> clientId = b.copyOfRange(d, d + len)
                    OPT_DNS -> for (i in 0 until len / 16) dns += b.copyOfRange(d + i * 16, d + i * 16 + 16)
                    OPT_STATUS -> if (len >= 2) { status = B.u16(b, d); statusText = String(b, d + 2, len - 2, Charsets.UTF_8) }
                    OPT_IA_NA -> if (len >= 12) { t1 = B.u32(b, d + 4); t2 = B.u32(b, d + 8); walk(d + 12, d + len, true) }
                    OPT_IAADDR -> if (inIa && len >= 24) {
                        addr = b.copyOfRange(d, d + 16); pref = B.u32(b, d + 16); valid = B.u32(b, d + 20)
                        walk(d + 24, d + len, true)
                    }
                }
                o = d + len
            }
        }
        walk(4, b.size, false)
        return Msg(B.u8(b, 0), (B.u8(b, 1) shl 16) or (B.u8(b, 2) shl 8) or B.u8(b, 3), serverId, clientId, addr, pref, valid, t1, t2, dns, status, statusText)
    }
}
