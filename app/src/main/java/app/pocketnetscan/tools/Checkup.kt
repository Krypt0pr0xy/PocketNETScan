package app.pocketnetscan.tools

import android.content.Context
import app.pocketnetscan.AppState
import app.pocketnetscan.net.Dns
import app.pocketnetscan.net.InternetCheck
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.NetSecurity
import app.pocketnetscan.net.Ports
import app.pocketnetscan.tr
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * "Netzwerk komplett testen": runs the chosen tools one after the other on the chosen network and
 * collects a short result per step for the screen and the PDF/text report.
 */
class Checkup(private val app: AppState, ctx: Context) {
    enum class Step(val label: String, val desc: String, val default: Boolean = true) {
        INFO("Netzwerk", "Adresse, Router, DNS, WLAN-Signal"),
        INTERNET("Internet-Check", "Gateway, DNS, Internet, Anmeldeseite"),
        SECURITY("Netz-Sicherheit", "Verschlüsselung, Fake-Hotspot, ARP, DNS, HTTPS"),
        SPEED("Speedtest", "Download, Upload, Ping (Cloudflare)"),
        DEVICES("Geräte im Netzwerk", "Alle Geräte im Subnetz suchen"),
        ROUTER("Ports des Routers", "Offene Dienste am Router"),
        DNS("DNS-Antwortzeit", "Abfrage beim DNS-Server des Netzes"),
        TRACE("Traceroute", "Weg ins Internet (1.1.1.1)"),
        MTU("MTU-Test", "Größtes Paket ohne Fragmentierung", false),
        IPV6("IPv6-Nachbarn", "IPv6-Router und Geräte", false),
    }
    enum class State { WAIT, RUN, OK, WARN, FAIL, SKIP }
    data class Line(val step: Step, val state: State = State.WAIT, val summary: String = "", val details: List<String> = emptyList())
    data class Run(val running: Boolean = false, val lines: List<Line> = emptyList(), val network: String = "",
                   val started: Long = 0, val finished: Long = 0) {
        val worst: State get() = lines.map { it.state }.filter { it in setOf(State.OK, State.WARN, State.FAIL) }.maxOrNull() ?: State.OK
    }

