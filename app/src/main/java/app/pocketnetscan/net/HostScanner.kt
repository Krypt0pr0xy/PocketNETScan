package app.pocketnetscan.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import javax.net.SocketFactory
import kotlin.coroutines.coroutineContext

/**
 * Dispatcher for blocking socket calls (connect, ping, reverse DNS). Dispatchers.IO alone has only
 * 64 threads: a /24 scan starts ~900 connects at once, most of them waiting for a timeout, so they
 * queued up and a scan took minutes. This elastic view of IO allows 512 blocking calls at a time.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
val NetIo: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO.limitedParallelism(512)

/** How a host was found. */
enum class FoundBy(val label: String) {
    PING("Ping (ICMP)"), TCP("TCP"), ARP("ARP-Tabelle"), NETBIOS("NetBIOS"), MDNS("mDNS/Bonjour"), SSDP("SSDP/UPnP"), SNMP("SNMP")
}

/** Device found in the network, with everything the discovery protocols reported about it. */
data class Host(
    val ip: Long,
    val millis: Long,
    val foundBy: FoundBy,
    val probePort: Int = 0,      // port that answered (TCP), 0 = ping
    val name: String = "",       // reverse DNS
    val mac: String = "",        // from the ARP table or NetBIOS
    val vendor: String = "",     // manufacturer of the MAC (IEEE list) or from UPnP
    val netbios: String = "",    // Windows/Samba computer name
    val workgroup: String = "",
    val mdns: String = "",       // Bonjour name (xyz.local)
    val upnpName: String = "",   // UPnP friendlyName
    val upnpModel: String = "",  // UPnP manufacturer + model
    val server: String = "",     // SSDP SERVER header (OS / UPnP stack)
    val services: List<MdnsService> = emptyList(),  // mDNS/DNS-SD
    val snmpName: String = "",
    val snmpDescr: String = "",
    val snmpLocation: String = "",
    val type: DeviceType = DeviceType.UNKNOWN,
    val openPorts: List<Int> = emptyList(),  // open TCP ports: quick check after the scan, plus port scans of this device
) {
    val address: String get() = Ipv4.format(ip)
    val randomMac: Boolean get() = mac.isNotEmpty() && Mac.isRandom(mac)

    /** Best name to show: Bonjour, NetBIOS, UPnP, then reverse DNS. */
    val displayName: String get() = mdns.removeSuffix(".local").takeIf { !GENERIC_NAME.matches(it) }.orEmpty().ifEmpty { castName }
        .ifEmpty { mdns.removeSuffix(".local") }.ifEmpty { netbios }.ifEmpty { upnpName }.ifEmpty { snmpName }
        .ifEmpty { services.firstOrNull { it.type != "_device-info._tcp" }?.instance ?: "" }.ifEmpty { name }

    private val cast: MdnsService? get() = services.firstOrNull { it.type == "_googlecast._tcp" }
    /** Chromecast / Google TV: name set by the user ("Wohnzimmer TV") and model ("Chromecast", "M387_QL"). */
    val castName: String get() = cast?.txt?.get("fn") ?: ""
    val castModel: String get() = cast?.txt?.get("md") ?: ""

    /** Apple model from mDNS device-info ("MacBookPro18,3"), else "". */
    val appleModel: String get() = services.firstOrNull { it.type == "_device-info._tcp" }?.txt?.get("model")
        ?.takeIf { !it.startsWith("MacSamba") && !it.startsWith("TimeCapsule") }
        ?: services.firstOrNull { it.type == "_airplay._tcp" || it.type == "_raop._tcp" }?.txt?.let { it["model"] ?: it["am"] }
            ?.takeIf { APPLE_MODEL.containsMatchIn(it) } ?: ""

    /** Apple computer, phone or tablet (not just something that speaks AirPlay, like a TV or speaker). */
    val isApple: Boolean get() = appleModel.isNotEmpty() || "_companion-link._tcp" in services.map { it.type } ||
        APPLE_NAME.containsMatchIn("$mdns $netbios $name") || vendor.lowercase().startsWith("apple")

    val isSynology: Boolean get() = "synology" in "$vendor $upnpModel $upnpName $server".lowercase() || "_synology" in services.joinToString { it.type }

    companion object {
        /** Host names that say nothing ("Android-3", "android-4f2a…", "ESP_12AB34"). */
        private val GENERIC_NAME = Regex("(?i)(android|esp|localhost)[-_]?[0-9a-f]*")
        private val APPLE_MODEL = Regex("^(Mac|MacBook|iMac|Macmini|MacPro|iPhone|iPad|iPod|AppleTV|AudioAccessory)", RegexOption.IGNORE_CASE)
        private val APPLE_NAME = Regex("(macbook|imac|mac-?mini|mac-?pro|mac-?studio|iphone|ipad)", RegexOption.IGNORE_CASE)
    }

    /** Every source that knows this host. */
    val sources: List<FoundBy> get() = buildList {
        add(foundBy)
        if (mac.isNotEmpty() && foundBy != FoundBy.ARP && netbios.isEmpty()) add(FoundBy.ARP)
        if (netbios.isNotEmpty() && foundBy != FoundBy.NETBIOS) add(FoundBy.NETBIOS)
        if (mdns.isNotEmpty() && foundBy != FoundBy.MDNS) add(FoundBy.MDNS)
        if ((upnpName.isNotEmpty() || server.isNotEmpty()) && foundBy != FoundBy.SSDP) add(FoundBy.SSDP)
        if (services.isNotEmpty() && mdns.isEmpty() && foundBy != FoundBy.MDNS) add(FoundBy.MDNS)
        if ((snmpName.isNotEmpty() || snmpDescr.isNotEmpty()) && foundBy != FoundBy.SNMP) add(FoundBy.SNMP)
    }.distinct()
}

