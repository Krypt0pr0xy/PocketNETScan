package app.pocketnetscan

import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.NetSecurity
import app.pocketnetscan.net.NetSecurity.Level
import app.pocketnetscan.net.WifiAp
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rules of the network security check (same cases as PocketAP's test_netcheck.py). */
class NetSecurityTest {
    private fun ap(ssid: String, bssid: String, caps: String, connected: Boolean = false) =
        WifiAp(ssid, bssid, -50, 2437, 0, 20, caps, 4, connected)

    @Test fun openWifiIsBadWithoutVpn() {
        val items = NetSecurity.wifiItems(listOf(ap("Hotel", "aa:aa:aa:aa:aa:01", "[ESS]", true)), "Hotel", "", false)
        assertEquals(Level.BAD, items[0].level)
        assertEquals(Level.WARN, NetSecurity.wifiItems(listOf(ap("Hotel", "aa:aa:aa:aa:aa:01", "[ESS]", true)), "Hotel", "", true)[0].level)
        assertEquals(4, NetSecurity.assess(items, false, false, false).stage)
    }

    @Test fun tkipIsWeakAndWpa3Ok() {
        assertEquals(Level.WARN, NetSecurity.wifiItems(listOf(ap("A", "b1", "[WPA-PSK-TKIP][ESS]", true)), "A", "", false)[0].level)
        assertEquals(Level.OK, NetSecurity.wifiItems(listOf(ap("A", "b1", "[RSN-SAE-CCMP][ESS]", true)), "A", "", false)[0].level)
    }

    @Test fun fakeHotspot() {
        val aps = listOf(ap("Cafe", "b1", "[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS]", true), ap("Cafe", "b2", "[ESS]"))
        val items = NetSecurity.wifiItems(aps, "Cafe", "b1", false)
        assertTrue(items.any { it.id == "twin" && it.level == Level.BAD })
    }

    @Test fun gatewayMacChangeAndDuplicate() {
        val gw = Ipv4.parse("192.168.1.1")!!
        assertEquals(Level.INFO, NetSecurity.gatewayItem("192.168.1.1", null, null, null, gw).level)
        assertEquals(Level.BAD, NetSecurity.gatewayItem("192.168.1.1", "aa:bb:cc:00:00:02", "aa:bb:cc:00:00:01", null, gw).level)
        val nb = mapOf(gw to "aa:bb:cc:00:00:01", Ipv4.parse("192.168.1.66")!! to "AA:BB:CC:00:00:01")
        val dup = NetSecurity.gatewayItem("192.168.1.1", "aa:bb:cc:00:00:01", "aa:bb:cc:00:00:01", nb, gw)
        assertEquals(Level.WARN, dup.level); assertTrue("192.168.1.66" in dup.text)
        assertEquals(Level.OK, NetSecurity.gatewayItem("192.168.1.1", "aa:bb:cc:00:00:01", null, mapOf(gw to "aa:bb:cc:00:00:01"), gw).level)
    }

    @Test fun dns() = runBlocking {
        val good: suspend (String) -> NetSecurity.DnsAnswer? = { n ->
            when (n) { "one.one.one.one" -> NetSecurity.DnsAnswer(0, listOf("1.1.1.1")); "dns.google" -> NetSecurity.DnsAnswer(0, listOf("8.8.8.8")); else -> NetSecurity.DnsAnswer(3, emptyList()) }
        }
        assertEquals(Level.OK, NetSecurity.checkDns("192.168.1.1", good, "x.example.com").level)
        val lies: suspend (String) -> NetSecurity.DnsAnswer? = { NetSecurity.DnsAnswer(0, listOf("10.0.0.5")) }
        assertEquals(Level.BAD, NetSecurity.checkDns("192.168.1.1", lies, "x.example.com").level)
        val nx: suspend (String) -> NetSecurity.DnsAnswer? = { n -> if (n == "x.example.com") NetSecurity.DnsAnswer(0, listOf("10.0.0.9")) else good(n) }
        assertEquals(Level.WARN, NetSecurity.checkDns("192.168.1.1", nx, "x.example.com").level)
        assertEquals(Level.WARN, NetSecurity.checkDns("192.168.1.1", { null }, "x.example.com").level)
        assertEquals(Level.WARN, NetSecurity.checkDns(null, good, "x").level)
    }

    @Test fun tls() = runBlocking {
        assertEquals(Level.OK, NetSecurity.checkTls({ NetSecurity.Tls.Ok("GTS") }).level)
        assertEquals(Level.BAD, NetSecurity.checkTls({ h -> if (h == "www.google.com") NetSecurity.Tls.Bad("unknown CA") else NetSecurity.Tls.Ok("x") }).level)
        assertEquals(Level.WARN, NetSecurity.checkTls({ NetSecurity.Tls.Bad("certificate expired") }).level)
        assertEquals(Level.WARN, NetSecurity.checkTls({ NetSecurity.Tls.Fail("timeout") }).level)
    }

    @Test fun riskStages() {
        val ok = listOf(NetSecurity.Item("wifi", Level.OK, ""), NetSecurity.Item("dns", Level.OK, ""), NetSecurity.Item("tls", Level.OK, ""))
        assertEquals(1, NetSecurity.assess(ok, true, false, false).stage)
        val foreign = NetSecurity.assess(ok, false, false, false)
        assertEquals(2, foreign.stage); assertEquals("empfohlen", foreign.advice.first { it.id == "vpn" }.need)
        val v6 = NetSecurity.assess(ok + listOfNotNull(NetSecurity.ipv6Item(2)), true, false, false)
        assertEquals(3, v6.stage)
        assertNull(NetSecurity.ipv6Item(1))
        val withVpn = NetSecurity.assess(ok + NetSecurity.Item("tls", Level.BAD, ""), false, true, false)
        assertEquals(4, withVpn.stage); assertEquals(2, withVpn.protectedStage); assertEquals("aktiv", withVpn.advice.first { it.id == "vpn" }.need)
    }
}
