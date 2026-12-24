package app.pocketnetscan.desktop

import app.pocketnetscan.net.DeviceType
import app.pocketnetscan.net.Discovered
import app.pocketnetscan.net.DnsSd
import app.pocketnetscan.net.Dns
import app.pocketnetscan.net.Hop
import app.pocketnetscan.net.Host
import app.pocketnetscan.net.HostRange
import app.pocketnetscan.net.HostScanner
import app.pocketnetscan.net.HttpCheck
import app.pocketnetscan.net.IcmpResult
import app.pocketnetscan.net.InternetCheck
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.Mdns
import app.pocketnetscan.net.MtuTest
import app.pocketnetscan.net.Neighbors
import app.pocketnetscan.net.NetBios
import app.pocketnetscan.net.NetSecurity
import app.pocketnetscan.net.Oui
import app.pocketnetscan.net.PingStats
import app.pocketnetscan.net.PortResult
import app.pocketnetscan.net.PortScanner
import app.pocketnetscan.net.PortState
import app.pocketnetscan.net.Ports
import app.pocketnetscan.net.Snmp
import app.pocketnetscan.net.SpeedTest
import app.pocketnetscan.net.Ssdp
import app.pocketnetscan.net.Traceroute
import app.pocketnetscan.net.V6
import app.pocketnetscan.net.WifiAp
import app.pocketnetscan.net.Wol
import app.pocketnetscan.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.net.Inet6Address
import java.net.InetAddress
import java.util.Properties

/** Settings and saved data in ~/.config/pocketnetscan and ~/.local/share/pocketnetscan. */
object Store {
    private val home = System.getProperty("user.home")
    val config = File(System.getenv("XDG_CONFIG_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.config", "pocketnetscan").apply { mkdirs() }
    val data = File(System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() } ?: "$home/.local/share", "pocketnetscan").apply { mkdirs() }
    val reports = File(data, "reports").apply { mkdirs() }
    private val file = File(config, "settings.properties")
    private val p = Properties().apply { try { file.inputStream().use { load(it) } } catch (_: Exception) {} }
    fun get(k: String, d: String = ""): String = p.getProperty(k, d)
    fun set(k: String, v: String?) { if (v == null) p.remove(k) else p.setProperty(k, v); try { file.outputStream().use { p.store(it, "PocketNETScan") } } catch (_: Exception) {} }
}

class DesktopState {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val path = LinuxPath
    val oui: Oui by lazy { try { DesktopState::class.java.getResourceAsStream("/oui.txt.gz")!!.use { Oui.load(it) } } catch (_: Exception) { Oui.EMPTY } }

    // ---------------- interfaces ----------------
    val ifaces = MutableStateFlow<List<Iface>>(emptyList())
    val selected = MutableStateFlow("")
    fun current(): Iface? = ifaces.value.firstOrNull { it.name == selected.value } ?: ifaces.value.firstOrNull { it.ipv4 != null }
    fun refreshIfaces() = scope.launch(Dispatchers.IO) {
        val l = LinuxNet.interfaces()
        ifaces.value = l
        if (l.none { it.name == selected.value }) selected.value = l.firstOrNull { it.ipv4 != null }?.name ?: l.firstOrNull()?.name ?: ""
    }
    init {
        refreshIfaces()
        scope.launch { while (isActive) { delay(10_000); refreshIfaces() } }
    }
    val via: String get() = current()?.title ?: "–"

    // ---------------- WLAN ----------------
    data class WifiState(val running: Boolean = false, val aps: List<WifiAp> = emptyList(), val at: Long = 0, val error: String = "")
    val wifi = MutableStateFlow(WifiState())
    fun scanWifi() {
        if (wifi.value.running) return
        wifi.update { it.copy(running = true, error = "") }
        scope.launch(Dispatchers.IO) {
            if (!Wifi.available()) { wifi.update { it.copy(running = false, error = tr("NetworkManager (nmcli) fehlt – WLAN-Liste nicht möglich.")) }; return@launch }
            val aps = Wifi.scan()
            wifi.update { it.copy(running = false, aps = aps, at = System.currentTimeMillis(),
                error = if (aps.isEmpty()) tr("Keine WLANs gefunden (kein WLAN-Adapter oder ausgeschaltet).") else "") }
        }
    }

