package app.pocketnetscan.stack

import app.pocketnetscan.net.Dns
import app.pocketnetscan.net.IcmpResult
import app.pocketnetscan.net.NetPath
import app.pocketnetscan.net.Prober
import app.pocketnetscan.net.Prober6
import app.pocketnetscan.net.Sweeper6
import app.pocketnetscan.net.V6
import java.net.Inet6Address
import app.pocketnetscan.net.UdpFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import javax.net.SocketFactory

/** Link state as the driver reports it. */
data class LinkStatus(val up: Boolean, val mbps: Int = 0, val fullDuplex: Boolean = true)

/** Link state of a [FrameLink] that knows it (USB drivers). */
interface LinkInfo { fun linkStatus(): LinkStatus? }

/** Tools over the own stack. */
class StackPath(private val stack: NetStack, override val label: String) : NetPath {
    override fun neighbours(): Map<Long, String> = stack.arpTable()
    override suspend fun macOf(ip: Long): String? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        stack.resolve(ip)?.joinToString(":") { "%02x".format(it) }
    }
    /** Blocking DNS over the stack (used inside sockets that resolve host names). */
    fun resolveBlocking(name: String, type: Int = Dns.A): InetAddress? {
        app.pocketnetscan.net.Ipv4.parse(name.trim())?.let { return NetStack.addr(it) }
        V6.parse(name.trim())?.let { return it }
        query(name, type)?.let { return it }
        // name without IPv4 address (IPv6-only host): try AAAA
        return if (type == Dns.A) query(name, Dns.AAAA) else null
    }

    /** IPv4 DNS servers (DHCP, else the gateway), then the IPv6 ones from the router advertisement. */
    private fun servers(): List<InetAddress> =
        stack.config.dns.ifEmpty { listOf(stack.config.gateway) }.filter { it != 0L }.map { NetStack.addr(it) } +
            stack.dns6().map { InetAddress.getByAddress(it) }

    private fun query(name: String, type: Int): InetAddress? {
        for (server in servers()) {
            val u = try { stack.udp() } catch (_: Exception) { return null }
            try {
                val id = (System.nanoTime() and 0xFFFF).toInt()
                u.send(server, 53, Dns.query(name.trim(), type, id, recursion = true))
                val end = System.currentTimeMillis() + 2500
                while (System.currentTimeMillis() < end) {
                    val r = u.receive((end - System.currentTimeMillis()).toInt()) ?: break
                    val m = Dns.parse(r.data) ?: continue
                    if (m.id != id) continue
                    m.answers.firstOrNull { it.type == type }?.let { return InetAddress.getByName(it.data) }
                    break
                }
            } catch (_: Exception) {
            } finally { u.close() }
        }
        return null
    }

    override val socketFactory: SocketFactory = StackSocketFactory(stack) { resolveBlocking(it) }
    override val udp: UdpFactory = UdpFactory { stack.udp() }
    override val prober: Prober = Prober { dst, ttl, payload, df, timeoutMs ->
        withContext(Dispatchers.IO) { stack.ping(dst, if (ttl > 0) ttl else 64, payload, df, timeoutMs) }
    }
    override suspend fun resolve(name: String): InetAddress? = withContext(Dispatchers.IO) { resolveBlocking(name) }

    /** ICMPv6 over the own stack (ping, traceroute, MTU, neighbour search). */
    private class Icmp6Path(private val stack: NetStack) : Prober6, Sweeper6 {
        override suspend fun probe6(dst: Inet6Address, hops: Int, payload: Int, df: Boolean, timeoutMs: Int): IcmpResult =
            withContext(Dispatchers.IO) { stack.ping6(dst.address, if (hops > 0) hops else 64, payload, timeoutMs) }
        override suspend fun sweep6(group: Inet6Address, timeoutMs: Int): List<Pair<Inet6Address, Double>> = withContext(Dispatchers.IO) {
            stack.sweep6(group.address, timeoutMs).map { (a, us) -> (InetAddress.getByAddress(a) as Inet6Address) to us / 1000.0 }
        }
    }

    override val prober6: Prober6 = Icmp6Path(stack)

    override suspend fun resolve6(name: String): Inet6Address? = withContext(Dispatchers.IO) {
        V6.parse(name) ?: resolveBlocking(name, Dns.AAAA) as? Inet6Address
    }
}

/**
 * One USB network adapter driven by the app: own stack, DHCP or static address, VLAN,
 * LLDP/CDP neighbours, address checks, capture. Plain Kotlin; the driver comes in as [link].
 */
class LanAdapter(val id: String, val title: String, val driverInfo: String, private val link: FrameLink, private val log: (String) -> Unit = {}) : Closeable {
    val stack = NetStack(link, log)
    val path = StackPath(stack, title)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    enum class Mode { DHCP, STATIC }

