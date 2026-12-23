package app.pocketnetscan.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong

/**
 * Internet speed test against Cloudflare (speed.cloudflare.com, the same server as speed.cloudflare.com
 * in the browser): latency and jitter, download and upload with several parallel connections.
 * Plain HTTP/1.1 over the chosen network ([connect] gives the socket, TLS included), so it also runs
 * over the own USB stack. Pure Kotlin, tested with a local HTTP server.
 */
class SpeedTest(
    private val connect: () -> Socket,
    private val host: String = HOST,
    private val streams: Int = 4,
    private val downloadMs: Long = 8000,
    private val uploadMs: Long = 8000,
    private val chunk: Long = 25_000_000,
) {
    data class Progress(val phase: Phase, val mbps: Double = 0.0, val pingMs: Double = 0.0, val fraction: Float = 0f)
    enum class Phase { INFO, PING, DOWNLOAD, UPLOAD, DONE }
    data class Result(
        val pingMs: Double, val jitterMs: Double, val downMbps: Double, val upMbps: Double,
        val ip: String = "", val colo: String = "", val loss: Int = 0, val downMb: Double = 0.0, val upMb: Double = 0.0,
    )

    /** One keep-alive HTTP connection. */
    private class Conn(val s: Socket) {
        val inp: InputStream = BufferedInputStream(s.getInputStream(), 65536)
        val out: OutputStream = s.getOutputStream()
        fun close() = try { s.close() } catch (_: Exception) {}
    }

    private fun open(): Conn = Conn(connect().apply { soTimeout = 10000; tcpNoDelay = true })

    private fun readLine(i: InputStream): String {
        val sb = StringBuilder()
        while (true) {
            val c = i.read()
            if (c < 0) { if (sb.isEmpty()) throw java.io.EOFException("Verbindung geschlossen"); break }
            if (c == '\n'.code) break
            if (c != '\r'.code) sb.append(c.toChar())
        }
        return sb.toString()
    }

    /** Status code and headers (lower-case names). */
    private fun readHead(i: InputStream): Pair<Int, Map<String, String>> {
        val status = readLine(i)
        val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: throw java.io.IOException("Keine HTTP-Antwort: $status")
        val h = HashMap<String, String>()
        while (true) {
            val l = readLine(i)
            if (l.isEmpty()) break
            val p = l.indexOf(':'); if (p > 0) h[l.substring(0, p).trim().lowercase()] = l.substring(p + 1).trim()
        }
        return code to h
    }

    /** Reads (and counts) the body; [count] gets every block. */
    private fun readBody(i: InputStream, h: Map<String, String>, buf: ByteArray, deadline: Long = Long.MAX_VALUE, count: (Int) -> Unit = {}): Boolean {
        var left = h["content-length"]?.toLongOrNull() ?: throw java.io.IOException("Antwort ohne Länge")
        while (left > 0) {
            if (System.nanoTime() > deadline) return false
            val n = i.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
            if (n < 0) throw java.io.EOFException("Verbindung geschlossen")
            left -= n; count(n)
        }
        return true
    }

    private fun get(c: Conn, path: String) {
        c.out.write("GET $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: PocketNETScan\r\nAccept-Encoding: identity\r\nConnection: keep-alive\r\n\r\n".toByteArray())
        c.out.flush()
    }

    /** Client IP and Cloudflare location (e.g. ZRH) from /cdn-cgi/trace. */
    private fun trace(c: Conn): Pair<String, String> {
        get(c, "/cdn-cgi/trace")
        val (code, h) = readHead(c.inp)
        val bytes = java.io.ByteArrayOutputStream()
        val buf = ByteArray(4096)
        readBody(c.inp, h, buf) { n -> bytes.write(buf, 0, n) }
        if (code != 200) return "" to ""
        val kv = bytes.toString().lines().mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        return (kv["ip"] ?: "") to (kv["colo"] ?: "")
    }

    suspend fun run(progress: (Progress) -> Unit): Result = withContext(Dispatchers.IO) {
        progress(Progress(Phase.INFO))
        val first = open()
        var ip = ""; var colo = ""
        try { trace(first).let { ip = it.first; colo = it.second } } catch (_: Exception) {}

        // latency: small requests on one open connection (TCP + TLS setup is not counted)
        val pings = ArrayList<Double>()
        var loss = 0
        val buf = ByteArray(65536)
        var c = first
        for (k in 0 until 12) {
            if (!isActive) break
            try {
                val t0 = System.nanoTime()
                get(c, "/__down?bytes=0")
                val (_, h) = readHead(c.inp)
                readBody(c.inp, h, buf)
                pings += (System.nanoTime() - t0) / 1e6
                progress(Progress(Phase.PING, pingMs = pings.sorted()[pings.size / 2], fraction = (k + 1) / 12f))
            } catch (_: Exception) { loss++; c.close(); c = try { open() } catch (e: Exception) { throw e } }
        }
        c.close()
        if (pings.isEmpty()) throw java.io.IOException("Keine Antwort vom Speedtest-Server")
        val sorted = pings.sorted()
        val ping = sorted[sorted.size / 2]
        // the first answers include the server waking up the connection: jitter from the rest
        val steady = if (pings.size > 4) pings.drop(2) else pings
        val jitter = if (steady.size > 1) steady.zipWithNext { a, b -> kotlin.math.abs(a - b) }.average() else 0.0

        val down = measure(downloadMs, { mbps, f -> progress(Progress(Phase.DOWNLOAD, mbps, ping, f)) }) { conn, total, deadline ->
            val b = ByteArray(65536)
            while (System.nanoTime() < deadline) {
                get(conn, "/__down?bytes=$chunk")
                val (code, h) = readHead(conn.inp)
                if (code != 200) throw java.io.IOException("HTTP $code")
                if (!readBody(conn.inp, h, b, deadline) { total.addAndGet(it.toLong()) }) break
            }
        }
        val up = measure(uploadMs, { mbps, f -> progress(Progress(Phase.UPLOAD, mbps, ping, f)) }) { conn, total, deadline ->
            val b = ByteArray(65536) { (it * 31).toByte() }
            val size = chunk / 5
            while (System.nanoTime() < deadline) {
                conn.out.write(("POST /__up HTTP/1.1\r\nHost: $host\r\nUser-Agent: PocketNETScan\r\nContent-Type: application/octet-stream\r\n" +
                    "Content-Length: $size\r\nConnection: keep-alive\r\n\r\n").toByteArray())
                var left = size
                var cut = false
                while (left > 0) {
                    if (System.nanoTime() > deadline) { cut = true; break }
                    val n = minOf(b.size.toLong(), left).toInt()
                    conn.out.write(b, 0, n); left -= n; total.addAndGet(n.toLong())
                }
                if (cut) break
                conn.out.flush()
                val (code, h) = readHead(conn.inp)
                if (code !in 200..299) throw java.io.IOException("HTTP $code")
                readBody(conn.inp, h, b)
            }
        }
        progress(Progress(Phase.DONE, up.first, ping, 1f))
        Result(ping, jitter, down.first, up.first, ip, colo, loss, down.second / 1e6, up.second / 1e6)
    }

    /**
     * Runs [streams] connections for [ms]; speed = bytes of the last 3/4 of the time (TCP slow start
     * and the first TLS round trips are left out). Returns Mbit/s and bytes.
     */
    private suspend fun measure(ms: Long, report: (Double, Float) -> Unit, work: (Conn, AtomicLong, Long) -> Unit): Pair<Double, Long> = coroutineScope {
        val total = AtomicLong()
        val t0 = System.nanoTime()
        val deadline = t0 + ms * 1_000_000
        val errors = ArrayList<Exception>()
        val jobs = (0 until streams).map {
            async(Dispatchers.IO) {
                var conn: Conn? = null
                try { conn = open(); work(conn, total, deadline) } catch (e: Exception) { synchronized(errors) { errors += e } } finally { conn?.close() }
            }
        }
        val warm = t0 + ms * 250_000   // first quarter
        var warmBytes = -1L; var warmT = 0L
        var last = 0L; var lastT = t0
        var speed = 0.0
        while (jobs.any { it.isActive }) {
            kotlinx.coroutines.delay(200)
            val now = System.nanoTime(); val b = total.get()
            if (warmBytes < 0 && now >= warm) { warmBytes = b; warmT = now }
            // live: speed of the last ~1 s blended in
            val inst = (b - last) * 8.0 / ((now - lastT) / 1e9) / 1e6
            speed = if (speed == 0.0) inst else speed * 0.7 + inst * 0.3
            last = b; lastT = now
            report(speed, ((now - t0) / (ms * 1e6)).toFloat().coerceIn(0f, 1f))
        }
        jobs.awaitAll()
        val end = System.nanoTime(); val bytes = total.get()
        if (bytes == 0L && errors.isNotEmpty()) throw errors.first()
        val mbps = if (warmBytes >= 0 && end - warmT > 500_000_000) (bytes - warmBytes) * 8.0 / ((end - warmT) / 1e9) / 1e6
                   else bytes * 8.0 / ((end - t0) / 1e9) / 1e6
        mbps to bytes
    }

    companion object { const val HOST = "speed.cloudflare.com" }
}
