package app.pocketnetscan.net

import java.io.ByteArrayOutputStream
import java.net.InetAddress

/** One service a device announces via mDNS/DNS-SD (Bonjour). */
data class MdnsService(val type: String, val instance: String, val port: Int = 0, val txt: Map<String, String> = emptyMap()) {
    /** "_ipp._tcp" → "Drucker (IPP)". */
    val label: String get() = DnsSd.label(type)
}

/**
 * Service discovery over mDNS (RFC 6763), plain Kotlin. Queries go from an ordinary port to the
 * multicast group and to every known host; responders answer such "legacy unicast" queries
 * directly to the sender, so no multicast receive permission is needed.
 */
object DnsSd {
    val group: InetAddress = InetAddress.getByName("224.0.0.251")
    const val META = "_services._dns-sd._udp.local"

    private val labels = mapOf(
        "_ipp._tcp" to "Drucker (IPP)", "_ipps._tcp" to "Drucker (IPPS)", "_printer._tcp" to "Drucker (LPD)",
        "_pdl-datastream._tcp" to "Drucker (RAW 9100)", "_scanner._tcp" to "Scanner", "_uscan._tcp" to "Scanner (eSCL)",
        "_airplay._tcp" to "AirPlay", "_raop._tcp" to "AirPlay-Audio", "_googlecast._tcp" to "Chromecast",
        "_spotify-connect._tcp" to "Spotify Connect", "_sonos._tcp" to "Sonos", "_hap._tcp" to "HomeKit",
        "_hap._udp" to "HomeKit (Thread)", "_matter._tcp" to "Matter", "_matterc._udp" to "Matter (Einrichtung)",
        "_homekit._tcp" to "HomeKit", "_hue._tcp" to "Philips Hue", "_ssh._tcp" to "SSH", "_sftp-ssh._tcp" to "SFTP",
        "_smb._tcp" to "Windows-Freigabe (SMB)", "_afpovertcp._tcp" to "Apple-Freigabe (AFP)", "_nfs._tcp" to "NFS",
        "_http._tcp" to "Web (HTTP)", "_https._tcp" to "Web (HTTPS)", "_workstation._tcp" to "Arbeitsplatz",
        "_device-info._tcp" to "Geräte-Info", "_companion-link._tcp" to "Apple-Gerät", "_apple-mobdev2._tcp" to "Apple-Mobilgerät",
        "_rdlink._tcp" to "Apple-Gerät", "_sleep-proxy._udp" to "Bonjour-Schlafproxy", "_adisk._tcp" to "Time Machine",
        "_rfb._tcp" to "Bildschirmfreigabe (VNC)", "_daap._tcp" to "iTunes-Mediathek", "_mqtt._tcp" to "MQTT",
        "_home-assistant._tcp" to "Home Assistant", "_esphomelib._tcp" to "ESPHome", "_shelly._tcp" to "Shelly",
        "_axis-video._tcp" to "Axis-Kamera", "_rtsp._tcp" to "Video (RTSP)", "_nvstream._tcp" to "NVIDIA Stream",
        "_amzn-wplay._tcp" to "Amazon Fire TV", "_androidtvremote2._tcp" to "Android TV", "_meshcop._udp" to "Thread-Router",
        "_trel._udp" to "Thread", "_srpl-tls._tcp" to "Thread", "_eppc._tcp" to "Apple-Ereignisse", "_ftp._tcp" to "FTP",
        "_telnet._tcp" to "Telnet", "_ipp-tls._tcp" to "Drucker (IPP)", "_privet._tcp" to "Google Cloud Print",
        "_teamviewer._tcp" to "TeamViewer", "_dacp._tcp" to "iTunes-Fernbedienung", "_touch-able._tcp" to "Apple-Fernbedienung",
    )

    fun label(type: String): String = labels[type] ?: type.removePrefix("_").substringBefore("._")

    /** Query with several questions of one type (legacy unicast: no QU bit, ordinary source port). */
    fun query(names: List<String>, type: Int): ByteArray {
        val b = ByteArrayOutputStream()
        b.write(byteArrayOf(0, 0, 0, 0, (names.size shr 8).toByte(), names.size.toByte(), 0, 0, 0, 0, 0, 0))
        for (n in names) {
            for (label in n.trimEnd('.').split('.')) { val l = label.toByteArray(); b.write(l.size); b.write(l) }
            b.write(0)
            b.write(byteArrayOf(0, type.toByte(), 0, 1))
        }
        return b.toByteArray()
    }