/** Results of the discovery protocols for one scan, merged into the host list. */
data class Discovered(
    val arp: Map<Long, String>? = null,               // null = table not readable on this phone
    val netbios: Map<Long, NetBios.Info> = emptyMap(),
    val mdns: Map<Long, String> = emptyMap(),
    val ssdp: Map<Long, Ssdp.Answer> = emptyMap(),
    val upnp: Map<Long, Ssdp.Device> = emptyMap(),
    val services: Map<Long, List<MdnsService>> = emptyMap(),
    val snmp: Map<Long, Snmp.SystemInfo> = emptyMap(),
    val gateway: Long? = null,
) {
    /**
     * Adds names/MACs to known hosts and adds hosts that only answered a discovery protocol
     * (no ping, no open/closed probe port). Only addresses inside [range] are added.
     */
    fun merge(hosts: List<Host>, range: HostRange, oui: Oui): List<Host> {
        val byIp = LinkedHashMap<Long, Host>()
        hosts.forEach { byIp[it.ip] = it }
        fun add(ip: Long, by: FoundBy) {
            if (ip !in byIp && ip >= range.first && ip <= range.last) byIp[ip] = Host(ip, 0, by)
        }
        netbios.keys.forEach { add(it, FoundBy.NETBIOS) }
        mdns.keys.forEach { add(it, FoundBy.MDNS) }
        ssdp.keys.forEach { add(it, FoundBy.SSDP) }
        services.keys.forEach { add(it, FoundBy.MDNS) }
        snmp.keys.forEach { add(it, FoundBy.SNMP) }
        arp?.keys?.forEach { add(it, FoundBy.ARP) }
        return byIp.values.map { h ->
            val nb = netbios[h.ip]
            val mac = arp?.get(h.ip) ?: nb?.mac?.takeIf { it.isNotEmpty() } ?: h.mac
            val dev = upnp[h.ip]
            h.copy(
                mac = mac,
                vendor = oui.vendor(mac).ifEmpty { dev?.manufacturer ?: "" }.ifEmpty { h.vendor },
                netbios = nb?.name ?: h.netbios,
                workgroup = nb?.group ?: h.workgroup,
                mdns = mdns[h.ip] ?: h.mdns,
                upnpName = dev?.friendlyName ?: h.upnpName,
                upnpModel = dev?.let { listOf(it.manufacturer, it.model).filter { s -> s.isNotEmpty() }.joinToString(" ") } ?: h.upnpModel,
                server = ssdp[h.ip]?.server ?: h.server,
                services = services[h.ip] ?: h.services,
                snmpName = snmp[h.ip]?.name ?: h.snmpName,
                snmpDescr = snmp[h.ip]?.descr ?: h.snmpDescr,
                snmpLocation = snmp[h.ip]?.location ?: h.snmpLocation,
            ).let { it.copy(type = DeviceType.guess(it, it.ip == gateway)) }
        }.sortedBy { it.ip }
    }
}

