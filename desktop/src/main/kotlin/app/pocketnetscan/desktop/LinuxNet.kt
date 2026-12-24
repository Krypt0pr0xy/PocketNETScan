package app.pocketnetscan.desktop

import app.pocketnetscan.net.DatagramUdp
import app.pocketnetscan.net.IcmpResult
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.Native
import app.pocketnetscan.net.NetPath
import app.pocketnetscan.net.Prober
import app.pocketnetscan.net.Prober6
import app.pocketnetscan.net.Subnet
import app.pocketnetscan.net.Sweeper6
import app.pocketnetscan.net.UdpFactory
import app.pocketnetscan.net.WifiAp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory

/** One network interface of the PC with what Linux knows about it. */
data class Iface(
    val name: String, val kind: Kind, val mac: String, val ipv4: Long?, val prefix: Int, val ipv6: List<String>,
    val gateway: Long?, val gateway6: String, val dns: List<String>, val up: Boolean, val mtu: Int, val speedMbps: Int,
    val ssid: String = "", val signal: Int = 0, val freq: Int = 0, val bitrate: String = "", val driver: String = "",
) {
    enum class Kind(val label: String) { WIFI("WLAN"), ETHERNET("LAN"), VPN("VPN"), OTHER("Andere") }
    val subnet: Subnet? get() = ipv4?.let { Subnet.of(it, prefix) }
    val title: String get() = "${app.pocketnetscan.tr(kind.label)} ($name)" + if (ssid.isNotEmpty()) " · $ssid" else ""
}

/** Runs a command, returns stdout ("" if it is missing or fails). */
fun sh(vararg cmd: String, timeoutS: Long = 8): String = try {
    val p = ProcessBuilder(*cmd).redirectErrorStream(false).redirectError(ProcessBuilder.Redirect.DISCARD).start()
    val out = p.inputStream.bufferedReader().readText()
    if (!p.waitFor(timeoutS, TimeUnit.SECONDS)) { p.destroyForcibly(); "" } else out
} catch (_: Exception) { "" }

fun has(cmd: String): Boolean = System.getenv("PATH").orEmpty().split(':').any { File(it, cmd).canExecute() }

object LinuxNet {
    /** Default gateways per interface from /proc/net/route (IPv4) and `ip -6 route` (IPv6). */
    private fun gateways(): Map<String, Long> {
        val m = HashMap<String, Long>()
        try {
            File("/proc/net/route").readLines().drop(1).forEach { l ->
                val f = l.trim().split(Regex("\\s+"))
                if (f.size > 3 && f[1] == "00000000" && f[2] != "00000000") {
                    val g = f[2].toLong(16)   // little endian
                    val ip = ((g and 0xFF) shl 24) or (((g shr 8) and 0xFF) shl 16) or (((g shr 16) and 0xFF) shl 8) or ((g shr 24) and 0xFF)
                    m.putIfAbsent(f[0], ip)
                }
            }
        } catch (_: Exception) {}
        return m
    }

    private fun gateways6(): Map<String, String> {
        val m = HashMap<String, String>()
        for (l in sh("ip", "-6", "route", "show", "default").lines()) {
            val via = Regex("via (\\S+)").find(l)?.groupValues?.get(1) ?: continue
            val dev = Regex("dev (\\S+)").find(l)?.groupValues?.get(1) ?: continue
            m.putIfAbsent(dev, via)
        }
        return m
    }

    /** DNS servers per interface (systemd-resolved), else /etc/resolv.conf for all. */
    private fun dns(): Pair<Map<String, List<String>>, List<String>> {
        val per = HashMap<String, List<String>>()
        if (has("resolvectl")) {
            for (l in sh("resolvectl", "dns").lines()) {
                val m = Regex("Link \\d+ \\(([^)]+)\\):\\s*(.*)").find(l) ?: continue
                val list = m.groupValues[2].split(' ').filter { it.isNotBlank() }
                if (list.isNotEmpty()) per[m.groupValues[1]] = list
            }
        }
        val global = try { File("/etc/resolv.conf").readLines().filter { it.startsWith("nameserver") }.map { it.substringAfter("nameserver").trim() } } catch (_: Exception) { emptyList() }
        // 127.0.0.53 is the local resolver: the real servers come from resolvectl
        return per to global
    }

