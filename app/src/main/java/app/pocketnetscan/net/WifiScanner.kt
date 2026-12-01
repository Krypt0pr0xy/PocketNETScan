package app.pocketnetscan.net

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.LocationManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * WLAN scan through Android's WifiManager. Android allows only 4 scans per 2 minutes for a
 * foreground app ("Wi-Fi scan throttling", can be switched off in the developer options);
 * a refused scan keeps the last results and says so.
 */
class WifiScanner(private val ctx: Context) {
    private val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    data class State(
        val aps: List<WifiAp> = emptyList(),
        val lastScan: Long = 0,        // System.currentTimeMillis of the last results
        val scanning: Boolean = false,
        val throttled: Boolean = false, // last startScan() was refused
        val auto: Boolean = false,
        val wifiOn: Boolean = true,
        val locationOn: Boolean = true,
    )

    /** RSSI over time per BSSID (last 120 values): time ms, dBm. */
    val history = java.util.concurrent.ConcurrentHashMap<String, ArrayDeque<Pair<Long, Int>>>()

    private fun record(bssid: String, rssi: Int, t: Long) {
        val h = history.getOrPut(bssid) { ArrayDeque() }
        synchronized(h) { if (h.lastOrNull()?.first != t) { h.addLast(t to rssi); while (h.size > 120) h.removeFirst() } }
    }

    fun historyOf(bssid: String): List<Pair<Long, Int>> = history[bssid]?.let { synchronized(it) { it.toList() } } ?: emptyList()

    // ---- walk test: follow one access point ----
    data class Walk(val bssid: String = "", val ssid: String = "", val rssi: Int? = null, val connected: Boolean = false, val sound: Boolean = true)
    private val _walk = MutableStateFlow(Walk())
    val walk: StateFlow<Walk> = _walk
    private var walkJob: Job? = null

    @Suppress("DEPRECATION")
    fun startWalk(ap: WifiAp) {
        walkJob?.cancel()
        _walk.value = Walk(ap.bssid, ap.ssid, ap.rssi, ap.connected)
        walkJob = scope.launch {
            val tone = try { android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 70) } catch (_: Exception) { null }
            var nextScan = 0L
            try {
                while (isActive) {
                    val now = System.currentTimeMillis()
                    val info = try { wifi.connectionInfo } catch (_: SecurityException) { null }
                    val rssi = if (info?.bssid?.lowercase() == ap.bssid && info.rssi > -127) info.rssi.also { record(ap.bssid, it, now) }
                        else { if (now >= nextScan) { scan(); nextScan = now + 8000 }; _state.value.aps.firstOrNull { it.bssid == ap.bssid }?.rssi }
                    _walk.value = _walk.value.copy(rssi = rssi, connected = info?.bssid?.lowercase() == ap.bssid)
                    // Geiger counter: the stronger, the faster the beeps
                    val gap = if (rssi == null) 1500L else (((rssi + 100).coerceIn(0, 60)).let { 1200 - it * 18 }).toLong().coerceAtLeast(120)
                    if (_walk.value.sound && rssi != null) tone?.startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 60)
                    delay(gap)
                }
            } finally { tone?.release() }
        }
    }

    fun setWalkSound(on: Boolean) { _walk.value = _walk.value.copy(sound = on) }
    fun stopWalk() { walkJob?.cancel(); _walk.value = Walk() }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state

    private var receiverOn = false
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            // EXTRA_RESULTS_UPDATED false = scan failed, results are the old ones
            publish(fresh = i.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED, false))
        }
    }

    private var autoJob: Job? = null

    fun start() {
        if (!receiverOn) {
            ContextCompat.registerReceiver(ctx.applicationContext, receiver,
                IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), ContextCompat.RECEIVER_EXPORTED)
            receiverOn = true
        }
        publish(fresh = false)
    }

    @Suppress("DEPRECATION")
    fun scan() {
        refreshFlags()
        val ok = try { wifi.startScan() } catch (_: SecurityException) { false }
        _state.value = _state.value.copy(scanning = ok, throttled = !ok)
        if (!ok) publish(fresh = false)
    }

    fun setAuto(on: Boolean) {
        _state.value = _state.value.copy(auto = on)
        autoJob?.cancel()
        if (on) autoJob = scope.launch {
            while (isActive) { scan(); delay(AUTO_INTERVAL_MS) }
        }
    }

    private fun refreshFlags() {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        _state.value = _state.value.copy(
            wifiOn = wifi.isWifiEnabled,
            locationOn = lm.isLocationEnabled,
        )
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun publish(fresh: Boolean) {
        refreshFlags()
        val results: List<android.net.wifi.ScanResult> = try { wifi.scanResults ?: emptyList() } catch (_: SecurityException) { emptyList() }
        val connected = try { wifi.connectionInfo?.bssid?.lowercase() } catch (_: SecurityException) { null }
        val aps = results.map { it.toAp(connected) }.sortedByDescending { it.rssi }
        if (fresh) { val now = System.currentTimeMillis(); aps.forEach { record(it.bssid, it.rssi, now) } }
        val newest = results.maxOfOrNull { it.timestamp } ?: 0L  // µs since boot
        val ageMs = if (newest > 0) android.os.SystemClock.elapsedRealtime() - newest / 1000 else 0
        _state.value = _state.value.copy(
            aps = aps,
            lastScan = if (aps.isEmpty()) 0 else System.currentTimeMillis() - ageMs,
            scanning = false,
            throttled = if (fresh) false else _state.value.throttled,
        )
    }

    companion object {
        const val AUTO_INTERVAL_MS = 10_000L

        @SuppressLint("SwitchIntDef")
        @Suppress("DEPRECATION")
        fun ScanResult.toAp(connectedBssid: String?): WifiAp {
            val name = if (Build.VERSION.SDK_INT >= 33) {
                wifiSsid?.toString()?.removeSurrounding("\"") ?: ""
            } else SSID ?: ""
            val width = when (channelWidth) {
                ScanResult.CHANNEL_WIDTH_40MHZ -> 40
                ScanResult.CHANNEL_WIDTH_80MHZ -> 80
                ScanResult.CHANNEL_WIDTH_160MHZ, ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ -> 160
                5 /* CHANNEL_WIDTH_320MHZ, API 33 */ -> 320
                else -> 20
            }
            val gen = if (Build.VERSION.SDK_INT >= 30) when (wifiStandard) {
                4 /* 11N */ -> 4
                5 /* 11AC */ -> 5
                6 /* 11AX */ -> 6
                8 /* 11BE */ -> 7
                else -> 0
            } else 0
            val b = BSSID?.lowercase() ?: ""
            return WifiAp(
                ssid = if (name == "<unknown ssid>") "" else name,
                bssid = b,
                rssi = level,
                frequency = frequency,
                centerFreq = if (width > 20 && centerFreq0 > 0) centerFreq0 else frequency,
                widthMhz = width,
                capabilities = capabilities ?: "",
                standard = gen,
                connected = connectedBssid != null && b == connectedBssid,
            )
        }
    }
}
