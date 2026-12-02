package app.pocketnetscan.net

/** WLAN band of a channel frequency. */
enum class Band(val label: String) {
    GHZ_2_4("2,4 GHz"), GHZ_5("5 GHz"), GHZ_6("6 GHz"), OTHER("?");
}

/** One access point (one BSSID) from a WLAN scan, independent of Android classes so it can be tested. */
data class WifiAp(
    val ssid: String,          // "" = hidden network
    val bssid: String,
    val rssi: Int,             // dBm
    val frequency: Int,        // MHz, primary channel
    val centerFreq: Int,       // MHz, centre of the whole (possibly wider) channel; 0 = unknown
    val widthMhz: Int,         // 20, 40, 80, 160, 320
    val capabilities: String,  // e.g. "[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS][WPS]"
    val standard: Int,         // WLAN generation 4/5/6/7, 0 = unknown (legacy a/b/g)
    val connected: Boolean = false,
) {
    val band: Band get() = WifiMath.band(frequency)
    val channel: Int get() = WifiMath.channel(frequency)
    val security: String get() = WifiMath.security(capabilities)
    val wps: Boolean get() = capabilities.contains("[WPS]")
    val quality: Int get() = WifiMath.quality(rssi)
}

/** Wi-Fi calculations: channels, bands, signal bars and quality. */
object WifiMath {
    fun band(freq: Int): Band = when (freq) {
        in 2400..2500 -> Band.GHZ_2_4
        in 4900..5899 -> Band.GHZ_5
        in 5925..7125 -> Band.GHZ_6
        else -> Band.OTHER
    }

    /** IEEE 802.11 channel number of a centre frequency in MHz, -1 if unknown. */
    fun channel(freq: Int): Int = when {
        freq == 2484 -> 14
        freq in 2412..2472 -> (freq - 2407) / 5
        freq == 5935 -> 2                          // 6 GHz channel 2 (special)
        freq in 5955..7115 -> (freq - 5950) / 5    // 6 GHz
        freq in 4910..4980 -> (freq - 4000) / 5    // Japan 4.9 GHz
        freq in 5000..5900 -> (freq - 5000) / 5
        else -> -1
    }

    /** Signal quality 0..100 % from RSSI (-100 dBm = 0 %, -50 dBm = 100 %). */
    fun quality(rssi: Int): Int = ((rssi + 100) * 2).coerceIn(0, 100)

    /** Number of bars 0..4 like the status bar. */
    fun bars(rssi: Int): Int = when {
        rssi >= -55 -> 4
        rssi >= -67 -> 3
        rssi >= -75 -> 2
        rssi >= -85 -> 1
        else -> 0
    }

    /** Short readable security from Android's capability string. */
    fun security(caps: String): String {
        val c = caps.uppercase()
        val sae = "SAE" in c
        val psk = "PSK" in c
        val rsn = "[RSN-" in c || "[WPA2-" in c
        val wpa1 = "[WPA-" in c
        val name = when {
            sae && psk -> "WPA2/WPA3"
            sae -> "WPA3"
            "OWE" in c -> "OWE"
            rsn && wpa1 -> "WPA/WPA2"
            rsn -> "WPA2"
            wpa1 -> "WPA"
            "WEP" in c -> "WEP"
            else -> return "Offen"
        }
        val enterprise = "EAP" in c || "802.1X" in c || "SUITE-B" in c
        return if (enterprise) "$name-Enterprise" else name
    }

    /** "WiFi 6" etc. from the generation number. */
    fun standardLabel(gen: Int): String = when (gen) {
        4 -> "WiFi 4 (n)"
        5 -> "WiFi 5 (ac)"
        6 -> "WiFi 6 (ax)"
        7 -> "WiFi 7 (be)"
        else -> "a/b/g"
    }

    /** Lower and upper edge in MHz of the occupied channel (for the channel graph). */
    fun span(ap: WifiAp): Pair<Int, Int> {
        val c = if (ap.centerFreq > 0) ap.centerFreq else ap.frequency
        val w = if (ap.band == Band.GHZ_2_4 && ap.widthMhz <= 20) 22 else ap.widthMhz
        return (c - w / 2) to (c + w / 2)
    }

    /** Channels worth using in a band, best first: (channel, interference score in mW, lower = better). */
    fun recommend(aps: List<WifiAp>, band: Band, skipBssids: Set<String> = emptySet()): List<Pair<Int, Double>> {
        val candidates = when (band) {
            Band.GHZ_2_4 -> listOf(1, 6, 11, 13)
            Band.GHZ_5 -> listOf(36, 40, 44, 48, 52, 56, 60, 64, 100, 104, 108, 112, 116, 120, 124, 128, 132, 136, 140, 149, 153, 157, 161, 165)
            Band.GHZ_6 -> (1..233 step 4).toList()
            else -> emptyList()
        }
        val others = aps.filter { it.band == band && it.bssid !in skipBssids }
        return candidates.map { ch ->
            val f = when (band) { Band.GHZ_2_4 -> 2407 + ch * 5; Band.GHZ_5 -> 5000 + ch * 5; else -> 5950 + ch * 5 }
            val lo = f - (if (band == Band.GHZ_2_4) 11 else 10); val hi = f + (if (band == Band.GHZ_2_4) 11 else 10)
            val score = others.sumOf { ap ->
                val (a0, a1) = span(ap)
                val overlap = (minOf(hi, a1) - maxOf(lo, a0)).coerceAtLeast(0).toDouble() / (hi - lo)
                overlap * Math.pow(10.0, ap.rssi / 10.0)
            }
            ch to score
        }.sortedBy { it.second }
    }
}