    // ---------------- device scan ----------------
    data class HostScan(val running: Boolean = false, val phase: String = "", val range: String = "", val total: Long = 0, val done: Long = 0,
                        val hosts: List<Host> = emptyList(), val error: String = "", val finishedAt: Long = 0)
    val hostScan = MutableStateFlow(HostScan())
    private var hostJob: Job? = null

    fun startHostScan(rangeText: String) {
        val range = HostRange.parse(rangeText)
        if (range == null) { hostScan.value = HostScan(range = rangeText, error = tr("Ungültiger Bereich. Beispiele: 192.168.1.0/24 oder 10.0.0.1-50")); return }
        if (range.count > 4096) { hostScan.value = HostScan(range = rangeText, error = tr("Bereich zu groß ({0} Adressen). Höchstens {1}, z. B. /20.", range.count, 4096)); return }
        val gw = current()?.gateway
        hostJob?.cancel()
        hostScan.value = HostScan(running = true, phase = tr("Ping und TCP"), range = rangeText, total = range.count)
        hostJob = scope.launch {
            try {
                val found = HostScanner(factory = path.socketFactory, prober = path.prober).scan(range) { done, h ->
                    hostScan.update { s -> s.copy(done = done, hosts = if (h != null) (s.hosts + h).sortedBy { it.ip } else s.hosts) }
                }
                hostScan.update { it.copy(phase = tr("NetBIOS, mDNS, UPnP, SNMP, ARP")) }
                val udp = path.udp
                val all = range.hosts().map { Ipv4.toInet(it) }.toList()
                val known = found.map { Ipv4.toInet(it.ip) }
                val nb = async { NetBios.scan(all, udp) }
                val md = async { Mdns.names(all, udp) }
                val sd = async { Ssdp.search(udp) }
                val dnssd = async { DnsSd.browse(known, udp) }
                val snmp = async { Snmp.scan(all, "public", udp) }
                val nbRes = nb.await(); val mdRes = md.await(); val sdRes = sd.await(); val svcRes = dnssd.await(); val snmpRes = snmp.await()
                val arp = withContext(Dispatchers.IO) { Neighbors.read() }
                val upnp = sdRes.map { (ip, a) -> async { fetchUpnp(ip, a)?.let { ip to it } } }.awaitAll().filterNotNull().toMap()
                val merged = Discovered(arp, nbRes, mdRes, sdRes, upnp, svcRes, snmpRes, gw).merge(found.ifEmpty { hostScan.value.hosts }, range, oui)
                hostScan.update { it.copy(hosts = merged, phase = tr("Namen und offene Ports")) }
                val sem = Semaphore(16)
                val names = merged.map { h -> async { sem.withPermit { val n = HostScanner.reverseName(h.ip); if (n.isNotEmpty()) updateHost(h.ip) { it.copy(name = n) } } } }
                val pSem = Semaphore(16)
                val quick = PortScanner(factory = path.socketFactory, timeoutMs = 600, parallel = 16, grabBanner = false)
                val ports = merged.map { h -> async { pSem.withPermit {
                    val open = quick.scan(Ipv4.toInet(h.ip), Ports.quick).filter { it.state == PortState.OPEN }.map { it.port }
                    if (open.isNotEmpty()) updateHost(h.ip) { it.copy(openPorts = (it.openPorts + open).distinct().sorted()) }
                } } }
                (names + ports).awaitAll()
                hostScan.update { it.copy(running = false, phase = "", finishedAt = System.currentTimeMillis()) }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Throwable) {
                hostScan.update { it.copy(running = false, phase = "", error = tr("Suche abgebrochen: {0}", "${e.javaClass.simpleName}: ${e.message ?: ""}")) }
            }
        }
    }

    private fun updateHost(ip: Long, change: (Host) -> Host) = hostScan.update { s -> s.copy(hosts = s.hosts.map { h ->
        if (h.ip != ip) h else change(h).let { n -> n.copy(type = DeviceType.guess(n, h.type == DeviceType.ROUTER)) } }) }

