package app.pocketnetscan.tools

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import app.pocketnetscan.AppState
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.Subnet
import app.pocketnetscan.stack.ArpScan
import app.pocketnetscan.stack.Dhcp
import app.pocketnetscan.stack.LanAdapter
import app.pocketnetscan.stack.PcapWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Shares a file from the app's share folder (FileProvider). */
object Share {
    fun dir(ctx: Context): File = File(ctx.cacheDir, "share").apply { mkdirs() }

    fun stamp(): String = SimpleDateFormat("yyyy-MM-dd_HHmmss", Locale.ROOT).format(Date())

    fun file(ctx: Context, f: File, mime: String, title: String) {
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, title)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun text(ctx: Context, name: String, text: String, title: String) {
        val f = File(dir(ctx), name)
        f.writeText(text)
        file(ctx, f, "text/plain", title)
    }
}

/** LAN tab actions that take a while (DHCP test, ARP scan, duplicate check). */
class LanTools(private val app: AppState) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    data class ArpRow(val ip: Long, val mac: String, val vendor: String)
    data class State(
        val busy: String = "",
        val offers: List<Dhcp.Packet>? = null,
        val arp: List<ArpRow>? = null,
        val duplicates: Map<Long, Set<String>>? = null,
        val probe: String = "",
        val captureFile: File? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    fun dhcpTest(a: LanAdapter) {
        _state.update { it.copy(busy = "DHCP-Test …", offers = null) }
        scope.launch { val r = a.dhcpTest(5000); _state.update { it.copy(busy = "", offers = r) } }
    }

    private fun hosts(a: LanAdapter): List<Long> {
        val c = a.state.value.config
        if (c.ip == 0L) return emptyList()
        val s = Subnet.of(c.ip, c.prefix.coerceAtLeast(20))
        return s.hosts().filter { it != c.ip }.toList()
    }

    fun arpScan(a: LanAdapter) {
        val h = hosts(a)
        if (h.isEmpty()) { _state.update { it.copy(busy = "", arp = emptyList()) }; return }
        _state.update { it.copy(busy = "ARP-Scan …", arp = emptyList()) }
        scope.launch {
            ArpScan.scan(a.stack, h, 1500) { ip, mac ->
                _state.update { s -> s.copy(arp = ((s.arp ?: emptyList()) + ArpRow(ip, mac, app.oui.vendor(mac))).sortedBy { it.ip }) }
            }
            _state.update { it.copy(busy = "") }
        }
    }

    fun duplicates(a: LanAdapter) {
        val h = hosts(a)
        _state.update { it.copy(busy = "Suche doppelte Adressen …", duplicates = null) }
        scope.launch { val d = ArpScan.duplicates(a.stack, h, 2000); _state.update { it.copy(busy = "", duplicates = d) } }
    }

    /** Is [ipText] free? (ARP probe) */
    fun probe(a: LanAdapter, ipText: String) {
        val ip = Ipv4.parse(ipText.trim()) ?: run { _state.update { it.copy(probe = "Ungültige Adresse") }; return }
        _state.update { it.copy(busy = "Prüfe $ipText …", probe = "") }
        scope.launch {
            val who = ArpScan.probe(a.stack, ip, 1200)
            _state.update { it.copy(busy = "", probe = if (who == null) "$ipText ist frei" else "$ipText wird benutzt von $who (${app.oui.vendor(who).ifEmpty { "?" }})") }
        }
    }

    fun startCapture(ctx: Context, a: LanAdapter, filter: String, host: String, promiscuous: Boolean) {
        val dir = File(ctx.filesDir, "captures").apply { mkdirs() }
        val f = File(dir, "pocketnetscan_${Share.stamp()}.pcap")
        a.startCapture(f, PcapWriter.filterFor(filter, Ipv4.parse(host.trim()) ?: 0), promiscuous)
        _state.update { it.copy(captureFile = f) }
    }

    fun stopCapture(a: LanAdapter) { a.stopCapture() }

    fun clear() { _state.value = State(captureFile = _state.value.captureFile) }
}
