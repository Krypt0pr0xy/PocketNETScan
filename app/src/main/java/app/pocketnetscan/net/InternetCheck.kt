package app.pocketnetscan.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress
import javax.net.SocketFactory

/**
 * Step by step from the phone to the internet, so the failing link is visible:
 * gateway → DNS server → name resolution → internet by IP → internet by name → HTTP (captive portal) → public IP.
 */
object InternetCheck {
    enum class State { OK, WARN, FAIL, SKIP }
    data class Step(val title: String, val state: State, val detail: String, val ms: Long = 0)

    class Env(
        val prober: Prober,
        val gateway: Long?,
        val dns: List<InetAddress>,
        val resolve: suspend (String) -> InetAddress?,  // through the chosen network
        val factory: SocketFactory,
        val fetch: suspend (String) -> Pair<Int, String>?,  // GET url → status, body (through the network)
        val udp: UdpFactory = DatagramUdp.DEFAULT,   // UDP (DNS) through the network
        val prober6: Prober6? = null,                // null = no IPv6 checks
        val v6: List<String> = emptyList(),          // own IPv6 addresses (with /prefix)
        val gateway6: java.net.Inet6Address? = null,
    )

    suspend fun run(env: Env, onStep: (Step) -> Unit) {
        suspend fun ping(ip: Long): IcmpResult {
            var r = env.prober.probe(ip, 0, 56, false, 1500)
            if (r.status != IcmpResult.Status.OK) r = env.prober.probe(ip, 0, 56, false, 1500)
            return r
        }
        fun ok(r: IcmpResult) = r.status == IcmpResult.Status.OK

        // 1 gateway
        val gw = env.gateway
        if (gw == null) onStep(Step("Gateway", State.FAIL, "Kein Gateway in diesem Netz"))
        else {
            val r = ping(gw)
            onStep(if (ok(r)) Step("Gateway ${Ipv4.format(gw)}", State.OK, "antwortet", r.rttUs / 1000L)
                   else Step("Gateway ${Ipv4.format(gw)}", State.WARN, "antwortet nicht auf Ping (manche Router blockieren das)"))
        }
        // 2 DNS servers
        if (env.dns.isEmpty()) onStep(Step("DNS-Server", State.FAIL, "Kein DNS-Server eingetragen"))
        for (d in env.dns.take(2)) {
            val r = Dns.lookup(d, "google.ch", Dns.A, timeoutMs = 2500, udp = env.udp, tcpFactory = env.factory)
            val m = r.message
            onStep(when {
                m != null && m.answers.isNotEmpty() -> Step("DNS ${d.hostAddress}", State.OK, "google.ch → ${m.answers.firstOrNull { it.type == Dns.A }?.data ?: m.answers.first().data}", r.ms)
                m != null -> Step("DNS ${d.hostAddress}", State.WARN, "antwortet: ${m.rcodeName}", r.ms)
                else -> Step("DNS ${d.hostAddress}", State.FAIL, r.error.ifEmpty { "keine Antwort" })
            })
        }
        // 3 internet by IP
        var anyIp = false
        for ((name, ip) in listOf("Cloudflare 1.1.1.1" to "1.1.1.1", "Google 8.8.8.8" to "8.8.8.8")) {
            val r = ping(Ipv4.parse(ip)!!)
            anyIp = anyIp || ok(r)
            onStep(if (ok(r)) Step(name, State.OK, "Ping", r.rttUs / 1000L) else Step(name, State.FAIL, "keine Antwort"))
        }
        // 4 internet by name
        val t0 = System.nanoTime()
        val g = env.resolve("google.ch")
        val resMs = (System.nanoTime() - t0) / 1_000_000
        if (g == null) onStep(Step("Name auflösen", State.FAIL, "google.ch nicht gefunden", resMs))
        else {
            val r = Ipv4.of(g)?.let { ping(it) }
            onStep(if (r != null && ok(r)) Step("google.ch", State.OK, "${g.hostAddress}", r.rttUs / 1000L)
                   else Step("google.ch", if (anyIp) State.WARN else State.FAIL, "${g.hostAddress}: kein Ping"))
        }
        // 5 HTTP / captive portal
        val t1 = System.nanoTime()
        val h = env.fetch("http://connectivitycheck.gstatic.com/generate_204")
        val hMs = (System.nanoTime() - t1) / 1_000_000
        onStep(when {
            h == null -> Step("Web (HTTP)", State.FAIL, "keine Verbindung", hMs)
            h.first == 204 -> Step("Web (HTTP)", State.OK, "frei", hMs)
            else -> Step("Web (HTTP)", State.WARN, "Anmeldeseite / Proxy dazwischen (HTTP ${h.first})", hMs)
        })
        // 6 public IP (Cloudflare trace)
        val tr = env.fetch("https://1.1.1.1/cdn-cgi/trace")
        val kv = tr?.second?.lines()?.mapNotNull { l -> l.indexOf('=').takeIf { it > 0 }?.let { l.substring(0, it) to l.substring(it + 1) } }?.toMap()
        onStep(if (kv?.get("ip") != null) Step("Öffentliche IP", State.OK, "${kv["ip"]} (${kv["loc"] ?: "?"}, Cloudflare ${kv["colo"] ?: "?"})")
               else Step("Öffentliche IP", State.SKIP, "nicht ermittelt"))
        runV6(env, onStep)
    }

