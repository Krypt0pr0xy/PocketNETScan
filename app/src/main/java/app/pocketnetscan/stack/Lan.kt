package app.pocketnetscan.stack

import java.io.Closeable
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

/** What a switch tells about the port the phone is plugged into (LLDP or CDP). */
data class Neighbor(
    val protocol: String,            // "LLDP" / "CDP"
    val sourceMac: String,
    val chassis: String = "",        // LLDP chassis ID / CDP device ID
    val portId: String = "",
    val portDescr: String = "",
    val sysName: String = "",
    val sysDescr: String = "",
    val mgmtIp: String = "",
    val vlan: Int = 0,               // port VLAN (PVID / native VLAN)
    val voiceVlan: Int = 0,
    val vlanNames: List<String> = emptyList(),
    val capabilities: String = "",
    val poe: String = "",
    val duplex: String = "",
    val platform: String = "",
    val ttl: Int = 0,
    val vtpDomain: String = "",
    val received: Long = System.currentTimeMillis(),
)

object Lldp {
    val MULTICAST = listOf("01:80:c2:00:00:0e", "01:80:c2:00:00:03", "01:80:c2:00:00:00")
    val CDP_MAC = B.mac("01:00:0c:cc:cc:cc")

    private val capNames = listOf("Andere", "Repeater", "Bridge/Switch", "Access Point", "Router", "Telefon", "DOCSIS", "Station", "C-VLAN", "S-VLAN", "TPMR")

    private fun netAddr(v: ByteArray): String? =
        if (v.size >= 5 && v[0].toInt() == 1) (1..4).joinToString(".") { "${v[it].toInt() and 255}" } else null

    /** Chassis ID subtypes: 4 = MAC, 5 = network address, others text. */
    private fun chassisText(sub: Int, v: ByteArray): String = when {
        sub == 4 && v.size == 6 -> B.macStr(v)
        sub == 5 -> netAddr(v) ?: String(v).trim()
        else -> String(v, Charsets.UTF_8).trim()
    }

    /** Port ID subtypes: 3 = MAC, 4 = network address, others (interface name, alias, local) text. */
    private fun portText(sub: Int, v: ByteArray): String = when {
        sub == 3 && v.size == 6 -> B.macStr(v)
        sub == 4 -> netAddr(v) ?: String(v).trim()
        else -> String(v, Charsets.UTF_8).trim()
    }

    /** Parses an LLDP frame (EtherType 0x88CC); null for other frames. */
    fun parse(f: ByteArray): Neighbor? {
        val e = Eth.parse(f) ?: return null
        if (e.type != Eth.LLDP) return null
        var n = Neighbor("LLDP", B.macStr(e.src))
        var p = e.payload
        val vlanNames = mutableListOf<String>()
        while (p + 2 <= f.size) {
            val h = B.u16(f, p)
            val type = h shr 9
            val len = h and 0x1FF
            if (type == 0 || p + 2 + len > f.size) break
            val v = f.copyOfRange(p + 2, p + 2 + len)
            when (type) {
                1 -> if (v.isNotEmpty()) n = n.copy(chassis = chassisText(B.u8(v, 0), v.copyOfRange(1, v.size)))
                2 -> if (v.isNotEmpty()) n = n.copy(portId = portText(B.u8(v, 0), v.copyOfRange(1, v.size)))
                3 -> n = n.copy(ttl = B.u16(v, 0))
                4 -> n = n.copy(portDescr = String(v).trim())
                5 -> n = n.copy(sysName = String(v).trim())
                6 -> n = n.copy(sysDescr = String(v).trim())
                7 -> if (v.size >= 4) {
                    val en = B.u16(v, 2)
                    n = n.copy(capabilities = capNames.indices.filter { en and (1 shl it) != 0 }.joinToString(", ") { capNames[it] })
                }
                8 -> if (v.size >= 6 && B.u8(v, 1) == 1 && B.u8(v, 0) >= 5) n = n.copy(mgmtIp = (2..5).joinToString(".") { "${v[it].toInt() and 255}" })
                127 -> if (v.size >= 4) {
                    val oui = (B.u8(v, 0) shl 16) or (B.u8(v, 1) shl 8) or B.u8(v, 2)
                    val sub = B.u8(v, 3)
                    when {
                        oui == 0x0080C2 && sub == 1 && v.size >= 6 -> n = n.copy(vlan = B.u16(v, 4))
                        oui == 0x0080C2 && sub == 3 && v.size >= 7 -> vlanNames += "${B.u16(v, 4)}: ${String(v, 7, B.u8(v, 6).coerceAtMost(v.size - 7))}"
                        oui == 0x00120F && sub == 1 && v.size >= 9 -> n = n.copy(duplex = mau(B.u16(v, 7)))
                        oui == 0x00120F && sub == 2 && v.size >= 7 -> n = n.copy(poe = poe8023(v))
                        oui == 0x0012BB && sub == 2 && v.size >= 7 -> {
                            // network policy: app type 1 = voice
                            val app = B.u8(v, 4)
                            val vid = ((B.u8(v, 5) and 0x1F) shl 7) or (B.u8(v, 6) shr 1)
                            if (app == 1 && vid > 0) n = n.copy(voiceVlan = vid)
                        }
                        oui == 0x0012BB && sub == 4 && v.size >= 7 -> n = n.copy(poe = n.poe.ifEmpty { "PoE: %.1f W angefordert".format(B.u16(v, 5) / 10.0) })
                    }
                }
            }
            p += 2 + len
        }
        return n.copy(vlanNames = vlanNames)
    }

