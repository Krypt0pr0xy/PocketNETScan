package app.pocketnetscan

import app.pocketnetscan.net.DefaultPath
import app.pocketnetscan.term.TermBuffer
import app.pocketnetscan.term.Telnet
import app.pocketnetscan.usb.Ch34x
import app.pocketnetscan.usb.Ftdi
import app.pocketnetscan.usb.LineSettings
import app.pocketnetscan.usb.UsbSerial
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class ConsoleTest {
    @Test fun termBuffer() {
        val t = TermBuffer()
        t.feed("Switch>en\r\nSwitch#show ver\r\n --More-- \b\b\b\b\b\b\b\b\b\b          \b\b\b\b\b\b\b\b\b\bline 2\r\n")
        t.feed("\u001b[1;32mgrün\u001b[0m und \u001b]0;Titel\u0007weiter\r\n")
        val l = t.snapshot()
        assertEquals("Switch>en", l[0])
        assertEquals("Switch#show ver", l[1])
        assertEquals("line 2", l[2].trimEnd())
        assertEquals("grün und weiter", l[3])
        t.feed("abc\u001b[2J"); assertEquals(listOf(""), t.snapshot())
        t.feed("12345\r\u001b[K9"); assertEquals("9", t.snapshot().last())
    }

    @Test fun baudDivisorsAsLinux() {
        assertEquals(0x4138 to 0, Ftdi.divisor(9600))
        assertEquals(0x001A to 0, Ftdi.divisor(115200))
        assertEquals(0 to 0, Ftdi.divisor(3_000_000))
        assertEquals(0xB202, Ch34x.divisor(9600))
        assertEquals(0xCC03, Ch34x.divisor(115200))
    }

    @Test fun lineCoding() {
        assertArrayEquals(byteArrayOf(0x80.toByte(), 0x25, 0, 0, 0, 0, 8), UsbSerial.lineCoding(LineSettings(9600)))
        assertArrayEquals(byteArrayOf(0, 0xC2.toByte(), 1, 0, 2, 2, 7), UsbSerial.lineCoding(LineSettings(115200, 7, 'E', 2)))
    }

    @Test fun telnetNegotiation() {
        val server = ServerSocket(0, 1, InetAddress.getLoopbackAddress())
        val fromClient = LinkedBlockingQueue<Int>()
        thread(isDaemon = true) {
            server.accept().use { s ->
                val o = s.getOutputStream()
                // IAC WILL ECHO, IAC DO TTYPE, text with an escaped 0xFF
                o.write(byteArrayOf(255.toByte(), 251.toByte(), 1, 255.toByte(), 253.toByte(), 24) + "Login: ".toByteArray() + byteArrayOf(255.toByte(), 255.toByte()))
                o.flush()
                val i = s.getInputStream()
                while (true) { val b = i.read(); if (b < 0) break; fromClient.offer(b) }
            }
        }
        val got = LinkedBlockingQueue<ByteArray>()
        val t = Telnet(DefaultPath, "127.0.0.1", server.localPort, { got.offer(it) }, {})
        val data = java.io.ByteArrayOutputStream()
        val end = System.currentTimeMillis() + 2000
        while (data.size() < 8 && System.currentTimeMillis() < end) got.poll(200, TimeUnit.MILLISECONDS)?.let { data.write(it) }
        assertArrayEquals("Login: ".toByteArray() + byteArrayOf(255.toByte()), data.toByteArray())
        // answers: DO ECHO, WONT TTYPE
        val answers = (1..6).map { fromClient.poll(2, TimeUnit.SECONDS) }
        assertEquals(listOf(255, 253, 1, 255, 252, 24), answers)
        t.send(byteArrayOf('a'.code.toByte(), 255.toByte()))
        assertEquals(listOf('a'.code, 255, 255), (1..3).map { fromClient.poll(2, TimeUnit.SECONDS) })
        t.close(); server.close()
    }
}