    private fun read(path: String) = try { File(path).readText().trim() } catch (_: Exception) { "" }

    /** WLAN details of the connected network: SSID, signal, frequency (iw), else nmcli. */
    private fun wifiLink(name: String): Triple<String, Int, Int> {
        if (has("iw")) {
            val t = sh("iw", "dev", name, "link")
            if ("Connected" in t) {
                val ssid = Regex("SSID: (.*)").find(t)?.groupValues?.get(1)?.trim() ?: ""
                val sig = Regex("signal: (-?\\d+)").find(t)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val freq = Regex("freq: (\\d+)").find(t)?.groupValues?.get(1)?.toDouble()?.toInt() ?: 0
                return Triple(ssid, sig, freq)
            }
        }
        val cur = Wifi.scan(rescan = false).firstOrNull { it.connected } ?: return Triple("", 0, 0)
        return Triple(cur.ssid, cur.rssi, cur.frequency)
    }

    fun interfaces(): List<Iface> {
        val gw = gateways(); val gw6 = gateways6(); val (dnsPer, dnsAll) = dns()
        val out = ArrayList<Iface>()
        val all = try { NetworkInterface.getNetworkInterfaces()?.toList() ?: emptyList() } catch (_: Exception) { emptyList() }
        for (ni in all) {
            if (ni.isLoopback) continue
            val name = ni.name
            if (name.startsWith("docker") || name.startsWith("br-") || name.startsWith("veth") || name.startsWith("virbr")) continue
            val sys = "/sys/class/net/$name"
            val wifi = File("$sys/wireless").exists() || File("$sys/phy80211").exists()
            val vpn = name.startsWith("tun") || name.startsWith("wg") || name.startsWith("tap") || name.startsWith("ppp") || name.startsWith("tailscale")
            val virt = File("/sys/devices/virtual/net/$name").exists()
            val kind = when { wifi -> Iface.Kind.WIFI; vpn -> Iface.Kind.VPN; File("$sys/device").exists() || (!virt && ni.hardwareAddress != null) || Regex("(eth|en[opsx])\\w*").matches(name) -> Iface.Kind.ETHERNET; else -> Iface.Kind.OTHER }
            val v4 = ni.interfaceAddresses.firstOrNull { it.address is Inet4Address }
            val v6 = ni.interfaceAddresses.filter { it.address is Inet6Address }.map { (it.address.hostAddress ?: "").substringBefore('%') + "/" + it.networkPrefixLength }
            val mac = ni.hardwareAddress?.joinToString(":") { "%02x".format(it) } ?: ""
            val (ssid, sig, freq) = if (wifi) wifiLink(name) else Triple("", 0, 0)
            val dns = dnsPer[name] ?: dnsAll.filter { it != "127.0.0.53" }.ifEmpty { dnsAll }
            out += Iface(name, kind, mac, v4?.address?.let { Ipv4.of(it) }, v4?.networkPrefixLength?.toInt() ?: 0, v6,
                gw[name], gw6[name] ?: "", dns, ni.isUp, ni.mtu, read("$sys/speed").toIntOrNull()?.takeIf { it > 0 } ?: 0,
                ssid, sig, freq, driver = File("$sys/device/driver").let { f -> if (!f.exists()) "" else try { f.canonicalFile.name } catch (_: Exception) { "" } })
        }
        // the interface with the default route first, then wired before wireless
        return out.sortedWith(compareBy({ it.gateway == null }, { it.ipv4 == null }, { it.kind.ordinal }))
    }
}

/** WLAN scan through NetworkManager (nmcli), fallback `iw scan` (needs root). */
object Wifi {
    private fun caps(sec: String): String {
        val s = sec.uppercase()
        return when {
            s.isBlank() || s == "--" -> "[ESS]"
            "802.1X" in s && "WPA3" in s -> "[RSN-EAP-SUITE-B-192-GCMP-256][ESS]"
            "802.1X" in s -> "[WPA2-EAP-CCMP][RSN-EAP-CCMP][ESS]"
            "OWE" in s -> "[RSN-OWE-CCMP][ESS]"
            "WPA3" in s && "WPA2" in s -> "[RSN-PSK+SAE-CCMP][ESS]"
            "WPA3" in s -> "[RSN-SAE-CCMP][ESS]"
            "WPA2" in s && "WPA1" in s -> "[WPA-PSK-CCMP+TKIP][RSN-PSK-CCMP+TKIP][ESS]"
            "WPA2" in s -> "[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]"
            "WPA1" in s || "WPA" in s -> "[WPA-PSK-TKIP][ESS]"
            "WEP" in s -> "[WEP][ESS]"
            else -> "[ESS]"
        }
    }

