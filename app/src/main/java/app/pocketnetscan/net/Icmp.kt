package app.pocketnetscan.net

import android.net.Network
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/** JNI functions in libpnsnative (app/src/main/cpp). */
object Native {
    val loaded: Boolean = try { System.loadLibrary("pnsnative"); true } catch (_: Throwable) { false }

    @JvmStatic external fun icmpProbe(dst: Int, ttl: Int, payload: Int, df: Boolean, timeoutMs: Int, seq: Int, netHandle: Long, useNet: Boolean): IntArray
    @JvmStatic external fun icmpProbe6(dst: ByteArray, scope: Int, hops: Int, payload: Int, df: Boolean, timeoutMs: Int, seq: Int, netHandle: Long, useNet: Boolean): IntArray?
    @JvmStatic external fun icmpSweep6(dst: ByteArray, scope: Int, timeoutMs: Int, netHandle: Long, useNet: Boolean): ByteArray?
}

/** Answer to one ICMP probe. Status numbers as in icmp.h. */
data class IcmpResult(
    val status: Status,
    val rttUs: Int = 0,
    val from: Long = 0,     // IPv4 of the answering host (target or router)
    val code: Int = 0,      // ICMP code (unreachable) or errno (error)
    val mtu: Int = 0,       // next-hop MTU (frag needed) or own MTU
    val ttl: Int = 0,       // TTL of an echo reply (IPv6: hop limit)
    val from6: String = "", // IPv6 of the answering host
) {
    /** Answering host as text (IPv4 or IPv6), "" if none. */
    val fromText: String get() = from6.ifEmpty { if (from != 0L) Ipv4.format(from) else "" }

    enum class Status { OK, TTL_EXCEEDED, UNREACH, TIMEOUT, FRAG_NEEDED, TOO_BIG_LOCAL, ERROR }

    val ms: Double get() = rttUs / 1000.0

    /** Human readable reason for unreachable answers (ICMP type 3 codes). */
    val unreachText: String get() = if (from6.isNotEmpty()) when (code) {   // ICMPv6 codes
        0 -> "Netz nicht erreichbar"
        1, 5, 6 -> "administrativ gesperrt (Firewall)"
        3 -> "Host nicht erreichbar"
        4 -> "Port nicht erreichbar"
        else -> "nicht erreichbar (Code $code)"
    } else when (code) {
        0 -> "Netz nicht erreichbar"
        1 -> "Host nicht erreichbar"
        2 -> "Protokoll nicht erreichbar"
        3 -> "Port nicht erreichbar"
        9, 10, 13 -> "administrativ gesperrt (Firewall)"
        else -> "nicht erreichbar (Code $code)"
    }

    companion object {
        fun of(a: IntArray) = IcmpResult(Status.entries[a[0].coerceIn(0, 6)], a[1], a[2].toLong() and 0xFFFFFFFFL, a[3], a[4], a[5])

        /** From the IPv6 JNI result: status, rtt, code, mtu, hops, 4 words of the address. */
        fun of6(a: IntArray): IcmpResult {
            val b = ByteArray(16) { i -> (a[5 + i / 4] ushr (24 - 8 * (i % 4))).toByte() }
            val from = if (b.all { it == 0.toByte() }) "" else V6.text(b)
            return IcmpResult(Status.entries[a[0].coerceIn(0, 6)], a[1], 0, a[2], a[3], a[4], from)
        }
    }
}

/** Sends one ICMP probe; replaceable in tests. */
fun interface Prober {
    suspend fun probe(dst: Long, ttl: Int, payload: Int, df: Boolean, timeoutMs: Int): IcmpResult
}

/** ICMPv6 probe to an IPv6 address; [hops] 0 = default hop limit. */
fun interface Prober6 {
    suspend fun probe6(dst: Inet6Address, hops: Int, payload: Int, df: Boolean, timeoutMs: Int): IcmpResult
}

/** Finds the hosts answering an echo to a multicast group (ff02::1 = all nodes, ff02::2 = all routers): address and ms. */
interface Sweeper6 {
    suspend fun sweep6(group: Inet6Address, timeoutMs: Int = 1500): List<Pair<Inet6Address, Double>>
}

/** Probe function for one target, address family already chosen (used by traceroute and the MTU test). */
typealias ProbeFn = suspend (ttl: Int, payload: Int, df: Boolean, timeoutMs: Int) -> IcmpResult

