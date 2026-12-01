package app.pocketnetscan.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import javax.net.SocketFactory

/** One network the phone is connected to (WLAN, USB-LAN recognised by Android, mobile, VPN). */
data class NetLink(
    val network: Network?,         // null only in tests/previews
    val kind: Kind,
    val iface: String,             // wlan0, eth0, rmnet0 …
    val ipv4: Long?,
    val prefix: Int,
    val ipv6: List<String>,
    val gateway: Long?,
    val dns: List<String>,
    val domain: String,
    val dhcpServer: Long? = null,  // WLAN only
    val ssid: String = "",         // WLAN only
    val linkMbps: Int = 0,         // WLAN only
    val rssi: Int = 0,             // WLAN only
    val frequency: Int = 0,        // WLAN only
    val mtu: Int = 0,
    val ownPath: NetPath? = null,  // own driver + stack (Phase 4); null = Android network
    val vlan: Int = 0,
    val gateway6: java.net.InetAddress? = null,   // IPv6 default router (usually link-local)
) {
    enum class Kind(val label: String) {
        WIFI("WLAN"), ETHERNET("LAN (USB)"), OWN("LAN (eigener Treiber)"), CELLULAR("Mobilfunk"), VPN("VPN"), OTHER("Andere")
    }

    /** How tools reach this network. */
    val path: NetPath get() = ownPath ?: AndroidPath(network, "${kind.label} ($iface)", iface)

    val subnet: Subnet? get() = ipv4?.let { Subnet.of(it, prefix) }
    val socketFactory: SocketFactory get() = path.socketFactory
    val netInterface: NetworkInterface? get() = try { NetworkInterface.getByName(iface) } catch (_: Exception) { null }
    val id: String get() = iface.ifEmpty { kind.name }
    /** Mobile networks are usually CGNAT; scanning them makes no sense. */
    val scannable: Boolean get() = ipv4 != null && kind != Kind.CELLULAR
}

/** Keeps the list of the phone's networks up to date (also when a USB-LAN adapter is plugged in). */
class Networks(private val ctx: Context) {
    private val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val wifi = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private val _links = MutableStateFlow<List<NetLink>>(emptyList())
    val links: StateFlow<List<NetLink>> = _links

    private var registered = false
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refresh()
        override fun onLost(network: Network) = refresh()
        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = refresh()
        override fun onCapabilitiesChanged(network: Network, nc: NetworkCapabilities) = refresh()
    }

    fun start() {
        if (!registered) {
            // a request without capabilities matches every network, not only the default one
            val req = NetworkRequest.Builder()
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            try { cm.registerNetworkCallback(req, callback); registered = true } catch (_: Exception) {}
        }
        refresh()
    }

    @Suppress("DEPRECATION")
    fun refresh() {
        val list = cm.allNetworks.mapNotNull { n ->
            val lp = cm.getLinkProperties(n) ?: return@mapNotNull null
            val nc = cm.getNetworkCapabilities(n)
            val kind = when {
                nc == null -> NetLink.Kind.OTHER
                nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> NetLink.Kind.VPN
                nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetLink.Kind.WIFI
                nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetLink.Kind.ETHERNET
                nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetLink.Kind.CELLULAR
                else -> NetLink.Kind.OTHER
            }
            val v4 = lp.linkAddresses.firstOrNull { it.address is Inet4Address }
            val gw = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.let { Ipv4.of(it) }
            var link = NetLink(
                network = n, kind = kind, iface = lp.interfaceName ?: "",
                ipv4 = v4?.address?.let { Ipv4.of(it) }, prefix = v4?.prefixLength ?: 0,
                ipv6 = lp.linkAddresses.filter { it.address is Inet6Address }.map { "${it.address.hostAddress?.substringBefore('%')}/${it.prefixLength}" },
                gateway = gw?.takeIf { it != 0L },
                gateway6 = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet6Address }?.gateway,
                dns = lp.dnsServers.mapNotNull { it.hostAddress?.substringBefore('%') },
                domain = lp.domains ?: "",
                mtu = if (android.os.Build.VERSION.SDK_INT >= 29) lp.mtu else 0,
            )
            if (kind == NetLink.Kind.WIFI) {
                val wi = wifi.connectionInfo
                val dhcp = wifi.dhcpInfo?.serverAddress ?: 0
                link = link.copy(
                    ssid = wi?.ssid?.removeSurrounding("\"")?.takeIf { it != "<unknown ssid>" } ?: "",
                    linkMbps = wi?.linkSpeed ?: 0, rssi = wi?.rssi ?: 0, frequency = wi?.frequency ?: 0,
                    // dhcpInfo is little-endian
                    dhcpServer = if (dhcp != 0) Integer.reverseBytes(dhcp).toLong() and 0xFFFFFFFFL else null,
                )
            }
            link
        }.sortedBy { it.kind.ordinal }
        _links.value = list
    }
}

/** Tools over an Android network (or the default one when [network] is null). */
class AndroidPath(private val network: Network?, override val label: String, iface: String = "") : NetPath {
    override val socketFactory: SocketFactory get() = network?.socketFactory ?: SocketFactory.getDefault()
    override val udp: UdpFactory = DatagramUdp { s -> network?.bindSocket(s) }
    private val icmp = IcmpProber(network, iface)
    override val prober: Prober = icmp
    override val prober6: IcmpProber = icmp

    private fun all(name: String): List<java.net.InetAddress> =
        try { (network?.getAllByName(name) ?: java.net.InetAddress.getAllByName(name)).toList() } catch (_: Exception) { emptyList() }

    override suspend fun resolve(name: String): java.net.InetAddress? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        Ipv4.parse(name.trim())?.let { return@withContext Ipv4.toInet(it) }
        V6.parse(name)?.let { return@withContext it }
        val a = all(name.trim())
        a.firstOrNull { it is Inet4Address } ?: a.firstOrNull { it is Inet6Address }   // IPv6-only hosts too
    }

    override suspend fun resolve6(name: String): Inet6Address? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        V6.parse(name) ?: all(name.trim()).firstOrNull { it is Inet6Address } as? Inet6Address
    }
}
