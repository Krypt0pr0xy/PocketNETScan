package app.pocketnetscan.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import java.io.Closeable
import java.io.IOException

/** Line settings of a serial console. */
data class LineSettings(val baud: Int = 9600, val dataBits: Int = 8, val parity: Char = 'N', val stopBits: Int = 1) {
    override fun toString() = "$baud $dataBits$parity$stopBits"
}

/**
 * USB serial adapter for switch/router consoles. Sequences after the Linux drivers (cdc-acm, ftdi_sio,
 * cp210x, ch341, pl2303). New chips: subclass and add to [SerialDrivers].
 */
abstract class UsbSerial(protected val dev: UsbDevice, protected val conn: UsbDeviceConnection) : Closeable {
    abstract val name: String
    protected lateinit var inEp: UsbEndpoint
    protected lateinit var outEp: UsbEndpoint
    protected var itf: UsbInterface? = null

    abstract fun open(s: LineSettings)
    open fun setLines(dtr: Boolean, rts: Boolean) {}
    open fun setBreak(on: Boolean) {}

    /** Bytes received, or null after [timeoutMs]. */
    open fun read(timeoutMs: Int): ByteArray? {
        val b = ByteArray(maxOf(inEp.maxPacketSize, 64) * 8)
        val n = conn.bulkTransfer(inEp, b, b.size, timeoutMs)
        return if (n > 0) b.copyOf(n) else null
    }

    fun write(data: ByteArray) {
        var off = 0
        while (off < data.size) {
            val n = conn.bulkTransfer(outEp, data.copyOfRange(off, minOf(data.size, off + outEp.maxPacketSize * 8)), minOf(data.size - off, outEp.maxPacketSize * 8), 1000)
            if (n < 0) throw IOException("$name: Schreiben fehlgeschlagen")
            off += n
        }
    }

    protected fun claimBulk(i: UsbInterface) {
        if (!conn.claimInterface(i, true)) throw IOException("$name: Schnittstelle nicht freigegeben")
        itf = i
        for (k in 0 until i.endpointCount) {
            val e = i.getEndpoint(k)
            if (e.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (e.direction == UsbConstants.USB_DIR_IN) inEp = e else outEp = e
        }
        if (!::inEp.isInitialized || !::outEp.isInitialized) throw IOException("$name: Endpunkte fehlen")
    }

    protected fun ctl(type: Int, req: Int, value: Int, index: Int, data: ByteArray? = null): Int {
        val n = conn.controlTransfer(type, req, value, index, data, data?.size ?: 0, 1000)
        if (n < 0) throw IOException("$name: Steuerbefehl 0x%02x fehlgeschlagen".format(req))
        return n
    }

    override fun close() { try { conn.close() } catch (_: Exception) {} }

    companion object {
        /** CDC line coding: rate LE32, stop bits (0=1, 2=2), parity (0 N, 1 O, 2 E, 3 M, 4 S), data bits. */
        fun lineCoding(s: LineSettings): ByteArray {
            val b = ByteArray(7)
            for (i in 0 until 4) b[i] = (s.baud shr (8 * i)).toByte()
            b[4] = if (s.stopBits == 2) 2 else 0
            b[5] = when (s.parity) { 'O' -> 1; 'E' -> 2; 'M' -> 3; 'S' -> 4; else -> 0 }
            b[6] = s.dataBits.toByte()
            return b
        }
    }
}

/** Standard CDC-ACM (many console cables, Cisco USB console ports, Arduino-like devices). */
class CdcAcm(dev: UsbDevice, conn: UsbDeviceConnection) : UsbSerial(dev, conn) {
    override val name = "CDC-ACM"
    private var commId = 0

    override fun open(s: LineSettings) {
        val all = (0 until dev.interfaceCount).map { dev.getInterface(it) }
        val comm = all.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_COMM }
        val data = all.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA } ?: all.first { it.endpointCount >= 2 }
        if (comm != null) { conn.claimInterface(comm, true); commId = comm.id }
        claimBulk(data)
        ctl(0x21, 0x20, 0, commId, lineCoding(s))
        setLines(true, true)
    }

    override fun setLines(dtr: Boolean, rts: Boolean) { ctl(0x21, 0x22, (if (dtr) 1 else 0) or (if (rts) 2 else 0), commId) }
    override fun setBreak(on: Boolean) { ctl(0x21, 0x23, if (on) 0xFFFF else 0, commId) }
}

