package app.pocketnetscan.usb

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.pocketnetscan.net.NetLink
import app.pocketnetscan.stack.LanAdapter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** USB network adapters the app drives itself (Phase 4): permission, driver start, detach. */
class UsbNicManager(private val ctx: Context) {
    private val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** A plugged-in device and what the app can do with it. */
    data class Candidate(val deviceName: String, val id: String, val title: String, val driver: String?, val active: Boolean)

    private val _candidates = MutableStateFlow<List<Candidate>>(emptyList())
    val candidates: StateFlow<List<Candidate>> = _candidates
    private val _adapters = MutableStateFlow<List<LanAdapter>>(emptyList())
    val adapters: StateFlow<List<LanAdapter>> = _adapters
    /** One NetLink per running adapter, so every tab can scan through it. */
    private val _links = MutableStateFlow<List<NetLink>>(emptyList())
    val links: StateFlow<List<NetLink>> = _links
    private val _error = MutableStateFlow("")
    val error: StateFlow<String> = _error

    private val logLines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)
    fun log(s: String) = synchronized(logLines) { logLines.addLast("${fmt.format(Date())} $s"); while (logLines.size > 500) logLines.removeFirst() }
    fun logText(): String = synchronized(logLines) { logLines.joinToString("\n") }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val dev: UsbDevice? = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                                  else @Suppress("DEPRECATION") i.getParcelableExtra(UsbManager.EXTRA_DEVICE)
            when (i.action) {
                ACTION_PERMISSION -> if (dev != null) {
                    if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) start(dev)
                    else _error.value = "Keine Berechtigung für den USB-Adapter"
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> { if (dev != null) stop(dev.deviceName, "abgezogen"); refresh() }
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> refresh()
            }
        }
    }

    init {
        val f = IntentFilter().apply { addAction(ACTION_PERMISSION); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED); addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED) }
        ContextCompat.registerReceiver(ctx.applicationContext, receiver, f, ContextCompat.RECEIVER_NOT_EXPORTED)
        refresh()
        scope.launch {
            // keep the NetLinks (address, VLAN) in step with the adapters
            while (isActive) { publishLinks(); delay(1000) }
        }
    }

    fun refresh() {
        val active = _adapters.value.map { it.id }.toSet()
        _candidates.value = um.deviceList.values.map { d ->
            val m = Drivers.match(d)
            val chip = app.pocketnetscan.net.UsbInfo.chip(d.vendorId, d.productId)
            Candidate(d.deviceName, "%04x:%04x".format(d.vendorId, d.productId), chip.ifEmpty { m?.name ?: "USB-Gerät" }, m?.name, d.deviceName in active)
        }.sortedBy { it.id }
    }

    /** Asks for permission if needed, then starts the driver. */
    fun take(deviceName: String) {
        val dev = um.deviceList[deviceName] ?: return
        _error.value = ""
        if (um.hasPermission(dev)) { start(dev); return }
        val intent = Intent(ACTION_PERMISSION).setPackage(ctx.packageName)
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        um.requestPermission(dev, PendingIntent.getBroadcast(ctx, 0, intent, flags))
    }

    private fun start(dev: UsbDevice) {
        if (_adapters.value.any { it.id == dev.deviceName }) return
        scope.launch {
            val m = Drivers.match(dev) ?: run { _error.value = "Kein Treiber für %04x:%04x".format(dev.vendorId, dev.productId); return@launch }
            log("Start ${m.name} auf ${dev.deviceName}\n${Drivers.describe(dev)}")
            val conn = um.openDevice(dev) ?: run { _error.value = "USB-Gerät lässt sich nicht öffnen"; return@launch }
            try {
                val nic = m.create(dev, conn) { log(it) }
                nic.start()
                val n = _adapters.value.size
                val a = LanAdapter(dev.deviceName, "LAN ${n + 1} (${m.name})", "${nic.driverName} · %04x:%04x".format(dev.vendorId, dev.productId), nic) { log(it) }
                _adapters.value = _adapters.value + a
                a.startDhcp()
                refresh()
            } catch (e: Exception) {
                log("Fehler: $e")
                _error.value = "Treiber-Start fehlgeschlagen: ${e.message}. Protokoll teilen hilft beim Beheben."
                try { conn.close() } catch (_: Exception) {}
            }
        }
    }

    /** Gives the adapter back (Android takes it again after re-plugging). */
    fun stop(deviceName: String, why: String = "freigegeben") {
        val a = _adapters.value.firstOrNull { it.id == deviceName } ?: return
        _adapters.value = _adapters.value - a
        scope.launch { try { a.close() } catch (_: Exception) {}; log("Adapter $deviceName $why") }
        publishLinks(); refresh()
    }

    private fun publishLinks() {
        _links.value = _adapters.value.map { a ->
            val s = a.state.value
            NetLink(network = null, kind = NetLink.Kind.OWN, iface = "usb${_adapters.value.indexOf(a)}", ipv4 = s.config.ip.takeIf { it != 0L },
                prefix = s.config.prefix, gateway = s.config.gateway.takeIf { it != 0L },
                ipv6 = s.v6?.let { v -> v.addresses + "${v.linkLocal}/64" } ?: emptyList(),
                gateway6 = s.v6?.router?.takeIf { it.isNotEmpty() }?.let { java.net.InetAddress.getByName(it) },
                dns = s.config.dns.map { app.pocketnetscan.stack.Dhcp.ipStr(it) }, domain = s.config.domain,
                dhcpServer = s.lease?.server, mtu = 1500, ownPath = a.path, vlan = s.vlan)
        }
    }

    fun adapter(iface: String): LanAdapter? = iface.removePrefix("usb").toIntOrNull()?.let { _adapters.value.getOrNull(it) }

    companion object { const val ACTION_PERMISSION = "app.pocketnetscan.USB_PERMISSION" }
}
