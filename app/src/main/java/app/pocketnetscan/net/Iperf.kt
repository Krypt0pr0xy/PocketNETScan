package app.pocketnetscan.net

import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.SocketFactory
import kotlin.random.Random

/** Minimal JSON (iperf3 parameters and results); plain Kotlin, no Android classes. */
object Json {
    fun write(v: Any?): String = when (v) {
        null -> "null"
        is String -> "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        is Boolean, is Int, is Long -> v.toString()
        is Double -> if (v.isFinite()) v.toString() else "0"
        is Map<*, *> -> v.entries.joinToString(",", "{", "}") { write(it.key.toString()) + ":" + write(it.value) }
        is List<*> -> v.joinToString(",", "[", "]") { write(it) }
        else -> write(v.toString())
    }

    fun parse(s: String): Any? = Parser(s).value()

    private class Parser(val s: String) {
        var p = 0
        fun ws() { while (p < s.length && s[p].isWhitespace()) p++ }
        fun value(): Any? {
            ws()
            return when (val c = s[p]) {
                '{' -> { p++; val m = linkedMapOf<String, Any?>(); ws(); if (s[p] == '}') { p++; return m }
                    while (true) { ws(); val k = value() as String; ws(); p++ /* : */; m[k] = value(); ws(); if (s[p++] == '}') return m } }
                '[' -> { p++; val l = mutableListOf<Any?>(); ws(); if (s[p] == ']') { p++; return l }
                    while (true) { l += value(); ws(); if (s[p++] == ']') return l } }
                '"' -> { p++; val b = StringBuilder()
                    while (s[p] != '"') { if (s[p] == '\\') { p++; b.append(when (s[p]) { 'n' -> '\n'; 't' -> '\t'; 'u' -> { val h = s.substring(p + 1, p + 5); p += 4; h.toInt(16).toChar() }; else -> s[p] }) } else b.append(s[p]); p++ }
                    p++; b.toString() }
                't' -> { p += 4; true }
                'f' -> { p += 5; false }
                'n' -> { p += 4; null }
                else -> { val st = p; while (p < s.length && (s[p].isDigit() || s[p] in "+-.eE")) p++
                    val t = s.substring(st, p); if (t.any { it in ".eE" }) t.toDouble() else t.toLong() }
            }
        }
    }

    fun num(v: Any?): Double = (v as? Number)?.toDouble() ?: 0.0
}

/** Accepts TCP connections (java.net.ServerSocket or the own stack). */
interface Acceptor : java.io.Closeable { fun accept(timeoutMs: Int): Socket? }

/** Acceptor on a normal Android server socket (Wi-Fi / mobile data). */
class ServerSocketAcceptor(port: Int) : Acceptor {
    private val ss = java.net.ServerSocket(port)
    override fun accept(timeoutMs: Int): Socket? { ss.soTimeout = timeoutMs; return try { ss.accept() } catch (_: java.net.SocketTimeoutException) { null } }
    override fun close() = ss.close()
}

/**
 * Throughput test compatible with iperf3 (TCP): control connection with cookie and state bytes,
 * JSON parameters and results with 4-byte length prefix, data streams that start with the cookie.
 */
object Iperf {
    const val PORT = 5201
    const val TEST_START = 1; const val TEST_RUNNING = 2; const val TEST_END = 4; const val PARAM_EXCHANGE = 9
    const val CREATE_STREAMS = 10; const val EXCHANGE_RESULTS = 13; const val DISPLAY_RESULTS = 14; const val IPERF_DONE = 16
    const val ACCESS_DENIED = -1; const val SERVER_ERROR = -2
    private const val BLOCK = 128 * 1024

    data class Interval(val second: Int, val bitsPerSec: Double)
    data class Result(val seconds: Double, val sentBytes: Long, val receivedBytes: Long, val reverse: Boolean, val streams: Int, val remoteVersion: String = "") {
        /** Rate seen by the receiver (what matters), Mbit/s. */
        val mbps: Double get() = if (seconds > 0) receivedBytes * 8 / seconds / 1e6 else 0.0
        val senderMbps: Double get() = if (seconds > 0) sentBytes * 8 / seconds / 1e6 else 0.0
    }