    data class State(
        val mode: Mode = Mode.DHCP,
        val config: IpConfig = IpConfig(),
        val vlan: Int = 0,
        val status: String = "",
        val busy: Boolean = false,
        val lease: Dhcp.Lease? = null,
        val link: LinkStatus? = null,
        val neighbors: List<Neighbor> = emptyList(),
        val conflict: String = "",
        val capturing: Boolean = false,
        val captureFrames: Int = 0,
        val framesIn: Int = 0,
        val framesOut: Int = 0,
        val v6: NetStack.V6Info? = null,
    )

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    private var dhcpJob: Job? = null
    private var pcap: PcapWriter? = null
    private val pcapTap: (ByteArray, Long, Boolean) -> Unit = { f, t, _ -> pcap?.write(f, t) }

    init {
        // LLDP/CDP come untagged and to multicast MACs: watch all frames
        stack.taps += { f, _, out ->
            if (!out) Lldp.any(f)?.let { n ->
                _state.update { s -> s.copy(neighbors = (s.neighbors.filter { it.protocol != n.protocol || it.sourceMac != n.sourceMac } + n)) }
            }
        }
        scope.launch {
            while (isActive) {
                val ls = (link as? LinkInfo)?.linkStatus()
                val c = stack.conflict
                _state.update { it.copy(link = ls ?: it.link, conflict = c?.let { (ip, mac) -> "${Dhcp.ipStr(ip)} wird auch von $mac benutzt" } ?: "",
                    framesIn = stack.framesIn.get(), framesOut = stack.framesOut.get(), captureFrames = pcap?.frames ?: 0, v6 = stack.v6Info()) }
                delay(1000)
            }
        }
    }

    /** DHCP with automatic renewal at half the lease time. */
    fun startDhcp() {
        dhcpJob?.cancel()
        _state.update { it.copy(mode = Mode.DHCP, busy = true, status = "DHCP: frage nach Adresse …") }
        dhcpJob = scope.launch {
            var previous = 0L
            while (isActive) {
                val lease = Dhcp.obtain(stack, 12_000, previous)
                if (lease == null) {
                    _state.update { it.copy(busy = false, status = "DHCP: kein Server antwortet (nochmals in 10 s)") }
                    delay(10_000); continue
                }
                previous = lease.config.ip
                stack.config = lease.config
                stack.conflict = null
                // check that nobody else uses the address (RFC 5227)
                val other = ArpScan.probe(stack, lease.config.ip, 600)
                _state.update { it.copy(config = lease.config, lease = lease, busy = false,
                    status = "DHCP: Adresse von ${Dhcp.ipStr(lease.server)}, gültig ${Dhcp.duration(lease.leaseSec)}",
                    conflict = other?.let { m -> "${Dhcp.ipStr(lease.config.ip)} wird auch von $m benutzt" } ?: "") }
                delay((lease.leaseSec * 500).coerceIn(30_000, 12 * 3600_000L))
            }
        }
    }

    /** Static address; checks first that it is free. Returns the MAC of a device already using it, or null. */
    fun setStatic(cfg: IpConfig): String? {
        dhcpJob?.cancel()
        _state.value.lease?.let { Dhcp.release(stack, it) }
        stack.config = IpConfig(0, cfg.prefix, cfg.gateway, cfg.dns)
        val used = ArpScan.probe(stack, cfg.ip, 900)
        stack.config = cfg
        stack.conflict = null
        // gratuitous ARP: tell the neighbours (and the switch) our address
        stack.arpRequest(cfg.ip, cfg.ip)
        _state.update { it.copy(mode = Mode.STATIC, config = cfg, lease = null, busy = false,
            status = if (used == null) "Feste Adresse gesetzt" else "Achtung: Adresse wird schon benutzt",
            conflict = used?.let { m -> "${Dhcp.ipStr(cfg.ip)} wird auch von $m benutzt" } ?: "") }
        return used
    }

    /** VLAN tag for all traffic (0 = untagged); then a new address in that VLAN. */
    fun setVlan(id: Int) {
        stack.vlan = id.coerceIn(0, 4094)
        stack.resetV6()
        _state.update { it.copy(vlan = stack.vlan, neighbors = it.neighbors) }
        if (_state.value.mode == Mode.DHCP) startDhcp()
    }

    fun dhcpTest(waitMs: Long = 4000): List<Dhcp.Packet> = Dhcp.test(stack, waitMs)

    fun startCapture(file: File, filter: (ByteArray) -> Boolean, promiscuous: Boolean) {
        stopCapture()
        pcap = PcapWriter(file, filter)
        link.setPromiscuous(promiscuous)
        stack.taps += pcapTap
        _state.update { it.copy(capturing = true, captureFrames = 0) }
    }

    fun stopCapture(): Int {
        stack.taps -= pcapTap
        val n = pcap?.frames ?: 0
        pcap?.close()
        pcap = null
        link.setPromiscuous(false)
        _state.update { it.copy(capturing = false) }
        return n
    }

    override fun close() {
        dhcpJob?.cancel()
        stopCapture()
        _state.value.lease?.let { Dhcp.release(stack, it) }
        stack.close()
        scope.coroutineContext[Job]?.cancel()
    }

    /** One echo through the stack, for tests and the UI. */
    fun ping(ip: Long): IcmpResult = stack.ping(ip)
}
