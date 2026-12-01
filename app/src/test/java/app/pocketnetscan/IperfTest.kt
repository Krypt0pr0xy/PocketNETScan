package app.pocketnetscan

import app.pocketnetscan.net.Iperf
import app.pocketnetscan.net.Json
import app.pocketnetscan.net.ServerSocketAcceptor
import app.pocketnetscan.stack.IpConfig
import app.pocketnetscan.stack.NetStack
import app.pocketnetscan.stack.StackAcceptor
import app.pocketnetscan.stack.StackSocketFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.Timeout
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import kotlin.concurrent.thread

class IperfTest {
    @get:Rule val timeout: Timeout = Timeout.seconds(60)

    @Test fun json() {
        val v = Json.parse("""{"tcp":true,"time":10,"x":[1,2.5,"a\"b"],"n":null,"neg":-3}""") as Map<*, *>
        assertEquals(true, v["tcp"]); assertEquals(10L, v["time"]); assertEquals(listOf(1L, 2.5, "a\"b"), v["x"]); assertEquals(-3L, v["neg"])
        assertEquals("""{"a":1,"b":[true,"x"]}""", Json.write(mapOf("a" to 1, "b" to listOf(true, "x"))))
        assertEquals(37, Iperf.cookie().size)
    }

    @Test fun loopbackUploadAndDownload() {
        for (reverse in listOf(false, true)) {
            val ss = java.net.ServerSocket(0, 10, InetAddress.getLoopbackAddress())
            val port = ss.localPort
            val acc = object : app.pocketnetscan.net.Acceptor {
                override fun accept(timeoutMs: Int) = try { ss.soTimeout = timeoutMs; ss.accept() } catch (_: java.net.SocketTimeoutException) { null }
                override fun close() = ss.close()
            }
            val srv = AtomicReference<Iperf.Result>()
            val t = thread { srv.set(Iperf.serveOne(acc, 10_000)) }
            val cli = Iperf.client(SocketFactory.getDefault(), InetAddress.getLoopbackAddress(), port, 2, 2, reverse)
            t.join(15_000); acc.close()
            assertTrue("client $cli", cli.receivedBytes > 1_000_000)
            assertEquals(cli.receivedBytes, srv.get().receivedBytes)
            assertEquals(cli.sentBytes, srv.get().sentBytes)
            assertEquals(2, srv.get().streams)
            assertEquals(reverse, srv.get().reverse)
        }
    }

    @Test fun overOwnStacks() {
        val hub = Hub()
        val a = NetStack(hub.port(1)).apply { config = IpConfig(0x0A00000AL, 24) }
        val b = NetStack(hub.port(2)).apply { config = IpConfig(0x0A000014L, 24) }
        val acc = StackAcceptor(b, 5201)
        val srv = AtomicReference<Iperf.Result>()
        val t = thread { srv.set(Iperf.serveOne(acc, 10_000)) }
        val cli = Iperf.client(StackSocketFactory(a) { null }, NetStack.addr(0x0A000014L), 5201, 2, 1, false)
        t.join(15_000)
        System.err.println("own stacks: %.0f Mbit/s".format(cli.mbps))
        assertTrue(cli.receivedBytes > 100_000)
        assertEquals(cli.sentBytes, srv.get().sentBytes)
        a.close(); b.close()
    }
}