/** FTDI FT232R/FT232BM/FT2232/FT232H (vendor 0403). The first 2 bytes of every packet are modem status. */
class Ftdi(dev: UsbDevice, conn: UsbDeviceConnection) : UsbSerial(dev, conn) {
    override val name = "FTDI"
    private var lcr = 0

    override fun open(s: LineSettings) {
        claimBulk(dev.getInterface(0))
        ctl(0x40, 0x00, 0, 0)                     // reset
        val (v, i) = divisor(s.baud)
        ctl(0x40, 0x03, v, i)                     // baud
        lcr = s.dataBits or (when (s.parity) { 'O' -> 1; 'E' -> 2; 'M' -> 3; 'S' -> 4; else -> 0 } shl 8) or ((if (s.stopBits == 2) 2 else 0) shl 11)
        ctl(0x40, 0x04, lcr, 0)                   // data bits, parity, stop
        ctl(0x40, 0x02, 0, 0)                     // no flow control
        ctl(0x40, 0x09, 1, 0)                     // latency timer 1 ms: snappy echo
        setLines(true, true)
    }

    override fun setLines(dtr: Boolean, rts: Boolean) {
        ctl(0x40, 0x01, if (dtr) 0x0101 else 0x0100, 0)
        ctl(0x40, 0x01, if (rts) 0x0202 else 0x0200, 0)
    }

    override fun setBreak(on: Boolean) { ctl(0x40, 0x04, lcr or (if (on) 1 shl 14 else 0), 0) }

    override fun read(timeoutMs: Int): ByteArray? {
        val raw = super.read(timeoutMs) ?: return null
        val mp = inEp.maxPacketSize
        val out = java.io.ByteArrayOutputStream()
        var p = 0
        while (p < raw.size) { val end = minOf(raw.size, p + mp); if (end - p > 2) out.write(raw, p + 2, end - p - 2); p = end }
        return if (out.size() == 0) null else out.toByteArray()
    }

    companion object {
        private val fracCode = intArrayOf(0, 3, 2, 4, 1, 5, 6, 7)
        /** Baud divisor for the 3 MHz base clock with 1/8 steps (wValue, wIndex). */
        fun divisor(baud: Int): Pair<Int, Int> {
            if (baud >= 3_000_000) return 0 to 0
            if (baud >= 2_000_000) return 1 to 0
            val d8 = ((24_000_000L + baud / 2) / baud).toInt()
            val enc = (d8 shr 3) or (fracCode[d8 and 7] shl 14)
            return (enc and 0xFFFF) to (enc ushr 16)
        }
    }
}

/** Silicon Labs CP210x (vendor 10c4). */
class Cp210x(dev: UsbDevice, conn: UsbDeviceConnection) : UsbSerial(dev, conn) {
    override val name = "CP210x"
    private var lineCtl = 0

    override fun open(s: LineSettings) {
        val i = dev.getInterface(0)
        claimBulk(i)
        ctl(0x41, 0x00, 1, i.id)                                  // IFC_ENABLE
        val b = ByteArray(4); for (k in 0 until 4) b[k] = (s.baud shr (8 * k)).toByte()
        ctl(0x41, 0x1E, 0, i.id, b)                               // SET_BAUDRATE
        lineCtl = (if (s.stopBits == 2) 2 else 0) or (when (s.parity) { 'O' -> 1; 'E' -> 2; 'M' -> 3; 'S' -> 4; else -> 0 } shl 4) or (s.dataBits shl 8)
        ctl(0x41, 0x03, lineCtl, i.id)                            // SET_LINE_CTL
        setLines(true, true)
    }

    override fun setLines(dtr: Boolean, rts: Boolean) { ctl(0x41, 0x07, (if (dtr) 0x0101 else 0x0100) or (if (rts) 0x0202 else 0x0200), itf!!.id) }
    override fun setBreak(on: Boolean) { ctl(0x41, 0x05, if (on) 1 else 0, itf!!.id) }
}

/** WCH CH340/CH341 (vendor 1a86). */
class Ch34x(dev: UsbDevice, conn: UsbDeviceConnection) : UsbSerial(dev, conn) {
    override val name = "CH340"

