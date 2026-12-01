package app.pocketnetscan.net

import java.math.BigInteger
import java.net.Inet6Address
import java.net.InetAddress

/** Subnet calculator for IPv4 and IPv6. */
object SubnetCalc {
    data class V4(
        val address: Long, val prefix: Int, val network: Long, val broadcast: Long, val mask: Long,
        val firstHost: Long, val lastHost: Long, val hosts: Long, val kind: String,
    ) {
        val wildcard: Long get() = mask.inv() and 0xFFFFFFFFL
        fun rows(): List<Pair<String, String>> = listOf(
            "Adresse" to Ipv4.format(address),
            "Netz" to "${Ipv4.format(network)}/$prefix",
            "Maske" to Ipv4.format(mask),
            "Wildcard" to Ipv4.format(wildcard),
            "Broadcast" to Ipv4.format(broadcast),
            "Erste Adresse" to Ipv4.format(firstHost),
            "Letzte Adresse" to Ipv4.format(lastHost),
            "Nutzbare Adressen" to "%,d".format(hosts).replace(',', '\''),
            "Art" to kind,
            "Binär (Maske)" to (0 until 4).joinToString(".") { Integer.toBinaryString(((mask shr (24 - 8 * it)) and 255).toInt()).padStart(8, '0') },
        )
    }

    /** Kind of an IPv4 address (RFC 1918 private, CGNAT, link-local …). */
    fun kindV4(ip: Long): String {
        fun inNet(n: String, p: Int) = Subnet.parse("$n/$p")!!.contains(ip)
        return when {
            inNet("10.0.0.0", 8) || inNet("172.16.0.0", 12) || inNet("192.168.0.0", 16) -> "privat (RFC 1918)"
            inNet("100.64.0.0", 10) -> "Carrier-NAT (RFC 6598)"
            inNet("127.0.0.0", 8) -> "Loopback"
            inNet("169.254.0.0", 16) -> "Link-Local (APIPA, kein DHCP)"
            inNet("224.0.0.0", 4) -> "Multicast"
            inNet("192.0.2.0", 24) || inNet("198.51.100.0", 24) || inNet("203.0.113.0", 24) -> "Dokumentation (TEST-NET)"
            inNet("240.0.0.0", 4) -> "reserviert"
            inNet("0.0.0.0", 8) -> "dieses Netz"
            else -> "öffentlich"
        }
    }

    /**
     * Accepts "192.168.1.10/24", "192.168.1.10 255.255.255.0", "192.168.1.10/255.255.255.0"
     * or just an address (then /24 for private addresses, /32 otherwise).
     */
    fun v4(input: String): V4? {
        val t = input.trim().replace(Regex("\\s+"), " ")
        val parts = t.split('/', ' ').filter { it.isNotEmpty() }
        val ip = Ipv4.parse(parts.getOrNull(0) ?: return null) ?: return null
        val prefix = when (val p = parts.getOrNull(1)) {
            null -> if (kindV4(ip).startsWith("privat")) 24 else 32
            else -> p.toIntOrNull()?.takeIf { it in 0..32 } ?: maskToPrefix(Ipv4.parse(p) ?: return null) ?: return null
        }
        val s = Subnet.of(ip, prefix)
        return V4(ip, prefix, s.network, s.broadcast, s.mask, s.firstHost, s.lastHost, s.hostCount, kindV4(ip))
    }

    /** 255.255.255.0 → 24; null if the mask has holes. */
    fun maskToPrefix(mask: Long): Int? {
        val p = java.lang.Long.bitCount(mask)
        return if (Ipv4.mask(p) == mask) p else null
    }

    data class V6(val address: String, val prefix: Int, val network: String, val first: String, val last: String, val count: BigInteger, val kind: String) {
        fun rows(): List<Pair<String, String>> = listOf(
            "Adresse" to address,
            "Netz" to "$network/$prefix",
            "Erste Adresse" to first,
            "Letzte Adresse" to last,
            "Adressen" to if (128 - prefix <= 20) "$count" else "2^${128 - prefix}",
            "/64-Netze darin" to if (prefix <= 64) "2^${64 - prefix}" else "–",
            "Art" to kind,
        )
    }

