package app.pocketnetscan

import android.content.Context
import app.pocketnetscan.net.Discovered
import app.pocketnetscan.net.DnsSd
import app.pocketnetscan.net.Snmp
import app.pocketnetscan.net.Host
import app.pocketnetscan.net.HostRange
import app.pocketnetscan.net.HostScanner
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.Mdns
import app.pocketnetscan.net.Neighbors
import app.pocketnetscan.net.NetBios
import app.pocketnetscan.net.Oui
import app.pocketnetscan.net.Ssdp
import app.pocketnetscan.net.UsbInfo
import app.pocketnetscan.net.UsbItem
import app.pocketnetscan.net.NetLink
import app.pocketnetscan.net.Networks
import app.pocketnetscan.net.PortResult
import app.pocketnetscan.net.PortScanner
import app.pocketnetscan.net.PortState
import app.pocketnetscan.net.Ports
import app.pocketnetscan.net.WifiScanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.net.InetAddress

/** Everything that keeps running while the user switches tabs. One instance per process. */
class AppState(ctx: Context) {
    private val appCtx: Context = ctx.applicationContext
    val wifi = WifiScanner(ctx)
    val networks = Networks(ctx)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + kotlinx.coroutines.CoroutineExceptionHandler { _, e -> android.util.Log.e("PocketNETScan", "background task", e) })

    /** USB adapters driven by the own driver (Phase 4). */
    val lan = app.pocketnetscan.usb.UsbNicManager(ctx.applicationContext)

    /** All networks: own adapters first, then Android's (WLAN, USB-LAN via Android, VPN, mobile). */
    val links: StateFlow<List<NetLink>> = kotlinx.coroutines.flow.combine(networks.links, lan.links) { android, own -> own + android }
        .stateIn(scope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptyList())

    /** Diagnostic tools (ping, traceroute, DNS …). */
    val tools by lazy { app.pocketnetscan.tools.Tools(this, appCtx) }
    val lanTools by lazy { app.pocketnetscan.tools.LanTools(this) }
    val checkup by lazy { app.pocketnetscan.tools.Checkup(this, appCtx) }
    val console by lazy { app.pocketnetscan.term.Console(appCtx) }
    val heatmap by lazy { app.pocketnetscan.ui.HeatmapController(appCtx) }

    /** Tool open in the tools tab (null = list), and a target handed over from another tab. */
    val openTool = MutableStateFlow<app.pocketnetscan.ui.Tool?>(null)
    val toolTarget = MutableStateFlow("")

    // ---- profiles (Phase 7) ----
    private val profileStore = app.pocketnetscan.data.ProfileStore(java.io.File(appCtx.filesDir, "profiles.json"))
    private val _profiles = MutableStateFlow(profileStore.load())
    val profiles: StateFlow<app.pocketnetscan.data.ProfileStore.Data> = _profiles
    fun activeProfile(): app.pocketnetscan.data.Profile? = _profiles.value.let { d -> d.profiles.firstOrNull { it.name == d.active } }

    fun saveProfile(p: app.pocketnetscan.data.Profile, oldName: String = p.name) {
        val d = _profiles.value
        val list = d.profiles.filter { it.name != oldName && it.name != p.name } + p
        val active = if (d.active == oldName) p.name else d.active
        _profiles.value = d.copy(profiles = list.sortedBy { it.name.lowercase() }, active = active)
        profileStore.save(_profiles.value)
    }

    fun deleteProfile(name: String) {
        val d = _profiles.value
        _profiles.value = d.copy(profiles = d.profiles.filter { it.name != name }, active = if (d.active == name) "" else d.active)
        profileStore.save(_profiles.value)
    }

    /** Activates a profile: SNMP community; static IP and VLAN go to the first own LAN adapter, if there is one. */
    fun activateProfile(name: String, applyToLan: Boolean) {
        _profiles.value = _profiles.value.copy(active = name)
        profileStore.save(_profiles.value)
        val p = activeProfile() ?: return
        snmpCommunity.value = p.snmpCommunity.ifBlank { "public" }
        val a = lan.adapters.value.firstOrNull() ?: return
        if (!applyToLan) return
        scope.launch(Dispatchers.IO) {
            if (p.vlan != a.state.value.vlan) a.setVlan(p.vlan)
            Ipv4.parse(p.ip)?.let { ip ->
                a.setStatic(app.pocketnetscan.stack.IpConfig(ip, p.prefix, Ipv4.parse(p.gateway) ?: 0, p.dns.split(',', ' ').mapNotNull { Ipv4.parse(it.trim()) }))
            }
        }
    }

    /** Note for a device in the active profile (creates a profile "Standard" if none is active). */
    fun saveNote(h: Host, name: String, note: String) {
        val p = activeProfile() ?: app.pocketnetscan.data.Profile("Standard").also { _profiles.value = _profiles.value.copy(active = it.name) }
        val key = h.mac.ifEmpty { h.address }
        val notes = p.devices.filter { it.key != key } + if (name.isBlank() && note.isBlank()) emptyList() else listOf(app.pocketnetscan.data.DeviceNote(key, name.trim(), note.trim()))
        saveProfile(p.copy(devices = notes))
    }

    /** Tab to switch to (set by other tabs, read by MainActivity). */
    val tabRequest = MutableStateFlow<Int?>(null)

    fun openToolWith(tool: app.pocketnetscan.ui.Tool, target: String) {
        toolTarget.value = target
        openTool.value = tool
        tabRequest.value = app.pocketnetscan.Tab.TOOLS.ordinal
    }

    /** Network all scans go through (WLAN or a USB-LAN adapter); null = first scannable one. */
    val selectedNet = MutableStateFlow<String?>(null)

    fun currentLink(): NetLink? {
        val l = links.value
        return l.firstOrNull { it.id == selectedNet.value && it.scannable } ?: l.firstOrNull { it.scannable }
    }

    // ---- network (host) scan ----
    data class HostScan(
        val running: Boolean = false,
        val phase: String = "",          // what is running right now
        val range: String = "",
        val total: Long = 0,
        val done: Long = 0,
        val hosts: List<Host> = emptyList(),
        val error: String = "",
        val finishedAt: Long = 0,
        val arpReadable: Boolean? = null, // null = not checked yet
    )

    private val _hostScan = MutableStateFlow(HostScan())
    val hostScan: StateFlow<HostScan> = _hostScan
    private var hostJob: Job? = null

    /** SNMP community the network scan asks with (read-only; "public" is the factory default of most devices). */
    val snmpCommunity = MutableStateFlow("public")

    /** Manufacturer list, loaded on first use (≈ 40 000 entries). */
    val oui: Oui by lazy { try { appCtx.assets.open("oui.txt.gz").use { Oui.load(it) } } catch (_: Exception) { Oui.EMPTY } }

    private val _usb = MutableStateFlow<List<UsbItem>>(emptyList())
    val usb: StateFlow<List<UsbItem>> = _usb
    fun refreshUsb() { _usb.value = UsbInfo.list(appCtx) }

    fun startHostScan(rangeText: String) {
        val range = HostRange.parse(rangeText)
        if (range == null) { _hostScan.value = HostScan(range = rangeText, error = tr("Ungültiger Bereich. Beispiele: 192.168.1.0/24 oder 10.0.0.1-50")); return }
        if (range.count > MAX_HOSTS) { _hostScan.value = HostScan(range = rangeText, error = tr("Bereich zu groß ({0} Adressen). Höchstens {1}, z. B. /20.", range.count, MAX_HOSTS)); return }
        val link = currentLink()
        hostJob?.cancel()
        _hostScan.value = HostScan(running = true, phase = tr("Ping und TCP"), range = rangeText, total = range.count)
        hostJob = scope.launch {
          try {
            val path = link?.path ?: app.pocketnetscan.net.DefaultPath
            val scanner = HostScanner(factory = path.socketFactory, prober = path.prober, iface = if (link?.ownPath == null) link?.netInterface else null)
            val found = scanner.scan(range) { done, h ->
                _hostScan.update { s -> s.copy(done = done, hosts = if (h != null) (s.hosts + h).sortedBy { it.ip } else s.hosts) }
            }

            // discovery protocols, all at once; they also find hosts that ignore ping
            _hostScan.update { it.copy(phase = tr("NetBIOS, mDNS, UPnP, SNMP, ARP")) }
            val udp = path.udp
            val all = range.hosts().map { Ipv4.toInet(it) }.toList()
            val known = found.map { Ipv4.toInet(it.ip) }
            val nb = async { NetBios.scan(all, udp) }
            val md = async { Mdns.names(all, udp) }
            val sd = async { Ssdp.search(udp) }
            val dnssd = async { DnsSd.browse(known, udp) }
            val snmp = async { Snmp.scan(all, snmpCommunity.value.ifBlank { "public" }, udp) }
            val nbRes = nb.await(); val mdRes = md.await(); val sdRes = sd.await()
            val svcRes = dnssd.await(); val snmpRes = snmp.await()
            // the ARP table is fullest right after all those packets
            val arp = kotlinx.coroutines.withContext(Dispatchers.IO) { Neighbors.read() }
            // all descriptions at once (one after the other took 1.5 s per silent device)
            val upnp = sdRes.map { (ip, a) -> async { fetchUpnp(path, ip, a)?.let { ip to it } } }.awaitAll().filterNotNull().toMap()
            val disc = Discovered(arp, nbRes, mdRes, sdRes, upnp, svcRes, snmpRes, link?.gateway)
            val merged = disc.merge(found.ifEmpty { _hostScan.value.hosts }, range, oui)
            _hostScan.update { it.copy(hosts = merged, arpReadable = arp != null, phase = tr("Namen")) }

            // reverse DNS and a quick check of common service ports last, so the list shows up quickly
            _hostScan.update { it.copy(phase = tr("Namen und offene Ports")) }
            val sem = Semaphore(16)
            val names = merged.map { h ->
                async {
                    sem.withPermit {
                        val n = HostScanner.reverseName(h.ip)
                        if (n.isNotEmpty()) updateHost(h.ip) { it.copy(name = n) }
                    }
                }
            }
            val portSem = Semaphore(16)   // 16 devices at a time, each with up to 16 parallel connects
            val quick = PortScanner(factory = path.socketFactory, timeoutMs = 600, parallel = 16, grabBanner = false)
            val ports = merged.map { h ->
                async {
                    portSem.withPermit {
                        val open = quick.scan(Ipv4.toInet(h.ip), Ports.quick).filter { it.state == PortState.OPEN }.map { it.port }
                        if (open.isNotEmpty()) updateHost(h.ip) { it.copy(openPorts = (it.openPorts + open).distinct().sorted()) }
                    }
                }
            }
            (names + ports).awaitAll()
            _hostScan.update { it.copy(running = false, phase = "", finishedAt = System.currentTimeMillis()) }
          } catch (e: kotlinx.coroutines.CancellationException) { throw e
          } catch (e: Throwable) {
            android.util.Log.e("PocketNETScan", "host scan", e)
            _hostScan.update { it.copy(running = false, phase = "", error = tr("Suche abgebrochen: {0}", "${e.javaClass.simpleName}: ${e.message ?: ""}")) }
          }
        }
    }

    /** Changes one device of the scan result (no-op if it is not in the list). */
    private fun updateHost(ip: Long, change: (Host) -> Host) =
        _hostScan.update { s -> s.copy(hosts = s.hosts.map { h ->
            if (h.ip != ip) h
            else change(h).let { n -> n.copy(type = app.pocketnetscan.net.DeviceType.guess(n, h.type == app.pocketnetscan.net.DeviceType.ROUTER)) }
        }) }

    /** Reads the UPnP description, but only from the device that answered (no foreign hosts). */
    private suspend fun fetchUpnp(path: app.pocketnetscan.net.NetPath, ip: Long, a: Ssdp.Answer): Ssdp.Device? {
        val url = try { java.net.URI(a.location) } catch (_: Exception) { return null }
        if (url.scheme != "http" || Ipv4.parse(url.host ?: "") != ip) return null
        val r = app.pocketnetscan.net.InternetCheck.fetch(a.location, path.socketFactory, 1500, 64 * 1024) ?: return null
        return Ssdp.parseDescription(r.second, a.server)
    }

    fun stopHostScan() {
        hostJob?.cancel()
        _hostScan.update { it.copy(running = false, phase = "") }
    }

    // ---- port scan ----
    data class PortScan(
        val running: Boolean = false,
        val target: String = "",
        val resolved: String = "",
        val total: Int = 0,
        val done: Int = 0,
        val results: List<PortResult> = emptyList(),  // only open ports are kept in full
        val closed: Int = 0,
        val filtered: Int = 0,
        val error: String = "",
    )

    private val _portScan = MutableStateFlow(PortScan())
    val portScan: StateFlow<PortScan> = _portScan
    private var portJob: Job? = null

    /** Target handed over from the network scanner. */
    val portTarget = MutableStateFlow("")

    fun startPortScan(target: String, spec: String) {
        val ports = Ports.parse(spec)
        if (ports == null) { _portScan.value = PortScan(target = target, error = tr("Ungültige Portliste. Beispiel: 22,80,443,8000-8100")); return }
        if (target.isBlank()) { _portScan.value = PortScan(error = tr("Bitte ein Ziel eingeben (IP-Adresse oder Name).")); return }
        val link = currentLink()
        portJob?.cancel()
        _portScan.value = PortScan(running = true, target = target, total = ports.size)
        portJob = scope.launch {
            val path = link?.path ?: app.pocketnetscan.net.DefaultPath
            val addr: InetAddress = path.resolve(target.trim()) ?: run {
                _portScan.update { it.copy(running = false, error = tr("Name nicht gefunden: {0}", target)) }
                return@launch
            }
            _portScan.update { it.copy(resolved = addr.hostAddress ?: "") }
            // many ports: shorter timeout per port, otherwise a full scan of a firewalled host takes very long
            val timeout = if (ports.size > 2000) 400 else 800
            PortScanner(factory = path.socketFactory, timeoutMs = timeout,
                parallel = if (ports.size > 2000) 256 else 128).scan(addr, ports) { done, r ->
                _portScan.update { s ->
                    when (r.state) {
                        PortState.OPEN -> s.copy(done = done, results = (s.results + r).sortedBy { it.port })
                        PortState.CLOSED -> s.copy(done = done, closed = s.closed + 1)
                        PortState.FILTERED -> s.copy(done = done, filtered = s.filtered + 1)
                    }
                }
            }
            _portScan.update { it.copy(running = false) }
            // remember the open ports on the device in the network list as well
            Ipv4.of(addr)?.let { ip -> updateHost(ip) { h -> h.copy(openPorts = (h.openPorts + _portScan.value.results.map { it.port }).distinct().sorted()) } }
        }
    }

    fun stopPortScan() {
        portJob?.cancel()
        _portScan.update { it.copy(running = false) }
    }

    companion object {
        const val MAX_HOSTS = 4096L

        // holds only the application context, which lives as long as the process anyway
        @android.annotation.SuppressLint("StaticFieldLeak")
        @Volatile private var instance: AppState? = null
        fun get(ctx: Context): AppState = instance ?: synchronized(this) {
            instance ?: AppState(ctx.applicationContext).also { instance = it }
        }

        fun isGateway(link: NetLink?, ip: Long) = link?.gateway == ip
        fun isSelf(link: NetLink?, ip: Long) = link?.ipv4 == ip
        fun fmt(ip: Long?) = ip?.let { Ipv4.format(it) } ?: "–"
    }
}

