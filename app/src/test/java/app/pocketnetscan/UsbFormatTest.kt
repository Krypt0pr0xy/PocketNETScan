package app.pocketnetscan

import app.pocketnetscan.stack.Ax88179Format
import app.pocketnetscan.stack.B
import app.pocketnetscan.stack.Ncm
import app.pocketnetscan.stack.Rtl8153Format
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class UsbFormatTest {
    private fun frame(n: Int, fill: Int) = ByteArray(n) { (fill + it).toByte() }

    /** Bulk-in transfer as the AX88179 sends it (layout of ax88179_rx_fixup in Linux). */
    @Test fun ax88179Rx() {
        val frames = listOf(frame(60, 1), frame(1514, 50), frame(98, 7))
        val buf = java.io.ByteArrayOutputStream()
        val hdrs = mutableListOf<Long>()
        for (f in frames) {
            val pktLen = f.size + 2                      // 2 bytes padding in front
            val padded = (pktLen + 7) and 0xFFF8
            val chunk = ByteArray(padded); System.arraycopy(f, 0, chunk, 2, f.size)
            buf.write(chunk)
            hdrs += pktLen.toLong() shl 16
        }
        // one frame with CRC error is skipped
        val bad = ByteArray(72); buf.write(bad); hdrs += (70L shl 16) or (1L shl 29)
        val hdrOff = buf.size()
        for (h in hdrs) { val b = ByteArray(4); B.put32le(b, 0, h); buf.write(b) }
        val tail = ByteArray(4); B.put32le(tail, 0, (hdrOff.toLong() shl 16) or hdrs.size.toLong()); buf.write(tail)
        val out = Ax88179Format.parseRx(buf.toByteArray(), buf.size())
        assertEquals(3, out.size)
        frames.indices.forEach { assertArrayEquals(frames[it], out[it]) }
    }

    @Test fun ax88179Tx() {
        val f = frame(100, 3)
        val t = Ax88179Format.buildTx(f, 512)
        assertEquals(100L, B.u32le(t, 0)); assertEquals(0L, B.u32le(t, 4))
        assertEquals(0x80008000L, B.u32le(Ax88179Format.buildTx(frame(504, 0), 512), 4))   // 504 + 8 = 512: padding flag
    }

    /** Bulk-in transfer as the RTL8153 sends it (rx_bottom in Linux r8152): descriptor, frame + CRC, align 8. */
    @Test fun rtl8153Rx() {
        val frames = listOf(frame(60, 1), frame(1514, 50), frame(99, 7))
        val buf = java.io.ByteArrayOutputStream()
        for (f in frames) {
            val d = ByteArray(24); B.put32le(d, 0, (f.size + 4).toLong() or (1L shl 23)); buf.write(d)
            buf.write(f); buf.write(ByteArray(4))                       // CRC
            while (buf.size() % 8 != 0) buf.write(0)
        }
        buf.write(ByteArray(24))                                        // empty descriptor ends the transfer
        val out = Rtl8153Format.parseRx(buf.toByteArray(), buf.size())
        assertEquals(3, out.size)
        frames.indices.forEach { assertArrayEquals(frames[it], out[it]) }
        // truncated last frame is dropped
        assertEquals(1, Rtl8153Format.parseRx(buf.toByteArray(), 24 + 64 + 30).size)
    }

    @Test fun rtl8153Tx() {
        val t = Rtl8153Format.buildTx(frame(42, 3))
        assertEquals(8 + 60, t.size)
        assertEquals(60L or (3L shl 30), B.u32le(t, 0)); assertEquals(0L, B.u32le(t, 4))
        assertEquals(1514L or (3L shl 30), B.u32le(Rtl8153Format.buildTx(frame(1514, 0)), 0))
    }

    @Test fun ncmRoundTrip() {
        val frames = listOf(frame(60, 9), frame(1514, 2), frame(333, 77))
        val ntb = Ncm.build(frames, 5)
        assertEquals("NCMH", String(ntb, 0, 4))
        val back = Ncm.parse(ntb)
        assertEquals(3, back.size)
        frames.indices.forEach { assertArrayEquals(frames[it], back[it]) }
        assertEquals(0, Ncm.parse(ByteArray(20)).size)
    }
}
