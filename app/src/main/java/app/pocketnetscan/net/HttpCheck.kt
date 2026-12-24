package app.pocketnetscan.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** HTTP status, server, page title, redirects and the TLS certificate of a web address. */
object HttpCheck {
    data class Step(val url: String, val status: Int, val reason: String, val ms: Long, val location: String = "")

    data class Cert(
        val subject: String, val issuer: String, val names: List<String>, val notBefore: Date, val notAfter: Date,
        val selfSigned: Boolean, val keyInfo: String, val sha256: String,
    ) {
        val daysLeft: Long get() = (notAfter.time - System.currentTimeMillis()) / 86_400_000L
    }

    data class Tls(val protocol: String, val cipher: String, val chain: List<Cert>, val trusted: Boolean, val trustError: String,
                   val hostnameOk: Boolean, val ms: Long)

    data class Result(
        val steps: List<Step> = emptyList(), val server: String = "", val title: String = "", val contentType: String = "",
        val tls: Tls? = null, val error: String = "",
    )

    /** "router.local", "192.168.1.1:8080", "https://example.com/x" → URI (http:// if no scheme). */
    fun normalize(input: String): URI? = try {
        val t = input.trim()
        val u = URI(if ("://" in t) t else "http://$t")
        if (u.host.isNullOrEmpty() || u.scheme !in setOf("http", "https")) null else u
    } catch (_: Exception) { null }

    private val fmt = SimpleDateFormat("dd.MM.yyyy", Locale.GERMANY)
    fun date(d: Date): String = fmt.format(d)