/** IPv6 helpers. */
object V6 {
    fun text(b: ByteArray): String = SubnetCalc.compress((InetAddress.getByAddress(b).hostAddress ?: "").substringBefore('%'))
    /** Global unicast 2000::/3 (reachable from the internet), not ULA fc00::/7 or link-local fe80::/10. */
    fun isGlobal(a: String): Boolean = a.substringBefore('/').trim().lowercase().let { it.isNotEmpty() && it[0] in '2'..'3' && ':' in it }
    fun isUla(a: String): Boolean = a.trim().lowercase().let { it.startsWith("fc") || it.startsWith("fd") }
    fun isLinkLocal(a: String): Boolean = a.trim().lowercase().startsWith("fe8")
    /** MAC hidden in an EUI-64 interface ID (…xx:xxff:fexx:xxxx), "" for random/privacy addresses. */
    fun macOf(a: Inet6Address): String {
        val b = a.address
        if (b[11] != 0xff.toByte() || b[12] != 0xfe.toByte()) return ""
        val m = byteArrayOf((b[8].toInt() xor 0x02).toByte(), b[9], b[10], b[13], b[14], b[15])
        return Mac.of(m)
    }
    /** IPv6 literal (also "[…]" or with %scope), null if the text is no IPv6 address. */
    fun parse(text: String): Inet6Address? {
        val t = text.trim().removePrefix("[").removeSuffix("]")
        if (':' !in t || t.any { !(it.isLetterOrDigit() || it == ':' || it == '.' || it == '%' || it == '_' || it == '-') }) return null
        return try { InetAddress.getByName(t) as? Inet6Address } catch (_: Exception) { null }
    }
}

/** Real ICMP through the native ping socket, optionally bound to an Android network. [iface]: scope for link-local IPv6. */
class IcmpProber(private val network: Network?, private val iface: String = "") : Prober, Prober6, Sweeper6 {
    private fun scope(a: Inet6Address): Int = when {
        a.scopeId != 0 -> a.scopeId
        a.isLinkLocalAddress || a.isMulticastAddress -> try { java.net.NetworkInterface.getByName(iface)?.index ?: 0 } catch (_: Exception) { 0 }
        else -> 0
    }

    override suspend fun probe6(dst: Inet6Address, hops: Int, payload: Int, df: Boolean, timeoutMs: Int): IcmpResult = withContext(Dispatchers.IO) {
        if (!Native.loaded) return@withContext IcmpResult(IcmpResult.Status.ERROR, code = -1)
        Native.icmpProbe6(dst.address, scope(dst), hops, payload, df, timeoutMs, seq.incrementAndGet() and 0xFFFF,
            network?.networkHandle ?: 0L, network != null)?.let { IcmpResult.of6(it) } ?: IcmpResult(IcmpResult.Status.ERROR, code = -2)
    }

    override suspend fun sweep6(group: Inet6Address, timeoutMs: Int): List<Pair<Inet6Address, Double>> = withContext(Dispatchers.IO) {
        if (!Native.loaded) return@withContext emptyList()
        val raw = Native.icmpSweep6(group.address, scope(group), timeoutMs, network?.networkHandle ?: 0L, network != null) ?: return@withContext emptyList()
        (0 until raw.size / 20).map { i ->
            val a = InetAddress.getByAddress(raw.copyOfRange(i * 20, i * 20 + 16)) as Inet6Address
            val us = (0 until 4).fold(0) { acc, k -> (acc shl 8) or (raw[i * 20 + 16 + k].toInt() and 255) }
            a to us / 1000.0
        }
    }

    override suspend fun probe(dst: Long, ttl: Int, payload: Int, df: Boolean, timeoutMs: Int): IcmpResult = withContext(Dispatchers.IO) {
        if (!Native.loaded) return@withContext IcmpResult(IcmpResult.Status.ERROR, code = -1)
        IcmpResult.of(Native.icmpProbe(dst.toInt(), ttl, payload, df, timeoutMs, seq.incrementAndGet() and 0xFFFF,
            network?.networkHandle ?: 0L, network != null))
    }

    companion object { private val seq = AtomicInteger((System.nanoTime() and 0x7FFF).toInt()) }
}

/** Running ping statistics: loss, min/avg/max and jitter (mean difference of consecutive replies). */
class PingStats {
    var sent = 0; private set
    var received = 0; private set
    var min = Double.NaN; private set
    var max = Double.NaN; private set
    private var sum = 0.0
    private var jitterSum = 0.0
    private var jitterN = 0
    private var last = Double.NaN

    fun add(ms: Double?) {
        sent++
        if (ms == null) return
        received++
        sum += ms
        min = if (min.isNaN()) ms else minOf(min, ms)
        max = if (max.isNaN()) ms else maxOf(max, ms)
        if (!last.isNaN()) { jitterSum += abs(ms - last); jitterN++ }
        last = ms
    }

    val lossPercent: Double get() = if (sent == 0) 0.0 else (sent - received) * 100.0 / sent
    val avg: Double get() = if (received == 0) Double.NaN else sum / received
    val jitter: Double get() = if (jitterN == 0) Double.NaN else jitterSum / jitterN
}

