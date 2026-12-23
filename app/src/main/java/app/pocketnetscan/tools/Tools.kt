package app.pocketnetscan.tools

import android.content.Context
import app.pocketnetscan.AppState
import app.pocketnetscan.net.Dns
import app.pocketnetscan.net.Hop
import app.pocketnetscan.net.HostScanner
import app.pocketnetscan.net.HttpCheck
import app.pocketnetscan.net.AndroidPath
import app.pocketnetscan.net.Iperf
import app.pocketnetscan.net.ServerSocketAcceptor
import app.pocketnetscan.stack.StackAcceptor
import app.pocketnetscan.net.NetPath
import app.pocketnetscan.net.Prober
import app.pocketnetscan.net.IcmpResult
import app.pocketnetscan.net.InternetCheck
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.Mac
import app.pocketnetscan.net.NetSecurity
import app.pocketnetscan.net.Neighbors
import app.pocketnetscan.net.MtuTest
import app.pocketnetscan.net.NetLink
import app.pocketnetscan.net.PingStats
import app.pocketnetscan.net.Snmp
import app.pocketnetscan.net.SpeedTest
import app.pocketnetscan.net.Traceroute
import app.pocketnetscan.net.Wol
import app.pocketnetscan.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.pocketnetscan.net.IcmpProber
import app.pocketnetscan.net.ProbeFn
import app.pocketnetscan.net.Sweeper6
import app.pocketnetscan.net.V6
import java.net.Inet6Address
import java.net.InetAddress

