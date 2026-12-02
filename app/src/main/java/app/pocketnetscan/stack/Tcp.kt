package app.pocketnetscan.stack

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketException
import java.net.SocketImpl
import java.net.SocketOptions
import java.net.SocketTimeoutException
import javax.net.SocketFactory

/** Byte ring buffer. */
internal class Ring(val cap: Int) {
    private val b = ByteArray(cap)
    private var head = 0
    var size = 0; private set
    val free get() = cap - size

    fun put(src: ByteArray, off: Int, len: Int): Int {
        val n = minOf(len, free)
        val w = (head + size) % cap
        val first = minOf(n, cap - w)
        System.arraycopy(src, off, b, w, first)
        if (n > first) System.arraycopy(src, off + first, b, 0, n - first)
        size += n
        return n
    }

    /** Copies [len] bytes starting [from] bytes after the head, without consuming. */
    fun peek(from: Int, dst: ByteArray, off: Int, len: Int) {
        val r = (head + from) % cap
        val first = minOf(len, cap - r)
        System.arraycopy(b, r, dst, off, first)
        if (len > first) System.arraycopy(b, 0, dst, off + first, len - first)
    }

    fun take(dst: ByteArray, off: Int, len: Int): Int {
        val n = minOf(len, size)
        peek(0, dst, off, n)
        drop(n)
        return n
    }

    fun drop(n: Int) { val k = minOf(n, size); head = (head + k) % cap; size -= k }
}

/** Sequence number arithmetic modulo 2^32. */
internal object Seq {
    fun add(a: Long, n: Long) = (a + n) and 0xFFFFFFFFL
    fun diff(a: Long, b: Long): Long { val d = (a - b) and 0xFFFFFFFFL; return if (d >= 0x80000000L) d - 0x100000000L else d }
    fun lt(a: Long, b: Long) = diff(a, b) < 0
    fun le(a: Long, b: Long) = diff(a, b) <= 0
}

/**
 * One TCP connection of [NetStack]: three-way handshake, sliding window, retransmission (timeout
 * with back-off, fast retransmit after 3 duplicate ACKs), out-of-order buffer, FIN/RST handling.
 * Good enough for LAN tools (HTTP, TLS, SSH, iperf); no congestion control or window scaling.
 */
