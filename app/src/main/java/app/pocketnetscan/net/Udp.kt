package app.pocketnetscan.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress

/** Received datagram: sender and payload. */
class Reply(val from: InetAddress, val data: ByteArray, val port: Int = 0)

/**
 * Sends one datagram to each target from a single socket, then collects every answer until
 * [waitMs] is over. [udp] opens the socket on the chosen path (Android network or own stack).
 */
object Udp {
    suspend fun burst(
        targets: List<Pair<InetAddress, Int>>,
        payload: (InetAddress) -> ByteArray,
        waitMs: Long,
        udp: UdpFactory = DatagramUdp.DEFAULT,
        repeat: Int = 1,
    ): List<Reply> = send(targets.map { (a, p) -> Triple(a, p, payload(a)) }, waitMs, udp, repeat)

    /** Like [burst], with an own payload per datagram (several packets to one target are fine). */
    suspend fun send(
        datagrams: List<Triple<InetAddress, Int, ByteArray>>,
        waitMs: Long,
        udp: UdpFactory = DatagramUdp.DEFAULT,
        repeat: Int = 1,
    ): List<Reply> = withContext(Dispatchers.IO) {
        val out = ArrayList<Reply>()
        val s = try { udp.open() } catch (_: Exception) { return@withContext out }
        try {
            repeat(repeat) {
                datagrams.forEachIndexed { i, (a, port, d) ->
                    try { s.send(a, port, d) } catch (_: Exception) {}
                    if (i % 32 == 31) Thread.sleep(2) // don't overrun the ARP queue
                }
            }
            val end = System.currentTimeMillis() + waitMs
            while (true) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) break
                out += s.receive(left.toInt()) ?: break
            }
        } finally { s.closeQuietly() }
        out
    }
}