/** Diagnostic tools (Phase 2). Long-running ones keep going when the user switches tabs. */
class Tools(private val app: AppState, ctx: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefs = ctx.applicationContext.getSharedPreferences("tools", Context.MODE_PRIVATE)

    private fun link(): NetLink? = app.currentLink()
    private fun path(l: NetLink?): NetPath = l?.path ?: AndroidPath(null, "System")
    private fun prober(l: NetLink?): Prober = path(l).prober ?: IcmpProber(null)

    /** IPv4 address of a target text (address or name), resolved through the chosen network. */
    suspend fun resolve(text: String, l: NetLink? = link()): InetAddress? = withContext(Dispatchers.IO) {
        path(l).resolve(text.trim())
    }

    /** Ping, traceroute and MTU test over IPv6 (for names; an IPv6 address is always used as IPv6). */
    val preferV6 = MutableStateFlow(prefs.getBoolean("v6", false))
    fun setPreferV6(v: Boolean) { preferV6.value = v; prefs.edit().putBoolean("v6", v).apply() }

    /** Target for ICMP tools: IPv6 if wanted (or typed), else IPv4. Error text when not possible. */
    private suspend fun icmpTarget(text: String, l: NetLink?): Pair<InetAddress?, String> {
        val p = path(l)
        val v6 = (preferV6.value && Ipv4.parse(text.trim()) == null) || V6.parse(text) != null
        if (v6) {
            if (p.prober6 == null) return null to tr("IPv6 geht nur über WLAN oder ein von Android erkanntes Netz, nicht über den eigenen USB-Treiber.")
            return (p.resolve6(text) ?: return null to tr("Keine IPv6-Adresse für {0} gefunden.", text)) to ""
        }
        return (p.resolve(text) ?: return null to tr("Name nicht gefunden: {0}", text)) to ""
    }

    private fun probeFn(l: NetLink?, a: InetAddress): ProbeFn =
        if (a is Inet6Address) { val p = path(l).prober6!!; { t, s, df, to -> p.probe6(a, t, s, df, to) } }
        else { val ip = Ipv4.of(a)!!; val p = prober(l); { t, s, df, to -> p.probe(ip, t, s, df, to) } }

    private fun addrText(a: InetAddress) = if (a is Inet6Address) V6.text(a.address) else (a.hostAddress ?: "")

    val via: String get() = link()?.let { "${tr(it.kind.label)} (${it.iface})" } ?: "–"

    // ---------------- ping ----------------
    data class PingLine(val seq: Int, val ms: Double?, val text: String)
    data class Ping(
        val running: Boolean = false, val target: String = "", val ip: String = "", val lines: List<PingLine> = emptyList(),
        val sent: Int = 0, val received: Int = 0, val loss: Double = 0.0, val min: Double = Double.NaN, val avg: Double = Double.NaN,
        val max: Double = Double.NaN, val jitter: Double = Double.NaN, val ttl: Int = 0, val error: String = "",
    )

    private val _ping = MutableStateFlow(Ping())
    val ping: StateFlow<Ping> = _ping
    private var pingJob: Job? = null

    /** [count] 0 = until stopped. */
    fun startPing(target: String, count: Int, intervalMs: Long, size: Int) {
        pingJob?.cancel()
        _ping.value = Ping(running = true, target = target)
        pingJob = scope.launch {
            val l = link()
            val (addr, err) = icmpTarget(target, l)
            if (addr == null) { _ping.value = Ping(target = target, error = err); return@launch }
            _ping.update { it.copy(ip = addrText(addr)) }
            val probe = probeFn(l, addr)
            val stats = PingStats()
            var seq = 0
            while (isActive && (count == 0 || seq < count)) {
                seq++
                val t0 = System.currentTimeMillis()
                val r = probe(0, size, false, 2000)
                val ms = if (r.status == IcmpResult.Status.OK) r.ms else null
                stats.add(ms)
                val text = when (r.status) {
                    IcmpResult.Status.OK -> tr("{0} ms · TTL {1}", "%.1f".format(r.ms), r.ttl)
                    IcmpResult.Status.TIMEOUT -> tr("Zeitüberschreitung")
                    IcmpResult.Status.UNREACH -> tr("{0} (von {1})", tr(r.unreachText), r.fromText.ifEmpty { "–" })
                    IcmpResult.Status.TTL_EXCEEDED -> tr("TTL abgelaufen bei {0}", r.fromText)
                    IcmpResult.Status.FRAG_NEEDED -> tr("Paket zu groß, {0} meldet MTU {1}", r.fromText, r.mtu)
                    IcmpResult.Status.TOO_BIG_LOCAL -> tr("größer als die eigene MTU")
                    IcmpResult.Status.ERROR -> tr("Fehler {0}", r.code)
                    else -> r.status.name
                }
                _ping.update {
                    it.copy(lines = (it.lines + PingLine(seq, ms, text)).takeLast(300), sent = stats.sent, received = stats.received,
                        loss = stats.lossPercent, min = stats.min, avg = stats.avg, max = stats.max, jitter = stats.jitter,
                        ttl = if (r.ttl > 0) r.ttl else it.ttl)
                }
                if (r.status == IcmpResult.Status.ERROR) break
                delay((intervalMs - (System.currentTimeMillis() - t0)).coerceAtLeast(0))
            }
            _ping.update { it.copy(running = false) }
        }
    }

    fun stopPing() { pingJob?.cancel(); _ping.update { it.copy(running = false) } }

    // ---------------- traceroute ----------------
    data class Trace(val running: Boolean = false, val target: String = "", val ip: String = "", val hops: List<Hop> = emptyList(), val error: String = "")

    private val _trace = MutableStateFlow(Trace())
    val trace: StateFlow<Trace> = _trace
    private var traceJob: Job? = null

    fun startTrace(target: String) {
        traceJob?.cancel()
        _trace.value = Trace(running = true, target = target)
        traceJob = scope.launch {
            val l = link()
            val (addr, err) = icmpTarget(target, l)
            if (addr == null) { _trace.value = Trace(target = target, error = err); return@launch }
            _trace.update { it.copy(ip = addrText(addr)) }
            Traceroute.runWith(probeFn(l, addr)) { hop ->
                _trace.update { it.copy(hops = it.hops + hop) }
                if (hop.fromText.isNotEmpty()) launch {
                    val n = HostScanner.reverseName(hop.fromText)
                    if (n.isNotEmpty()) _trace.update { s -> s.copy(hops = s.hops.map { if (it.ttl == hop.ttl) it.copy(name = n) else it }) }
                }
            }
            _trace.update { it.copy(running = false) }
        }
    }

    fun stopTrace() { traceJob?.cancel(); _trace.update { it.copy(running = false) } }

    // ---------------- MTU ----------------
    data class Mtu(val running: Boolean = false, val target: String = "", val log: List<String> = emptyList(), val result: MtuTest.Result? = null, val error: String = "")

    private val _mtu = MutableStateFlow(Mtu())
    val mtu: StateFlow<Mtu> = _mtu
    private var mtuJob: Job? = null

    fun startMtu(target: String) {
        mtuJob?.cancel()
        _mtu.value = Mtu(running = true, target = target)
        mtuJob = scope.launch {
            val l = link()
            val (addr, err) = icmpTarget(target, l)
            if (addr == null) { _mtu.value = Mtu(target = target, error = err); return@launch }
            val linkMtu = l?.mtu?.takeIf { it > 0 } ?: 1500
            val v6 = addr is Inet6Address
            val res = MtuTest.runWith(probeFn(l, addr), linkMtu, if (v6) 48 else 28, if (v6) 1280 else 68) { size, r ->
                val t = when (r.status) {
                    IcmpResult.Status.OK -> tr("{0} Bytes: passt", size)
                    IcmpResult.Status.FRAG_NEEDED -> tr("{0} Bytes: zu groß, {1} meldet MTU {2}", size, r.fromText, r.mtu)
                    IcmpResult.Status.TOO_BIG_LOCAL -> tr("{0} Bytes: größer als die eigene MTU", size)
                    IcmpResult.Status.TIMEOUT -> tr("{0} Bytes: keine Antwort", size)
                    else -> tr("{0} Bytes: {1}", size, r.status.name)
                }
                _mtu.update { it.copy(log = it.log + t) }
            }
            _mtu.update { it.copy(running = false, result = res) }
        }
    }

    // ---------------- internet check ----------------
    data class Internet(val running: Boolean = false, val steps: List<InternetCheck.Step> = emptyList())

    private val _internet = MutableStateFlow(Internet())
    val internet: StateFlow<Internet> = _internet

    fun startInternet() {
        _internet.value = Internet(running = true)
        scope.launch {
            val l = link()
            val dns = l?.dns?.mapNotNull { try { InetAddress.getByName(it) } catch (_: Exception) { null } } ?: emptyList()
            val factory = path(l).socketFactory
            val env = InternetCheck.Env(prober(l), l?.gateway, dns, { resolve(it, l) }, factory,
                { url -> InternetCheck.fetch(url, factory) }, path(l).udp,
                prober6 = path(l).prober6, v6 = l?.ipv6 ?: emptyList(), gateway6 = l?.gateway6 as? Inet6Address)
            InternetCheck.run(env) { step -> _internet.update { it.copy(steps = it.steps + step) } }
            _internet.update { it.copy(running = false) }
        }
    }

    // ---------------- Internet speed test (Cloudflare) ----------------
    data class Speed(val running: Boolean = false, val progress: SpeedTest.Progress? = null, val result: SpeedTest.Result? = null,
                     val error: String = "", val via: String = "", val at: Long = 0)
    private val _speed = MutableStateFlow(Speed())
    val speed: StateFlow<Speed> = _speed
    private var speedJob: Job? = null

    fun startSpeed() {
        if (_speed.value.running) return
        val l = link()
        val p = path(l)
        _speed.value = Speed(running = true, via = via)
        speedJob = scope.launch {
            try {
                val addr = p.resolve(SpeedTest.HOST) ?: throw java.io.IOException(tr("Name nicht gefunden: {0}", SpeedTest.HOST))
                val ssl = javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory
                val st = SpeedTest({
                    val plain = p.socketFactory.createSocket()
                    plain.connect(java.net.InetSocketAddress(addr, 443), 6000)
                    (ssl.createSocket(plain, SpeedTest.HOST, 443, true) as javax.net.ssl.SSLSocket).apply { startHandshake() }
                })
                val r = st.run { pr -> _speed.update { it.copy(progress = pr) } }
                _speed.update { it.copy(running = false, result = r, at = System.currentTimeMillis()) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                _speed.update { it.copy(running = false) }; throw e
            } catch (e: Exception) {
                _speed.update { it.copy(running = false, error = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    fun stopSpeed() { speedJob?.cancel(); _speed.update { it.copy(running = false) } }

    // ---------------- network security (like PocketAP) ----------------
    data class Security(
        val running: Boolean = false, val items: List<NetSecurity.Item> = emptyList(),
        val risk: NetSecurity.Risk? = null, val network: String = "", val key: String = "",
        val known: Boolean = false, val checked: Long = 0, val phase: String = "",
    )
    private val _security = MutableStateFlow(Security())
    val security: StateFlow<Security> = _security
    private val appCtx = ctx.applicationContext

    /** Networks the user marked as trusted (home, office), by network key. */
    private fun trusted(): Set<String> = prefs.getStringSet("trustedNets", emptySet()) ?: emptySet()

    fun setTrusted(key: String, on: Boolean) {
        prefs.edit().putStringSet("trustedNets", if (on) trusted() + key else trusted() - key).apply()
        _security.update { it.copy(known = on) }
        _security.value.let { st -> if (st.items.isNotEmpty()) _security.update { it.copy(risk = assessNow(it.items, on)) } }
    }

    private var lastVpn = false; private var lastPrivDns = false
    private fun assessNow(items: List<NetSecurity.Item>, known: Boolean) =
        NetSecurity.assess(items, known, lastVpn, lastPrivDns)

    /** All checks of PocketAP's network security, for the chosen network. */
    fun runSecurity() {
        val l = link() ?: run { _security.value = Security(items = listOf(NetSecurity.Item("none",
            NetSecurity.Level.INFO, tr("Kein Netz gewählt.")))); return }
        if (_security.value.running) return
        val p = path(l)
        val gw = l.gateway
        val key = "${l.kind}|${l.ssid}|${gw?.let { Ipv4.format(it) } ?: ""}"
        val name = tr(l.kind.label) + if (l.ssid.isNotEmpty()) " · ${l.ssid}" else ""
        _security.value = Security(running = true, network = name, key = key, known = key in trusted(), phase = tr("WLAN und Router"))
        scope.launch {
            val items = ArrayList<NetSecurity.Item>()
            fun add(i: NetSecurity.Item?) { if (i != null) { items += i; _security.update { it.copy(items = items.toList()) } } }
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            val caps = l.network?.let { cm.getNetworkCapabilities(it) }
            val lp = l.network?.let { cm.getLinkProperties(it) }
            val vpn = app.links.value.any { it.kind == NetLink.Kind.VPN } ||
                cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
            val privDns = lp?.isPrivateDnsActive == true
            lastVpn = vpn; lastPrivDns = privDns
            // WLAN encryption and fake hotspots
            if (l.kind == NetLink.Kind.WIFI) {
                val aps = app.wifi.state.value.aps
                @Suppress("DEPRECATION") val bssid = try { (appCtx.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).connectionInfo?.bssid ?: "" } catch (_: Exception) { "" }
                NetSecurity.wifiItems(aps, l.ssid, bssid, vpn).forEach { add(it) }
            } else if (l.kind == NetLink.Kind.ETHERNET || l.kind == NetLink.Kind.OWN) {
                add(NetSecurity.Item("wifi", NetSecurity.Level.OK, tr("Kabel ({0})", l.iface), tr("Kein Funk – niemand liest aus der Luft mit.")))
            } else if (l.kind == NetLink.Kind.CELLULAR) {
                add(NetSecurity.Item("wifi", NetSecurity.Level.OK, tr("Mobilfunk"), tr("Verschlüsselt bis zum Mobilfunkanbieter.")))
            }
            // router / ARP
            if (gw != null) {
                val mac = withContext(Dispatchers.IO) { p.macOf(gw) ?: Neighbors.read()?.get(gw) }
                val nb = p.neighbours() ?: withContext(Dispatchers.IO) { Neighbors.read() }
                val firstKey = "gwmac:$key"
                val first = prefs.getString(firstKey, null)
                if (mac != null && first == null) prefs.edit().putString(firstKey, mac).apply()
                add(NetSecurity.gatewayItem(Ipv4.format(gw), mac, first, nb, gw))
            }
            // IPv6 routers: ask all routers on the link (ff02::2), else the routes Android knows
            _security.update { it.copy(phase = tr("IPv6-Router")) }
            val routers6 = (p.prober6 as? Sweeper6)?.let { sw -> try { sw.sweep6(V6.parse("ff02::2")!!, 1200).map { it.first }.toSet().size } catch (_: Exception) { null } }
                ?: lp?.routes?.filter { it.isDefaultRoute && it.gateway is Inet6Address }?.mapNotNull { it.gateway }?.toSet()?.size ?: 0
            add(NetSecurity.ipv6Item(routers6))
            // login page, then DNS and HTTPS
            val captive = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true
            val validated = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) != false
            if (captive) {
                add(NetSecurity.Item("captive", NetSecurity.Level.WARN, tr("Anmeldeseite (Hotel, Café)"), tr("DNS und HTTPS nach der Anmeldung prüfen – die Login-Seite leitet alles um.")))
            } else if (!validated && l.ownPath == null) {
                add(NetSecurity.Item("dns", NetSecurity.Level.INFO, tr("Kein Internet"), tr("DNS und HTTPS können nicht geprüft werden.")))
            } else {
                _security.update { it.copy(phase = "DNS") }
                val server = l.dns.firstOrNull()
                val srvAddr = server?.let { try { InetAddress.getByName(it) } catch (_: Exception) { null } }
                var dnsItem = NetSecurity.checkDns(server, { n ->
                    srvAddr?.let { a ->
                        val r = Dns.lookup(a, n, Dns.A, udp = p.udp, tcpFactory = p.socketFactory)
                        r.message?.let { m -> NetSecurity.DnsAnswer(m.rcode, m.answers.filter { it.type == Dns.A }.map { it.data }) }
                    }
                }, "pns${(100_000_000..999_999_999).random()}.example.com")
                if (dnsItem.level == NetSecurity.Level.BAD && privDns)
                    dnsItem = dnsItem.copy(level = NetSecurity.Level.WARN, text = dnsItem.text + tr(". Das Handy fragt verschlüsselt (Privates DNS) – Apps sind geschützt."))
                add(dnsItem)
                _security.update { it.copy(phase = "HTTPS") }
                add(NetSecurity.checkTls({ host -> tlsCheck(p, host) }).let { if (vpn && it.level != NetSecurity.Level.BAD) it.copy(text = it.text + tr(" (Prüfung lief durch das VPN.)")) else it })
            }
            if (vpn) add(NetSecurity.Item("vpn", NetSecurity.Level.OK, tr("VPN aktiv"), tr("Der Verkehr des Handys geht verschlüsselt durch das VPN.")))
            if (privDns) add(NetSecurity.Item("privdns", NetSecurity.Level.OK, tr("Privates DNS aktiv"), lp?.privateDnsServerName ?: tr("automatisch")))
            val known = key in trusted()
            _security.update { it.copy(running = false, items = items.toList(), risk = NetSecurity.assess(items, known, vpn, privDns), known = known,
                checked = System.currentTimeMillis(), phase = "") }
        }
    }

    private suspend fun tlsCheck(p: NetPath, host: String): NetSecurity.Tls = withContext(Dispatchers.IO) {
        try {
            val addr = p.resolve(host) ?: return@withContext NetSecurity.Tls.Fail("DNS")
            val sock = p.socketFactory.createSocket()
            sock.connect(java.net.InetSocketAddress(addr, 443), 6000); sock.soTimeout = 6000
            val (ssl, tls) = HttpCheck.tlsHandshake(sock, host, 443)
            ssl?.close(); try { sock.close() } catch (_: Exception) {}
            when {
                tls.trusted && tls.hostnameOk -> NetSecurity.Tls.Ok(tls.chain.firstOrNull()?.issuer ?: "")
                !tls.trusted -> NetSecurity.Tls.Bad(tls.trustError.ifEmpty { tls.chain.firstOrNull()?.issuer ?: "?" })
                else -> NetSecurity.Tls.Bad(tr("Name passt nicht zum Zertifikat"))
            }
        } catch (e: Exception) { NetSecurity.Tls.Fail(e.message ?: e.javaClass.simpleName) }
    }

    // ---------------- IPv6 ----------------
    data class V6Host(val address: String, val ms: Double, val router: Boolean, val own: Boolean, val mac: String, val vendor: String, val name: String = "")
    data class V6State(val running: Boolean = false, val hosts: List<V6Host> = emptyList(), val done: Boolean = false, val error: String = "")

    private val _v6 = MutableStateFlow(V6State())
    val v6: StateFlow<V6State> = _v6

    /** Finds IPv6 neighbours: echo to all nodes (ff02::1) and all routers (ff02::2) on the link. */
    fun scanV6() {
        val l = link()
        val p = l?.path?.prober6 as? Sweeper6
        if (l == null || p == null) { _v6.value = V6State(done = true, error = tr("Kein Netz gewählt.")); return }
        _v6.value = V6State(running = true)
        scope.launch {
            val routers = p.sweep6(V6.parse("ff02::2")!!, 1200).map { it.first }.toSet()
            val all = p.sweep6(V6.parse("ff02::1")!!, 2000)
            val own = l.ipv6.map { it.substringBefore('/').lowercase() }.toSet()
            val list = (all + routers.filter { r -> all.none { it.first == r } }.map { it to 0.0 }).map { (a, ms) ->
                val t = addrText(a)
                val mac = V6.macOf(a)
                V6Host(t, ms, a in routers, t.lowercase() in own, mac, if (mac.isNotEmpty()) app.oui.vendor(mac) else "")
            }.sortedWith(compareBy({ !it.router }, { it.own }, { it.ms }))
            _v6.value = V6State(hosts = list, done = true, error = if (list.isEmpty()) tr("Keine Antwort. Manche Netze (Gäste-WLAN, Client-Isolation) blocken das, oder IPv6 ist aus.") else "")
            // names in the background (reverse DNS)
            for (h in list.filter { !it.own }.take(40)) launch {
                val n = HostScanner.reverseName(h.address)
                if (n.isNotEmpty()) _v6.update { s -> s.copy(hosts = s.hosts.map { if (it.address == h.address) it.copy(name = n) else it }) }
            }
        }
    }

    // ---------------- DNS ----------------
    data class DnsState(val running: Boolean = false, val query: String = "", val type: Int = Dns.A, val response: Dns.Response? = null, val error: String = "")

    private val _dns = MutableStateFlow(DnsState())
    val dns: StateFlow<DnsState> = _dns

    /** [server] empty = first DNS server of the chosen network. */
    fun lookup(name: String, type: Int, server: String) {
        _dns.value = DnsState(running = true, query = name, type = type)
        scope.launch {
            val l = link()
            val srvText = server.trim().ifEmpty { l?.dns?.firstOrNull() ?: "" }
            if (srvText.isEmpty()) { _dns.value = DnsState(query = name, type = type, error = tr("Kein DNS-Server bekannt. Bitte einen eingeben, z. B. 1.1.1.1.")); return@launch }
            val srv = withContext(Dispatchers.IO) { try { InetAddress.getByName(srvText) } catch (_: Exception) { null } }
                ?: run { _dns.value = DnsState(query = name, type = type, error = tr("Ungültiger DNS-Server: {0}", srvText)); return@launch }
            // an address with type PTR (or "Auto") becomes a reverse query
            val q = if (type == Dns.PTR) Dns.reverseOf(name.trim()) ?: name.trim() else name.trim()
            val r = Dns.lookup(srv, q, type, udp = path(l).udp, tcpFactory = path(l).socketFactory)
            _dns.value = DnsState(query = q, type = type, response = r)
        }
    }

    // ---------------- HTTP / TLS ----------------
    data class Http(val running: Boolean = false, val input: String = "", val result: HttpCheck.Result? = null)

    private val _http = MutableStateFlow(Http())
    val http: StateFlow<Http> = _http

    fun checkHttp(input: String) {
        _http.value = Http(running = true, input = input)
        scope.launch {
            val r = HttpCheck.check(input, path(link()).socketFactory)
            _http.value = Http(input = input, result = r)
        }
    }

    // ---------------- SNMP ----------------
    data class SnmpState(val running: Boolean = false, val target: String = "", val system: Snmp.SystemInfo? = null,
                         val ifaces: List<Snmp.Iface> = emptyList(), val error: String = "")

    private val _snmp = MutableStateFlow(SnmpState())
    val snmp: StateFlow<SnmpState> = _snmp
    val snmpOnlyUp = MutableStateFlow(false)

    fun querySnmp(target: String, community: String, v2c: Boolean) {
        _snmp.value = SnmpState(running = true, target = target)
        scope.launch {
            val l = link()
            val addr = resolve(target, l) ?: run { _snmp.value = SnmpState(target = target, error = tr("Name nicht gefunden: {0}", target)); return@launch }
            val c = Snmp(community.ifEmpty { "public" }, v2c, udp = path(l).udp)
            val sys = c.system(addr)
            if (sys == null) {
                _snmp.value = SnmpState(target = target, error = tr("Keine Antwort. SNMP aus, falsche Community oder Version, oder eine Firewall blockt UDP 161."))
                return@launch
            }
            _snmp.update { it.copy(system = sys) }
            val ifs = c.interfaces(addr)
            _snmp.update { it.copy(running = false, ifaces = ifs) }
        }
    }

    // ---------------- throughput (iperf3) ----------------
    data class Perf(val running: Boolean = false, val server: Boolean = false, val intervals: List<Double> = emptyList(),
                    val result: Iperf.Result? = null, val results: List<Iperf.Result> = emptyList(),
                    val error: String = "", val info: String = "")

    private val _perf = MutableStateFlow(Perf())
    val perf: StateFlow<Perf> = _perf
    private var perfJob: Job? = null
    @Volatile private var perfStop = false

    fun startPerfClient(target: String, port: Int, seconds: Int, parallel: Int, reverse: Boolean) {
        perfJob?.cancel(); perfStop = false
        _perf.value = Perf(running = true)
        perfJob = scope.launch(Dispatchers.IO) {
            val l = link()
            val addr = resolve(target, l) ?: run { _perf.value = Perf(error = tr("Name nicht gefunden: {0}", target)); return@launch }
            try {
                val r = Iperf.client(path(l).socketFactory, addr, port, seconds, parallel, reverse,
                    { iv -> _perf.update { it.copy(intervals = it.intervals + iv.bitsPerSec / 1e6) } }, { perfStop })
                _perf.update { it.copy(running = false, result = r) }
            } catch (e: Exception) { _perf.update { it.copy(running = false, error = e.message ?: e.javaClass.simpleName) } }
        }
    }

    /** The phone as iperf3 server on port 5201 (until stopped). */
    fun startPerfServer() {
        perfJob?.cancel(); perfStop = false
        val l = link()
        perfJob = scope.launch(Dispatchers.IO) {
            val own = l?.ownPath != null
            val acc = try {
                if (own) StackAcceptor(app.lan.adapters.value.first { it.path === l!!.ownPath }.stack, Iperf.PORT)
                else ServerSocketAcceptor(Iperf.PORT)
            } catch (e: Exception) { _perf.value = Perf(error = e.message ?: "Port 5201 belegt"); return@launch }
            _perf.value = Perf(running = true, server = true, info = tr("Server läuft: iperf3 -c {0}", l?.ipv4?.let { Ipv4.format(it) } ?: "?"))
            try {
                while (!perfStop) {
                    val r = try {
                        Iperf.serveOne(acc, 1000, { iv -> _perf.update { it.copy(intervals = (it.intervals + iv.bitsPerSec / 1e6).takeLast(120)) } }, { perfStop })
                    } catch (e: Exception) { _perf.update { it.copy(error = e.message ?: "Fehler") }; null }
                    if (r != null) _perf.update { it.copy(result = r, results = (it.results + r).takeLast(20)) }
                }
            } finally { acc.close(); _perf.update { it.copy(running = false) } }
        }
    }

    fun stopPerf() { perfStop = true }

    // ---------------- Wake-on-LAN ----------------
    data class WolDevice(val name: String, val mac: String)

    private val _wolDevices = MutableStateFlow(loadWol())
    val wolDevices: StateFlow<List<WolDevice>> = _wolDevices

    private fun loadWol(): List<WolDevice> = (prefs.getString("wol", "") ?: "").lines().mapNotNull { l ->
        val i = l.lastIndexOf('|')
        if (i <= 0) null else WolDevice(l.substring(0, i), l.substring(i + 1))
    }

    private fun saveWol(list: List<WolDevice>) {
        _wolDevices.value = list
        prefs.edit().putString("wol", list.joinToString("\n") { "${it.name.replace('|', '/')}|${it.mac}" }).apply()
    }

    /** Returns false if the MAC is invalid. */
    fun addWol(name: String, mac: String): Boolean {
        val m = Mac.normalize(mac) ?: return false
        saveWol(_wolDevices.value.filter { it.mac != m } + WolDevice(name.trim().ifEmpty { m }, m))
        return true
    }

    fun removeWol(mac: String) = saveWol(_wolDevices.value.filter { it.mac != mac })

    suspend fun wake(mac: String): Boolean {
        val l = link()
        return Wol.send(mac, l?.subnet?.broadcast, path(l).udp)
    }
}
