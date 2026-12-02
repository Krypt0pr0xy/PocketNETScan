package app.pocketnetscan.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.SocketFactory
import kotlin.coroutines.coroutineContext

/** Result of probing one TCP port. */
enum class PortState { OPEN, CLOSED, FILTERED }

/** One scanned port, with the service banner if the device sent one. */
data class PortResult(val port: Int, val state: PortState, val millis: Long, val banner: String = "") {
    val service: String get() = Ports.name(port)
}

/**
 * TCP connect scan. Uses only normal sockets (no root): connection accepted = open,
 * refused = closed, timeout = filtered. [factory] selects the network (WLAN, USB-LAN).
 */
class PortScanner(
    private val factory: SocketFactory = SocketFactory.getDefault(),
    private val timeoutMs: Int = 800,
    private val parallel: Int = 128,
    private val grabBanner: Boolean = true,
) {
    suspend fun scan(
        host: InetAddress,
        ports: List<Int>,
        onProgress: (done: Int, result: PortResult) -> Unit = { _, _ -> },
    ): List<PortResult> = coroutineScope {
        val sem = Semaphore(parallel)
        var done = 0
        val lock = Any()
        ports.map { port ->
            async(Dispatchers.IO) {
                sem.withPermit {
                    coroutineContext.ensureActive()
                    val r = probe(host, port)
                    synchronized(lock) { done++; onProgress(done, r) }
                    r
                }
            }
        }.awaitAll()
    }

    suspend fun probe(host: InetAddress, port: Int): PortResult = withContext(Dispatchers.IO) {
        val t0 = System.nanoTime()
        val s: Socket = factory.createSocket()
        try {
            s.connect(InetSocketAddress(host, port), timeoutMs)
            val ms = (System.nanoTime() - t0) / 1_000_000
            val banner = if (grabBanner) Banner.read(s, port) else ""
            PortResult(port, PortState.OPEN, ms, banner)
        } catch (e: ConnectException) {
            // "Connection refused" = host answered with RST: port closed. "Network/Host unreachable" = filtered.
            val ms = (System.nanoTime() - t0) / 1_000_000
            val refused = e.message?.contains("refused", ignoreCase = true) ?: true
            PortResult(port, if (refused) PortState.CLOSED else PortState.FILTERED, ms)
        } catch (e: SocketTimeoutException) {
            PortResult(port, PortState.FILTERED, timeoutMs.toLong())
        } catch (e: NoRouteToHostException) {
            PortResult(port, PortState.FILTERED, (System.nanoTime() - t0) / 1_000_000)
        } catch (e: IOException) {
            PortResult(port, PortState.FILTERED, (System.nanoTime() - t0) / 1_000_000)
        } finally {
            try { s.close() } catch (_: IOException) {}
        }
    }
}

/** Reads what a service says first (SSH, FTP, SMTP …) or asks a web server for its name. */
object Banner {
    private val httpPorts = setOf(80, 8000, 8008, 8080, 8081, 8888, 9000, 3000, 5000, 8123, 8086, 9090, 10000)

    fun read(s: Socket, port: Int, waitMs: Int = 600): String = try {
        s.soTimeout = waitMs
        if (port in httpPorts) {
            s.getOutputStream().write("HEAD / HTTP/1.0\r\nHost: ${s.inetAddress.hostAddress}\r\nUser-Agent: PocketNETScan\r\n\r\n".toByteArray())
        }
        val buf = ByteArray(512)
        val n = s.getInputStream().read(buf)
        if (n <= 0) "" else summarize(String(buf, 0, n, Charsets.ISO_8859_1))
    } catch (_: IOException) {
        ""
    }

    /** One readable line: the "Server:" header of an HTTP answer, otherwise the first line. */
    fun summarize(text: String): String {
        val lines = text.split("\r\n", "\n").map { it.trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return ""
        if (lines[0].startsWith("HTTP/")) {
            val server = lines.firstOrNull { it.startsWith("server:", ignoreCase = true) }?.substringAfter(':')?.trim()
            val status = lines[0].substringAfter(' ')
            return if (server.isNullOrEmpty()) "HTTP $status" else "HTTP $status · $server"
        }
        return lines[0].filter { it.code in 32..126 || it.code >= 160 }.take(120)
    }
}
