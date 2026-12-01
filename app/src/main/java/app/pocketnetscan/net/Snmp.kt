package app.pocketnetscan.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.net.InetAddress

/** ASN.1 BER, as far as SNMP needs it. Plain Kotlin (no Android), so it can move to iOS later. */
object Ber {
    const val INTEGER = 0x02; const val OCTETS = 0x04; const val NULL = 0x05; const val OID = 0x06; const val SEQ = 0x30
    const val IPADDR = 0x40; const val COUNTER32 = 0x41; const val GAUGE32 = 0x42; const val TIMETICKS = 0x43
    const val OPAQUE = 0x44; const val COUNTER64 = 0x46
    const val NO_SUCH_OBJECT = 0x80; const val NO_SUCH_INSTANCE = 0x81; const val END_OF_MIB = 0x82

    fun tlv(tag: Int, content: ByteArray): ByteArray {
        val b = ByteArrayOutputStream()
        b.write(tag)
        val n = content.size
        when {
            n < 0x80 -> b.write(n)
            n < 0x100 -> { b.write(0x81); b.write(n) }
            else -> { b.write(0x82); b.write(n shr 8); b.write(n and 255) }
        }
        b.write(content)
        return b.toByteArray()
    }

    /** Minimal two's complement encoding. */
    fun int(v: Long, tag: Int = INTEGER): ByteArray {
        var bytes = java.math.BigInteger.valueOf(v).toByteArray()
        if (tag != INTEGER && bytes.size > 1 && bytes[0] == 0.toByte() && bytes[1] >= 0) bytes = bytes.copyOfRange(1, bytes.size)
        return tlv(tag, bytes)
    }

    fun octets(s: ByteArray) = tlv(OCTETS, s)
    fun nul() = tlv(NULL, ByteArray(0))
    fun seq(vararg parts: ByteArray) = tlv(SEQ, parts.fold(ByteArray(0)) { a, p -> a + p })

    fun oid(oid: String): ByteArray {
        val arcs = oid.trim('.').split('.').map { it.toLong() }
        val b = ByteArrayOutputStream()
        // the first two arcs share one sub-identifier (X.690 8.19), itself base-128 like the rest
        for (a in listOf(arcs[0] * 40 + arcs[1]) + arcs.drop(2)) {
            val tmp = mutableListOf<Int>()
            var v = a
            do { tmp += (v and 0x7F).toInt(); v = v shr 7 } while (v > 0)
            for (i in tmp.indices.reversed()) b.write(tmp[i] or if (i > 0) 0x80 else 0)
        }
        return tlv(OID, b.toByteArray())
    }

    /** One decoded element: tag and the content range in [data]. */
    class Node(val tag: Int, val data: ByteArray, val start: Int, val len: Int) {
        val end get() = start + len
        fun bytes() = data.copyOfRange(start, end)
        fun children(): List<Node> {
            val out = mutableListOf<Node>()
            var p = start
            while (p < end) { val n = read(data, p); out += n; p = n.end }
            return out
        }
        fun long(): Long {
            if (len == 0) return 0
            var v = if (tag == INTEGER && data[start] < 0) -1L else 0L
            for (i in start until end) v = (v shl 8) or (data[i].toLong() and 255)
            return v
        }
        fun oid(): String {
            val subs = mutableListOf<Long>()
            var p = start
            var v = 0L
            while (p < end) {
                val b = data[p++].toInt() and 255
                v = (v shl 7) or (b and 0x7F).toLong()
                if (b and 0x80 == 0) { subs += v; v = 0 }
            }
            if (subs.isEmpty()) return ""
            val f = subs[0]
            val (a, b) = if (f < 80) (f / 40) to (f % 40) else 2L to (f - 80)
            return (listOf(a, b) + subs.drop(1)).joinToString(".")
        }
    }

    fun read(d: ByteArray, at: Int): Node {
        val tag = d[at].toInt() and 255
        var p = at + 1
        var len = d[p++].toInt() and 255
        if (len and 0x80 != 0) {
            val n = len and 0x7F
            if (n == 0 || n > 3) throw IndexOutOfBoundsException("length")
            len = 0
            repeat(n) { len = (len shl 8) or (d[p++].toInt() and 255) }
        }
        if (p + len > d.size) throw IndexOutOfBoundsException("short")
        return Node(tag, d, p, len)
    }
}

/** A value from an SNMP answer. */
data class SnmpValue(val type: Int, val text: String, val num: Long? = null, val raw: ByteArray = ByteArray(0)) {
    val missing: Boolean get() = type == Ber.NO_SUCH_OBJECT || type == Ber.NO_SUCH_INSTANCE || type == Ber.END_OF_MIB

    override fun equals(other: Any?) = other is SnmpValue && other.type == type && other.text == text
    override fun hashCode() = type * 31 + text.hashCode()