    /** Splits a `nmcli -t` line (fields separated by ':', '\:' escaped). */
    fun fields(l: String): List<String> {
        val out = ArrayList<String>(); val sb = StringBuilder(); var esc = false
        for (c in l) { if (esc) { sb.append(c); esc = false } else if (c == '\\') esc = true else if (c == ':') { out += sb.toString(); sb.clear() } else sb.append(c) }
        out += sb.toString(); return out
    }

    /** Parses `nmcli -t -f IN-USE,BSSID,SSID,FREQ,SIGNAL,SECURITY dev wifi list`. */
    fun parseNmcli(text: String): List<WifiAp> = text.lines().mapNotNull { l ->
        val f = fields(l)
        if (f.size < 6) return@mapNotNull null
        val freq = f[3].filter { it.isDigit() }.toIntOrNull() ?: return@mapNotNull null
        val signal = f[4].toIntOrNull() ?: 0
        WifiAp(f[2], f[1].lowercase(), signal / 2 - 100, freq, 0, 20, caps(f[5]), 0, connected = f[0].trim() == "*")
    }

    fun available(): Boolean = has("nmcli")

    fun scan(rescan: Boolean = true): List<WifiAp> {
        if (!has("nmcli")) return emptyList()
        val t = sh("nmcli", "-t", "-f", "IN-USE,BSSID,SSID,FREQ,SIGNAL,SECURITY", "dev", "wifi", "list", "--rescan", if (rescan) "yes" else "no", timeoutS = 20)
        return parseNmcli(t).sortedByDescending { it.rssi }
    }
}

/** ICMP over Linux ping sockets (the C code of the Android app), fallback the `ping` command. */
class LinuxProber : Prober, Prober6, Sweeper6 {
    private val nativeOk: Boolean = Native.loaded && try {
        Native.icmpProbe(0x7F000001, 0, 8, false, 300, 1, 0, false)[0] != IcmpResult.Status.ERROR.ordinal
    } catch (_: Throwable) { false }

    override suspend fun probe(dst: Long, ttl: Int, payload: Int, df: Boolean, timeoutMs: Int): IcmpResult = withContext(Dispatchers.IO) {
        if (nativeOk) IcmpResult.of(Native.icmpProbe(dst.toInt(), ttl, payload, df, timeoutMs, seq.incrementAndGet() and 0xFFFF, 0, false))
        else pingCmd(Ipv4.format(dst), ttl, payload, timeoutMs)
    }

    override suspend fun probe6(dst: Inet6Address, hops: Int, payload: Int, df: Boolean, timeoutMs: Int): IcmpResult = withContext(Dispatchers.IO) {
        if (!nativeOk) return@withContext pingCmd6(dst, hops, payload, timeoutMs)
        Native.icmpProbe6(dst.address, dst.scopeId, hops, payload, df, timeoutMs, seq.incrementAndGet() and 0xFFFF, 0, false)
            ?.let { IcmpResult.of6(it) } ?: IcmpResult(IcmpResult.Status.ERROR, code = -2)
    }