    private suspend fun fetchUpnp(ip: Long, a: Ssdp.Answer): Ssdp.Device? {
        val url = try { java.net.URI(a.location) } catch (_: Exception) { return null }
        if (url.scheme != "http" || Ipv4.parse(url.host ?: "") != ip) return null
        val r = InternetCheck.fetch(a.location, path.socketFactory, 1500, 64 * 1024) ?: return null
        return Ssdp.parseDescription(r.second, a.server)
    }

    fun stopHostScan() { hostJob?.cancel(); hostScan.update { it.copy(running = false, phase = "") } }

    // ---------------- port scan ----------------
    data class PortScan(val running: Boolean = false, val target: String = "", val resolved: String = "", val total: Int = 0, val done: Int = 0,
                        val results: List<PortResult> = emptyList(), val closed: Int = 0, val filtered: Int = 0, val error: String = "")
    val portScan = MutableStateFlow(PortScan())
    private var portJob: Job? = null
    val portTarget = MutableStateFlow("")

    fun startPortScan(target: String, spec: String) {
        val ports = Ports.parse(spec) ?: run { portScan.value = PortScan(target = target, error = tr("Ungültige Portliste. Beispiel: 22,80,443,8000-8100")); return }
        if (target.isBlank()) { portScan.value = PortScan(error = tr("Bitte ein Ziel eingeben (IP-Adresse oder Name).")); return }
        portJob?.cancel()
        portScan.value = PortScan(running = true, target = target, total = ports.size)
        portJob = scope.launch {
            val addr = path.resolve(target) ?: run { portScan.update { it.copy(running = false, error = tr("Name nicht gefunden: {0}", target)) }; return@launch }
            portScan.update { it.copy(resolved = addr.hostAddress ?: "") }
            val big = ports.size > 2000
            PortScanner(factory = path.socketFactory, timeoutMs = if (big) 400 else 800, parallel = if (big) 256 else 128).scan(addr, ports) { done, r ->
                portScan.update { s -> when (r.state) {
                    PortState.OPEN -> s.copy(done = done, results = (s.results + r).sortedBy { it.port })
                    PortState.CLOSED -> s.copy(done = done, closed = s.closed + 1)
                    else -> s.copy(done = done, filtered = s.filtered + 1)
                } }
            }
            portScan.update { it.copy(running = false) }
        }
    }
    fun stopPortScan() { portJob?.cancel(); portScan.update { it.copy(running = false) } }

    // ---------------- ping ----------------
    data class PingLine(val seq: Int, val ms: Double?, val text: String)
    data class Ping(val running: Boolean = false, val target: String = "", val ip: String = "", val lines: List<PingLine> = emptyList(),
                    val sent: Int = 0, val lost: Int = 0, val min: Double = 0.0, val avg: Double = 0.0, val max: Double = 0.0, val jitter: Double = 0.0, val error: String = "")
    val ping = MutableStateFlow(Ping())
    private var pingJob: Job? = null
    fun startPing(target: String, count: Int) {
        pingJob?.cancel()
        ping.value = Ping(running = true, target = target)
        pingJob = scope.launch {
            val v6 = V6.parse(target)
            val addr: InetAddress = v6 ?: path.resolve(target) ?: run { ping.value = Ping(target = target, error = tr("Name nicht gefunden: {0}", target)); return@launch }
            ping.update { it.copy(ip = (addr.hostAddress ?: "").substringBefore('%')) }
            val st = PingStats()
            var i = 0
            while (isActive && (count <= 0 || i < count)) {
                i++
                val r = if (addr is Inet6Address) path.icmp.probe6(addr, 0, 56, false, 2000) else path.icmp.probe(Ipv4.of(addr)!!, 0, 56, false, 2000)
                val ms = if (r.status == IcmpResult.Status.OK) r.ms else null
                st.add(ms)
                val text = if (ms != null) tr("Antwort von {0}: {1} ms, TTL {2}", r.fromText.ifEmpty { addr.hostAddress ?: "" }, "%.1f".format(ms), r.ttl)
                           else when (r.status) { IcmpResult.Status.TIMEOUT -> tr("Zeitüberschreitung"); IcmpResult.Status.UNREACH -> tr("Nicht erreichbar"); else -> r.status.name }
                ping.update { it.copy(lines = (it.lines + PingLine(i, ms, text)).takeLast(500), sent = st.sent, lost = st.sent - st.received,
                    min = st.min, avg = st.avg, max = st.max, jitter = st.jitter) }
                if (count <= 0 || i < count) delay(1000)
            }
            ping.update { it.copy(running = false) }
        }
    }
    fun stopPing() { pingJob?.cancel(); ping.update { it.copy(running = false) } }