/**
 * Finds active hosts in a range without root: ICMP echo (Android allows unprivileged ping
 * sockets, used by InetAddress.isReachable) and in parallel TCP connects to typical ports —
 * "connection refused" also proves that a host exists.
 */
class HostScanner(
    private val factory: SocketFactory = SocketFactory.getDefault(),
    private val prober: Prober? = null,          // ICMP of the chosen path; null = InetAddress.isReachable
    private val iface: NetworkInterface? = null,
    private val timeoutMs: Int = 700,
    private val parallel: Int = 64,
    private val probePorts: List<Int> = Ports.probe,
    private val usePing: Boolean = true,
) {
    suspend fun scan(
        range: HostRange,
        onProgress: (done: Long, found: Host?) -> Unit = { _, _ -> },
    ): List<Host> = coroutineScope {
        val sem = Semaphore(parallel)
        var done = 0L
        val lock = Any()
        range.hosts().toList().map { ip ->
            async(NetIo) {
                sem.withPermit {
                    coroutineContext.ensureActive()
                    val h = probe(ip)
                    synchronized(lock) { done++; onProgress(done, h) }
                    h
                }
            }
        }.awaitAll().filterNotNull()
    }

    /** Returns the host if any probe answers; the first answer wins. */
    suspend fun probe(ip: Long): Host? = coroutineScope {
        val addr = Ipv4.toInet(ip)
        val t0 = System.nanoTime()
        val tries = buildList {
            if (usePing) add(async(NetIo) { if (ping(addr)) Host(ip, ms(t0), FoundBy.PING) else null })
            for (p in probePorts) add(async(NetIo) { if (tcp(addr, p)) Host(ip, ms(t0), FoundBy.TCP, p) else null })
        }
        val first = withTimeoutOrNull(timeoutMs + 300L) {
            var pending = tries
            var hit: Host? = null
            while (hit == null && pending.isNotEmpty()) {
                val (res, d) = select { pending.forEach { d -> d.onAwait { it to d } } }
                hit = res
                pending = pending - d
            }
            hit
        }
        tries.forEach { it.cancel() }
        first
    }

    private fun ms(t0: Long) = (System.nanoTime() - t0) / 1_000_000

    private suspend fun ping(a: InetAddress): Boolean = try {
        if (prober != null) prober.probe(Ipv4.of(a)!!, 0, 56, false, timeoutMs).status == IcmpResult.Status.OK
        else if (iface != null) a.isReachable(iface, 0, timeoutMs) else a.isReachable(timeoutMs)
    } catch (_: IOException) {
        false
    }

    private suspend fun tcp(a: InetAddress, port: Int): Boolean = withContext(NetIo) {
        val s = factory.createSocket()
        try {
            s.connect(InetSocketAddress(a, port), timeoutMs)
            true
        } catch (e: ConnectException) {
            e.message?.contains("refused", ignoreCase = true) == true
        } catch (_: SocketTimeoutException) {
            false
        } catch (_: IOException) {
            false
        } finally {
            try { s.close() } catch (_: IOException) {}
        }
    }

    companion object {
        /** Reverse DNS name, "" if none (PTR lookups can be slow, so they are limited). */
        suspend fun reverseName(ip: Long, timeoutMs: Long = 1500): String {
            // the lookup blocks and cannot be interrupted: run it detached, wait only timeoutMs
            val lookup = dnsScope.async {
                val a = Ipv4.toInet(ip)
                val n = a.canonicalHostName
                if (n == a.hostAddress) "" else n
            }
            return withTimeoutOrNull(timeoutMs) { lookup.await() } ?: ""
        }

        /** Reverse DNS name of an address text (IPv4 or IPv6), "" if none. */
        suspend fun reverseName(address: String, timeoutMs: Long = 1500): String {
            Ipv4.parse(address)?.let { return reverseName(it, timeoutMs) }
            val a = V6.parse(address) ?: return ""
            val lookup = dnsScope.async { val n = a.canonicalHostName; if (n.substringBefore('%') == address || ':' in n) "" else n }
            return withTimeoutOrNull(timeoutMs) { lookup.await() } ?: ""
        }

        private val dnsScope = kotlinx.coroutines.CoroutineScope(NetIo + kotlinx.coroutines.SupervisorJob())
    }
}
