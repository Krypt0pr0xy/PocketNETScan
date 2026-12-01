package app.pocketnetscan.term

import app.pocketnetscan.net.NetPath
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Text screen of a console: handles CR, LF, backspace, tab and strips ANSI escape sequences
 * (colours, cursor moves). Enough for switch/router CLIs (Cisco "--More--" uses backspaces).
 */
class TermBuffer(private val maxLines: Int = 3000) {
    private val lines = ArrayList<StringBuilder>().apply { add(StringBuilder()) }
    private var col = 0
    private var esc = 0          // 0 none, 1 after ESC, 2 in CSI, 3 in OSC
    private val csi = StringBuilder()
    var version = 0; private set

    @Synchronized fun feed(text: String) {
        for (ch in text) {
            when (esc) {
                1 -> { esc = when (ch) { '[' -> { csi.clear(); 2 }; ']' -> 3; else -> 0 }; continue }
                2 -> { if (ch in '@'..'~') { csiCommand(ch); esc = 0 } else csi.append(ch); continue }
                3 -> { if (ch == '\u0007' || ch == '\u001b') esc = 0; continue }
            }
            val cur = lines.last()
            when (ch) {
                '\u001b' -> esc = 1
                '\r' -> col = 0
                '\n' -> { lines += StringBuilder(); col = 0; if (lines.size > maxLines) lines.removeAt(0) }
                '\b' -> if (col > 0) col--
                '\t' -> { val n = 8 - col % 8; repeat(n) { put(cur, ' ') } }
                '\u0007', '\u0000' -> {}
                else -> if (ch >= ' ') put(cur, ch)
            }
        }
        version++
    }

    private fun put(cur: StringBuilder, ch: Char) {
        if (col < cur.length) cur.setCharAt(col, ch) else { while (cur.length < col) cur.append(' '); cur.append(ch) }
        col++
    }

    private fun csiCommand(c: Char) {
        val cur = lines.last()
        val n = csi.toString().trimStart('?').split(';').firstOrNull()?.toIntOrNull() ?: 0
        when (c) {
            'K' -> when (n) { 0 -> if (col < cur.length) cur.setLength(col); 1 -> for (i in 0 until minOf(col, cur.length)) cur.setCharAt(i, ' '); 2 -> cur.setLength(0) }
            'J' -> if (n == 2 || n == 3) { lines.clear(); lines += StringBuilder(); col = 0 }
            'C' -> col += maxOf(n, 1)
            'D' -> col = maxOf(0, col - maxOf(n, 1))
            'G' -> col = maxOf(0, n - 1)
            'P' -> { val k = maxOf(n, 1); if (col < cur.length) cur.delete(col, minOf(cur.length, col + k)) }
            else -> {}   // colours (m), cursor position (H), modes: ignored
        }
    }

    @Synchronized fun snapshot(): List<String> = lines.map { it.toString() }
    @Synchronized fun text(): String = lines.joinToString("\n")
    @Synchronized fun clear() { lines.clear(); lines += StringBuilder(); col = 0; version++ }
}

/** A running console connection (serial, SSH, Telnet). */
interface TermSession : Closeable {
    val title: String
    fun send(data: ByteArray)
    fun sendBreak() {}
}

/** Telnet client: refuses all options except echo and suppress-go-ahead, strips IAC from the output. */
class Telnet(path: NetPath, host: String, port: Int, private val onData: (ByteArray) -> Unit, private val onClose: (String) -> Unit) : TermSession {
    override val title = "Telnet $host:$port"
    private val sock: Socket = path.socketFactory.createSocket().apply {
        val a = kotlinx.coroutines.runBlocking { path.resolve(host) } ?: throw java.net.UnknownHostException(host)
        connect(InetSocketAddress(a, port), 8000)
    }
    private val out: OutputStream = sock.getOutputStream()

    init {
        Thread({
            val inp: InputStream = sock.getInputStream()
            val buf = ByteArray(4096)
            try {
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    val clean = filter(buf, n)
                    if (clean.isNotEmpty()) onData(clean)
                }
                onClose("Verbindung beendet")
            } catch (e: Exception) { onClose(e.message ?: "Verbindung beendet") }
        }, "telnet").apply { isDaemon = true; start() }
    }

    private var state = 0
    private var cmd = 0

    private fun filter(b: ByteArray, n: Int): ByteArray {
        val o = java.io.ByteArrayOutputStream()
        for (i in 0 until n) {
            val c = b[i].toInt() and 255
            when (state) {
                0 -> if (c == IAC) state = 1 else o.write(c)
                1 -> when (c) {
                    IAC -> { o.write(IAC); state = 0 }
                    DO, DONT, WILL, WONT -> { cmd = c; state = 2 }
                    SB -> state = 3
                    else -> state = 0
                }
                2 -> { answer(cmd, c); state = 0 }
                3 -> if (c == IAC) state = 4
                4 -> state = if (c == SE) 0 else 3
            }
        }
        return o.toByteArray()
    }

    private fun answer(cmd: Int, opt: Int) {
        val reply = when (cmd) {
            WILL -> if (opt == ECHO || opt == SGA) DO else DONT
            DO -> if (opt == SGA) WILL else WONT
            else -> return
        }
        synchronized(out) { out.write(byteArrayOf(IAC.toByte(), reply.toByte(), opt.toByte())); out.flush() }
    }

    override fun send(data: ByteArray) {
        val o = java.io.ByteArrayOutputStream()
        for (b in data) { o.write(b.toInt()); if (b.toInt() and 255 == IAC) o.write(IAC) }
        synchronized(out) { out.write(o.toByteArray()); out.flush() }
    }

    override fun sendBreak() = synchronized(out) { out.write(byteArrayOf(IAC.toByte(), 243.toByte())); out.flush() }
    override fun close() { try { sock.close() } catch (_: Exception) {} }

    companion object {
        const val IAC = 255; const val DONT = 254; const val DO = 253; const val WONT = 252; const val WILL = 251; const val SB = 250; const val SE = 240
        const val ECHO = 1; const val SGA = 3
    }
}