    // ---------------- traceroute ----------------
    data class Trace(val running: Boolean = false, val target: String = "", val ip: String = "", val hops: List<Hop> = emptyList(), val error: String = "")
    val trace = MutableStateFlow(Trace())
    private var traceJob: Job? = null
    fun startTrace(target: String) {
        traceJob?.cancel()
        trace.value = Trace(running = true, target = target)
        traceJob = scope.launch {
            val addr = path.resolve(target) ?: run { trace.value = Trace(target = target, error = tr("Name nicht gefunden: {0}", target)); return@launch }
            trace.update { it.copy(ip = addr.hostAddress ?: "") }
            val fn: suspend (Int, Int, Boolean, Int) -> IcmpResult = if (addr is Inet6Address) { t, s, df, to -> path.icmp.probe6(addr, t, s, df, to) }
                else { val ip = Ipv4.of(addr)!!; { t, s, df, to -> path.icmp.probe(ip, t, s, df, to) } }
            Traceroute.runWith(fn) { hop ->
                trace.update { it.copy(hops = it.hops + hop) }
                if (hop.fromText.isNotEmpty()) launch {
                    val n = HostScanner.reverseName(hop.fromText)
                    if (n.isNotEmpty()) trace.update { s -> s.copy(hops = s.hops.map { if (it.ttl == hop.ttl) it.copy(name = n) else it }) }
                }
            }
            trace.update { it.copy(running = false) }
        }
    }
    fun stopTrace() { traceJob?.cancel(); trace.update { it.copy(running = false) } }

    // ---------------- MTU ----------------
    data class Mtu(val running: Boolean = false, val target: String = "", val log: List<String> = emptyList(), val result: MtuTest.Result? = null, val error: String = "")
    val mtu = MutableStateFlow(Mtu())
    fun startMtu(target: String) {
        mtu.value = Mtu(running = true, target = target)
        scope.launch {
            val addr = path.resolve(target) ?: run { mtu.value = Mtu(target = target, error = tr("Name nicht gefunden: {0}", target)); return@launch }
            val ip = Ipv4.of(addr) ?: run { mtu.value = Mtu(target = target, error = tr("Nur IPv4")); return@launch }
            val linkMtu = current()?.mtu?.takeIf { it > 0 } ?: 1500
            val res = MtuTest.run(path.icmp, ip, linkMtu) { size, r ->
                val t = when (r.status) {
                    IcmpResult.Status.OK -> tr("{0} Bytes: passt", size)
                    IcmpResult.Status.FRAG_NEEDED -> tr("{0} Bytes: zu groß, {1} meldet MTU {2}", size, r.fromText, r.mtu)
                    IcmpResult.Status.TOO_BIG_LOCAL -> tr("{0} Bytes: größer als die eigene MTU", size)
                    IcmpResult.Status.TIMEOUT -> tr("{0} Bytes: keine Antwort", size)
                    else -> tr("{0} Bytes: {1}", size, r.status.name)
                }
                mtu.update { it.copy(log = it.log + t) }
            }
            mtu.update { it.copy(running = false, result = res) }
        }
    }

