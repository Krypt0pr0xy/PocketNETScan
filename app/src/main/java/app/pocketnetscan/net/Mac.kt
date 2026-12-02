package app.pocketnetscan.net

import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

/** MAC address helpers: formatting, vendor lookup (OUI) and random/private address detection. */
object Mac {
    /** "AA-BB-CC-DD-EE-FF", "aabb.ccdd.eeff" … → "aa:bb:cc:dd:ee:ff"; null if not a MAC. */
    fun normalize(s: String): String? {
        val hex = s.filter { it.isLetterOrDigit() }.lowercase()
        if (hex.length != 12 || hex.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
        return hex.chunked(2).joinToString(":")
    }

    fun of(bytes: ByteArray, off: Int = 0): String = (0 until 6).joinToString(":") { "%02x".format(bytes[off + it].toInt() and 255) }

    fun isZero(mac: String) = mac.all { it == '0' || it == ':' }

    /**
     * Locally administered address (bit 1 of the first byte): phones, tablets and laptops use
     * random "private" MACs in WLANs, which belong to no manufacturer.
     */
    fun isRandom(mac: String): Boolean = (mac.take(2).toIntOrNull(16) ?: 0) and 0x02 != 0
}

/** Manufacturer of a MAC address from the built-in IEEE list (assets/oui.txt.gz, scripts/update_oui.py). */
class Oui private constructor(private val map: Map<Int, String>) {
    fun vendor(mac: String): String {
        val n = Mac.normalize(mac) ?: return ""
        if (Mac.isRandom(n)) return ""
        return map[n.replace(":", "").take(6).toInt(16)] ?: ""
    }

    /**
     * Manufacturer, also for locally administered addresses that access points derive from their
     * real MAC (extra SSIDs): then the bit is cleared and the result marked as a guess.
     */
    fun vendorGuess(mac: String): Pair<String, Boolean> {
        val n = Mac.normalize(mac) ?: return "" to false
        vendor(n).takeIf { it.isNotEmpty() }?.let { return it to false }
        if (!Mac.isRandom(n)) return "" to false
        val first = n.take(2).toInt(16) and 0x02.inv()
        return (map[("%02x".format(first) + n.substring(3, 5) + n.substring(6, 8)).toInt(16)] ?: "") to true
    }

    val size: Int get() = map.size

    companion object {
        fun load(gz: InputStream): Oui {
            val m = HashMap<Int, String>(48_000)
            BufferedReader(InputStreamReader(GZIPInputStream(gz), Charsets.UTF_8)).useLines { lines ->
                for (l in lines) {
                    val tab = l.indexOf('\t')
                    if (tab == 6) m[l.substring(0, 6).toInt(16)] = l.substring(7)
                }
            }
            return Oui(m)
        }

        val EMPTY = Oui(emptyMap())
    }
}

/**
 * The kernel's neighbour (ARP) table. Android 10+ blocks it for normal apps on most devices;
 * some manufacturers still allow one of the two ways. Returns null if both are blocked.
 */
object Neighbors {
    fun read(): Map<Long, String>? {
        val proc = try { java.io.File("/proc/net/arp").readText() } catch (_: Exception) { null }
        parseProcArp(proc ?: "").takeIf { it.isNotEmpty() }?.let { return it }
        val ip = try {
            val p = ProcessBuilder("ip", "-4", "neigh", "show").redirectErrorStream(true).start()
            // wait first (the table is small and fits the pipe), so a hanging command cannot block the scan
            if (!p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)) { p.destroy(); "" }
            else p.inputStream.bufferedReader().readText()
        } catch (_: Exception) { "" }
        return parseIpNeigh(ip).takeIf { it.isNotEmpty() }
    }

    /** /proc/net/arp: "IP  HW-type  Flags  HW-address  Mask  Device"; flags 0x0 = incomplete. */
    fun parseProcArp(text: String): Map<Long, String> = text.lineSequence().drop(1).mapNotNull { line ->
        val f = line.trim().split(Regex("\\s+"))
        if (f.size < 4 || f[2] == "0x0") return@mapNotNull null
        val ip = Ipv4.parse(f[0]) ?: return@mapNotNull null
        val mac = Mac.normalize(f[3])?.takeIf { !Mac.isZero(it) } ?: return@mapNotNull null
        ip to mac
    }.toMap()

    /** "192.168.1.1 dev wlan0 lladdr aa:bb:cc:dd:ee:ff REACHABLE" */
    fun parseIpNeigh(text: String): Map<Long, String> = text.lineSequence().mapNotNull { line ->
        val f = line.trim().split(Regex("\\s+"))
        val i = f.indexOf("lladdr")
        if (i < 0 || i + 1 >= f.size || f.last() == "FAILED" || f.last() == "INCOMPLETE") return@mapNotNull null
        val ip = Ipv4.parse(f[0]) ?: return@mapNotNull null
        val mac = Mac.normalize(f[i + 1])?.takeIf { !Mac.isZero(it) } ?: return@mapNotNull null
        ip to mac
    }.toMap()
}