    private val prefs = ctx.applicationContext.getSharedPreferences("checkup", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    val chosen = MutableStateFlow(Step.entries.filter { prefs.getBoolean(it.name, it.default) }.toSet())
    fun choose(s: Step, on: Boolean) {
        chosen.update { if (on) it + s else it - s }
        prefs.edit().putBoolean(s.name, on).apply()
    }

    private val _run = MutableStateFlow(Run())
    val run: StateFlow<Run> = _run

    private fun set(s: Step, state: State, summary: String = "", details: List<String> = emptyList()) =
        _run.update { r -> r.copy(lines = r.lines.map { if (it.step == s) Line(s, state, summary, details) else it }) }

    private suspend fun <T> waitDone(flow: StateFlow<T>, maxMs: Long, running: (T) -> Boolean): Boolean =
        withTimeoutOrNull(maxMs) { flow.first { !running(it) } } != null

    fun stop() {
        job?.cancel()
        app.tools.stopSpeed(); app.tools.stopTrace(); app.stopHostScan(); app.stopPortScan()
        _run.update { r -> r.copy(running = false, finished = System.currentTimeMillis(),
            lines = r.lines.map { if (it.state == State.WAIT || it.state == State.RUN) it.copy(state = State.SKIP, summary = tr("abgebrochen")) else it }) }
    }

    fun start() {
        if (_run.value.running) return
        val steps = Step.entries.filter { it in chosen.value }
        val l = app.currentLink()
        val t = app.tools
        _run.value = Run(running = true, lines = steps.map { Line(it) }, started = System.currentTimeMillis(),
            network = l?.let { tr(it.kind.label) + " (${it.iface})" + if (it.ssid.isNotEmpty()) " · ${it.ssid}" else "" } ?: "–")
        job = scope.launch {
            for (s in steps) {
                set(s, State.RUN)
                try { runStep(s, l, t) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) {
                    set(s, State.FAIL, e.message ?: e.javaClass.simpleName)
                }
            }
            _run.update { it.copy(running = false, finished = System.currentTimeMillis()) }
        }
    }

    private suspend fun runStep(s: Step, l: app.pocketnetscan.net.NetLink?, t: Tools) {
        if (l == null && s != Step.INFO) { set(s, State.SKIP, tr("Kein Netz gewählt.")); return }
        when (s) {
            Step.INFO -> {
                if (l == null) { set(s, State.FAIL, tr("Kein Netz gewählt.")); return }
                val d = listOfNotNull(
                    tr("Netz: {0}", tr(l.kind.label) + " (${l.iface})"),
                    l.ipv4?.let { "IPv4: ${Ipv4.format(it)}/${l.prefix}" },
                    l.gateway?.let { tr("Router: {0}", Ipv4.format(it)) },
                    l.dns.takeIf { it.isNotEmpty() }?.let { "DNS: " + it.joinToString(", ") },
                    l.ipv6.takeIf { it.isNotEmpty() }?.let { "IPv6: " + it.joinToString(", ") },
                    l.ssid.takeIf { it.isNotEmpty() }?.let { "WLAN: $it · ${l.rssi} dBm · ${l.frequency} MHz · ${l.linkMbps} Mbit/s" },
                    l.mtu.takeIf { it > 0 }?.let { "MTU: $it" },
                )
                val weak = l.ssid.isNotEmpty() && l.rssi < -75
                set(s, if (l.ipv4 == null) State.WARN else if (weak) State.WARN else State.OK,
                    (l.ipv4?.let { "${Ipv4.format(it)}/${l.prefix}" } ?: tr("keine IPv4-Adresse")) + if (weak) " · " + tr("schwaches WLAN-Signal ({0} dBm)", l.rssi) else "", d)
            }
            Step.INTERNET -> {
                t.startInternet(); waitDone(t.internet, 60_000) { it.running }
                val st = t.internet.value.steps
                val worst = st.maxOfOrNull { it.state.ordinal }?.let { InternetCheck.State.entries[it] }
                val bad = st.firstOrNull { it.state == InternetCheck.State.FAIL } ?: st.firstOrNull { it.state == InternetCheck.State.WARN }
                set(s, when (worst) { InternetCheck.State.FAIL -> State.FAIL; InternetCheck.State.WARN -> State.WARN; null -> State.FAIL; else -> State.OK },
                    bad?.let { tr(it.title) + ": " + tr(it.detail) } ?: tr("Internet erreichbar"),
                    st.map { "${sym(it.state)} ${tr(it.title)}: ${tr(it.detail)}" + if (it.ms > 0) " (${it.ms} ms)" else "" })
            }
            Step.SECURITY -> {
                t.runSecurity(); waitDone(t.security, 90_000) { it.running }
                val sec = t.security.value
                val r = sec.risk
                set(s, when (r?.stage) { 1 -> State.OK; 2 -> State.OK; 3 -> State.WARN; null -> State.FAIL; else -> State.FAIL },
                    r?.let { tr("Risiko: {0}", tr(it.label)) + " (${it.stage}/4)" } ?: tr("nicht prüfbar"),
                    sec.items.map { "${secSym(it.level)} ${it.title}" + if (it.text.isNotEmpty()) ": ${it.text}" else "" } +
                        (r?.advice?.map { "→ ${tr(it.title)}: ${tr(it.need)}" } ?: emptyList()))
            }
            Step.SPEED -> {
                t.startSpeed(); waitDone(t.speed, 60_000) { it.running }
                val sp = t.speed.value
                val r = sp.result
                if (r == null) { set(s, State.FAIL, sp.error.ifEmpty { tr("kein Ergebnis") }); return }
                set(s, if (r.downMbps < 5) State.WARN else State.OK, speedText(r),
                    listOf(tr("Download: {0} Mbit/s", mbps(r.downMbps)), tr("Upload: {0} Mbit/s", mbps(r.upMbps)),
                        tr("Ping: {0} ms, Jitter {1} ms", "%.0f".format(r.pingMs), "%.1f".format(r.jitterMs))) +
                        listOfNotNull(r.colo.takeIf { it.isNotEmpty() }?.let { tr("Server: Cloudflare {0}", it) },
                            r.ip.takeIf { it.isNotEmpty() }?.let { tr("Öffentliche IP: {0}", it) }))
            }
            Step.DEVICES -> {
                val sub = l!!.subnet ?: run { set(s, State.SKIP, tr("keine IPv4-Adresse")); return }
                if (sub.prefix < 20) { set(s, State.SKIP, tr("Netz zu groß ({0}), bitte im Tab Netzwerk einen Bereich wählen", sub.toString())); return }
                app.startHostScan(sub.toString()); waitDone(app.hostScan, 300_000) { it.running }
                val hs = app.hostScan.value
                if (hs.error.isNotEmpty()) { set(s, State.FAIL, hs.error); return }
                set(s, State.OK, tr("{0} Geräte", hs.hosts.size),
                    hs.hosts.map { h -> listOf(h.address, h.mac, h.displayName, h.vendor, tr(h.type.label)).filter { it.isNotEmpty() }.joinToString(" · ") +
                        if (h.openPorts.isNotEmpty()) " · " + tr("Ports: {0}", h.openPorts.joinToString(",")) else "" })
            }
            Step.ROUTER -> {
                val gw = l!!.gateway ?: run { set(s, State.SKIP, tr("Kein Router bekannt")); return }
                app.startPortScan(Ipv4.format(gw), Ports.Preset.COMMON.spec); waitDone(app.portScan, 180_000) { it.running }
                val ps = app.portScan.value
                if (ps.error.isNotEmpty()) { set(s, State.FAIL, ps.error); return }
                // services that should not be open on a router from inside are only noted
                val risky = ps.results.map { it.port }.filter { it in setOf(21, 23, 445, 3389, 5900) }
                set(s, if (risky.isNotEmpty()) State.WARN else State.OK,
                    if (ps.results.isEmpty()) tr("keine offenen Ports") else ps.results.joinToString(", ") { "${it.port}" } +
                        if (risky.isNotEmpty()) " · " + tr("unsicher: {0}", risky.joinToString(", ")) else "",
                    ps.results.map { "${it.port} ${it.service} ${it.banner}".trim() })
            }
            Step.DNS -> {
                val srv = l!!.dns.firstOrNull() ?: run { set(s, State.WARN, tr("Kein DNS-Server bekannt")); return }
                t.lookup("www.google.com", Dns.A, srv); waitDone(t.dns, 15_000) { it.running }
                val d = t.dns.value
                val r = d.response
                val m = r?.message
                if (m == null) { set(s, State.FAIL, d.error.ifEmpty { r?.error?.ifEmpty { null } ?: tr("keine Antwort") }); return }
                set(s, if (r.ms > 300) State.WARN else State.OK, tr("{0} antwortet in {1} ms", srv, r.ms),
                    m.answers.map { "${it.typeName} ${it.data}" })
            }
            Step.TRACE -> {
                t.startTrace("1.1.1.1"); waitDone(t.trace, 90_000) { it.running }
                val tr0 = t.trace.value
                if (tr0.error.isNotEmpty()) { set(s, State.FAIL, tr0.error); return }
                val reached = tr0.hops.any { it.reachedTarget }
                set(s, if (reached) State.OK else State.WARN, tr("{0} Hops", tr0.hops.size) + if (!reached) " · " + tr("Ziel nicht erreicht") else "",
                    tr0.hops.map { h -> "${h.ttl}  " + (h.fromText.ifEmpty { "*" }) + (if (h.name.isNotEmpty()) " (${h.name})" else "") +
                        h.answers.firstOrNull { it.rttUs > 0 }?.let { "  %.1f ms".format(it.rttUs / 1000.0) }.orEmpty() })
            }
            Step.MTU -> {
                t.startMtu("1.1.1.1"); waitDone(t.mtu, 60_000) { it.running }
                val m = t.mtu.value
                val r = m.result ?: run { set(s, State.FAIL, m.error.ifEmpty { tr("kein Ergebnis") }); return }
                set(s, if (r.pathMtu < 1400) State.WARN else State.OK, "MTU ${r.pathMtu}", listOfNotNull(r.note.takeIf { it.isNotEmpty() }?.let { tr(it) }))
            }
            Step.IPV6 -> {
                t.scanV6(); waitDone(t.v6, 30_000) { it.running }
                val v = t.v6.value
                val routers = v.hosts.count { it.router }
                if (v.hosts.isEmpty()) { set(s, State.SKIP, v.error.ifEmpty { tr("keine Antwort") }); return }
                set(s, if (routers > 1) State.WARN else State.OK, tr("{0} Geräte, {1} Router", v.hosts.size, routers),
                    v.hosts.map { h -> h.address + (if (h.router) " (Router)" else "") + (if (h.vendor.isNotEmpty()) " · ${h.vendor}" else "") })
            }
        }
    }

    /** Plain text of the whole run, for sharing. */
    fun text(): String {
        val r = _run.value
        val sb = StringBuilder()
        sb.append(tr("Netzwerktest")).append(" · ").append(r.network).append('\n')
        sb.append(java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.GERMANY).format(java.util.Date(r.started))).append("\n\n")
        for (line in r.lines) {
            sb.append(stateSym(line.state)).append(' ').append(tr(line.step.label)).append(": ").append(line.summary).append('\n')
            for (d in line.details) sb.append("    ").append(d).append('\n')
        }
        return sb.toString()
    }

    companion object {
        fun mbps(v: Double) = if (v >= 100) "%.0f".format(v) else "%.1f".format(v)
        fun speedText(r: app.pocketnetscan.net.SpeedTest.Result) = "↓ ${mbps(r.downMbps)} · ↑ ${mbps(r.upMbps)} Mbit/s · ${"%.0f".format(r.pingMs)} ms"
        fun stateSym(s: State) = when (s) { State.OK -> "✓"; State.WARN -> "!"; State.FAIL -> "✕"; State.SKIP -> "–"; State.RUN -> "…"; State.WAIT -> "·" }
        private fun sym(s: InternetCheck.State) = when (s) { InternetCheck.State.OK -> "✓"; InternetCheck.State.WARN -> "!"; InternetCheck.State.FAIL -> "✕"; InternetCheck.State.SKIP -> "–" }
        private fun secSym(l: NetSecurity.Level) = when (l) { NetSecurity.Level.OK -> "✓"; NetSecurity.Level.INFO -> "i"; NetSecurity.Level.WARN -> "!"; NetSecurity.Level.BAD -> "✕" }
    }
}