    // ---------------- internet check ----------------
    data class Internet(val running: Boolean = false, val steps: List<InternetCheck.Step> = emptyList())
    val internet = MutableStateFlow(Internet())
    fun startInternet() {
        internet.value = Internet(running = true)
        scope.launch {
            val l = current()
            val dns = l?.dns?.mapNotNull { try { InetAddress.getByName(it) } catch (_: Exception) { null } } ?: emptyList()
            val env = InternetCheck.Env(path.icmp, l?.gateway, dns, { path.resolve(it) }, path.socketFactory,
                { url -> InternetCheck.fetch(url, path.socketFactory) }, path.udp, prober6 = path.icmp, v6 = l?.ipv6 ?: emptyList(),
                gateway6 = l?.gateway6?.takeIf { it.isNotEmpty() }?.let { V6.parse(it + if (V6.isLinkLocal(it)) "%${l.name}" else "") })
            InternetCheck.run(env) { step -> internet.update { it.copy(steps = it.steps + step) } }
            internet.update { it.copy(running = false) }
        }
    }

    // ---------------- DNS ----------------
    data class DnsState(val running: Boolean = false, val query: String = "", val type: Int = Dns.A, val response: Dns.Response? = null, val error: String = "")
    val dns = MutableStateFlow(DnsState())
    fun lookup(name: String, type: Int, server: String) {
        dns.value = DnsState(running = true, query = name, type = type)
        scope.launch {
            val srvText = server.trim().ifEmpty { current()?.dns?.firstOrNull() ?: "" }
            if (srvText.isEmpty()) { dns.value = DnsState(query = name, type = type, error = tr("Kein DNS-Server bekannt. Bitte einen eingeben, z. B. 1.1.1.1.")); return@launch }
            val srv = withContext(Dispatchers.IO) { try { InetAddress.getByName(srvText) } catch (_: Exception) { null } }
                ?: run { dns.value = DnsState(query = name, type = type, error = tr("Ungültiger DNS-Server: {0}", srvText)); return@launch }
            val q = if (type == Dns.PTR) Dns.reverseOf(name.trim()) ?: name.trim() else name.trim()
            dns.value = DnsState(query = q, type = type, response = Dns.lookup(srv, q, type, udp = path.udp, tcpFactory = path.socketFactory))
        }
    }

    // ---------------- web / TLS ----------------
    data class Http(val running: Boolean = false, val input: String = "", val result: HttpCheck.Result? = null)
    val http = MutableStateFlow(Http())
    fun checkHttp(input: String) {
        http.value = Http(running = true, input = input)
        scope.launch { http.value = Http(input = input, result = HttpCheck.check(input, path.socketFactory)) }
    }

    // ---------------- IPv6 neighbours ----------------
    data class V6Host(val address: String, val ms: Double, val router: Boolean, val mac: String, val vendor: String)
    data class V6State(val running: Boolean = false, val hosts: List<V6Host> = emptyList(), val error: String = "")
    val v6 = MutableStateFlow(V6State())
    fun scanV6() {
        v6.value = V6State(running = true)
        scope.launch {
            val routers = path.icmp.sweep6(V6.parse("ff02::2")!!, 1200).map { it.first }.toSet()
            val all = path.icmp.sweep6(V6.parse("ff02::1")!!, 2000)
            val list = (all + routers.filter { r -> all.none { it.first == r } }.map { it to 0.0 }).distinctBy { it.first }.map { (a, ms) ->
                val mac = V6.macOf(a)
                V6Host(V6.text(a.address), ms, a in routers, mac, if (mac.isNotEmpty()) oui.vendor(mac) else "")
            }.sortedWith(compareBy({ !it.router }, { it.ms }))
            v6.value = V6State(hosts = list, error = if (list.isEmpty()) tr("Keine Antwort. Manche Netze (Gäste-WLAN, Client-Isolation) blocken das, oder IPv6 ist aus.") else "")
        }
    }

    // ---------------- Wake-on-LAN ----------------
    val wolMsg = MutableStateFlow("")
    fun wake(mac: String) = scope.launch {
        val bc = current()?.subnet?.broadcast
        wolMsg.value = try { Wol.send(mac, bc, path.udp); tr("Magic Packet an {0} gesendet.", mac) } catch (e: Exception) { e.message ?: "?" }
    }

