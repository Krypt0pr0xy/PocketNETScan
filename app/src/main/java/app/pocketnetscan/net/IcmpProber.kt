package app.pocketnetscan.net

import android.net.Network
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.Inet6Address
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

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

