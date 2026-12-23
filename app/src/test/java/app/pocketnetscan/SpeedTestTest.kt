package app.pocketnetscan

import app.pocketnetscan.net.SpeedTest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Speed test against a local server that speaks like speed.cloudflare.com (trace, __down, __up, keep-alive). */
class SpeedTestTest {
    private fun line(i: java.io.InputStream): String? {
        val sb = StringBuilder()
        while (true) { val c = i.read(); if (c < 0) return if (sb.isEmpty()) null else sb.toString(); if (c == '\n'.code) break; if (c != '\r'.code) sb.append(c.toChar()) }
        return sb.toString()
    }

    private fun serve(c: Socket) = thread(isDaemon = true) {
        try {
            val i = BufferedInputStream(c.getInputStream()); val o = c.getOutputStream()
            val big = ByteArray(65536)
            while (true) {
                val req = line(i) ?: break
                var len = 0L
                while (true) { val h = line(i) ?: break; if (h.isEmpty()) break; if (h.lowercase().startsWith("content-length:")) len = h.substringAfter(':').trim().toLong() }
                while (len > 0) { val n = i.read(big, 0, minOf(big.size.toLong(), len).toInt()); if (n < 0) break; len -= n }
                val path = req.split(' ')[1]
                when {
                    path.startsWith("/cdn-cgi/trace") -> { val b = "fl=1\nip=203.0.113.7\ncolo=ZRH\n".toByteArray(); o.write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\n\r\n".toByteArray()); o.write(b) }
                    path.startsWith("/__down") -> {
                        var n = path.substringAfter("bytes=").toLong()
                        o.write("HTTP/1.1 200 OK\r\nContent-Length: $n\r\n\r\n".toByteArray())
                        while (n > 0) { val k = minOf(n, big.size.toLong()).toInt(); o.write(big, 0, k); n -= k }
                    }
                    path.startsWith("/__up") -> o.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray())
                    else -> o.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n".toByteArray())
                }
                o.flush()
            }
        } catch (_: Exception) {} finally { c.close() }
    }

    @Test fun measuresLocalServer() = runBlocking {
        val ss = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) { try { while (true) serve(ss.accept()) } catch (_: Exception) {} }
        val phases = HashSet<SpeedTest.Phase>()
        val r = SpeedTest({ Socket(InetAddress.getLoopbackAddress(), ss.localPort) }, host = "localhost",
            streams = 2, downloadMs = 1200, uploadMs = 1200, chunk = 2_000_000).run { phases += it.phase }
        ss.close()
        assertEquals("ZRH", r.colo); assertEquals("203.0.113.7", r.ip)
        assertTrue("down ${r.downMbps}", r.downMbps > 50); assertTrue("up ${r.upMbps}", r.upMbps > 50)
        assertTrue(r.pingMs >= 0 && r.pingMs < 200); assertEquals(0, r.loss)
        assertTrue(phases.containsAll(listOf(SpeedTest.Phase.PING, SpeedTest.Phase.DOWNLOAD, SpeedTest.Phase.UPLOAD, SpeedTest.Phase.DONE)))
    }
}