    // ---------------- speed test ----------------
    data class Speed(val running: Boolean = false, val progress: SpeedTest.Progress? = null, val result: SpeedTest.Result? = null, val error: String = "")
    val speed = MutableStateFlow(Speed())
    private var speedJob: Job? = null
    fun startSpeed() {
        if (speed.value.running) return
        speed.value = Speed(running = true)
        speedJob = scope.launch {
            try {
                val ssl = javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory
                val st = SpeedTest({
                    val plain = path.socketFactory.createSocket()
                    plain.connect(java.net.InetSocketAddress(SpeedTest.HOST, 443), 6000)
                    (ssl.createSocket(plain, SpeedTest.HOST, 443, true) as javax.net.ssl.SSLSocket).apply { startHandshake() }
                })
                val r = st.run { pr -> speed.update { it.copy(progress = pr) } }
                speed.update { it.copy(running = false, result = r) }
            } catch (e: kotlinx.coroutines.CancellationException) { speed.update { it.copy(running = false) }; throw e
            } catch (e: Exception) { speed.update { it.copy(running = false, error = e.message ?: e.javaClass.simpleName) } }
        }
    }
    fun stopSpeed() { speedJob?.cancel(); speed.update { it.copy(running = false) } }

    // ---------------- network security ----------------
    data class Security(val running: Boolean = false, val items: List<NetSecurity.Item> = emptyList(), val risk: NetSecurity.Risk? = null,
                        val network: String = "", val key: String = "", val known: Boolean = false, val phase: String = "")
    val security = MutableStateFlow(Security())
    private fun trusted(): Set<String> = Store.get("trustedNets").split('\n').filter { it.isNotBlank() }.toSet()
    private var lastVpn = false; private var lastPriv = false
    fun setTrusted(key: String, on: Boolean) {
        Store.set("trustedNets", (if (on) trusted() + key else trusted() - key).joinToString("\n"))
        security.update { s -> s.copy(known = on, risk = if (s.items.isNotEmpty()) NetSecurity.assess(s.items, on, lastVpn, lastPriv) else s.risk) }
    }