class TcpConn internal constructor(private val stack: NetStack, val localPort: Int, val remote: Long, val remotePort: Int,
                                   /** Set for IPv6 connections ([remote] is then 0). */
                                   val remote6: ByteArray? = null, private val local6: ByteArray? = null) {
    enum class State { CLOSED, SYN_SENT, SYN_RCVD, ESTABLISHED, FIN_WAIT_1, FIN_WAIT_2, CLOSE_WAIT, CLOSING, LAST_ACK, TIME_WAIT }

    val key = if (remote6 != null) key6(localPort, remote6, remotePort) else key(localPort, remote, remotePort)
    val remoteAddress: InetAddress get() = remote6?.let { InetAddress.getByAddress(it) } ?: NetStack.addr(remote)
    /** IP + TCP header: 60 for IPv6, 40 for IPv4. */
    private val hdr = if (remote6 != null) 60 else 40
    private fun pathMtu() = if (remote6 != null) stack.pathMtu6(remote6) else stack.link.mtu
    private val lock = Object()
    @Volatile var state = State.CLOSED; private set

    private val iss = (System.nanoTime() * 2654435761L) and 0xFFFFFFFL
    private var sndUna = iss
    private var sndNxt = iss
    private var sndWnd = 0
    private var mss = 536
    private val sendBuf = Ring(256 * 1024)          // unacknowledged + unsent data, starting at sndUna (+1 while SYN unacked)
    private var finQueued = false
    private var finSent = false
    private var finSeq = 0L

    private var rcvNxt = 0L
    private val recvBuf = Ring(256 * 1024)
    private val ooo = java.util.TreeMap<Long, ByteArray>(Comparator { a, b -> java.lang.Long.signum(Seq.diff(a, b)) })
    private var peerFin = false

    private var rto = 1000L
    private var rtoAt = 0L
    private var retries = 0
    private var dupAcks = 0
    private var rttSeq = -1L
    private var rttStart = 0L
    private var srtt = 0.0
    private var persistAt = 0L
    private var closeAt = 0L
    private var lastWndSent = 0
    private var error: IOException? = null
    private var onEstablished: (() -> Unit)? = null

    var retransmissions = 0; private set

    // ---------------- open ----------------
    internal fun activeOpen(timeoutMs: Int) {
        synchronized(lock) {
            state = State.SYN_SENT
            sndUna = iss; sndNxt = Seq.add(iss, 1)
            sendSyn(false)
            rtoAt = System.currentTimeMillis() + rto
            val end = System.currentTimeMillis() + timeoutMs
            while (state == State.SYN_SENT && error == null) {
                val left = end - System.currentTimeMillis()
                if (left <= 0) { state = State.CLOSED; stack.remove(this); throw SocketTimeoutException("connect timed out") }
                lock.wait(left)
            }
            error?.let { throw it }
        }
    }

    internal fun passiveOpen(syn: Tcp4.Seg, established: () -> Unit) {
        synchronized(lock) {
            rcvNxt = Seq.add(syn.seq, 1)
            mss = effectiveMss(syn.mss)
            sndWnd = syn.window
            state = State.SYN_RCVD
            sndUna = iss; sndNxt = Seq.add(iss, 1)
            onEstablished = established
            sendSyn(true)
            rtoAt = System.currentTimeMillis() + rto
        }
    }

    private fun effectiveMss(peer: Int) = minOf(if (peer > 0) peer else (if (remote6 != null) 1220 else 536), pathMtu() - hdr)

    private fun sendSyn(ack: Boolean) = seg(iss, if (ack) Tcp4.SYN or Tcp4.ACK else Tcp4.SYN, ByteArray(0), mssOpt = pathMtu() - hdr)

    private fun window() = minOf(recvBuf.free, 65535)

    private fun seg(seq: Long, flags: Int, data: ByteArray, mssOpt: Int = 0) {
        val w = window()
        lastWndSent = w
        try {
            val ack = if (flags and Tcp4.ACK != 0 || state != State.SYN_SENT) rcvNxt else 0
            val fl = if (state == State.SYN_SENT && flags == Tcp4.SYN) flags else flags or Tcp4.ACK
            if (remote6 != null) stack.sendTcp6(remote6, local6!!, Tcp4.build6(local6, remote6, localPort, remotePort, seq, ack, fl, w, data, mssOpt))
            else stack.sendTcp(remote, Tcp4.build(stack.config.ip, remote, localPort, remotePort, seq, ack, fl, w, data, mssOpt))
        } catch (e: IOException) {
            // no ARP answer etc.: the retransmission timer tries again
        }
    }

    private fun ackNow() = seg(sndNxt, Tcp4.ACK, ByteArray(0))

    // ---------------- receive ----------------
    internal fun onSegment(s: Tcp4.Seg) {
        synchronized(lock) {
            try { handle(s) } finally { lock.notifyAll() }
        }
        onEstablished?.let { cb -> if (state == State.ESTABLISHED) { onEstablished = null; cb() } }
    }

    private fun handle(s: Tcp4.Seg) {
        if (s.has(Tcp4.RST)) {
            if (state == State.SYN_SENT) {
                if (s.has(Tcp4.ACK) && s.ack == sndNxt) fail(ConnectException("Connection refused"))
            } else if (state != State.CLOSED) fail(SocketException("Connection reset"))
            return
        }
        when (state) {
            State.SYN_SENT -> {
                if (s.has(Tcp4.SYN) && s.has(Tcp4.ACK) && s.ack == sndNxt) {
                    rcvNxt = Seq.add(s.seq, 1)
                    sndUna = s.ack
                    sndWnd = s.window
                    mss = effectiveMss(s.mss)
                    state = State.ESTABLISHED
                    rtoAt = 0; retries = 0
                    ackNow()
                }
                return
            }
            State.SYN_RCVD -> {
                if (s.has(Tcp4.SYN) && !s.has(Tcp4.ACK)) { sendSyn(true); return }   // our SYN-ACK got lost
                if (s.has(Tcp4.ACK) && s.ack == sndNxt) {
                    sndUna = s.ack; sndWnd = s.window; state = State.ESTABLISHED; rtoAt = 0; retries = 0
                } else return
            }
            State.CLOSED -> return
            else -> {}
        }
        if (s.has(Tcp4.SYN)) { ackNow(); return }   // duplicate SYN-ACK: our ACK got lost
        if (s.has(Tcp4.ACK)) onAck(s)
        if (s.data.isNotEmpty()) onData(s)
        if (s.has(Tcp4.FIN) && Seq.add(s.seq, s.data.size.toLong()) == rcvNxt && !peerFin) {
            rcvNxt = Seq.add(rcvNxt, 1)
            peerFin = true
            state = when (state) {
                State.ESTABLISHED -> State.CLOSE_WAIT
                State.FIN_WAIT_1 -> if (finAcked()) State.TIME_WAIT else State.CLOSING
                State.FIN_WAIT_2 -> State.TIME_WAIT
                else -> state
            }
            if (state == State.TIME_WAIT) closeAt = System.currentTimeMillis() + 1000
            ackNow()
        }
        trySend()
    }

    private fun finAcked() = finSent && Seq.le(Seq.add(finSeq, 1), sndUna)

    private fun onAck(s: Tcp4.Seg) {
        val ack = s.ack
        if (Seq.lt(sndUna, ack) && Seq.le(ack, sndNxt)) {
            var acked = Seq.diff(ack, sndUna).toInt()
            if (finSent && Seq.le(Seq.add(finSeq, 1), ack)) acked -= 1   // the FIN takes one sequence number
            sendBuf.drop(acked)
            if (rttSeq >= 0 && Seq.le(rttSeq, ack)) {
                val sample = (System.currentTimeMillis() - rttStart).toDouble()
                srtt = if (srtt == 0.0) sample else srtt * 0.875 + sample * 0.125
                rto = (srtt * 2 + 50).toLong().coerceIn(200, 8000)
                rttSeq = -1
            }
            sndUna = ack
            sndWnd = s.window
            dupAcks = 0; retries = 0
            rtoAt = if (sndUna != sndNxt) System.currentTimeMillis() + rto else 0
            if (finAcked()) state = when (state) {
                State.FIN_WAIT_1 -> { closeAt = System.currentTimeMillis() + 30_000; State.FIN_WAIT_2 }   // peer must FIN within 30 s
                State.CLOSING -> { closeAt = System.currentTimeMillis() + 1000; State.TIME_WAIT }
                State.LAST_ACK -> { finish(); State.CLOSED }
                else -> state
            }
        } else if (ack == sndUna) {
            val windowChanged = s.window != sndWnd
            sndWnd = s.window
            if (s.data.isEmpty() && !windowChanged && sndUna != sndNxt && !s.has(Tcp4.FIN)) {
                if (++dupAcks == 3) { retransmit(); retransmissions++ }
            }
        }
    }

    private fun onData(s: Tcp4.Seg) {
        val d = Seq.diff(s.seq, rcvNxt)
        when {
            d == 0L -> {
                val n = recvBuf.put(s.data, 0, s.data.size)
                rcvNxt = Seq.add(rcvNxt, n.toLong())
                // fill from the out-of-order store
                while (ooo.isNotEmpty()) {
                    val k = ooo.firstKey()
                    val dd = Seq.diff(k, rcvNxt)
                    if (dd > 0) break
                    val seg = ooo.remove(k)!!
                    val skip = (-dd).toInt()
                    if (skip < seg.size) rcvNxt = Seq.add(rcvNxt, recvBuf.put(seg, skip, seg.size - skip).toLong())
                }
            }
            d > 0 -> if (ooo.size < 256 && d + s.data.size <= recvBuf.free) ooo[s.seq] = s.data
            else -> {
                // partly old: take the new part
                val skip = (-d).toInt()
                if (skip < s.data.size) {
                    val n = recvBuf.put(s.data, skip, s.data.size - skip)
                    rcvNxt = Seq.add(rcvNxt, n.toLong())
                }
            }
        }
        ackNow()
    }

    // ---------------- send ----------------
    private fun unsent(): Int = sendBuf.size - inflightData()
    private fun inflightData(): Int {
        val f = Seq.diff(sndNxt, sndUna).toInt() - (if (finSent && !finAcked()) 1 else 0)
        return f.coerceIn(0, sendBuf.size)
    }

    private fun canSend() = state == State.ESTABLISHED || state == State.CLOSE_WAIT

    private fun trySend(probe: Boolean = false) {
        if (canSend()) {
            while (unsent() > 0) {
                val inflight = inflightData()
                var usable = sndWnd - inflight
                if (usable <= 0 && probe && inflight == 0) usable = 1
                if (usable <= 0) break
                val n = minOf(mss, unsent(), usable)
                val data = ByteArray(n)
                sendBuf.peek(inflight, data, 0, n)
                if (rttSeq < 0) { rttSeq = Seq.add(sndNxt, n.toLong()); rttStart = System.currentTimeMillis() }
                seg(sndNxt, Tcp4.ACK or (if (n == unsent()) Tcp4.PSH else 0), data)
                sndNxt = Seq.add(sndNxt, n.toLong())
                if (rtoAt == 0L) rtoAt = System.currentTimeMillis() + rto
                if (probe) break
            }
        }
        if (finQueued && !finSent && unsent() == 0 && (canSend())) {
            finSeq = sndNxt
            seg(sndNxt, Tcp4.FIN or Tcp4.ACK, ByteArray(0))
            sndNxt = Seq.add(sndNxt, 1)
            finSent = true
            state = if (state == State.ESTABLISHED) State.FIN_WAIT_1 else State.LAST_ACK
            if (rtoAt == 0L) rtoAt = System.currentTimeMillis() + rto
        }
    }

    /** Go back to the first unacknowledged byte and send the window again. */
    private fun retransmit() {
        when (state) {
            State.SYN_SENT -> { sendSyn(false); return }
            State.SYN_RCVD -> { sendSyn(true); return }
            else -> {}
        }
        rttSeq = -1
        val wasFin = finSent && !finAcked()
        sndNxt = sndUna
        if (wasFin) {
            finSent = false
            if (state == State.FIN_WAIT_1) state = State.ESTABLISHED
            if (state == State.LAST_ACK || state == State.CLOSING) state = State.CLOSE_WAIT
        }
        trySend()
    }

    internal fun tick(now: Long) {
        synchronized(lock) {
            if ((state == State.TIME_WAIT || state == State.FIN_WAIT_2) && closeAt in 1..now) { finish(); state = State.CLOSED; lock.notifyAll(); return }
            if (rtoAt in 1..now) {
                if (++retries > 8) { fail(SocketTimeoutException("Verbindung abgebrochen (keine Bestätigung)")); return }
                retransmissions++
                retransmit()
                rto = (rto * 2).coerceAtMost(8000)
                rtoAt = now + rto
            }
            if (sndWnd == 0 && unsent() > 0 && inflightData() == 0 && canSend() && now >= persistAt) {
                trySend(probe = true)
                persistAt = now + 500
            }
        }
    }

    /** ICMPv6 "packet too big" for one of our segments: smaller segments, send again right away. */
    internal fun pmtu(mtu: Int) {
        synchronized(lock) {
            val m = (mtu - hdr).coerceAtLeast(536)
            if (m >= mss) return
            mss = m
            if (canSend() || state == State.FIN_WAIT_1 || state == State.LAST_ACK) retransmit()
        }
    }

    internal fun icmpError(code: Int) {
        synchronized(lock) { if (state == State.SYN_SENT) fail(ConnectException("Host unreachable (ICMP $code)")); lock.notifyAll() }
    }

    private fun fail(e: IOException) {
        error = e
        state = State.CLOSED
        finish()
    }

    private fun finish() { stack.remove(this) }

    // ---------------- user side ----------------
    fun read(dst: ByteArray, off: Int, len: Int, timeoutMs: Int): Int {
        synchronized(lock) {
            val end = if (timeoutMs > 0) System.currentTimeMillis() + timeoutMs else Long.MAX_VALUE
            while (recvBuf.size == 0) {
                if (peerFin) return -1
                error?.let { throw it }
                if (state == State.CLOSED) return -1
                val left = end - System.currentTimeMillis()
                if (left <= 0) throw SocketTimeoutException("Read timed out")
                lock.wait(minOf(left, 1000))
            }
            val wasSmall = window() < 2 * mss
            val n = recvBuf.take(dst, off, len)
            if (wasSmall && window() >= 2 * mss && canSendAck()) ackNow()   // window update
            return n
        }
    }

    private fun canSendAck() = state != State.CLOSED && state != State.SYN_SENT

    fun available(): Int = synchronized(lock) { recvBuf.size }

    fun write(src: ByteArray, off: Int, len: Int) {
        var o = off; var left = len
        synchronized(lock) {
            while (left > 0) {
                error?.let { throw it }
                if (!canSend() || finQueued) throw SocketException("Socket closed")
                val n = sendBuf.put(src, o, left)
                o += n; left -= n
                trySend()
                if (left > 0) lock.wait(1000)
            }
        }
    }

    /** Orderly close: FIN after all data. */
    fun close() {
        synchronized(lock) {
            when (state) {
                State.SYN_SENT, State.SYN_RCVD -> { abortLocked(); return }
                State.CLOSED -> return
                else -> { finQueued = true; trySend() }
            }
            lock.notifyAll()
        }
    }

    fun abort() = synchronized(lock) { abortLocked() }

    private fun abortLocked() {
        if (state != State.CLOSED && state != State.SYN_SENT) seg(sndNxt, Tcp4.RST or Tcp4.ACK, ByteArray(0))
        fail(SocketException("Socket closed"))
        lock.notifyAll()
    }

    companion object {
        fun key(localPort: Int, remote: Long, remotePort: Int) = "$localPort/$remote/$remotePort"
        fun key6(localPort: Int, remote: ByteArray, remotePort: Int) = "$localPort/${remote.joinToString("") { "%02x".format(it) }}/$remotePort"
    }
}

