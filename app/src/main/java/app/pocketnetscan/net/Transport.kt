package app.pocketnetscan.net

import java.io.Closeable
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import javax.net.SocketFactory

/** A UDP socket of any transport: the phone's own network stack or PocketNETScan's stack on a USB adapter. */
interface UdpEndpoint : Closeable {
    val localPort: Int
    fun send(to: InetAddress, port: Int, data: ByteArray)
    /** Next datagram or null after [timeoutMs]. */
    fun receive(timeoutMs: Int): Reply?
}

/** Creates UDP endpoints on the active path (Android socket or own USB stack). */
fun interface UdpFactory {
    fun open(): UdpEndpoint
}

/** UDP through java.net.DatagramSocket; [bind] attaches it to an Android network. */
class DatagramUdp(private val bind: (DatagramSocket) -> Unit = {}) : UdpFactory {
    override fun open(): UdpEndpoint {
        val s = DatagramSocket()
        try { bind(s) } catch (_: Exception) {}
        s.broadcast = true
        return object : UdpEndpoint {
            override val localPort: Int get() = s.localPort
            override fun send(to: InetAddress, port: Int, data: ByteArray) = s.send(DatagramPacket(data, data.size, to, port))
            override fun receive(timeoutMs: Int): Reply? {
                s.soTimeout = timeoutMs.coerceAtLeast(1)
                val buf = ByteArray(65535)
                val p = DatagramPacket(buf, buf.size)
                return try { s.receive(p); Reply(p.address, buf.copyOf(p.length), p.port) } catch (_: SocketTimeoutException) { null }
            }
            override fun close() = s.close()
        }
    }

    companion object { val DEFAULT = DatagramUdp() }
}

/**
 * Everything a tool needs to reach the network on one path: TCP, UDP, ICMP and name lookup.
 * Implemented for Android networks (WLAN, USB-LAN recognised by Android) and for the own stack.
 */
interface NetPath {
    val label: String
    val socketFactory: SocketFactory
    val udp: UdpFactory
    val prober: Prober?
    /** ICMPv6; null where IPv6 is not available (own USB stack). */
    val prober6: Prober6? get() = null
    /** IPv4 address of a name (IPv6 only if the text is an IPv6 address or the name has no IPv4). */
    suspend fun resolve(name: String): InetAddress?
    /** IPv6 address of a name or literal, null if none. */
    suspend fun resolve6(name: String): java.net.Inet6Address? = V6.parse(name)
    /** Neighbour (ARP) table IPv4 → MAC where the path can read it (own stack), else null. */
    fun neighbours(): Map<Long, String>? = null
    /** MAC of an on-link IPv4 address (asks with ARP on the own stack), null if unknown. */
    suspend fun macOf(ip: Long): String? = null
}

/** Plain JVM path (tests, fallback). */
object DefaultPath : NetPath {
    override val label = "System"
    override val socketFactory: SocketFactory = SocketFactory.getDefault()
    override val udp: UdpFactory = DatagramUdp.DEFAULT
    override val prober: Prober? = null
    override suspend fun resolve(name: String): InetAddress? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try { InetAddress.getAllByName(name).firstOrNull { it is java.net.Inet4Address } } catch (_: Exception) { null }
    }
}

/** Closes quietly. */
fun Closeable.closeQuietly() = try { close() } catch (_: Exception) {}