    fun runSecurity() {
        if (security.value.running) return
        val l = current() ?: run { security.value = Security(items = listOf(NetSecurity.Item("none", NetSecurity.Level.INFO, tr("Kein Netz gewählt.")))); return }
        val gw = l.gateway
        val key = "${l.kind}|${l.ssid}|${gw?.let { Ipv4.format(it) } ?: ""}"
        security.value = Security(running = true, network = l.title, key = key, known = key in trusted(), phase = tr("WLAN und Router"))
        scope.launch {
            val items = ArrayList<NetSecurity.Item>()
            fun add(i: NetSecurity.Item?) { if (i != null) { items += i; security.update { it.copy(items = items.toList()) } } }
            val vpn = ifaces.value.any { it.kind == Iface.Kind.VPN && it.up && (it.ipv4 != null || it.ipv6.any { a -> V6.isGlobal(a) }) }
            val priv = withContext(Dispatchers.IO) { sh("resolvectl", "status").let { "+DNSOverTLS" in it || "DNSOverTLS=yes" in it } }
            lastVpn = vpn; lastPriv = priv
            when (l.kind) {
                Iface.Kind.WIFI -> {
                    val aps = withContext(Dispatchers.IO) { Wifi.scan(rescan = false) }.also { if (it.isNotEmpty()) wifi.update { s -> s.copy(aps = it) } }
                    NetSecurity.wifiItems(aps, l.ssid, "", vpn).forEach { add(it) }
                }
                Iface.Kind.ETHERNET -> add(NetSecurity.Item("wifi", NetSecurity.Level.OK, tr("Kabel ({0})", l.name), tr("Kein Funk – niemand liest aus der Luft mit.")))
                else -> {}
            }
            if (gw != null) {
                // ARP entry is there after one packet to the router
                path.icmp.probe(gw, 0, 8, false, 800)
                val nb = withContext(Dispatchers.IO) { Neighbors.read() }
                val mac = nb?.get(gw)
                val firstKey = "gwmac.$key"
                val first = Store.get(firstKey).ifEmpty { null }
                if (mac != null && first == null) Store.set(firstKey, mac)
                add(NetSecurity.gatewayItem(Ipv4.format(gw), mac, first, nb, gw))
            }
            security.update { it.copy(phase = tr("IPv6-Router")) }
            add(NetSecurity.ipv6Item(try { path.icmp.sweep6(V6.parse("ff02::2")!!, 1200).map { it.first }.toSet().size } catch (_: Exception) { 0 }))
            val portal = InternetCheck.fetch("http://connectivitycheck.gstatic.com/generate_204", path.socketFactory, 4000)
            when {
                portal == null -> add(NetSecurity.Item("dns", NetSecurity.Level.INFO, tr("Kein Internet"), tr("DNS und HTTPS können nicht geprüft werden.")))
                portal.first != 204 -> add(NetSecurity.Item("captive", NetSecurity.Level.WARN, tr("Anmeldeseite (Hotel, Café)"), tr("DNS und HTTPS nach der Anmeldung prüfen – die Login-Seite leitet alles um.")))
                else -> {
                    security.update { it.copy(phase = "DNS") }
                    val server = l.dns.firstOrNull()
                    val srvAddr = server?.let { try { InetAddress.getByName(it) } catch (_: Exception) { null } }
                    var d = NetSecurity.checkDns(server, { n -> srvAddr?.let { a ->
                        Dns.lookup(a, n, Dns.A, udp = path.udp, tcpFactory = path.socketFactory).message?.let { m -> NetSecurity.DnsAnswer(m.rcode, m.answers.filter { it.type == Dns.A }.map { it.data }) }
                    } }, "pns${(100_000_000..999_999_999).random()}.example.com")
                    if (d.level == NetSecurity.Level.BAD && priv) d = d.copy(level = NetSecurity.Level.WARN, text = d.text + tr(". Das Handy fragt verschlüsselt (Privates DNS) – Apps sind geschützt."))
                    add(d)
                    security.update { it.copy(phase = "HTTPS") }
                    add(NetSecurity.checkTls({ host -> tls(host) }))
                }
            }
            if (vpn) add(NetSecurity.Item("vpn", NetSecurity.Level.OK, tr("VPN aktiv"), tr("Der Verkehr des PCs geht verschlüsselt durch das VPN.")))
            if (priv) add(NetSecurity.Item("privdns", NetSecurity.Level.OK, tr("DNS über TLS aktiv"), "systemd-resolved"))
            val known = key in trusted()
            security.update { it.copy(running = false, items = items.toList(), risk = NetSecurity.assess(items, known, vpn, priv), known = known, phase = "") }
        }
    }

    private suspend fun tls(host: String): NetSecurity.Tls = withContext(Dispatchers.IO) {
        try {
            val addr = path.resolve(host) ?: return@withContext NetSecurity.Tls.Fail("DNS")
            val sock = path.socketFactory.createSocket()
            sock.connect(java.net.InetSocketAddress(addr, 443), 6000); sock.soTimeout = 6000
            val (ssl, t) = HttpCheck.tlsHandshake(sock, host, 443)
            ssl?.close(); try { sock.close() } catch (_: Exception) {}
            when {
                t.trusted && t.hostnameOk -> NetSecurity.Tls.Ok(t.chain.firstOrNull()?.issuer ?: "")
                !t.trusted -> NetSecurity.Tls.Bad(t.trustError.ifEmpty { t.chain.firstOrNull()?.issuer ?: "?" })
                else -> NetSecurity.Tls.Bad(tr("Name passt nicht zum Zertifikat"))
            }
        } catch (e: Exception) { NetSecurity.Tls.Fail(e.message ?: e.javaClass.simpleName) }
    }

    // ---------------- reports ----------------
    val reportsChanged = MutableStateFlow(0)
    val openReport = MutableStateFlow<File?>(null)
    fun reports(): List<File> = (Store.reports.listFiles { f -> f.name.endsWith(".pdf") } ?: emptyArray()).sortedByDescending { it.lastModified() }

    val checkup by lazy { DesktopCheckup(this) }

    suspend fun <T> waitDone(flow: StateFlow<T>, maxMs: Long, running: (T) -> Boolean): Boolean =
        withTimeoutOrNull(maxMs) { flow.first { !running(it) } } != null
}
