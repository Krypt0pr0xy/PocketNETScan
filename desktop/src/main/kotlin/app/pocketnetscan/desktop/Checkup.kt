package app.pocketnetscan.desktop

import app.pocketnetscan.net.Dns
import app.pocketnetscan.net.InternetCheck
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.NetSecurity
import app.pocketnetscan.net.Ports
import app.pocketnetscan.net.SpeedTest
import app.pocketnetscan.tr
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** "Netzwerk komplett testen" on the PC: same steps and report as in the Android app. */
class DesktopCheckup(private val s: DesktopState) {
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
    data class Run(val running: Boolean = false, val lines: List<Line> = emptyList(), val network: String = "", val started: Long = 0, val finished: Long = 0) {
        val worst: State get() = lines.map { it.state }.filter { it in setOf(State.OK, State.WARN, State.FAIL) }.maxOrNull() ?: State.OK
    }

    val chosen = MutableStateFlow(Step.entries.filter { Store.get("check.${it.name}", "${it.default}") == "true" }.toSet())
    fun choose(st: Step, on: Boolean) { chosen.update { if (on) it + st else it - st }; Store.set("check.${st.name}", "$on") }
    val run = MutableStateFlow(Run())
    private var job: Job? = null

    private fun set(st: Step, state: State, summary: String = "", details: List<String> = emptyList()) =
        run.update { r -> r.copy(lines = r.lines.map { if (it.step == st) Line(st, state, summary, details) else it }) }

    fun stop() {
        job?.cancel(); s.stopSpeed(); s.stopTrace(); s.stopHostScan(); s.stopPortScan()
        run.update { r -> r.copy(running = false, finished = System.currentTimeMillis(),
            lines = r.lines.map { if (it.state == State.WAIT || it.state == State.RUN) it.copy(state = State.SKIP, summary = tr("abgebrochen")) else it }) }
    }

