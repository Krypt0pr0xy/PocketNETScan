package app.pocketnetscan.term

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import app.pocketnetscan.net.NetPath
import app.pocketnetscan.usb.LineSettings
import app.pocketnetscan.usb.SerialDrivers
import app.pocketnetscan.usb.UsbSerial
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/** Saved SSH/Telnet connection (password encrypted with [SecretStore]). */
data class SavedHost(val name: String, val proto: String, val host: String, val port: Int, val user: String, val secret: String = "")

/** Console tool: one active session (serial, SSH or Telnet) with its screen. */
class Console(private val ctx: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val um = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
    private val prefs = ctx.getSharedPreferences("console", Context.MODE_PRIVATE)

    val buffer = TermBuffer()
    data class State(val title: String = "", val connected: Boolean = false, val busy: Boolean = false, val info: String = "", val version: Int = 0,
                     val logging: Boolean = false)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private var session: TermSession? = null
    private var log: java.io.OutputStream? = null
    private var logFile: File? = null

    data class SerialDev(val name: String, val id: String, val driver: String)
    fun serialDevices(): List<SerialDev> = um.deviceList.values.filter { SerialDrivers.isSerial(it) }
        .map { SerialDev(it.deviceName, "%04x:%04x".format(it.vendorId, it.productId), SerialDrivers.name(it)) }

    private fun onData(b: ByteArray) {
        buffer.feed(String(b, Charsets.UTF_8))
        try { log?.write(b) } catch (_: Exception) {}
        _state.update { it.copy(version = buffer.version) }
    }

    private fun onClose(why: String) {
        buffer.feed("\r\n[$why]\r\n")
        session = null
        _state.update { it.copy(connected = false, busy = false, version = buffer.version) }
    }

    private fun info(s: String) = _state.update { it.copy(info = s) }

    private fun begin(title: String) {
        close()
        buffer.feed("\r\n[$title]\r\n")
        _state.update { State(title = title, busy = true, version = buffer.version, logging = it.logging) }
    }

    private fun connected(s: TermSession) {
        session = s
        _state.update { it.copy(connected = true, busy = false, title = s.title) }
    }

    private fun fail(e: Exception) {
        buffer.feed("\r\n[Fehler: ${e.message ?: e.javaClass.simpleName}]\r\n")
        _state.update { it.copy(busy = false, connected = false, version = buffer.version) }
    }

    // ---------------- serial ----------------
    private var pendingSerial: Pair<String, LineSettings>? = null
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val p = pendingSerial ?: return
            if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) openSerial(p.first, p.second)
            else info("Keine Berechtigung für den USB-Adapter")
        }
    }

    init { ContextCompat.registerReceiver(ctx.applicationContext, receiver, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED) }

    fun openSerial(deviceName: String, s: LineSettings) {
        val dev: UsbDevice = um.deviceList[deviceName] ?: run { info("Adapter nicht mehr da"); return }
        if (!um.hasPermission(dev)) {
            pendingSerial = deviceName to s
            um.requestPermission(dev, PendingIntent.getBroadcast(ctx, 1, Intent(ACTION).setPackage(ctx.packageName),
                if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
            return
        }
        begin("Seriell $s")
        scope.launch {
            try {
                val conn = um.openDevice(dev) ?: throw java.io.IOException("USB-Gerät lässt sich nicht öffnen")
                val port: UsbSerial = SerialDrivers.match(dev)!!.invoke(dev, conn)
                port.open(s)
                var alive = true
                val sess = object : TermSession {
                    override val title = "${port.name} $s"
                    override fun send(data: ByteArray) = port.write(data)
                    override fun sendBreak() { port.setBreak(true); Thread.sleep(300); port.setBreak(false) }
                    override fun close() { alive = false; port.close() }
                }
                connected(sess)
                Thread({
                    while (alive) {
                        try { port.read(200)?.let { onData(it) } } catch (e: Exception) { if (alive) onClose(e.message ?: "Fehler"); break }
                    }
                }, "serial").apply { isDaemon = true; start() }
            } catch (e: Exception) { fail(e) }
        }
    }

    // ---------------- network ----------------
    fun openSsh(path: NetPath, host: String, port: Int, user: String, password: String, key: String?) {
        begin("SSH $user@$host:$port")
        scope.launch {
            try { connected(Ssh(path, host, port, user, password, key, File(ctx.filesDir, "known_hosts"), ::onData, ::onClose, ::info)) }
            catch (e: Exception) { fail(e) }
        }
    }

    fun openTelnet(path: NetPath, host: String, port: Int) {
        begin("Telnet $host:$port")
        scope.launch { try { connected(Telnet(path, host, port, ::onData, ::onClose)) } catch (e: Exception) { fail(e) } }
    }

    fun send(text: String) { val s = session ?: return; scope.launch { try { s.send(text.toByteArray()) } catch (e: Exception) { fail(e) } } }
    fun sendBytes(b: ByteArray) { val s = session ?: return; scope.launch { try { s.send(b) } catch (e: Exception) { fail(e) } } }
    fun sendBreak() { val s = session ?: return; scope.launch { try { s.sendBreak() } catch (e: Exception) { fail(e) } } }

    fun close() { session?.let { s -> session = null; scope.launch { s.close() } }; _state.update { it.copy(connected = false) } }

    /** Session log to a text file (raw bytes as received). */
    fun setLogging(on: Boolean): File? {
        if (on) {
            val dir = File(ctx.filesDir, "consolelogs").apply { mkdirs() }
            logFile = File(dir, "konsole_${app.pocketnetscan.tools.Share.stamp()}.txt")
            log = logFile!!.outputStream().buffered()
        } else { try { log?.close() } catch (_: Exception) {}; log = null }
        _state.update { it.copy(logging = on) }
        return logFile
    }

    fun lastLog(): File? = logFile

    // ---------------- saved hosts ----------------
    fun saved(): List<SavedHost> = (prefs.getString("hosts", "") ?: "").lines().filter { it.isNotBlank() }.mapNotNull { l ->
        val p = l.split('\t'); if (p.size < 6) null else SavedHost(p[0], p[1], p[2], p[3].toIntOrNull() ?: 22, p[4], p[5])
    }

    fun save(h: SavedHost, password: String) {
        val enc = if (password.isNotEmpty()) SecretStore.encrypt(password) else ""
        val list = saved().filter { it.name != h.name } + h.copy(secret = enc)
        prefs.edit().putString("hosts", list.joinToString("\n") { listOf(it.name, it.proto, it.host, it.port, it.user, it.secret).joinToString("\t") { f -> f.toString().replace('\t', ' ') } }).apply()
    }

    fun remove(name: String) {
        prefs.edit().putString("hosts", saved().filter { it.name != name }.joinToString("\n") { listOf(it.name, it.proto, it.host, it.port, it.user, it.secret).joinToString("\t") }).apply()
    }

    companion object { const val ACTION = "app.pocketnetscan.SERIAL_PERMISSION" }
}