/** Language of the UI: German texts are the keys, English comes from assets/i18n_en.txt. */
object I18n {
    @Volatile var lang = "de"; private set
    private var en: Map<String, String> = emptyMap()
    val language = MutableStateFlow("de")

    fun init(ctx: Context) {
        en = try {
            ctx.assets.open("i18n_en.txt").bufferedReader().readLines().mapNotNull { l ->
                val i = l.indexOf('\t'); if (i <= 0 || l.startsWith("#")) null else l.substring(0, i).replace("\\n", "\n") to l.substring(i + 1).replace("\\n", "\n")
            }.toMap()
        } catch (_: Exception) { emptyMap() }
        val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)
        set(prefs.getString("lang", null) ?: if (java.util.Locale.getDefault().language == "de") "de" else "en", null)
    }

    fun set(l: String, ctx: Context?) {
        lang = l; language.value = l
        ctx?.getSharedPreferences("settings", Context.MODE_PRIVATE)?.edit()?.putString("lang", l)?.apply()
    }

    fun lookup(s: String): String = if (lang == "de") s else en[s] ?: s
}

/**
 * UI text. The German text is the key (as in Pocket Spectra); English comes from assets/i18n_en.txt.
 * Placeholders {0}, {1} … are replaced by the arguments.
 */
fun tr(text: String, vararg args: Any?): String {
    var s = I18n.lookup(text)
    args.forEachIndexed { i, a -> s = s.replace("{$i}", a.toString()) }
    return s
}