    fun start() {
        if (run.value.running) return
        val steps = Step.entries.filter { it in chosen.value }
        val l = s.current()
        run.value = Run(true, steps.map { Line(it) }, l?.title ?: "–", System.currentTimeMillis())
        job = s.scope.launch {
            for (st in steps) {
                set(st, State.RUN)
                try { step(st, l) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { set(st, State.FAIL, e.message ?: e.javaClass.simpleName) }
            }
            run.update { it.copy(running = false, finished = System.currentTimeMillis()) }
        }
    }

    private suspend fun step(st: Step, l: Iface?) {
        if (l == null) { set(st, if (st == Step.INFO) State.FAIL else State.SKIP, tr("Kein Netz gewählt.")); return }
        when (st) {
            Step.INFO -> {
                val d = listOfNotNull(
                    tr("Netz: {0}", l.title), l.ipv4?.let { "IPv4: ${Ipv4.format(it)}/${l.prefix}" }, l.gateway?.let { tr("Router: {0}", Ipv4.format(it)) },
                    l.dns.takeIf { it.isNotEmpty() }?.let { "DNS: " + it.joinToString(", ") }, l.ipv6.takeIf { it.isNotEmpty() }?.let { "IPv6: " + it.joinToString(", ") },
                    l.ssid.takeIf { it.isNotEmpty() }?.let { "WLAN: $it · ${l.signal} dBm · ${l.freq} MHz" },
                    l.speedMbps.takeIf { it > 0 }?.let { "Link: $it Mbit/s" }, l.mac.takeIf { it.isNotEmpty() }?.let { "MAC: $it" }, "MTU: ${l.mtu}")
                val weak = l.ssid.isNotEmpty() && l.signal < -75
                set(st, if (l.ipv4 == null || weak) State.WARN else State.OK,
                    (l.ipv4?.let { "${Ipv4.format(it)}/${l.prefix}" } ?: tr("keine IPv4-Adresse")) + if (weak) " · " + tr("schwaches WLAN-Signal ({0} dBm)", l.signal) else "", d)
            }
            Step.INTERNET -> {
                s.startInternet(); s.waitDone(s.internet, 60_000) { it.running }
                val sts = s.internet.value.steps
                val worst = sts.maxOfOrNull { it.state.ordinal }?.let { InternetCheck.State.entries[it] }
                val bad = sts.firstOrNull { it.state == InternetCheck.State.FAIL } ?: sts.firstOrNull { it.state == InternetCheck.State.WARN }
                set(st, when (worst) { InternetCheck.State.FAIL, null -> State.FAIL; InternetCheck.State.WARN -> State.WARN; else -> State.OK },
                    bad?.let { tr(it.title) + ": " + tr(it.detail) } ?: tr("Internet erreichbar"),
                    sts.map { "${sym(it.state)} ${tr(it.title)}: ${tr(it.detail)}" + if (it.ms > 0) " (${it.ms} ms)" else "" })
            }
            Step.SECURITY -> {
                s.runSecurity(); s.waitDone(s.security, 90_000) { it.running }
                val sec = s.security.value; val r = sec.risk
                set(st, when (r?.stage) { 1, 2 -> State.OK; 3 -> State.WARN; else -> State.FAIL },
                    r?.let { tr("Risiko: {0}", tr(it.label)) + " (${it.stage}/4)" } ?: tr("nicht prüfbar"),
                    sec.items.map { "${secSym(it.level)} ${it.title}" + if (it.text.isNotEmpty()) ": ${it.text}" else "" } +
                        (r?.advice?.map { "→ ${tr(it.title)}: ${tr(it.need)}" } ?: emptyList()))
            }
            Step.SPEED -> {
                s.startSpeed(); s.waitDone(s.speed, 60_000) { it.running }
                val r = s.speed.value.result ?: run { set(st, State.FAIL, s.speed.value.error.ifEmpty { tr("kein Ergebnis") }); return }
                set(st, if (r.downMbps < 5) State.WARN else State.OK, speedText(r),
                    listOf(tr("Download: {0} Mbit/s", mbps(r.downMbps)), tr("Upload: {0} Mbit/s", mbps(r.upMbps)),
                        tr("Ping: {0} ms, Jitter {1} ms", "%.0f".format(r.pingMs), "%.1f".format(r.jitterMs))) +
                        listOfNotNull(r.colo.takeIf { it.isNotEmpty() }?.let { tr("Server: Cloudflare {0}", it) }, r.ip.takeIf { it.isNotEmpty() }?.let { tr("Öffentliche IP: {0}", it) }))
            }
            Step.DEVICES -> {
                val sub = l.subnet ?: run { set(st, State.SKIP, tr("keine IPv4-Adresse")); return }
                if (sub.prefix < 20) { set(st, State.SKIP, tr("Netz zu groß ({0}), bitte im Tab Netzwerk einen Bereich wählen", sub.toString())); return }
                s.startHostScan(sub.toString()); s.waitDone(s.hostScan, 300_000) { it.running }
                val hs = s.hostScan.value
                if (hs.error.isNotEmpty()) { set(st, State.FAIL, hs.error); return }
                set(st, State.OK, tr("{0} Geräte", hs.hosts.size), hs.hosts.map { h ->
                    listOf(h.address, h.mac, h.displayName, h.vendor, tr(h.type.label)).filter { it.isNotEmpty() }.joinToString(" · ") +
                        if (h.openPorts.isNotEmpty()) " · " + tr("Ports: {0}", h.openPorts.joinToString(",")) else "" })
            }
            Step.ROUTER -> {
                val gw = l.gateway ?: run { set(st, State.SKIP, tr("Kein Router bekannt")); return }
                s.startPortScan(Ipv4.format(gw), Ports.Preset.COMMON.spec); s.waitDone(s.portScan, 180_000) { it.running }
                val ps = s.portScan.value
                if (ps.error.isNotEmpty()) { set(st, State.FAIL, ps.error); return }
                val risky = ps.results.map { it.port }.filter { it in setOf(21, 23, 445, 3389, 5900) }
                set(st, if (risky.isNotEmpty()) State.WARN else State.OK,
                    if (ps.results.isEmpty()) tr("keine offenen Ports") else ps.results.joinToString(", ") { "${it.port}" } +
                        if (risky.isNotEmpty()) " · " + tr("unsicher: {0}", risky.joinToString(", ")) else "",
                    ps.results.map { "${it.port} ${it.service} ${it.banner}".trim() })
            }
            Step.DNS -> {
                val srv = l.dns.firstOrNull() ?: run { set(st, State.WARN, tr("Kein DNS-Server bekannt")); return }
                s.lookup("www.google.com", Dns.A, srv); s.waitDone(s.dns, 15_000) { it.running }
                val r = s.dns.value.response; val m = r?.message
                if (m == null) { set(st, State.FAIL, s.dns.value.error.ifEmpty { r?.error?.ifEmpty { null } ?: tr("keine Antwort") }); return }
                set(st, if (r.ms > 300) State.WARN else State.OK, tr("{0} antwortet in {1} ms", srv, r.ms), m.answers.map { "${it.typeName} ${it.data}" })
            }
            Step.TRACE -> {
                s.startTrace("1.1.1.1"); s.waitDone(s.trace, 90_000) { it.running }
                val t = s.trace.value
                if (t.error.isNotEmpty()) { set(st, State.FAIL, t.error); return }
                val reached = t.hops.any { it.reachedTarget }
                set(st, if (reached) State.OK else State.WARN, tr("{0} Hops", t.hops.size) + if (!reached) " · " + tr("Ziel nicht erreicht") else "",
                    t.hops.map { h -> "${h.ttl}  " + h.fromText.ifEmpty { "*" } + (if (h.name.isNotEmpty()) " (${h.name})" else "") +
                        h.answers.firstOrNull { it.rttUs > 0 }?.let { "  %.1f ms".format(it.rttUs / 1000.0) }.orEmpty() })
            }
            Step.MTU -> {
                s.startMtu("1.1.1.1"); s.waitDone(s.mtu, 60_000) { it.running }
                val r = s.mtu.value.result ?: run { set(st, State.FAIL, s.mtu.value.error.ifEmpty { tr("kein Ergebnis") }); return }
                set(st, if (r.pathMtu < 1400) State.WARN else State.OK, "MTU ${r.pathMtu}", listOfNotNull(r.note.takeIf { it.isNotEmpty() }?.let { tr(it) }))
            }
            Step.IPV6 -> {
                s.scanV6(); s.waitDone(s.v6, 30_000) { it.running }
                val v = s.v6.value
                if (v.hosts.isEmpty()) { set(st, State.SKIP, v.error.ifEmpty { tr("keine Antwort") }); return }
                val routers = v.hosts.count { it.router }
                set(st, if (routers > 1) State.WARN else State.OK, tr("{0} Geräte, {1} Router", v.hosts.size, routers),
                    v.hosts.map { h -> h.address + (if (h.router) tr(" (Router)") else "") + (if (h.vendor.isNotEmpty()) " · ${h.vendor}" else "") })
            }
        }
    }

    fun text(): String {
        val r = run.value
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
        fun speedText(r: SpeedTest.Result) = "↓ ${mbps(r.downMbps)} · ↑ ${mbps(r.upMbps)} Mbit/s · ${"%.0f".format(r.pingMs)} ms"
        fun stateSym(s: State) = when (s) { State.OK -> "✓"; State.WARN -> "!"; State.FAIL -> "✕"; State.SKIP -> "–"; State.RUN -> "…"; State.WAIT -> "·" }
        private fun sym(s: InternetCheck.State) = when (s) { InternetCheck.State.OK -> "✓"; InternetCheck.State.WARN -> "!"; InternetCheck.State.FAIL -> "✕"; InternetCheck.State.SKIP -> "–" }
        private fun secSym(l: NetSecurity.Level) = when (l) { NetSecurity.Level.OK -> "✓"; NetSecurity.Level.INFO -> "i"; NetSecurity.Level.WARN -> "!"; NetSecurity.Level.BAD -> "✕" }
    }
}