    private const val COOKIE_CHARS = "abcdefghijklmnopqrstuvwxyz234567"
    fun cookie(): ByteArray = (1..36).map { COOKIE_CHARS[Random.nextInt(32)].code.toByte() }.toByteArray() + 0

    private fun writeJson(o: OutputStream, v: Any) {
        val b = Json.write(v).toByteArray()
        o.write(byteArrayOf((b.size ushr 24).toByte(), (b.size ushr 16).toByte(), (b.size ushr 8).toByte(), b.size.toByte()))
        o.write(b); o.flush()
    }

    private fun readJson(i: DataInputStream): Map<*, *> {
        val n = i.readInt()
        if (n !in 0..1_000_000) throw IOException("iperf: ungültige JSON-Länge $n")
        val b = ByteArray(n); i.readFully(b)
        return Json.parse(String(b)) as Map<*, *>
    }

    private fun streamId(k: Int) = if (k == 0) 1 else k + 2   // iperf3 numbers streams 1, 3, 4, …

    private fun results(bytes: List<Long>, seconds: Double, sender: Boolean) = mapOf(
        "cpu_util_total" to 0.0, "cpu_util_user" to 0.0, "cpu_util_system" to 0.0, "sender_has_retransmits" to if (sender) 0 else -1,
        "streams" to bytes.mapIndexed { k, b -> mapOf("id" to streamId(k), "bytes" to b, "retransmits" to if (sender) 0 else -1, "jitter" to 0,
            "errors" to 0, "omitted_errors" to 0, "packets" to 0, "omitted_packets" to 0, "start_time" to 0, "end_time" to seconds) })

    /** Client: [reverse] = the server sends (download). */
    fun client(factory: SocketFactory, server: InetAddress, port: Int = PORT, seconds: Int = 10, parallel: Int = 1, reverse: Boolean = false,
               onInterval: (Interval) -> Unit = {}, cancelled: () -> Boolean = { false }): Result {
        val ck = cookie()
        val ctrl = factory.createSocket().apply { connect(InetSocketAddress(server, port), 5000); soTimeout = (seconds + 20) * 1000 }
        ctrl.use {
            val co = ctrl.getOutputStream(); val ci = DataInputStream(ctrl.getInputStream())
            co.write(ck); co.flush()
            val data = mutableListOf<Socket>()
            val counters = LongArray(parallel)
            var elapsed = 0.0
            var serverResults: Map<*, *>? = null
            while (true) {
                when (val state = ci.readByte().toInt()) {
                    PARAM_EXCHANGE -> writeJson(co, buildMap {
                        put("tcp", true); put("omit", 0); put("time", seconds); put("num", 0); put("blockcount", 0); put("parallel", parallel)
                        put("len", BLOCK); put("pacing_timer", 1000); put("client_version", "3.17-pocketnetscan")
                        if (reverse) put("reverse", true)
                    })
                    CREATE_STREAMS -> repeat(parallel) {
                        val s = factory.createSocket().apply { connect(InetSocketAddress(server, port), 5000); soTimeout = 2000 }
                        s.getOutputStream().apply { write(ck); flush() }
                        data += s
                    }
                    TEST_START -> {}
                    TEST_RUNNING -> {
                        elapsed = transfer(data, counters, seconds, sending = !reverse, onInterval, cancelled)
                        co.write(TEST_END); co.flush()
                    }
                    EXCHANGE_RESULTS -> {
                        writeJson(co, results(counters.toList(), elapsed, sender = !reverse))
                        serverResults = readJson(ci)
                    }
                    DISPLAY_RESULTS -> {
                        co.write(IPERF_DONE); co.flush()
                        data.forEach { try { it.close() } catch (_: Exception) {} }
                        val remote = (serverResults?.get("streams") as? List<*>)?.sumOf { Json.num((it as Map<*, *>)["bytes"]).toLong() } ?: 0L
                        val mine = counters.sum()
                        return if (reverse) Result(elapsed, remote, mine, true, parallel) else Result(elapsed, mine, remote, false, parallel)
                    }
                    ACCESS_DENIED -> throw IOException("iperf-Server ist belegt (Zugriff verweigert)")
                    SERVER_ERROR -> throw IOException("iperf-Server meldet einen Fehler")
                    else -> if (state < 0) throw IOException("iperf: Zustand $state")
                }
            }
        }
    }

