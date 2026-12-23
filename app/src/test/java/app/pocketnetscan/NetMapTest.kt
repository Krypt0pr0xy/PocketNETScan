package app.pocketnetscan

import app.pocketnetscan.net.DeviceType
import app.pocketnetscan.net.FoundBy
import app.pocketnetscan.net.Host
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.NetMap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class NetMapTest {
    private val gw = Ipv4.parse("192.168.1.1")!!
    private val own = Ipv4.parse("192.168.1.20")!!
    private fun hosts(n: Int) = listOf(Host(gw, 1, FoundBy.PING, type = DeviceType.ROUTER)) +
        (2..n + 1).map { Host(Ipv4.parse("192.168.1.0")!! + 100 + it, 1, FoundBy.PING, type = DeviceType.entries[it % DeviceType.entries.size]) } +
        Host(own, 0, FoundBy.PING)
    private val nets = listOf(NetMap.Net("wlan0", "WLAN", "192.168.1.0/24", true, gw), NetMap.Net("rmnet0", "Mobilfunk", "rmnet0", true, null))

    @Test fun structure() {
        val m = NetMap.build(nets, hosts(10), "wlan0", own, "Handy")
        assertEquals(1, m.nodes.count { it.kind == NetMap.Kind.SELF })
        assertEquals(2, m.nodes.count { it.kind == NetMap.Kind.NET })
        assertEquals(10, m.nodes.count { it.kind == NetMap.Kind.DEVICE })   // own phone is the centre, not a device
        val router = m.nodes.single { it.kind == NetMap.Kind.ROUTER }
        val inet = m.node("inet")!!
        assertTrue(m.links.any { it.s == router && it.t == inet && !it.dashed })
        // every device hangs on the scanned network
        assertTrue(m.links.filter { it.t.kind == NetMap.Kind.DEVICE }.all { it.s.id == "net:wlan0" })
    }

    @Test fun routerShownEvenIfItDidNotAnswer() {
        val m = NetMap.build(nets, hosts(3).drop(1), "wlan0", own, "Handy")
        assertNotNull(m.nodes.singleOrNull { it.kind == NetMap.Kind.ROUTER && it.ip == gw })
    }

    @Test fun layoutSpreadsNodes() {
        val m = NetMap.build(nets, hosts(120), "wlan0", own, "Handy")
        for (n in m.nodes) { assertTrue(n.x.isFinite() && n.y.isFinite()) }
        // nodes do not sit on top of each other
        val ns = m.nodes
        var overlaps = 0
        for (i in ns.indices) for (j in i + 1 until ns.size)
            if (hypot((ns[i].x - ns[j].x).toDouble(), (ns[i].y - ns[j].y).toDouble()) < (ns[i].radius + ns[j].radius) * 0.8) overlaps++
        assertTrue("overlaps: $overlaps", overlaps <= ns.size / 20)
        // the map stays a reasonable size
        val b = NetMap.bounds(m)
        assertTrue(b[2] - b[0] < 3000 && b[3] - b[1] < 3000)
    }
}