/** java.net.Socket on top of [NetStack], so existing code (TLS, HTTP, SSH …) runs over the own stack. */
class StackSocketImpl(private val stack: NetStack, private val resolver: (String) -> InetAddress?, accepted: TcpConn? = null) : SocketImpl() {
    /** Set for connections from [StackAcceptor]: connect() then only marks the socket connected. */
    private var conn: TcpConn? = accepted
    private var timeout = 0

    override fun create(stream: Boolean) {}
    override fun connect(host: String, port: Int) = connect(InetSocketAddress(resolver(host) ?: throw java.net.UnknownHostException(host), port), 0)
    override fun connect(address: InetAddress, port: Int) = connect(InetSocketAddress(address, port), 0)
    override fun connect(address: SocketAddress, timeout: Int) {
        val a = address as InetSocketAddress
        conn?.let { c -> this.address = c.remoteAddress; this.port = c.remotePort; this.localport = c.localPort; return }
        val ip = a.address ?: resolver(a.hostString) ?: throw java.net.UnknownHostException(a.hostString)
        val t = if (timeout > 0) timeout else 15000
        val c = if (ip is java.net.Inet6Address) stack.connect6(ip.address, a.port, t) else stack.connect(NetStack.ip(ip), a.port, t)
        conn = c
        this.address = ip
        this.port = a.port
        this.localport = c.localPort
    }

