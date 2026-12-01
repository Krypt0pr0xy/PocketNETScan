package app.pocketnetscan

import app.pocketnetscan.net.IcmpResult
import app.pocketnetscan.net.IcmpResult.Status
import app.pocketnetscan.net.InternetCheck
import app.pocketnetscan.net.MtuTest
import app.pocketnetscan.net.Prober
import app.pocketnetscan.net.Prober6
import app.pocketnetscan.net.Traceroute
import app.pocketnetscan.net.V6
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet6Address
import java.net.InetAddress
import javax.net.SocketFactory

class Ipv6Test {
    @Test fun addresses() {
        assertTrue(V6.isGlobal("2a02:1210:abcd::5/64")); assertTrue(V6.isGlobal("2001:db8::1"))
        assertFalse(V6.isGlobal("fe80::1/64")); assertFalse(V6.isGlobal("fd00::1")); assertFalse(V6.isGlobal("192.168.1.1"))
        assertTrue(V6.isUla("fd12:3456::1")); assertTrue(V6.isLinkLocal("fe80::1"))
        assertEquals("2001:db8::1", V6.text(V6.parse("[2001:db8::1]")!!.address))
        assertNull(V6.parse("192.168.1.1")); assertNull(V6.parse("google.ch")); assertNull(V6.parse("a:b c"))
        // EUI-64: MAC 00:11:22:33:44:55 → fe80::211:22ff:fe33:4455
        assertEquals("00:11:22:33:44:55", V6.macOf(V6.parse("fe80::211:22ff:fe33:4455")!!))
        assertEquals("", V6.macOf(V6.parse("2001:db8::1234:5678:9abc:def0")!!))
    }

    @Test fun nativeResult() {
        val r = IcmpResult.of6(intArrayOf(1, 2500, 0, 0, 0, 0x20010db8, 0, 0, 1))
        assertEquals(Status.TTL_EXCEEDED, r.status); assertEquals("2001:db8:0:0:0:0:0:1".let { V6.text(V6.parse(it)!!.address) }, r.fromText)
        assertEquals("Port nicht erreichbar", IcmpResult(Status.UNREACH, code = 4, from6 = "2001:db8::1").unreachText)
        assertEquals("Host nicht erreichbar", IcmpResult(Status.UNREACH, code = 1, from = 1).unreachText)
    }

    /** IPv6 path: router 2001:db8:1::1, path MTU 1400 there (packet too big), target answers. */
    private class FakeNet6(val pathMtu: Int = 1400) : Prober6 {
        val router = "2001:db8:1::1"
        override suspend fun probe6(dst: Inet6Address, hops: Int, payload: Int, df: Boolean, timeoutMs: Int): IcmpResult {
            val size = payload + 48
            if (size > 1500) return IcmpResult(Status.TOO_BIG_LOCAL, mtu = 1500)
            if (size > pathMtu) return IcmpResult(Status.FRAG_NEEDED, 900, mtu = pathMtu, from6 = router)
            if (hops == 1) return IcmpResult(Status.TTL_EXCEEDED, 1000, from6 = router)
            return IcmpResult(Status.OK, 3000, ttl = 62, from6 = V6.text(dst.address))
        }
    }

    @Test fun traceAndMtuOverIpv6() = runBlocking {
        val net = FakeNet6(); val dst = V6.parse("2001:db8:2::2")!!
        val hops = Traceroute.runWith({ t, p, df, to -> net.probe6(dst, t, p, df, to) }, probes = 1)
        assertEquals(listOf("2001:db8:1::1", "2001:db8:2::2"), hops.map { it.fromText })
        val m = MtuTest.runWith({ t, p, df, to -> net.probe6(dst, t, p, df, to) }, 1500, 48, 1280)
        assertEquals(1400, m.pathMtu); assertEquals("2001:db8:1::1", m.limitedByText); assertEquals(48, m.overhead)
    }

    @Test fun internetCheckIpv6() = runBlocking {
        val v4 = Prober { dst, _, _, _, _ -> IcmpResult(Status.OK, 1000, dst) }
        val v6 = Prober6 { dst, _, _, _, _ -> if (V6.text(dst.address).startsWith("2606")) IcmpResult(Status.OK, 8000, from6 = V6.text(dst.address)) else IcmpResult(Status.TIMEOUT) }
        val steps = mutableListOf<InternetCheck.Step>()
        InternetCheck.run(InternetCheck.Env(v4, 1L, emptyList(), { InetAddress.getByName("192.0.2.1") }, SocketFactory.getDefault(),
            { url -> if ("2606" in url) 200 to "ip=2001:db8:99::5\n" else null }, prober6 = v6,
            v6 = listOf("fe80::1/64", "2001:db8:99::5/64"), gateway6 = V6.parse("fe80::1"))) { steps += it }
        assertEquals("2001:db8:99::5", steps.first { it.title == "IPv6-Adresse" }.detail)
        assertEquals(InternetCheck.State.WARN, steps.first { it.title == "IPv6-Router" }.state)
        assertEquals(InternetCheck.State.OK, steps.first { it.title == "Cloudflare IPv6" }.state)
        assertEquals(InternetCheck.State.FAIL, steps.first { it.title == "Google IPv6" }.state)
        assertEquals("2001:db8:99::5", steps.last().detail)

        // IPv4-only network: one warning, no further IPv6 steps
        val only = mutableListOf<InternetCheck.Step>()
        InternetCheck.run(InternetCheck.Env(v4, 1L, emptyList(), { null }, SocketFactory.getDefault(), { null }, prober6 = v6, v6 = listOf("fe80::1/64"))) { only += it }
        assertEquals("IPv6", only.last().title); assertEquals(InternetCheck.State.WARN, only.last().state)
    }
}