    /** Fetches up to 5 redirects. Plain sockets, so it works through any network's SocketFactory. */
    suspend fun check(input: String, factory: SocketFactory = SocketFactory.getDefault(), timeoutMs: Int = 5000): Result = withContext(Dispatchers.IO) {
        var uri = normalize(input) ?: return@withContext Result(error = "Ungültige Adresse")
        val steps = mutableListOf<Step>()
        var server = ""; var title = ""; var ctype = ""
        var tls: Tls? = null
        try {
            repeat(6) {
                val https = uri.scheme == "https"
                val port = if (uri.port > 0) uri.port else if (https) 443 else 80
                val t0 = System.nanoTime()
                val plain = factory.createSocket()
                plain.connect(InetSocketAddress(uri.host, port), timeoutMs)
                plain.soTimeout = timeoutMs
                val s: Socket = if (https) {
                    val (ssl, info) = tlsHandshake(plain, uri.host, port, t0)
                    if (tls == null || ssl == null) tls = info
                    ssl ?: return@withContext Result(steps, server, title, ctype, tls, "Zertifikat nicht vertrauenswürdig: Seite nicht abgerufen")
                } else plain
                s.use { sock ->
                    val path = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
                    val hostHdr = if (uri.port > 0) "${uri.host}:${uri.port}" else uri.host
                    sock.getOutputStream().write(("GET $path HTTP/1.1\r\nHost: $hostHdr\r\nUser-Agent: PocketNETScan\r\n" +
                        "Accept: text/html,*/*\r\nConnection: close\r\n\r\n").toByteArray())
                    val resp = readLimited(sock, 128 * 1024)
                    val ms = (System.nanoTime() - t0) / 1_000_000
                    val head = resp.substringBefore("\r\n\r\n")
                    val lines = head.split("\r\n")
                    val status = lines[0].split(' ').getOrNull(1)?.toIntOrNull() ?: 0
                    val reason = lines[0].split(' ', limit = 3).getOrNull(2) ?: ""
                    val h = lines.drop(1).mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).lowercase() to l.substring(it + 1).trim() } }.toMap()
                    val loc = h["location"] ?: ""
                    steps += Step(uri.toString(), status, reason, ms, loc)
                    server = h["server"] ?: server
                    ctype = h["content-type"] ?: ""
                    if (status in 300..399 && loc.isNotEmpty()) {
                        uri = uri.resolve(loc)
                    } else {
                        title = titleOf(resp.substringAfter("\r\n\r\n", ""))
                        return@withContext Result(steps, server, title, ctype, tls)
                    }
                }
            }
            Result(steps, server, title, ctype, tls, "Zu viele Weiterleitungen")
        } catch (e: IOException) {
            Result(steps, server, title, ctype, tls, e.message ?: e.javaClass.simpleName)
        }
    }

    private fun readLimited(s: Socket, max: Int): String {
        val buf = java.io.ByteArrayOutputStream()
        val b = ByteArray(8192)
        val inp = s.getInputStream()
        try {
            while (buf.size() < max) {
                val n = inp.read(b)
                if (n < 0) break
                buf.write(b, 0, n)
            }
        } catch (_: java.net.SocketTimeoutException) {}
        return String(buf.toByteArray(), Charsets.UTF_8)
    }

    fun titleOf(html: String): String =
        Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).find(html)?.groupValues?.get(1)
            ?.replace(Regex("\\s+"), " ")?.trim()?.replace("&amp;", "&")?.replace("&lt;", "<")?.replace("&gt;", ">")?.take(120) ?: ""

    /**
     * TLS handshake with the phone's normal certificate check. The chain is recorded during the
     * check, so an invalid certificate (expired, self-signed, unknown CA) can still be shown:
     * then the handshake fails, the socket is null and nothing is sent to the server.
     */
    fun tlsHandshake(plain: Socket, host: String, port: Int, t0: Long = System.nanoTime(), trust: X509TrustManager = systemTrust()): Pair<SSLSocket?, Tls> {
        val rec = RecordingTrust(trust)
        val ctx = SSLContext.getInstance("TLS")
        ctx.init(null, arrayOf(rec), null)
        val ssl = ctx.socketFactory.createSocket(plain, host, port, true) as SSLSocket
        val ok = try { ssl.startHandshake(); true } catch (e: javax.net.ssl.SSLException) {
            if (rec.chain.isEmpty()) throw e   // failed before any certificate came (no TLS, old protocol …)
            try { ssl.close() } catch (_: IOException) {}
            false
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        val chain = rec.chain
        val names = chain.firstOrNull()?.let(::names) ?: emptyList()
        val tls = Tls(if (ok) ssl.session.protocol else "", if (ok) ssl.session.cipherSuite else "", chain.map(::certOf), ok,
            rec.error, matches(host, names), ms)
        return (if (ok) ssl else null) to tls
    }

    fun systemTrust(): X509TrustManager {
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(null as KeyStore?)
        return tmf.trustManagers.filterIsInstance<X509TrustManager>().first()
    }

    /** Delegates every decision to [inner] (rejects what it rejects) and keeps the chain and the reason. */
    @Suppress("CustomX509TrustManager")  // lint: delegates to the system trust
    private class RecordingTrust(private val inner: X509TrustManager) : X509TrustManager {
        var chain: List<X509Certificate> = emptyList()
        var error = ""
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = inner.checkClientTrusted(chain, authType)
        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            this.chain = chain.toList()
            try { inner.checkServerTrusted(chain, authType) } catch (e: java.security.cert.CertificateException) {
                error = (e.cause?.message ?: e.message ?: e.javaClass.simpleName).take(160)
                throw e
            }
        }
        override fun getAcceptedIssuers(): Array<X509Certificate> = inner.acceptedIssuers
    }

    fun names(c: X509Certificate): List<String> {
        val san = try { c.subjectAlternativeNames?.mapNotNull { (it[1] as? String) } } catch (_: Exception) { null } ?: emptyList()
        return san.ifEmpty { listOfNotNull(cn(c.subjectX500Principal.name)) }
    }

    fun cn(dn: String): String? = Regex("(?:^|,)\\s*CN=([^,]+)").find(dn)?.groupValues?.get(1)

    /** Host name check including one-level wildcards (*.example.com). */
    fun matches(host: String, names: List<String>): Boolean = names.any { n ->
        val h = host.lowercase(); val p = n.lowercase()
        if (p.startsWith("*.")) h.substringAfter('.', "") == p.substring(2) && h.count { it == '.' } == p.count { it == '.' } else h == p
    }

    private fun certOf(c: X509Certificate): Cert {
        val key = c.publicKey
        val bits = (key as? java.security.interfaces.RSAPublicKey)?.modulus?.bitLength()?.let { "RSA $it Bit" }
            ?: (key as? java.security.interfaces.ECPublicKey)?.params?.order?.bitLength()?.let { "EC $it Bit" } ?: key.algorithm
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(c.encoded).joinToString(":") { "%02X".format(it) }
        return Cert(cn(c.subjectX500Principal.name) ?: c.subjectX500Principal.name, cn(c.issuerX500Principal.name) ?: c.issuerX500Principal.name,
            names(c), c.notBefore, c.notAfter, c.subjectX500Principal == c.issuerX500Principal, bits, sha)
    }

}