    override suspend fun sweep6(group: Inet6Address, timeoutMs: Int): List<Pair<Inet6Address, Double>> = withContext(Dispatchers.IO) {
        if (!nativeOk) return@withContext emptyList()
        // link-local multicast needs the interface: try each one with IPv6
        val out = ArrayList<Pair<Inet6Address, Double>>()
        val ifs = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && it.inetAddresses.toList().any { a -> a is Inet6Address } }
        for (ni in ifs) {
            val raw = Native.icmpSweep6(group.address, ni.index, timeoutMs, 0, false) ?: continue
            for (i in 0 until raw.size / 20) {
                val a = InetAddress.getByAddress(raw.copyOfRange(i * 20, i * 20 + 16)) as Inet6Address
                val us = (0 until 4).fold(0) { acc, k -> (acc shl 8) or (raw[i * 20 + 16 + k].toInt() and 255) }
                out += a to us / 1000.0
            }
        }
        out
    }

    /** `ping -c1 -W -t` (iputils): reply, TTL exceeded from a router, or timeout. */
    private fun pingCmd(ip: String, ttl: Int, payload: Int, timeoutMs: Int): IcmpResult {
        val args = arrayListOf("ping", "-n", "-c", "1", "-W", "${(timeoutMs + 999) / 1000}", "-s", "$payload")
        if (ttl > 0) args += listOf("-t", "$ttl")
        val t = sh(*args.toTypedArray(), ip, timeoutS = (timeoutMs / 1000L) + 3)
        Regex("time[=<]([\\d.]+) ms").find(t)?.let { m ->
            val ttlR = Regex("ttl=(\\d+)").find(t)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            return IcmpResult(IcmpResult.Status.OK, (m.groupValues[1].toDouble() * 1000).toInt(), Ipv4.parse(ip) ?: 0, ttl = ttlR)
        }
        Regex("From ([\\d.]+).*Time to live exceeded").find(t)?.let { m ->
            return IcmpResult(IcmpResult.Status.TTL_EXCEEDED, 0, Ipv4.parse(m.groupValues[1]) ?: 0)
        }
        return IcmpResult(IcmpResult.Status.TIMEOUT)
    }

    /** The same for IPv6 (`ping -6`); replies and errors carry the address before ": icmp_seq". */
    private fun pingCmd6(dst: Inet6Address, hops: Int, payload: Int, timeoutMs: Int): IcmpResult {
        val args = arrayListOf("ping", "-6", "-n", "-c", "1", "-W", "${(timeoutMs + 999) / 1000}", "-s", "$payload")
        if (hops > 0) args += listOf("-t", "$hops")
        val t = sh(*args.toTypedArray(), dst.hostAddress ?: "", timeoutS = (timeoutMs / 1000L) + 3)
        return parsePing6(t)
    }

    val usesPingSocket: Boolean get() = nativeOk

    companion object {
        private val seq = AtomicInteger((System.nanoTime() and 0x7FFF).toInt())

        fun parsePing6(t: String): IcmpResult {
            fun addr(s: String) = s.substringBefore('%').removeSuffix(":")
            Regex("bytes from (\\S+?):? icmp_seq=\\d+ (?:ttl|hlim)=(\\d+) time[=<]([\\d.]+) ms").find(t)?.let { m ->
                return IcmpResult(IcmpResult.Status.OK, (m.groupValues[3].toDouble() * 1000).toInt(), ttl = m.groupValues[2].toInt(), from6 = addr(m.groupValues[1]))
            }
            Regex("From (\\S+?):? icmp_seq=\\d+ (.*)").find(t)?.let { m ->
                val st = if ("Hop limit" in m.groupValues[2] || "Time exceeded" in m.groupValues[2]) IcmpResult.Status.TTL_EXCEEDED else IcmpResult.Status.UNREACH
                return IcmpResult(st, from6 = addr(m.groupValues[1]))
            }
            return IcmpResult(IcmpResult.Status.TIMEOUT)
        }
    }
}

/** Network path of the PC: the system's routing decides the interface. */
object LinuxPath : NetPath {
    override val label = "Linux"
    override val socketFactory: SocketFactory = SocketFactory.getDefault()
    override val udp: UdpFactory = DatagramUdp.DEFAULT
    val icmp = LinuxProber()
    override val prober: Prober = icmp
    override val prober6: Prober6 = icmp
    override suspend fun resolve(name: String): InetAddress? = withContext(Dispatchers.IO) {
        try { InetAddress.getAllByName(name.trim()).let { a -> a.firstOrNull { it is Inet4Address } ?: a.firstOrNull() } } catch (_: Exception) { null }
    }
    override suspend fun resolve6(name: String): Inet6Address? = withContext(Dispatchers.IO) {
        app.pocketnetscan.net.V6.parse(name) ?: try { InetAddress.getAllByName(name.trim()).firstOrNull { it is Inet6Address } as? Inet6Address } catch (_: Exception) { null }
    }
    override fun neighbours(): Map<Long, String>? = app.pocketnetscan.net.Neighbors.read()
    override suspend fun macOf(ip: Long): String? = withContext(Dispatchers.IO) { app.pocketnetscan.net.Neighbors.read()?.get(ip) }
}