    fun v6(input: String): V6? {
        val t = input.trim()
        val slash = t.indexOf('/')
        val addrText = if (slash < 0) t else t.substring(0, slash)
        if (':' !in addrText) return null
        val prefix = if (slash < 0) 64 else t.substring(slash + 1).toIntOrNull()?.takeIf { it in 0..128 } ?: return null
        val a = try { InetAddress.getByName(addrText) } catch (_: Exception) { return null } as? Inet6Address ?: return null
        val v = BigInteger(1, a.address)
        val all = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE)
        val mask = if (prefix == 0) BigInteger.ZERO else all.shiftRight(128 - prefix).shiftLeft(128 - prefix)
        val net = v.and(mask)
        val last = net.or(all.xor(mask))
        val b0 = (a.address[0].toInt() and 255)
        val kind = when {
            b0 == 0xfe && (a.address[1].toInt() and 0xc0) == 0x80 -> "Link-Local (fe80::/10)"
            b0 and 0xfe == 0xfc -> "Unique Local (privat, fc00::/7)"
            b0 == 0xff -> "Multicast"
            v == BigInteger.ONE -> "Loopback"
            b0 and 0xe0 == 0x20 -> "Global Unicast (öffentlich)"
            else -> "andere"
        }
        return V6(fmt6(v), prefix, fmt6(net), fmt6(net), fmt6(last), BigInteger.ONE.shiftLeft(128 - prefix), kind)
    }

    private fun fmt6(v: BigInteger): String {
        val raw = v.toByteArray().let { b -> if (b.size > 16) b.copyOfRange(b.size - 16, b.size) else ByteArray(16 - b.size) + b }
        return (InetAddress.getByAddress(raw) as Inet6Address).hostAddress!!.substringBefore('%').let(::compress)
    }

    /** Java prints 2001:db8:0:0:0:0:0:1; RFC 5952 short form is 2001:db8::1. */
    fun compress(full: String): String {
        val g = full.split(':')
        if (g.size != 8) return full
        var bestStart = -1; var bestLen = 0
        var i = 0
        while (i < 8) {
            if (g[i] == "0") {
                var j = i
                while (j < 8 && g[j] == "0") j++
                if (j - i > bestLen && j - i >= 2) { bestStart = i; bestLen = j - i }
                i = j
            } else i++
        }
        if (bestStart < 0) return g.joinToString(":")
        val left = g.subList(0, bestStart).joinToString(":")
        val right = g.subList(bestStart + bestLen, 8).joinToString(":")
        return "$left::$right"
    }
}

/** Wake-on-LAN magic packet: 6 × FF, then the MAC 16 times. */
object Wol {
    fun packet(mac: String): ByteArray? {
        val m = Mac.normalize(mac) ?: return null
        val b = m.split(':').map { it.toInt(16).toByte() }.toByteArray()
        return ByteArray(6) { 0xFF.toByte() } + (1..16).flatMap { b.toList() }.toByteArray()
    }

    /** Sends to the subnet broadcast and 255.255.255.255 on ports 9 and 7. */
    suspend fun send(mac: String, broadcast: Long?, udp: UdpFactory = DatagramUdp.DEFAULT, port: Int? = null,
                     target: InetAddress? = null): Boolean = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val p = packet(mac) ?: return@withContext false
        val dests = buildList {
            if (target != null) add(target)
            else {
                if (broadcast != null) add(Ipv4.toInet(broadcast))
                add(InetAddress.getByName("255.255.255.255"))
            }
        }
        var ok = false
        udp.open().use { s ->
            for (d in dests) for (pt in if (port != null) listOf(port) else listOf(9, 7)) {
                try { s.send(d, pt, p); ok = true } catch (_: Exception) {}
            }
        }
        ok
    }
}