    /** IPv6: own global address, router, internet by IPv6, public IPv6. */
    private suspend fun runV6(env: Env, onStep: (Step) -> Unit) {
        val p = env.prober6 ?: return
        suspend fun ping6(a: java.net.Inet6Address): IcmpResult {
            var r = p.probe6(a, 0, 56, false, 1500)
            if (r.status != IcmpResult.Status.OK) r = p.probe6(a, 0, 56, false, 1500)
            return r
        }
        val global = env.v6.map { it.substringBefore('/') }.filter { V6.isGlobal(it) }
        if (global.isEmpty()) {
            onStep(Step("IPv6", State.WARN, if (env.v6.any { V6.isUla(it) }) "nur lokale IPv6 (fd…), kein IPv6-Internet" else "keine öffentliche IPv6-Adresse: dieses Netz hat nur IPv4"))
            return
        }
        onStep(Step("IPv6-Adresse", State.OK, global.first() + if (global.size > 1) " (+${global.size - 1})" else ""))
        env.gateway6?.let { g ->
            val r = ping6(g)
            val t = (g.hostAddress ?: "").substringBefore('%')
            onStep(if (r.status == IcmpResult.Status.OK) Step("IPv6-Router", State.OK, t, r.rttUs / 1000L)
                   else Step("IPv6-Router", State.WARN, "$t antwortet nicht auf Ping"))
        } ?: onStep(Step("IPv6-Router", State.FAIL, "kein IPv6-Standard-Router"))
        var any = false
        for ((name, ip) in listOf("Cloudflare IPv6" to "2606:4700:4700::1111", "Google IPv6" to "2001:4860:4860::8888")) {
            val r = ping6(V6.parse(ip)!!)
            any = any || r.status == IcmpResult.Status.OK
            onStep(if (r.status == IcmpResult.Status.OK) Step(name, State.OK, ip, r.rttUs / 1000L)
                   else Step(name, State.FAIL, if (r.status == IcmpResult.Status.UNREACH) r.unreachText else "keine Antwort"))
        }
        val tr = env.fetch("https://[2606:4700:4700::1111]/cdn-cgi/trace") ?: env.fetch("http://[2606:4700:4700::1111]/cdn-cgi/trace")
        val ip = tr?.second?.lines()?.firstOrNull { it.startsWith("ip=") }?.substringAfter('=')
        onStep(if (ip != null) Step("Öffentliche IPv6", State.OK, ip) else Step("Öffentliche IPv6", if (any) State.WARN else State.SKIP, "nicht ermittelt"))
    }

    /** GET through a SocketFactory (plain HTTP or HTTPS), status and up to [max] bytes of body. */
    suspend fun fetch(url: String, factory: SocketFactory, timeoutMs: Int = 4000, max: Int = 4096): Pair<Int, String>? = withContext(Dispatchers.IO) {
        try {
            val u = java.net.URI(url)
            val https = u.scheme == "https"
            val port = if (u.port > 0) u.port else if (https) 443 else 80
            val plain = factory.createSocket()
            plain.connect(java.net.InetSocketAddress(u.host, port), timeoutMs)
            plain.soTimeout = timeoutMs
            val s = if (https) {
                val ssl = (javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory).createSocket(plain, u.host, port, true) as javax.net.ssl.SSLSocket
                ssl.startHandshake(); ssl
            } else plain
            s.use {
                it.getOutputStream().write("GET ${u.rawPath.ifEmpty { "/" }} HTTP/1.1\r\nHost: ${u.host}\r\nUser-Agent: PocketNETScan\r\nConnection: close\r\n\r\n".toByteArray())
                // readNBytes needs Android 13; read by hand
                val inp = it.getInputStream()
                val out = java.io.ByteArrayOutputStream()
                val b = ByteArray(2048)
                while (out.size() < max) { val n = inp.read(b); if (n < 0) break; out.write(b, 0, n) }
                val text = out.toString("UTF-8")
                val status = text.substringBefore("\r\n").split(' ').getOrNull(1)?.toIntOrNull() ?: 0
                status to text.substringAfter("\r\n\r\n", "")
            }
        } catch (_: Exception) { null }
    }
}