    override fun bind(host: InetAddress?, port: Int) {}
    override fun listen(backlog: Int) = throw IOException("listen: StackServer benutzen")
    override fun accept(s: SocketImpl?) = throw IOException("accept: StackServer benutzen")

    override fun getInputStream(): InputStream {
        val c = conn ?: throw SocketException("not connected")
        return object : InputStream() {
            override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 255 }
            override fun read(b: ByteArray, off: Int, len: Int): Int = if (len == 0) 0 else c.read(b, off, len, timeout)
            override fun available() = c.available()
            override fun close() = this@StackSocketImpl.close()
        }
    }

    override fun getOutputStream(): OutputStream {
        val c = conn ?: throw SocketException("not connected")
        return object : OutputStream() {
            override fun write(b: Int) = c.write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) = c.write(b, off, len)
            override fun close() = this@StackSocketImpl.close()
        }
    }

    override fun available() = conn?.available() ?: 0
    override fun close() { conn?.close() }
    override fun shutdownOutput() { conn?.close() }
    override fun shutdownInput() {}
    override fun sendUrgentData(data: Int) = throw SocketException("not supported")

    override fun setOption(optID: Int, value: Any?) {
        if (optID == SocketOptions.SO_TIMEOUT) timeout = (value as? Int) ?: 0
    }

    override fun getOption(optID: Int): Any? = when (optID) {
        SocketOptions.SO_TIMEOUT -> timeout
        SocketOptions.TCP_NODELAY -> true
        SocketOptions.SO_KEEPALIVE, SocketOptions.SO_OOBINLINE, SocketOptions.SO_REUSEADDR -> false
        SocketOptions.SO_LINGER -> -1
        SocketOptions.SO_RCVBUF, SocketOptions.SO_SNDBUF -> 256 * 1024
        SocketOptions.SO_BINDADDR -> NetStack.addr(stack.config.ip)
        SocketOptions.IP_TOS -> 0
        else -> null
    }
}

