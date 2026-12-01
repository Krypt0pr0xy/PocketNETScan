package app.pocketnetscan.net

import java.net.Inet4Address
import java.net.InetAddress

/** IPv4 address as unsigned 32-bit value in a Long. */
object Ipv4 {
    fun parse(s: String): Long? {
        val p = s.trim().split('.')
        if (p.size != 4) return null
        var v = 0L
        for (x in p) {
            val n = x.toIntOrNull() ?: return null
            if (n !in 0..255 || x.isEmpty() || (x.length > 1 && x[0] == '0')) return null
            v = (v shl 8) or n.toLong()
        }
        return v
    }

    fun format(v: Long): String = "${(v shr 24) and 255}.${(v shr 16) and 255}.${(v shr 8) and 255}.${v and 255}"

    fun of(a: InetAddress): Long? = (a as? Inet4Address)?.address?.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 255) }

    fun toInet(v: Long): InetAddress =
        InetAddress.getByAddress(byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte()))

    fun mask(prefix: Int): Long = if (prefix == 0) 0L else (0xFFFFFFFFL shl (32 - prefix)) and 0xFFFFFFFFL
}

/** An IPv4 subnet, e.g. 192.168.1.0/24. */
data class Subnet(val network: Long, val prefix: Int) {
    val mask: Long get() = Ipv4.mask(prefix)
    val broadcast: Long get() = network or (mask.inv() and 0xFFFFFFFFL)
    /** First and last usable host address (for /31 and /32 the addresses themselves). */
    val firstHost: Long get() = if (prefix >= 31) network else network + 1
    val lastHost: Long get() = if (prefix >= 31) broadcast else broadcast - 1
    val hostCount: Long get() = lastHost - firstHost + 1

    fun contains(ip: Long) = (ip and mask) == network
    fun hosts(): Sequence<Long> = (firstHost..lastHost).asSequence()
    override fun toString() = "${Ipv4.format(network)}/$prefix"

    companion object {
        fun of(ip: Long, prefix: Int) = Subnet(ip and Ipv4.mask(prefix), prefix)

        /** "192.168.1.0/24", "10.0.0.5/16" or a single address "10.0.0.5" (= /32). */
        fun parse(s: String): Subnet? {
            val t = s.trim()
            val slash = t.indexOf('/')
            val ip = Ipv4.parse(if (slash < 0) t else t.substring(0, slash)) ?: return null
            val prefix = if (slash < 0) 32 else t.substring(slash + 1).toIntOrNull() ?: return null
            if (prefix !in 0..32) return null
            return of(ip, prefix)
        }
    }
}

/**
 * Range of hosts to scan: a subnet ("192.168.1.0/24") or a range ("192.168.1.10-50",
 * "10.0.0.1-10.0.1.255").
 */
data class HostRange(val first: Long, val last: Long) {
    val count: Long get() = last - first + 1
    fun hosts(): Sequence<Long> = (first..last).asSequence()
    override fun toString() = if (first == last) Ipv4.format(first) else "${Ipv4.format(first)} – ${Ipv4.format(last)}"

    companion object {
        fun parse(s: String): HostRange? {
            val t = s.trim()
            if ('/' in t) return Subnet.parse(t)?.let { HostRange(it.firstHost, it.lastHost) }
            val dash = t.indexOf('-')
            if (dash < 0) return Ipv4.parse(t)?.let { HostRange(it, it) }
            val a = Ipv4.parse(t.substring(0, dash)) ?: return null
            val rest = t.substring(dash + 1).trim()
            val b = Ipv4.parse(rest) ?: rest.toIntOrNull()?.takeIf { it in 0..255 }?.let { (a and 0xFFFFFF00L) or it.toLong() } ?: return null
            return if (b >= a) HostRange(a, b) else null
        }
    }
}