/** One traceroute hop: up to [probes] answers. */
data class Hop(val ttl: Int, val answers: List<IcmpResult>, val name: String = "") {
    val from: Long get() = answers.firstOrNull { it.from != 0L }?.from ?: 0L
    val fromText: String get() = answers.firstOrNull { it.fromText.isNotEmpty() }?.fromText ?: ""
    val reachedTarget: Boolean get() = answers.any { it.status == IcmpResult.Status.OK }
    val unreachable: IcmpResult? get() = answers.firstOrNull { it.status == IcmpResult.Status.UNREACH }
}

/** Traceroute over ICMP with rising TTL. */
object Traceroute {
    /** Hop by hop with rising TTL until the target answers, an unreachable comes back or [maxHops]. */
    suspend fun run(prober: Prober, dst: Long, maxHops: Int = 30, probes: Int = 2, timeoutMs: Int = 1000, onHop: (Hop) -> Unit = {}): List<Hop> =
        runWith({ t, p, df, to -> prober.probe(dst, t, p, df, to) }, maxHops, probes, timeoutMs, onHop)

    /** Same for any address family. */
    suspend fun runWith(probe: ProbeFn, maxHops: Int = 30, probes: Int = 2, timeoutMs: Int = 1000, onHop: (Hop) -> Unit = {}): List<Hop> {
        val hops = mutableListOf<Hop>()
        for (ttl in 1..maxHops) {
            val answers = (1..probes).map { probe(ttl, 32, false, timeoutMs) }
            val hop = Hop(ttl, answers)
            hops += hop
            onHop(hop)
            if (hop.reachedTarget || hop.unreachable != null || answers.any { it.status == IcmpResult.Status.ERROR }) break
        }
        return hops
    }
}

/** Finds the largest packet that passes without fragmentation (binary search with DF set). */
object MtuTest {
    data class Result(val pathMtu: Int, val limitedBy: Long, val probes: Int, val note: String, val limitedByText: String = "", val overhead: Int = 28)

    /**
     * Largest packet (IP + ICMP header + payload) that reaches [dst] with DF set, by binary search.
     * [linkMtu] is the own interface MTU (upper limit). Packets are 28 bytes larger than the payload.
     */
    suspend fun run(prober: Prober, dst: Long, linkMtu: Int = 1500, timeoutMs: Int = 1500, onProbe: (Int, IcmpResult) -> Unit = { _, _ -> }): Result =
        runWith({ t, p, df, to -> prober.probe(dst, t, p, df, to) }, linkMtu, 28, 68, timeoutMs, onProbe)

    /** Any address family: [overhead] = IP + ICMP header (IPv4 28, IPv6 48), [minMtu] always fits (IPv4 68, IPv6 1280). */
    suspend fun runWith(probe: ProbeFn, linkMtu: Int = 1500, overhead: Int = 28, minMtu: Int = 68, timeoutMs: Int = 1500,
                        onProbe: (Int, IcmpResult) -> Unit = { _, _ -> }): Result {
        var lo = minMtu
        var hi = linkMtu.coerceIn(minMtu, 9000)
        var count = 0
        var limiter = 0L
        var limiterText = ""
        var tryHi = false    // a router reported its MTU: test exactly that size next
        // first try the full size: the common case needs one probe
        suspend fun fits(size: Int): Boolean? {
            var r = probe(0, size - overhead, true, timeoutMs)
            if (r.status == IcmpResult.Status.TIMEOUT) r = probe(0, size - overhead, true, timeoutMs) // one retry
            count++
            onProbe(size, r)
            return when (r.status) {
                IcmpResult.Status.OK -> true
                IcmpResult.Status.FRAG_NEEDED -> {
                    limiter = r.from; limiterText = r.fromText
                    // the router tells its MTU: shrink the search range right away
                    if (r.mtu in minMtu until size && r.mtu < hi) { hi = r.mtu; tryHi = true }
                    false
                }
                IcmpResult.Status.TOO_BIG_LOCAL -> { if (r.mtu in minMtu until size && r.mtu < hi) { hi = r.mtu; tryHi = true }; false }
                IcmpResult.Status.TIMEOUT -> false   // silently dropped (often a black hole)
                else -> null
            }
        }
        val first = fits(lo) ?: return Result(0, 0, count, "Ziel antwortet nicht auf Ping", overhead = overhead)
        if (!first) return Result(0, 0, count, "Ziel antwortet nicht auf Ping", overhead = overhead)
        val top = hi
        if (fits(top) == true) return Result(top, 0, count, "", overhead = overhead)
        hi = minOf(hi, top - 1)   // fits() may already have lowered hi to the MTU a router reported
        while (lo < hi) {
            val mid = if (tryHi) hi else (lo + hi + 1) / 2
            tryHi = false
            when (fits(mid)) {
                true -> lo = mid
                false -> hi = minOf(hi, mid - 1)
                null -> return Result(lo, limiter, count, "abgebrochen", limiterText, overhead)
            }
        }
        return Result(lo, limiter, count, "", limiterText, overhead)
    }
}