/** java.net.Socket on top of the own TCP stack, so existing socket code (SSH, HTTP, iperf3) works over the USB adapter. */
class StackSocket(stack: NetStack, resolver: (String) -> InetAddress?, accepted: TcpConn? = null) : Socket(StackSocketImpl(stack, resolver, accepted))

/** Incoming TCP connections on the own stack (iperf server). */
class StackAcceptor(private val stack: NetStack, private val port: Int) : app.pocketnetscan.net.Acceptor {
    private val q = stack.listen(port)
    override fun accept(timeoutMs: Int): Socket? {
        val c = q.poll(timeoutMs.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS) ?: return null
        return StackSocket(stack, { null }, c).apply { connect(InetSocketAddress(c.remoteAddress, c.remotePort)) }
    }
    override fun close() = stack.unlisten(port)
}

/** SocketFactory that creates [StackSocket]s for libraries that take a factory. */
class StackSocketFactory(private val stack: NetStack, private val resolver: (String) -> InetAddress?) : SocketFactory() {
    override fun createSocket(): Socket = StackSocket(stack, resolver)
    override fun createSocket(host: String, port: Int): Socket = createSocket().apply { connect(InetSocketAddress(resolver(host) ?: throw java.net.UnknownHostException(host), port)) }
    override fun createSocket(host: String, port: Int, localHost: InetAddress?, localPort: Int) = createSocket(host, port)
    override fun createSocket(host: InetAddress, port: Int): Socket = createSocket().apply { connect(InetSocketAddress(host, port)) }
    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress?, localPort: Int) = createSocket(address, port)
}