    private fun mau(t: Int): String = when (t) {
        16 -> "100BASE-TX Vollduplex"; 15 -> "100BASE-TX Halbduplex"; 30 -> "1000BASE-T Vollduplex"; 29 -> "1000BASE-T Halbduplex"
        11 -> "10BASE-T Vollduplex"; 10 -> "10BASE-T Halbduplex"; 54 -> "2.5GBASE-T"; 55 -> "5GBASE-T"; 40 -> "10GBASE-T"
        else -> "MAU $t"
    }

    private fun poe8023(v: ByteArray): String {
        val caps = B.u8(v, 4)
        val supported = caps and 0x02 != 0
        val enabled = caps and 0x04 != 0
        val cls = if (v.size >= 7) B.u8(v, 6) - 1 else -1
        var s = if (enabled) "PoE aktiv" else if (supported) "PoE möglich, aus" else "kein PoE"
        if (cls in 0..8) s += ", Klasse $cls"
        if (v.size >= 12) s += ", %.1f W".format(B.u16(v, 10) / 10.0)
        return s
    }

    /** Parses a CDP frame (802.3 + LLC/SNAP 00000C 2000). */
    fun parseCdp(f: ByteArray): Neighbor? {
        if (f.size < 26 || !f.copyOfRange(0, 6).contentEquals(CDP_MAC)) return null
        val lenOrType = B.u16(f, 12)
        if (lenOrType > 1500) return null
        if (B.u16(f, 14) != 0xAAAA || B.u8(f, 16) != 3 || B.u16(f, 20) != 0x2000) return null
        var n = Neighbor("CDP", B.macStr(f, 6), ttl = B.u8(f, 23))
        val end = minOf(f.size, 14 + lenOrType)
        var p = 26
        while (p + 4 <= end) {
            val type = B.u16(f, p)
            val len = B.u16(f, p + 2)
            if (len < 4 || p + len > end) break
            val v = f.copyOfRange(p + 4, p + len)
            when (type) {
                0x01 -> n = n.copy(chassis = String(v).trim(), sysName = String(v).trim())
                0x02, 0x16 -> cdpAddress(v)?.let { if (n.mgmtIp.isEmpty() || type == 0x16) n = n.copy(mgmtIp = it) }
                0x03 -> n = n.copy(portId = String(v).trim())
                0x04 -> if (v.size >= 4) n = n.copy(capabilities = cdpCaps(B.u32(v, 0)))
                0x05 -> n = n.copy(sysDescr = String(v).trim())
                0x06 -> n = n.copy(platform = String(v).trim())
                0x09 -> n = n.copy(vtpDomain = String(v).trim())
                0x0A -> if (v.size >= 2) n = n.copy(vlan = B.u16(v, 0))
                0x0B -> if (v.isNotEmpty()) n = n.copy(duplex = if (v[0].toInt() == 1) "Vollduplex" else "Halbduplex")
                0x0E -> if (v.size >= 3) n = n.copy(voiceVlan = B.u16(v, 1))
                0x10 -> if (v.size >= 2) n = n.copy(poe = "PoE: %.1f W".format(B.u16(v, 0) / 1000.0))
            }
            p += len
        }
        return n
    }

    private fun cdpAddress(v: ByteArray): String? {
        if (v.size < 4) return null
        val count = B.u32(v, 0).toInt()
        var p = 4
        repeat(count) {
            if (p + 2 > v.size) return null
            val pl = B.u8(v, p + 1)
            val proto = v.copyOfRange(p + 2, p + 2 + pl)
            val alen = B.u16(v, p + 2 + pl)
            val a = p + 4 + pl
            if (proto.size == 1 && (proto[0].toInt() and 255) == 0xCC && alen == 4 && a + 4 <= v.size) return (0..3).joinToString(".") { "${v[a + it].toInt() and 255}" }
            p = a + alen
        }
        return null
    }

    private fun cdpCaps(c: Long): String = listOf(1 to "Router", 2 to "Bridge", 4 to "Source-Route-Bridge", 8 to "Switch", 16 to "Host",
        32 to "IGMP", 64 to "Repeater", 128 to "Telefon", 0x400 to "Access Point").filter { c and it.first.toLong() != 0L }.joinToString(", ") { it.second }

    fun any(f: ByteArray): Neighbor? = parse(f) ?: parseCdp(f)
}