    /** Sends or receives on all streams for [seconds]; returns the real duration. */
    private fun transfer(streams: List<Socket>, counters: LongArray, seconds: Int, sending: Boolean, onInterval: (Interval) -> Unit, cancelled: () -> Boolean): Double {
        val t0 = System.nanoTime()
        val end = t0 + seconds * 1_000_000_000L
        val stopFlag = java.util.concurrent.atomic.AtomicBoolean(false)
        val threads = streams.mapIndexed { k, s ->
            Thread({
                val buf = ByteArray(BLOCK).also { if (sending) Random.nextBytes(it) }
                try {
                    if (sending) { val o = s.getOutputStream(); while (!stopFlag.get() && System.nanoTime() < end) { o.write(buf); counters[k] += buf.size.toLong() } }
                    else { val i: InputStream = s.getInputStream()
                        while (!stopFlag.get()) { val n = try { i.read(buf) } catch (_: java.net.SocketTimeoutException) { if (System.nanoTime() > end + 3_000_000_000L) break else continue }
                            if (n < 0) break; counters[k] += n.toLong(); if (System.nanoTime() > end) break } }
                } catch (_: IOException) {}
            }, "iperf-$k").apply { isDaemon = true; start() }
        }
        var last = 0L; var sec = 0
        while (System.nanoTime() < end && !cancelled()) {
            Thread.sleep(1000 - ((System.nanoTime() - t0) / 1_000_000 % 1000).coerceAtMost(999))
            val now = counters.sum(); sec++
            onInterval(Interval(sec, (now - last) * 8.0)); last = now
        }
        stopFlag.set(true)
        val dt = (System.nanoTime() - t0) / 1e9
        threads.forEach { it.join(3000) }
        return minOf(dt, seconds.toDouble() + 0.5)
    }

    /** Server for one test at a time (the phone as iperf3 server). Returns after one test. */
    fun serveOne(acceptor: Acceptor, waitMs: Int, onInterval: (Interval) -> Unit = {}, cancelled: () -> Boolean = { false }): Result? {
        val ctrl = acceptor.accept(waitMs) ?: return null
        ctrl.use {
            ctrl.soTimeout = 60_000
            val ci = DataInputStream(ctrl.getInputStream()); val co = ctrl.getOutputStream()
            val ck = ByteArray(37); ci.readFully(ck)
            co.write(PARAM_EXCHANGE); co.flush()
            val p = readJson(ci)
            if (p["tcp"] != true && p["udp"] == true) { co.write(SERVER_ERROR); co.flush(); throw IOException("UDP-Tests werden nicht unterstützt") }
            val seconds = Json.num(p["time"]).toInt().coerceIn(1, 3600)
            val parallel = Json.num(p["parallel"]).toInt().coerceIn(1, 32)
            val reverse = p["reverse"] == true
            co.write(CREATE_STREAMS); co.flush()
            val data = (0 until parallel).map {
                val s = acceptor.accept(10_000) ?: throw IOException("Datenverbindung fehlt")
                val c2 = ByteArray(37); DataInputStream(s.getInputStream()).readFully(c2)
                if (!c2.contentEquals(ck)) throw IOException("falsches Cookie")
                s.soTimeout = 2000; s
            }
            co.write(TEST_START); co.write(TEST_RUNNING); co.flush()
            val counters = LongArray(parallel)
            val elapsed = transfer(data, counters, seconds, sending = reverse, onInterval, cancelled)
            // wait for the client's TEST_END
            while (ci.readByte().toInt() != TEST_END) {}
            co.write(EXCHANGE_RESULTS); co.flush()
            val clientRes = readJson(ci)
            writeJson(co, results(counters.toList(), elapsed, sender = reverse))
            co.write(DISPLAY_RESULTS); co.flush()
            try { ci.readByte() } catch (_: Exception) {}   // IPERF_DONE
            data.forEach { try { it.close() } catch (_: Exception) {} }
            val remote = (clientRes["streams"] as? List<*>)?.sumOf { Json.num((it as Map<*, *>)["bytes"]).toLong() } ?: 0L
            val mine = counters.sum()
            return if (reverse) Result(elapsed, mine, remote, true, parallel, p["client_version"]?.toString() ?: "")
                   else Result(elapsed, remote, mine, false, parallel, p["client_version"]?.toString() ?: "")
        }
    }
}
