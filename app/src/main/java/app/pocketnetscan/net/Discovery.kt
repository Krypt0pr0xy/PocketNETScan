package app.pocketnetscan.net

import java.io.ByteArrayOutputStream
import java.net.InetAddress

/** NetBIOS node status (UDP 137): computer name, workgroup and MAC of Windows PCs and Samba/NAS. */
object NetBios {
    data class Info(val name: String, val group: String, val mac: String)

    const val PORT = 137

    /** Node status request for the wildcard name "*". */
    fun request(txid: Int = 0x4E53): ByteArray {
        val b = ByteArrayOutputStream()
        b.write(byteArrayOf((txid shr 8).toByte(), txid.toByte(), 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        b.write(encodeName("*", 0))
        b.write(byteArrayOf(0, 0x21, 0, 1)) // NBSTAT, IN
        return b.toByteArray()
    }

    /** First-level NetBIOS name encoding: 16 bytes → 32 letters 'A'..'P', with length and terminator. */
    fun encodeName(name: String, suffix: Int): ByteArray {
        val raw = ByteArray(16)
        val n = name.toByteArray(Charsets.US_ASCII)
        val pad: Byte = if (name == "*") 0 else 0x20
        for (i in 0 until 15) raw[i] = if (i < n.size) n[i] else pad
        raw[15] = suffix.toByte()
        val out = ByteArray(34)
        out[0] = 32
        for (i in 0 until 16) {
            val v = raw[i].toInt() and 255
            out[1 + 2 * i] = ('A'.code + (v shr 4)).toByte()
            out[2 + 2 * i] = ('A'.code + (v and 15)).toByte()
        }
        out[33] = 0
        return out
    }

    fun parse(d: ByteArray): Info? = try {
        if (d.size < 12 || (d[2].toInt() and 0x80) == 0) null else {
            var p = 12
            // answer name: either a pointer or labels
            if ((d[p].toInt() and 0xC0) == 0xC0) p += 2 else { while (d[p].toInt() != 0) p += (d[p].toInt() and 255) + 1; p++ }
            val type = ((d[p].toInt() and 255) shl 8) or (d[p + 1].toInt() and 255)
            if (type != 0x21) null else {
                p += 10 // type, class, ttl, rdlength
                val count = d[p].toInt() and 255
                p++
                var name = ""
                var group = ""
                repeat(count) {
                    val n = String(d, p, 15, Charsets.ISO_8859_1).trimEnd(' ', '\u0000')
                    val suffix = d[p + 15].toInt() and 255
                    val isGroup = (d[p + 16].toInt() and 0x80) != 0
                    if (suffix == 0x00 && !isGroup && name.isEmpty()) name = n
                    if (suffix == 0x20 && !isGroup && name.isEmpty()) name = n
                    if (suffix == 0x00 && isGroup && group.isEmpty()) group = n
                    p += 18
                }
                val mac = if (p + 6 <= d.size) Mac.of(d, p).takeIf { !Mac.isZero(it) } ?: "" else ""
                if (name.isEmpty() && mac.isEmpty()) null else Info(name, group, mac)
            }
        }
    } catch (_: IndexOutOfBoundsException) { null }

    suspend fun scan(hosts: List<InetAddress>, udp: UdpFactory = DatagramUdp.DEFAULT, waitMs: Long = 1500, port: Int = PORT): Map<Long, Info> =
        Udp.burst(hosts.map { it to port }, { request() }, waitMs, udp)
            .mapNotNull { r -> parse(r.data)?.let { Ipv4.of(r.from)?.to(it) } }.toMap()
}

/** DNS message encoding/decoding (mDNS discovery and the DNS tool). */
object Dns {
    const val A = 1; const val NS = 2; const val CNAME = 5; const val SOA = 6; const val PTR = 12; const val MX = 15
    const val TXT = 16; const val AAAA = 28; const val SRV = 33; const val CAA = 257; const val ANY = 255

    val typeNames = mapOf(A to "A", NS to "NS", CNAME to "CNAME", SOA to "SOA", PTR to "PTR", MX to "MX", TXT to "TXT",
        AAAA to "AAAA", SRV to "SRV", CAA to "CAA", ANY to "ANY")

    fun typeName(t: Int) = typeNames[t] ?: "TYPE$t"

    val rcodes = mapOf(0 to "NOERROR", 1 to "FORMERR", 2 to "SERVFAIL", 3 to "NXDOMAIN", 4 to "NOTIMP", 5 to "REFUSED")

    fun query(name: String, type: Int, id: Int = 0, unicastResponse: Boolean = false, recursion: Boolean = false): ByteArray {
        val b = ByteArrayOutputStream()
        b.write(byteArrayOf((id shr 8).toByte(), id.toByte(), if (recursion) 1 else 0, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        for (label in name.trimEnd('.').split('.').filter { it.isNotEmpty() }) {
            val l = label.toByteArray(Charsets.UTF_8)
            b.write(l.size); b.write(l)
        }
        b.write(0)
        val cls = if (unicastResponse) 0x8001 else 1
        b.write(byteArrayOf((type shr 8).toByte(), type.toByte(), (cls shr 8).toByte(), cls.toByte()))
        return b.toByteArray()
    }

    /** Reads a (possibly compressed) name at [start]; returns the name and the offset after it. */
    fun readName(d: ByteArray, start: Int): Pair<String, Int> {
        val labels = mutableListOf<String>()
        var p = start
        var end = -1
        var jumps = 0
        while (true) {
            val len = d[p].toInt() and 255
            when {
                len == 0 -> { p++; break }
                len and 0xC0 == 0xC0 -> {
                    if (end < 0) end = p + 2
                    p = ((len and 0x3F) shl 8) or (d[p + 1].toInt() and 255)
                    if (++jumps > 20) throw IndexOutOfBoundsException("loop")
                }
                else -> { labels += String(d, p + 1, len, Charsets.UTF_8); p += len + 1 }
            }
        }
        return labels.joinToString(".") to (if (end >= 0) end else p)
    }

    enum class Section { ANSWER, AUTHORITY, ADDITIONAL }

    data class Record(val name: String, val type: Int, val data: String, val ttl: Long = 0, val section: Section = Section.ANSWER) {
        val typeName: String get() = Dns.typeName(type)
    }

    data class Message(
        val id: Int, val rcode: Int, val authoritative: Boolean, val truncated: Boolean, val recursionAvailable: Boolean,
        val records: List<Record>,
    ) {
        val rcodeName: String get() = rcodes[rcode] ?: "RCODE$rcode"
        val answers: List<Record> get() = records.filter { it.section == Section.ANSWER }
    }

    private fun u16(d: ByteArray, p: Int) = ((d[p].toInt() and 255) shl 8) or (d[p + 1].toInt() and 255)
    private fun u32(d: ByteArray, p: Int) = (u16(d, p).toLong() shl 16) or u16(d, p + 2).toLong()

    private fun rdata(d: ByteArray, type: Int, rd: Int, len: Int): String = when (type) {
        A -> if (len == 4) (0 until 4).joinToString(".") { "${d[rd + it].toInt() and 255}" } else ""
        AAAA -> if (len == 16) V6.text(d.copyOfRange(rd, rd + 16)) else ""
        NS, CNAME, PTR -> readName(d, rd).first
        MX -> "${u16(d, rd)} ${readName(d, rd + 2).first}"
        SRV -> "${u16(d, rd)} ${u16(d, rd + 2)} ${u16(d, rd + 4)} ${readName(d, rd + 6).first}"
        SOA -> {
            val (m, p1) = readName(d, rd)
            val (r, p2) = readName(d, p1)
            "$m $r ${u32(d, p2)} ${u32(d, p2 + 4)} ${u32(d, p2 + 8)} ${u32(d, p2 + 12)} ${u32(d, p2 + 16)}"
        }
        TXT -> {
            val parts = mutableListOf<String>()
            var p = rd
            while (p < rd + len) { val l = d[p].toInt() and 255; parts += "\"" + String(d, p + 1, l, Charsets.UTF_8) + "\""; p += l + 1 }
            parts.joinToString(" ")
        }
        CAA -> { val tl = d[rd + 1].toInt() and 255; "${d[rd].toInt() and 255} ${String(d, rd + 2, tl)} \"${String(d, rd + 2 + tl, len - 2 - tl)}\"" }
        else -> d.copyOfRange(rd, rd + len).joinToString("") { "%02x".format(it) }
    }

    /** Parses a whole message; null if it is broken. */
    fun parse(d: ByteArray): Message? = try {
        val qd = u16(d, 4)
        val counts = listOf(u16(d, 6) to Section.ANSWER, u16(d, 8) to Section.AUTHORITY, u16(d, 10) to Section.ADDITIONAL)
        var p = 12
        repeat(qd) { p = readName(d, p).second + 4 }
        val out = mutableListOf<Record>()
        for ((n, sec) in counts) repeat(n) {
            val (name, q) = readName(d, p)
            val type = u16(d, q)
            val ttl = u32(d, q + 4)
            val len = u16(d, q + 8)
            val rd = q + 10
            if (rd + len > d.size) throw IndexOutOfBoundsException("rdata")
            if (type != 41) out += Record(name, type, rdata(d, type, rd, len), ttl, sec) // 41 = OPT (EDNS), not shown
            p = rd + len
        }
        Message(u16(d, 0), d[3].toInt() and 15, d[2].toInt() and 4 != 0, d[2].toInt() and 2 != 0, d[3].toInt() and 0x80 != 0, out)
    } catch (_: IndexOutOfBoundsException) { null } catch (_: java.net.UnknownHostException) { null }

    /** Answer and additional records (mDNS puts names in both). */
    fun answers(d: ByteArray): List<Record> = parse(d)?.records ?: emptyList()

    fun reverseName(ip: Long) = "${ip and 255}.${(ip shr 8) and 255}.${(ip shr 16) and 255}.${(ip shr 24) and 255}.in-addr.arpa"

    /** Reverse name for an IPv4 or IPv6 address text, null if it is no address. */
    fun reverseOf(text: String): String? {
        Ipv4.parse(text)?.let { return reverseName(it) }
        if (':' !in text) return null
        val a = try { java.net.InetAddress.getByName(text) } catch (_: Exception) { return null }
        if (a !is java.net.Inet6Address) return null
        return a.address.joinToString("") { "%02x".format(it) }.reversed().toCharArray().joinToString(".") + ".ip6.arpa"
    }

    data class Response(val message: Message?, val ms: Long, val server: String, val viaTcp: Boolean, val error: String = "")

    /**
     * Asks [server] directly (UDP, TCP if the answer is truncated) over the given transports.
     */
    suspend fun lookup(
        server: java.net.InetAddress, name: String, type: Int, port: Int = 53, timeoutMs: Int = 3000,
        udp: UdpFactory = DatagramUdp.DEFAULT, tcpFactory: javax.net.SocketFactory = javax.net.SocketFactory.getDefault(),
    ): Response = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val id = (System.nanoTime() and 0xFFFF).toInt()
        val q = query(name, type, id, recursion = true)
        val t0 = System.nanoTime()
        fun ms() = (System.nanoTime() - t0) / 1_000_000
        val srv = server.hostAddress ?: ""
        try {
            var data: ByteArray? = null
            udp.open().use { s ->
                s.send(server, port, q)
                val end = System.currentTimeMillis() + timeoutMs
                while (data == null) {
                    val left = (end - System.currentTimeMillis()).toInt()
                    if (left <= 0) throw java.net.SocketTimeoutException()
                    val pk = s.receive(left) ?: throw java.net.SocketTimeoutException()
                    if (pk.data.size >= 12 && u16(pk.data, 0) == id) data = pk.data
                }
            }
            val m = data?.let { parse(it) }
            if (m != null && !m.truncated) return@withContext Response(m, ms(), srv, false)
            // truncated: ask again over TCP (2-byte length prefix)
            tcpFactory.createSocket().use { s ->
                s.connect(java.net.InetSocketAddress(server, port), timeoutMs)
                s.soTimeout = timeoutMs
                val o = s.getOutputStream()
                o.write(byteArrayOf((q.size shr 8).toByte(), q.size.toByte())); o.write(q); o.flush()
                val i = java.io.DataInputStream(s.getInputStream())
                val len = i.readUnsignedShort()
                val buf = ByteArray(len)
                i.readFully(buf)
                Response(parse(buf), ms(), srv, true)
            }
        } catch (e: java.net.SocketTimeoutException) {
            Response(null, ms(), srv, false, "Keine Antwort vom Server")
        } catch (e: java.io.IOException) {
            Response(null, ms(), srv, false, e.message ?: e.javaClass.simpleName)
        }
    }
}

/**
 * mDNS/Bonjour name of each host: a reverse (PTR) query sent unicast to the host's port 5353
 * from an ordinary port. Responders (Apple, Avahi on Linux/NAS, printers, many IoT devices)
 * answer it directly to the sender ("legacy unicast").
 */
object Mdns {
    const val PORT = 5353

    suspend fun names(hosts: List<InetAddress>, udp: UdpFactory = DatagramUdp.DEFAULT, waitMs: Long = 1500, port: Int = PORT): Map<Long, String> =
        Udp.burst(hosts.map { it to port }, { a -> Dns.query(Dns.reverseName(Ipv4.of(a)!!), Dns.PTR, id = 0x6D64) }, waitMs, udp)
            .mapNotNull { r ->
                val ip = Ipv4.of(r.from) ?: return@mapNotNull null
                val name = Dns.answers(r.data).firstOrNull { it.type == Dns.PTR && it.name.endsWith(".in-addr.arpa") }?.data
                name?.takeIf { it.isNotEmpty() }?.let { ip to it.removeSuffix(".") }
            }.toMap()
}

/** SSDP/UPnP: routers, TVs, cameras, NAS, printers answer an M-SEARCH with their description URL. */
object Ssdp {
    data class Answer(val location: String, val server: String, val st: String)
    data class Device(val friendlyName: String, val manufacturer: String, val model: String, val server: String)

    val group: InetAddress = InetAddress.getByName("239.255.255.250")
    const val PORT = 1900

    val search: ByteArray = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n" +
        "MX: 2\r\nST: ssdp:all\r\nUSER-AGENT: Android UPnP/1.1 PocketNETScan/1.0.0\r\n\r\n").toByteArray()

    fun parse(d: ByteArray): Answer? {
        val text = String(d, Charsets.ISO_8859_1)
        if (!text.startsWith("HTTP/1.1 200") && !text.startsWith("NOTIFY")) return null
        val h = text.split("\r\n", "\n").mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim().uppercase() to l.substring(it + 1).trim() } }.toMap()
        return Answer(h["LOCATION"] ?: "", h["SERVER"] ?: "", h["ST"] ?: h["NT"] ?: "")
    }

    /** friendlyName/manufacturer/modelName of the first (root) device in a UPnP description. */
    fun parseDescription(xml: String, server: String): Device {
        fun tag(t: String) = Regex("<$t>\\s*([^<]*?)\\s*</$t>", RegexOption.IGNORE_CASE).find(xml)?.groupValues?.get(1)?.let(::unescape) ?: ""
        return Device(tag("friendlyName"), tag("manufacturer"), listOf(tag("modelName"), tag("modelNumber")).filter { it.isNotEmpty() }.distinct().joinToString(" "), server)
    }

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")

    /** One answer per IP, preferring the root device. */
    suspend fun search(udp: UdpFactory = DatagramUdp.DEFAULT, waitMs: Long = 3000, target: InetAddress = group, port: Int = PORT): Map<Long, Answer> {
        val replies = Udp.burst(listOf(target to port), { search }, waitMs, udp, repeat = 2)
        val out = LinkedHashMap<Long, Answer>()
        for (r in replies) {
            val ip = Ipv4.of(r.from) ?: continue
            val a = parse(r.data) ?: continue
            val old = out[ip]
            if (old == null || (a.st.contains("rootdevice") && !old.st.contains("rootdevice"))) out[ip] = a
        }
        return out
    }
}