    companion object {
        fun of(n: Ber.Node): SnmpValue = when (n.tag) {
            Ber.INTEGER, Ber.COUNTER32, Ber.GAUGE32, Ber.COUNTER64 -> n.long().let { SnmpValue(n.tag, "$it", it) }
            Ber.TIMETICKS -> n.long().let { SnmpValue(n.tag, Snmp.ticks(it), it) }
            Ber.OCTETS -> n.bytes().let { SnmpValue(n.tag, Snmp.text(it), null, it) }
            Ber.OID -> SnmpValue(n.tag, n.oid())
            Ber.IPADDR -> n.bytes().let { SnmpValue(n.tag, it.joinToString(".") { b -> "${b.toInt() and 255}" }, null, it) }
            else -> SnmpValue(n.tag, "", null, n.bytes())
        }
    }
}

/**
 * SNMP v1/v2c client: GET, GETNEXT, GETBULK, walk; system group and interface table.
 * [udp] opens the UDP socket on the chosen path – everything here is plain Kotlin.
 */
class Snmp(
    private val community: String = "public",
    private val v2c: Boolean = true,
    private val timeoutMs: Int = 1500,
    private val retries: Int = 1,
    private val port: Int = 161,
    private val udp: UdpFactory = DatagramUdp.DEFAULT,
) {
    data class Response(val requestId: Int, val error: Int, val errorIndex: Int, val vars: List<Pair<String, SnmpValue>>)

    private var nextId = (System.nanoTime() and 0x3FFFFFFF).toInt()

    fun request(pdu: Int, oids: List<String>, id: Int, nonRepeaters: Int = 0, maxRep: Int = 0): ByteArray =
        Ber.seq(
            Ber.int(if (v2c) 1 else 0),
            Ber.octets(community.toByteArray()),
            Ber.tlv(pdu, Ber.int(id.toLong()) + Ber.int(if (pdu == GETBULK) nonRepeaters.toLong() else 0) +
                Ber.int(if (pdu == GETBULK) maxRep.toLong() else 0) + Ber.seq(*oids.map { Ber.seq(Ber.oid(it), Ber.nul()) }.toTypedArray())),
        )

    private suspend fun exchange(host: InetAddress, pdu: Int, oids: List<String>, maxRep: Int = 0): Response? = withContext(Dispatchers.IO) {
        val id = nextId++ and 0x3FFFFFFF
        val req = request(pdu, oids, id, 0, maxRep)
        udp.open().use { s ->
            repeat(retries + 1) {
                s.send(host, port, req)
                val end = System.currentTimeMillis() + timeoutMs
                while (true) {
                    val left = (end - System.currentTimeMillis()).toInt()
                    if (left <= 0) break
                    val p = s.receive(left) ?: break
                    val r = parse(p.data) ?: continue
                    if (r.requestId == id) return@withContext r
                }
            }
        }
        null
    }

    suspend fun get(host: InetAddress, oids: List<String>): Map<String, SnmpValue>? =
        exchange(host, GET, oids)?.takeIf { it.error == 0 }?.vars?.filter { !it.second.missing }?.toMap()

    /** All values below [root], in order. GETBULK for v2c, GETNEXT for v1; at most [limit] values. */
    suspend fun walk(host: InetAddress, root: String, limit: Int = 2000): List<Pair<String, SnmpValue>> {
        val out = mutableListOf<Pair<String, SnmpValue>>()
        var cur = root
        val prefix = "$root."
        while (out.size < limit) {
            val r = (if (v2c) exchange(host, GETBULK, listOf(cur), maxRep = 25) else exchange(host, GETNEXT, listOf(cur))) ?: break
            if (r.error != 0 || r.vars.isEmpty()) break
            var done = false
            for ((oid, v) in r.vars) {
                if (!oid.startsWith(prefix) || v.type == Ber.END_OF_MIB) { done = true; break }
                out += oid to v
                cur = oid
            }
            if (done) break
        }
        return out
    }

    data class SystemInfo(val descr: String, val objectId: String, val uptime: String, val contact: String, val name: String, val location: String)

    suspend fun system(host: InetAddress): SystemInfo? {
        val m = get(host, SYS.values.toList()) ?: return null
        fun v(k: String) = m[SYS[k]]?.text ?: ""
        return SystemInfo(v("descr"), v("objectId"), v("uptime"), v("contact"), v("name"), v("location"))
    }

    data class Iface(val index: Int, val name: String, val descr: String, val alias: String, val up: Boolean?, val adminUp: Boolean?,
                     val mbps: Long, val mac: String)

    /** Interface table (IF-MIB): name, description, alias, oper/admin status, speed, MAC. */
    suspend fun interfaces(host: InetAddress): List<Iface> {
        fun col(rows: List<Pair<String, SnmpValue>>, base: String) = rows.associate { (o, v) -> o.removePrefix("$base.").toIntOrNull() to v }
        val descr = col(walk(host, IF_DESCR), IF_DESCR)
        if (descr.isEmpty()) return emptyList()
        val name = col(walk(host, IF_NAME), IF_NAME)
        val alias = col(walk(host, IF_ALIAS), IF_ALIAS)
        val oper = col(walk(host, IF_OPER), IF_OPER)
        val admin = col(walk(host, IF_ADMIN), IF_ADMIN)
        val high = col(walk(host, IF_HIGHSPEED), IF_HIGHSPEED)
        val speed = col(walk(host, IF_SPEED), IF_SPEED)
        val mac = col(walk(host, IF_MAC), IF_MAC)
        return descr.keys.filterNotNull().sorted().map { i ->
            Iface(i, name[i]?.text ?: "", descr[i]?.text ?: "", alias[i]?.text ?: "",
                oper[i]?.num?.let { it == 1L }, admin[i]?.num?.let { it == 1L },
                high[i]?.num?.takeIf { it > 0 } ?: ((speed[i]?.num ?: 0L) / 1_000_000L),
                mac[i]?.raw?.takeIf { it.size == 6 }?.let { Mac.of(it) } ?: "")
        }
    }

    companion object {
        const val GET = 0xA0; const val GETNEXT = 0xA1; const val RESPONSE = 0xA2; const val GETBULK = 0xA5

        val SYS = linkedMapOf(
            "descr" to "1.3.6.1.2.1.1.1.0", "objectId" to "1.3.6.1.2.1.1.2.0", "uptime" to "1.3.6.1.2.1.1.3.0",
            "contact" to "1.3.6.1.2.1.1.4.0", "name" to "1.3.6.1.2.1.1.5.0", "location" to "1.3.6.1.2.1.1.6.0",
        )
        const val IF_DESCR = "1.3.6.1.2.1.2.2.1.2"
        const val IF_SPEED = "1.3.6.1.2.1.2.2.1.5"
        const val IF_MAC = "1.3.6.1.2.1.2.2.1.6"
        const val IF_ADMIN = "1.3.6.1.2.1.2.2.1.7"
        const val IF_OPER = "1.3.6.1.2.1.2.2.1.8"
        const val IF_NAME = "1.3.6.1.2.1.31.1.1.1.1"
        const val IF_HIGHSPEED = "1.3.6.1.2.1.31.1.1.1.15"
        const val IF_ALIAS = "1.3.6.1.2.1.31.1.1.1.18"

        fun parse(d: ByteArray): Response? = try {
            val msg = Ber.read(d, 0).children()
            val pdu = msg[2]
            if (pdu.tag != RESPONSE) null else {
                val f = pdu.children()
                val vars = f[3].children().map { vb -> val (o, v) = vb.children(); o.oid() to SnmpValue.of(v) }
                Response(f[0].long().toInt(), f[1].long().toInt(), f[2].long().toInt(), vars)
            }
        } catch (_: Exception) { null }

        /** Printable text, or hex for binary values. */
        fun text(b: ByteArray): String {
            val s = String(b, Charsets.UTF_8).trimEnd('\u0000')
            return if (s.all { it == '\n' || it == '\r' || it == '\t' || it.code >= 32 } && !s.contains('�')) s.trim()
                   else b.joinToString(":") { "%02x".format(it) }
        }

        /** TimeTicks (1/100 s) → "12 T 03:04:05". */
        fun ticks(t: Long): String {
            val s = t / 100
            val d = s / 86400
            return (if (d > 0) "$d T " else "") + "%02d:%02d:%02d".format((s % 86400) / 3600, (s % 3600) / 60, s % 60)
        }

        /** Asks many hosts at once for sysName/sysDescr/sysObjectID/sysLocation (network scan). */
        suspend fun scan(hosts: List<InetAddress>, community: String = "public", udp: UdpFactory = DatagramUdp.DEFAULT, waitMs: Long = 1500,
                         port: Int = 161): Map<Long, SystemInfo> {
            val c = Snmp(community, true, port = port)
            val oids = listOf(SYS["descr"]!!, SYS["objectId"]!!, SYS["name"]!!, SYS["location"]!!)
            val req = c.request(GET, oids, 0x5053)
            return Udp.burst(hosts.map { it to port }, { req }, waitMs, udp).mapNotNull { r ->
                val ip = Ipv4.of(r.from) ?: return@mapNotNull null
                val resp = parse(r.data)?.takeIf { it.error == 0 } ?: return@mapNotNull null
                val m = resp.vars.filter { !it.second.missing }.toMap()
                fun v(k: String) = m[SYS[k]]?.text ?: ""
                ip to SystemInfo(v("descr"), v("objectId"), "", "", v("name"), v("location"))
            }.toMap()
        }
    }
}