/** Writes frames as a pcap file (Wireshark, tcpdump). */
class PcapWriter(file: File, private val filter: (ByteArray) -> Boolean = { true }) : Closeable {
    private val out = DataOutputStream(FileOutputStream(file).buffered())
    var frames = 0; private set
    var bytes = 0L; private set

    init {
        // global header, little endian magic as written by libpcap on x86/ARM
        le32(0xA1B2C3D4); le16(2); le16(4); le32(0); le32(0); le32(65535); le32(1)
    }

    private fun le16(v: Int) { out.write(v and 255); out.write((v shr 8) and 255) }
    private fun le32(v: Long) { le16((v and 0xFFFF).toInt()); le16(((v shr 16) and 0xFFFF).toInt()) }

    @Synchronized fun write(frame: ByteArray, timeMs: Long) {
        if (!filter(frame)) return
        le32(timeMs / 1000); le32((timeMs % 1000) * 1000); le32(frame.size.toLong()); le32(frame.size.toLong())
        out.write(frame)
        frames++; bytes += frame.size
    }

    @Synchronized override fun close() = out.close()

    companion object {
        /** Capture filters offered in the app. */
        fun filterFor(kind: String, hostIp: Long = 0): (ByteArray) -> Boolean = { f ->
            val e = Eth.parse(f)
            when (kind) {
                "arp" -> e?.type == Eth.ARP
                "dhcp" -> e?.type == Eth.IPV4 && Ip.parse(f, e.payload)?.let { it.proto == Ip.UDP && B.u16(f, it.dataOff + 2) in setOf(67, 68) } == true
                "lldp" -> e?.type == Eth.LLDP || f.copyOfRange(0, 6).contentEquals(Lldp.CDP_MAC)
                "host" -> e?.type == Eth.IPV4 && Ip.parse(f, e.payload)?.let { it.src == hostIp || it.dst == hostIp } == true ||
                    (e?.type == Eth.ARP && Arp.parse(f, e.payload)?.let { it.senderIp == hostIp || it.targetIp == hostIp } == true)
                else -> true
            }
        }
    }
}

/** ARP scan and address checks on the own stack: finds every device, also those that ignore ping. */
object ArpScan {
    /** IP → MAC of all answers in [hosts]; ~1 request per ms, waits [waitMs] after the last. */
    fun scan(stack: NetStack, hosts: List<Long>, waitMs: Long = 1500, onFound: (Long, String) -> Unit = { _, _ -> }): Map<Long, String> {
        val found = ConcurrentHashMap<Long, String>()
        val set = hosts.toHashSet()
        val l: (Arp.Packet) -> Unit = { a ->
            if (a.op == Arp.REPLY && a.senderIp in set && found.putIfAbsent(a.senderIp, B.macStr(a.senderMac)) == null) onFound(a.senderIp, B.macStr(a.senderMac))
        }
        stack.arpListeners += l
        try {
            repeat(2) { round ->
                for ((i, h) in hosts.withIndex()) {
                    if (found.containsKey(h)) continue
                    stack.arpRequest(h)
                    if (i % 16 == 15) Thread.sleep(8)
                }
                Thread.sleep(if (round == 0) 600 else waitMs)
            }
        } finally { stack.arpListeners -= l }
        return found
    }

    /**
     * ARP probe (sender IP 0.0.0.0, RFC 5227): who uses [ip]? MAC of the first answer, null if free.
     * Used for "is this address free?" before setting a static IP and for the duplicate IP check.
     */
    fun probe(stack: NetStack, ip: Long, waitMs: Long = 1000): String? {
        var who: String? = null
        val l: (Arp.Packet) -> Unit = { a -> if (a.senderIp == ip && !a.senderMac.contentEquals(stack.mac)) who = B.macStr(a.senderMac) }
        stack.arpListeners += l
        try {
            repeat(3) { stack.arpRequest(ip, senderIp = 0); Thread.sleep(waitMs / 3); if (who != null) return who }
        } finally { stack.arpListeners -= l }
        return who
    }

    /** Duplicate addresses: an IP answered by more than one MAC during a scan. */
    fun duplicates(stack: NetStack, hosts: List<Long>, waitMs: Long = 1500): Map<Long, Set<String>> {
        val seen = ConcurrentHashMap<Long, MutableSet<String>>()
        val set = hosts.toHashSet()
        val l: (Arp.Packet) -> Unit = { a -> if (a.op == Arp.REPLY && a.senderIp in set) seen.getOrPut(a.senderIp) { ConcurrentHashMap.newKeySet() } += B.macStr(a.senderMac) }
        stack.arpListeners += l
        try { hosts.forEachIndexed { i, h -> stack.arpRequest(h); if (i % 16 == 15) Thread.sleep(8) }; Thread.sleep(waitMs) }
        finally { stack.arpListeners -= l }
        return seen.filterValues { it.size > 1 }
    }
}
