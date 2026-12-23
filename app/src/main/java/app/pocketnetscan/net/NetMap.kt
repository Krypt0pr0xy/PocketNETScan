package app.pocketnetscan.net

import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Network map like the "Netzkarte" of PocketAP: the phone in the middle, its networks around it,
 * the devices of the scanned network on that network, the router with the Internet behind it.
 * Pure Kotlin (no Android) so the layout can be tested; the UI only draws [Node.x]/[Node.y].
 */
object NetMap {
    enum class Kind { SELF, NET, ROUTER, DEVICE, INTERNET }

    class Node(
        val id: String, val kind: Kind, val label: String, val sub: String, val type: DeviceType,
        val radius: Float, val group: Int, val ip: Long? = null, val dim: Boolean = false,
    ) {
        var x = 0f; var y = 0f
        internal var vx = 0f; internal var vy = 0f
        internal var fixed = false
        internal var charge = 170f
    }

    class Link(val s: Node, val t: Node, val width: Float, val dist: Float, val dashed: Boolean = false, val group: Int = -1)

    class Model(val nodes: List<Node>, val links: List<Link>) {
        fun node(id: String) = nodes.firstOrNull { it.id == id }
        fun neighbours(id: String): Set<String> = links.filter { it.s.id == id || it.t.id == id }.flatMap { listOf(it.s.id, it.t.id) }.toSet()
    }

    /** A network of the phone, as the map needs it. */
    data class Net(val id: String, val label: String, val sub: String, val up: Boolean, val gateway: Long?)

    /**
     * Builds the model. [hosts] belong to the network [scannedNet] (the one the scan ran on);
     * [ownIp] is left out of the devices (the phone itself is the centre).
     */
    fun build(nets: List<Net>, hosts: List<Host>, scannedNet: String?, ownIp: Long?, selfName: String): Model {
        val nodes = ArrayList<Node>(); val links = ArrayList<Link>()
        val self = Node("self", Kind.SELF, selfName, "", DeviceType.PHONE, 22f, -1).apply { fixed = true; charge = 700f }
        nodes += self
        val devs = hosts.filter { it.ip != ownIp }
        val netNodes = HashMap<String, Node>()
        nets.forEachIndexed { i, n ->
            val count = if (n.id == scannedNet) devs.size else 0
            val node = Node("net:${n.id}", Kind.NET, n.label, n.sub, DeviceType.NETWORK, 15f, i, dim = !n.up).apply { charge = 500f }
            nodes += node; netNodes[n.id] = node
            links += Link(self, node, 4f, 110f + min(160f, 8f * count), group = i)
        }
        val net = scannedNet?.let { netNodes[it] }
        val group = net?.group ?: -1
        val parent = net ?: self
        val gwIp = nets.firstOrNull { it.id == scannedNet }?.gateway
        var router: Node? = null
        for (h in devs) {
            val isGw = h.ip == gwIp || h.type == DeviceType.ROUTER && router == null
            val n = Node("dev:${h.ip}", if (isGw) Kind.ROUTER else Kind.DEVICE, h.displayName.ifEmpty { h.name.substringBefore('.') }.ifEmpty { h.address },
                h.address, if (isGw) DeviceType.ROUTER else h.type, if (isGw) 14f else 10f, group, ip = h.ip)
            if (isGw) router = n
            nodes += n
            val w = 1.2f + min(3f, h.openPorts.size * 0.5f)
            links += Link(parent, n, w, 60f + min(70f, 9f * sqrt(max(1, devs.size).toFloat())) + min(30f, w * 4f), group = group)
        }
        // the router may not have answered the scan: still show it, it is the way to the Internet
        if (router == null && gwIp != null && net != null) {
            router = Node("dev:$gwIp", Kind.ROUTER, Ipv4.format(gwIp), "Gateway", DeviceType.ROUTER, 14f, group, ip = gwIp)
            nodes += router
            links += Link(net, router, 2f, 90f, group = group)
        }
        val inet = Node("inet", Kind.INTERNET, "Internet", "", DeviceType.UNKNOWN, 17f, -1).apply { charge = 500f }
        nodes += inet
        links += Link(router ?: net ?: self, inet, 3f, 90f, dashed = router == null)
        layout(Model(nodes, links))
        return Model(nodes, links)
    }

    /**
     * Force layout (springs on the links, all nodes repel each other, a little gravity to the centre),
     * like the d3 layout of PocketAP. Deterministic start positions, so the map looks the same each time.
     */
    fun layout(m: Model, iterations: Int = 320) {
        val ns = m.nodes
        // start on a spiral, children near their parent
        val golden = 2.39996f
        ns.forEachIndexed { i, n ->
            if (n.fixed) { n.x = 0f; n.y = 0f; return@forEachIndexed }
            val r = 30f + 18f * sqrt(i.toFloat())
            n.x = r * kotlin.math.cos(i * golden); n.y = r * kotlin.math.sin(i * golden)
        }
        var alpha = 1f
        val decay = 1f - Math.pow(0.001, 1.0 / iterations).toFloat()
        repeat(iterations) {
            // links: spring to the wanted length
            for (l in m.links) {
                var dx = l.t.x - l.s.x; var dy = l.t.y - l.s.y
                val d = sqrt(dx * dx + dy * dy).coerceAtLeast(0.01f)
                val f = (d - l.dist) / d * alpha * 0.5f
                dx *= f; dy *= f
                if (!l.t.fixed) { l.t.vx -= dx; l.t.vy -= dy }
                if (!l.s.fixed) { l.s.vx += dx; l.s.vy += dy }
            }
            // charge: everyone repels everyone (n² is fine for a few hundred devices)
            for (i in ns.indices) for (j in i + 1 until ns.size) {
                val a = ns[i]; val b = ns[j]
                var dx = b.x - a.x; var dy = b.y - a.y
                var d2 = dx * dx + dy * dy
                if (d2 < 0.01f) { dx = 0.1f * (j - i); dy = 0.1f; d2 = dx * dx + dy * dy }
                val minD = a.radius + b.radius + 6f
                val push = (if (d2 < minD * minD) 4f else 1f) * alpha / d2
                if (!a.fixed) { a.vx -= dx * b.charge * push; a.vy -= dy * b.charge * push }
                if (!b.fixed) { b.vx += dx * a.charge * push; b.vy += dy * a.charge * push }
            }
            for (n in ns) {
                if (n.fixed) { n.vx = 0f; n.vy = 0f; continue }
                n.vx -= n.x * 0.01f * alpha; n.vy -= n.y * 0.01f * alpha
                n.vx *= 0.6f; n.vy *= 0.6f
                n.x += n.vx.coerceIn(-50f, 50f); n.y += n.vy.coerceIn(-50f, 50f)
            }
            alpha -= alpha * decay
        }
    }

    /** Bounding box of all nodes incl. radius and label room: left, top, right, bottom. */
    fun bounds(m: Model): FloatArray {
        if (m.nodes.isEmpty()) return floatArrayOf(-100f, -100f, 100f, 100f)
        return floatArrayOf(m.nodes.minOf { it.x - it.radius - 40f }, m.nodes.minOf { it.y - it.radius },
            m.nodes.maxOf { it.x + it.radius + 40f }, m.nodes.maxOf { it.y + it.radius + 28f })
    }
}