    /** Raw TXT rdata → key/value pairs. */
    fun parseTxt(d: ByteArray, start: Int, len: Int): Map<String, String> {
        val out = linkedMapOf<String, String>()
        var p = start
        while (p < start + len) {
            val l = d[p].toInt() and 255
            val s = String(d, p + 1, l, Charsets.UTF_8)
            if (s.isNotEmpty()) out[s.substringBefore('=')] = s.substringAfter('=', "")
            p += l + 1
        }
        return out
    }

    /** Records of one answer, with SRV port and TXT pairs decoded (Dns.parse only gives text). */
    private data class Raw(val name: String, val type: Int, val data: String, val port: Int = 0, val txt: Map<String, String> = emptyMap())

    private fun records(d: ByteArray): List<Raw> = try {
        fun u16(p: Int) = ((d[p].toInt() and 255) shl 8) or (d[p + 1].toInt() and 255)
        var p = 12
        repeat(u16(4)) { p = Dns.readName(d, p).second + 4 }
        val total = u16(6) + u16(8) + u16(10)
        val out = mutableListOf<Raw>()
        repeat(total) {
            val (name, q) = Dns.readName(d, p)
            val type = u16(q)
            val len = u16(q + 8)
            val rd = q + 10
            out += when (type) {
                Dns.PTR -> Raw(name, type, Dns.readName(d, rd).first)
                Dns.SRV -> Raw(name, type, Dns.readName(d, rd + 6).first, port = u16(rd + 4))
                Dns.TXT -> Raw(name, type, "", txt = parseTxt(d, rd, len))
                Dns.A -> Raw(name, type, if (len == 4) (0 until 4).joinToString(".") { "${d[rd + it].toInt() and 255}" } else "")
                else -> Raw(name, type, "")
            }
            p = rd + len
        }
        out
    } catch (_: IndexOutOfBoundsException) { emptyList() }

    /**
     * Two rounds: which service types exist (meta query), then the instances of every type.
     * Returns the services per device IP (the address that answered).
     */
    suspend fun browse(hosts: List<InetAddress>, udp: UdpFactory = DatagramUdp.DEFAULT, waitMs: Long = 1500,
                       port: Int = 5353, multicast: InetAddress? = group): Map<Long, List<MdnsService>> {
        val targets = (listOfNotNull(multicast) + hosts).map { it to port }
        val metaQ = query(listOf(META), Dns.PTR)
        val types = sortedSetOf<String>()
        for (r in Udp.burst(targets, { metaQ }, waitMs, udp)) {
            for (rec in records(r.data)) if (rec.type == Dns.PTR && rec.name.equals(META, true)) types += rec.data.removeSuffix(".")
        }
        if (types.isEmpty()) return emptyMap()
        val perIp = HashMap<Long, MutableMap<String, MdnsService>>()
        // up to 8 questions per packet keeps it small
        val packets = types.toList().chunked(8).map { query(it, Dns.PTR) }
        val replies = Udp.send(targets.flatMap { (a, p) -> packets.map { Triple(a, p, it) } }, waitMs, udp)
        for (r in replies) {
            val ip = Ipv4.of(r.from) ?: continue
            val recs = records(r.data)
            val map = perIp.getOrPut(ip) { linkedMapOf() }
            for (rec in recs) if (rec.type == Dns.PTR && types.any { rec.name.removeSuffix(".").equals(it, true) }) {
                val type = rec.name.removeSuffix(".").removeSuffix(".local")
                val inst = rec.data
                val srv = recs.firstOrNull { it.type == Dns.SRV && it.name.equals(inst, true) }
                val txt = recs.firstOrNull { it.type == Dns.TXT && it.name.equals(inst, true) }?.txt ?: emptyMap()
                map[inst] = MdnsService(type, inst.substringBefore("._").replace("\\032", " "), srv?.port ?: 0, txt)
            }
            // device-info is not browsed as a type by everyone: take it when it comes along
            for (rec in recs) if (rec.type == Dns.TXT && rec.name.contains("._device-info._tcp")) {
                map[rec.name] = MdnsService("_device-info._tcp", rec.name.substringBefore("._"), 0, rec.txt)
            }
        }
        return perIp.filterValues { it.isNotEmpty() }.mapValues { it.value.values.toList() }
    }
}