    override fun open(s: LineSettings) {
        claimBulk(dev.getInterface(0))
        val ver = ByteArray(2)
        conn.controlTransfer(0xC0, 0x5F, 0, 0, ver, 2, 1000)
        ctl(0x40, 0xA1, 0, 0)                                     // serial init
        val lcr = 0xC0 or (s.dataBits - 5) or (if (s.stopBits == 2) 0x04 else 0) or when (s.parity) {
            'O' -> 0x08; 'E' -> 0x18; 'M' -> 0x28; 'S' -> 0x38; else -> 0 }
        ctl(0x40, 0x9A, 0x1312, divisor(s.baud) or 0x80)          // prescaler/divisor, bit 7: send at once
        ctl(0x40, 0x9A, 0x2518, lcr)                              // line control
        setLines(true, true)
    }

    override fun setLines(dtr: Boolean, rts: Boolean) {
        val mcr = (if (dtr) 1 shl 5 else 0) or (if (rts) 1 shl 6 else 0)
        ctl(0x40, 0xA4, mcr.inv() and 0xFF, 0)
    }

    companion object {
        private const val CLK = 48_000_000
        private fun clkDiv(ps: Int, fact: Int) = 1 shl (12 - 3 * ps - fact)

        /** Divisor word as in Linux ch341_get_divisor(). */
        fun divisor(baud: Int): Int {
            val speed = baud.coerceIn(46, 3_000_000)
            var ps = 3
            while (ps > 0 && speed <= CLK / (clkDiv(ps, 1) * 512)) ps--
            var fact = 1
            var cd = clkDiv(ps, fact)
            var div = CLK / (cd * speed)
            if (div < 9 || div > 255) { div /= 2; cd *= 2; fact = 0 }
            if (16L * CLK / (cd * div) - 16L * speed >= 16L * speed - 16L * CLK / (cd * (div + 1))) div++
            if (fact == 1 && div % 2 == 0) { div /= 2; fact = 0 }
            return ((0x100 - div) shl 8) or (fact shl 2) or ps
        }
    }
}

/** Prolific PL2303 / PL2303HX (vendor 067b). Not the newer PL2303G types. */
class Pl2303(dev: UsbDevice, conn: UsbDeviceConnection) : UsbSerial(dev, conn) {
    override val name = "PL2303"

    private fun vr(v: Int) { val b = ByteArray(1); conn.controlTransfer(0xC0, 0x01, v, 0, b, 1, 1000) }
    private fun vw(v: Int, i: Int) = ctl(0x40, 0x01, v, i)

    override fun open(s: LineSettings) {
        claimBulk(dev.getInterface(0))
        // start-up sequence of the Linux driver
        vr(0x8484); vw(0x0404, 0); vr(0x8484); vr(0x8383); vr(0x8484); vw(0x0404, 1); vr(0x8484); vr(0x8383)
        vw(0, 1); vw(1, 0); vw(2, 0x44)
        ctl(0x21, 0x20, 0, 0, lineCoding(s))
        setLines(true, true)
    }

    override fun setLines(dtr: Boolean, rts: Boolean) { ctl(0x21, 0x22, (if (dtr) 1 else 0) or (if (rts) 2 else 0), 0) }
    override fun setBreak(on: Boolean) { ctl(0x21, 0x23, if (on) 0xFFFF else 0, 0) }
}

/** Picks the driver for a USB serial adapter (CDC-ACM, FTDI, CP210x, CH34x, PL2303). */
object SerialDrivers {
    fun match(dev: UsbDevice): ((UsbDevice, UsbDeviceConnection) -> UsbSerial)? = when (dev.vendorId) {
        0x0403 -> ::Ftdi
        0x10C4 -> ::Cp210x
        0x1A86 -> ::Ch34x
        0x067B -> ::Pl2303
        else -> if ((0 until dev.interfaceCount).any { dev.getInterface(it).let { i -> i.interfaceClass == UsbConstants.USB_CLASS_COMM && i.interfaceSubclass == 2 } }) ::CdcAcm else null
    }

    fun isSerial(dev: UsbDevice) = match(dev) != null

    fun name(dev: UsbDevice): String = when (dev.vendorId) {
        0x0403 -> "FTDI"; 0x10C4 -> "Silicon Labs CP210x"; 0x1A86 -> "WCH CH340/CH341"; 0x067B -> "Prolific PL2303"; else -> "CDC-ACM"
    }
}
