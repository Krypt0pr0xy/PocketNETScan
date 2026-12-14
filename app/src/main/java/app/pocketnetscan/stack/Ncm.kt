package app.pocketnetscan.stack

/**
 * CDC-NCM transfer blocks (NTB16): several Ethernet frames per USB transfer.
 * NTH16 "NCMH" header, NDP16 "NCM0" table of (offset, length) pairs ending with 0/0.
 */
object Ncm {
    private const val NTH16 = 0x484D434EL   // "NCMH" little endian
    private const val NDP16 = 0x304D434EL   // "NCM0" (no CRC)

    /** Splits a received NTB into frames; empty if the block is broken. */
    fun parse(b: ByteArray, len: Int = b.size): List<ByteArray> {
        if (len < 12 || B.u32le(b, 0) != NTH16) return emptyList()
        val hdrLen = B.u16le(b, 4)
        val blockLen = B.u16le(b, 8).let { if (it == 0) len else minOf(it, len) }
        var ndp = B.u16le(b, 10)
        val out = mutableListOf<ByteArray>()
        var guard = 0
        while (ndp in hdrLen until blockLen - 8 && guard++ < 16) {
            if (B.u32le(b, ndp) and 0xFFFFFFL != NDP16 and 0xFFFFFFL) break   // "NCM0" or "NCM1"
            val ndpLen = B.u16le(b, ndp + 4)
            val next = B.u16le(b, ndp + 6)
            var p = ndp + 8
            while (p + 4 <= ndp + ndpLen) {
                val off = B.u16le(b, p); val l = B.u16le(b, p + 2)
                if (off == 0 || l == 0) break
                if (off + l <= blockLen) out += b.copyOfRange(off, off + l)
                p += 4
            }
            ndp = next
        }
        return out
    }

    /** Builds one NTB with the given frames (datagrams aligned to 4 bytes). */
    fun build(frames: List<ByteArray>, seq: Int): ByteArray {
        val ndpLen = 8 + (frames.size + 1) * 4
        var off = 12
        val ndpOff = off
        off += ndpLen
        val offsets = frames.map { f -> off = (off + 3) and 3.inv(); val o = off; off += f.size; o }
        val b = ByteArray(off)
        B.put32le(b, 0, NTH16); B.put16le(b, 4, 12); B.put16le(b, 6, seq and 0xFFFF); B.put16le(b, 8, b.size); B.put16le(b, 10, ndpOff)
        B.put32le(b, ndpOff, NDP16); B.put16le(b, ndpOff + 4, ndpLen); B.put16le(b, ndpOff + 6, 0)
        frames.forEachIndexed { i, f ->
            B.put16le(b, ndpOff + 8 + i * 4, offsets[i]); B.put16le(b, ndpOff + 10 + i * 4, f.size)
            System.arraycopy(f, 0, b, offsets[i], f.size)
        }
        return b
    }
}

/** AX88179 bulk formats (after the Linux ax88179_178a driver): RX aggregation, TX header. */
object Ax88179Format {
    private const val CRC_ERR = 1L shl 29
    private const val DROP_ERR = 1L shl 31

    /**
     * One bulk-in transfer: frames back to back (each with 2 bytes of padding in front, aligned to 8),
     * then per-frame headers at hdr_off; the last 4 bytes give count and hdr_off.
     */
    fun parseRx(b: ByteArray, len: Int): List<ByteArray> {
        if (len < 4) return emptyList()
        val rxHdr = B.u32le(b, len - 4)
        val count = (rxHdr and 0xFFFF).toInt()
        var hdr = (rxHdr shr 16).toInt()
        val out = mutableListOf<ByteArray>()
        var data = 0
        repeat(count) {
            if (hdr + 4 > len - 4) return out
            val h = B.u32le(b, hdr)
            val pktLen = ((h shr 16) and 0x1FFF).toInt()
            val padded = (pktLen + 7) and 0xFFF8
            if (h and (CRC_ERR or DROP_ERR) == 0L && pktLen >= 2 + 14 && data + pktLen <= hdr) {
                out += b.copyOfRange(data + 2, data + pktLen)
            }
            data += padded
            hdr += 4
        }
        return out
    }

    /** 8 byte header: frame length, then "padding" flag when the transfer would end on a packet boundary. */
    fun buildTx(frame: ByteArray, maxPacket: Int): ByteArray {
        val out = ByteArray(8 + frame.size)
        B.put32le(out, 0, frame.size.toLong())
        B.put32le(out, 4, if ((frame.size + 8) % maxPacket == 0) 0x80008000L else 0L)
        System.arraycopy(frame, 0, out, 8, frame.size)
        return out
    }
}

/** Realtek RTL8152/8153 bulk formats (after the Linux r8152 driver): 24 byte RX descriptor, 8 byte TX descriptor. */
object Rtl8153Format {
    const val RX_DESC = 24
    const val TX_DESC = 8
    private const val TX_FS = 1L shl 31
    private const val TX_LS = 1L shl 30

    /** One bulk-in transfer: [descriptor][frame incl. 4 byte CRC], each next descriptor aligned to 8. */
    fun parseRx(b: ByteArray, len: Int): List<ByteArray> {
        val out = mutableListOf<ByteArray>()
        var p = 0
        while (p + RX_DESC <= len) {
            val pktLen = (B.u32le(b, p) and 0x7FFF).toInt()
            if (pktLen < 60) break
            val start = p + RX_DESC
            if (start + pktLen > len) break
            out += b.copyOfRange(start, start + pktLen - 4)
            p = (start + pktLen + 7) and 7.inv()
        }
        return out
    }

    /** First and last segment, frame length; short frames padded to 60 bytes. */
    fun buildTx(frame: ByteArray): ByteArray {
        val n = maxOf(frame.size, 60)
        val out = ByteArray(TX_DESC + n)
        B.put32le(out, 0, n.toLong() or TX_FS or TX_LS)
        System.arraycopy(frame, 0, out, TX_DESC, frame.size)
        return out
    }
}
