package app.pocketnetscan.usb

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import app.pocketnetscan.stack.Ax88179Format
import app.pocketnetscan.stack.FrameLink
import app.pocketnetscan.stack.LinkInfo
import app.pocketnetscan.stack.LinkStatus
import app.pocketnetscan.stack.Ncm
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * A USB network adapter driven by the app (no root): the kernel driver is detached with
 * claimInterface(force = true), frames go over bulk transfers.
 *
 * New chips: implement [UsbNic] (init, frame format, link status) and add an entry to [Drivers].
 * The stack, VLAN, LLDP, ARP, DHCP and capture work with every driver unchanged.
 */
abstract class UsbNic(protected val dev: UsbDevice, protected val conn: UsbDeviceConnection, protected val log: (String) -> Unit) : FrameLink, LinkInfo {
    abstract val driverName: String
    protected lateinit var bulkIn: UsbEndpoint
    protected lateinit var bulkOut: UsbEndpoint
    protected val rxQueue = LinkedBlockingQueue<ByteArray>(2048)
    @Volatile protected var running = false
    @Volatile protected var status: LinkStatus? = null
    private var rxThread: Thread? = null
    private var statusThread: Thread? = null
    var rxErrors = 0; protected set

    /** Chip set-up; finds the endpoints and claims the interfaces. */
    abstract fun init()
    /** Splits one bulk-in transfer into frames. */
    protected abstract fun decode(buf: ByteArray, len: Int): List<ByteArray>
    /** Wraps a frame for bulk-out. */
    protected abstract fun encode(frame: ByteArray): ByteArray
    /** Reads the link state (called every second). */
    protected abstract fun pollStatus(): LinkStatus?
    protected open val rxBufferSize = 32 * 1024

    fun start() {
        init()
        running = true
        rxThread = Thread({
            val buf = ByteArray(rxBufferSize)
            while (running) {
                val n = conn.bulkTransfer(bulkIn, buf, buf.size, 500)
                if (n > 0) {
                    try { for (f in decode(buf, n)) if (!rxQueue.offer(f)) { rxQueue.poll(); rxQueue.offer(f) } }
                    catch (e: Exception) { rxErrors++; if (rxErrors < 10) log("$driverName rx: $e") }
                }
            }
        }, "usbnic-rx").apply { isDaemon = true; start() }
        statusThread = Thread({
            while (running) {
                try { status = pollStatus() } catch (e: Exception) { log("$driverName status: $e") }
                try { Thread.sleep(1000) } catch (_: InterruptedException) { break }
            }
        }, "usbnic-status").apply { isDaemon = true; start() }
    }

    override fun send(frame: ByteArray) {
        val d = encode(frame)
        synchronized(this) {
            val n = conn.bulkTransfer(bulkOut, d, d.size, 1000)
            if (n < 0) throw IOException("$driverName: USB-Senden fehlgeschlagen")
            // a transfer that ends exactly on a packet boundary needs a zero-length packet
            if (needsZlp() && d.size % bulkOut.maxPacketSize == 0) conn.bulkTransfer(bulkOut, ByteArray(0), 0, 100)
        }
    }

    protected open fun needsZlp() = true

    override fun receive(timeoutMs: Int): ByteArray? = rxQueue.poll(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
    override fun linkStatus(): LinkStatus? = status

    override fun close() {
        running = false
        rxThread?.join(1000); statusThread?.interrupt()
        try { conn.close() } catch (_: Exception) {}
    }

    protected fun endpoints(itf: UsbInterface) {
        for (i in 0 until itf.endpointCount) {
            val e = itf.getEndpoint(i)
            if (e.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (e.direction == UsbConstants.USB_DIR_IN) bulkIn = e else bulkOut = e
        }
        if (!::bulkIn.isInitialized || !::bulkOut.isInitialized) throw IOException("Bulk-Endpunkte nicht gefunden")
    }

    protected fun claim(itf: UsbInterface) {
        if (!conn.claimInterface(itf, true)) throw IOException("Schnittstelle ${itf.id} nicht freigegeben (Android-Treiber?)")
    }
}

/**
 * ASIX AX88179 / AX88178A / AX88179B (USB 3 Gigabit). Register map and sequences after the Linux
 * driver ax88179_178a.c. Checksum offload stays off: the own stack computes checksums.
 */
class Ax88179(dev: UsbDevice, conn: UsbDeviceConnection, log: (String) -> Unit) : UsbNic(dev, conn, log) {
    override val driverName = "AX88179"
    override lateinit var mac: ByteArray
    private var usbSuperSpeed = false
    private var lastMode = -1
    private var rxCtl = 0

    private fun read(cmd: Int, value: Int, index: Int, len: Int): ByteArray {
        val b = ByteArray(len)
        val n = conn.controlTransfer(0xC0, cmd, value, index, b, len, 1000)
        if (n < len) throw IOException("AX88179: Lesen $cmd/$value fehlgeschlagen ($n)")
        return b
    }

    private fun write(cmd: Int, value: Int, index: Int, data: ByteArray) {
        val n = conn.controlTransfer(0x40, cmd, value, index, data, data.size, 1000)
        if (n < 0) throw IOException("AX88179: Schreiben $cmd/$value fehlgeschlagen")
    }

    private fun mac8(reg: Int, v: Int) = write(ACCESS_MAC, reg, 1, byteArrayOf(v.toByte()))
    private fun mac16(reg: Int, v: Int) = write(ACCESS_MAC, reg, 2, byteArrayOf(v.toByte(), (v shr 8).toByte()))
    private fun phyRead(reg: Int): Int = read(ACCESS_PHY, PHY_ID, reg, 2).let { (it[0].toInt() and 255) or ((it[1].toInt() and 255) shl 8) }
    private fun phyWrite(reg: Int, v: Int) = write(ACCESS_PHY, PHY_ID, reg, byteArrayOf(v.toByte(), (v shr 8).toByte()))

    override fun init() {
        val itf = dev.getInterface(0)
        claim(itf)
        endpoints(itf)
        // power up the PHY
        mac16(PHYPWR_RSTCTL, 0)
        mac16(PHYPWR_RSTCTL, PHYPWR_IPRL)
        Thread.sleep(200)
        mac8(CLK_SELECT, CLK_ACS or CLK_BCS)
        Thread.sleep(100)
        mac = read(ACCESS_MAC, NODE_ID, 6, 6)
        usbSuperSpeed = read(ACCESS_MAC, PHYSICAL_LINK_STATUS, 1, 1)[0].toInt() and USB_SS != 0
        write(ACCESS_MAC, RX_BULKIN_QCTRL, 5, BULKIN[if (usbSuperSpeed) 0 else 1])
        mac8(PAUSE_WATERLVL_LOW, 0x34)
        mac8(PAUSE_WATERLVL_HIGH, 0x52)
        mac8(RXCOE_CTL, 0)
        mac8(TXCOE_CTL, 0)
        rxCtl = RX_DROPCRCERR or RX_IPE or RX_START or RX_AP or RX_AMALL or RX_AB
        mac16(RX_CTL, rxCtl)
        mac8(MONITOR_MOD, 0x1C)
        mac16(MEDIUM_STATUS_MODE, MEDIUM_RECEIVE_EN or MEDIUM_TXFLOW or MEDIUM_RXFLOW or MEDIUM_FD or MEDIUM_GM)
        // restart auto-negotiation
        phyWrite(MII_BMCR, BMCR_ANENABLE or BMCR_ANRESTART)
        log("AX88179: MAC ${mac.joinToString(":") { "%02x".format(it) }}, USB ${if (usbSuperSpeed) "3" else "2"}")
    }

    override fun setPromiscuous(on: Boolean) {
        rxCtl = if (on) rxCtl or RX_PRO else rxCtl and RX_PRO.inv()
        try { mac16(RX_CTL, rxCtl) } catch (e: IOException) { log(e.message ?: "promisc") }
    }

    override fun pollStatus(): LinkStatus {
        val physr = phyRead(PHY_PHYSR)
        val up = physr and PHYSR_LINK != 0
        val mbps = when (physr and PHYSR_SMASK) { PHYSR_GIGA -> 1000; PHYSR_100 -> 100; else -> 10 }
        val full = physr and PHYSR_FULL != 0
        if (up) {
            // medium mode and RX aggregation must follow the negotiated speed (link_reset in Linux)
            var mode = MEDIUM_RECEIVE_EN or MEDIUM_TXFLOW or MEDIUM_RXFLOW
            val bulk = when (mbps) {
                1000 -> { mode = mode or MEDIUM_GM or MEDIUM_EN_125MHZ; if (usbSuperSpeed) 0 else 1 }
                100 -> { mode = mode or MEDIUM_PS; 2 }
                else -> 3
            }
            if (full) mode = mode or MEDIUM_FD
            if (mode != lastMode) {
                write(ACCESS_MAC, RX_BULKIN_QCTRL, 5, BULKIN[bulk])
                mac16(MEDIUM_STATUS_MODE, mode)
                lastMode = mode
                log("AX88179: Link $mbps Mbit/s ${if (full) "voll" else "halb"}duplex")
            }
        } else lastMode = -1
        return LinkStatus(up, if (up) mbps else 0, full)
    }

    override fun decode(buf: ByteArray, len: Int) = Ax88179Format.parseRx(buf, len)
    override fun encode(frame: ByteArray) = Ax88179Format.buildTx(frame, bulkOut.maxPacketSize)
    override fun needsZlp() = false   // the "padding" bit in the TX header replaces the zero-length packet

    companion object {
        const val ACCESS_MAC = 0x01; const val ACCESS_PHY = 0x02; const val PHY_ID = 0x03
        const val PHYSICAL_LINK_STATUS = 0x02; const val USB_SS = 0x04
        const val RX_CTL = 0x0B; const val NODE_ID = 0x10; const val MEDIUM_STATUS_MODE = 0x22; const val MONITOR_MOD = 0x24
        const val PHYPWR_RSTCTL = 0x26; const val PHYPWR_IPRL = 0x0020; const val RX_BULKIN_QCTRL = 0x2E
        const val CLK_SELECT = 0x33; const val CLK_BCS = 0x01; const val CLK_ACS = 0x02
        const val RXCOE_CTL = 0x34; const val TXCOE_CTL = 0x35; const val PAUSE_WATERLVL_HIGH = 0x54; const val PAUSE_WATERLVL_LOW = 0x55
        const val RX_PRO = 0x0001; const val RX_AMALL = 0x0002; const val RX_AB = 0x0008; const val RX_AP = 0x0020
        const val RX_START = 0x0080; const val RX_DROPCRCERR = 0x0100; const val RX_IPE = 0x0200
        const val MEDIUM_GM = 0x0001; const val MEDIUM_FD = 0x0002; const val MEDIUM_EN_125MHZ = 0x0008; const val MEDIUM_RXFLOW = 0x0010
        const val MEDIUM_TXFLOW = 0x0020; const val MEDIUM_RECEIVE_EN = 0x0100; const val MEDIUM_PS = 0x0200
        const val MII_BMCR = 0x00; const val BMCR_ANENABLE = 0x1000; const val BMCR_ANRESTART = 0x0200
        const val PHY_PHYSR = 0x11; const val PHYSR_SMASK = 0xC000; const val PHYSR_GIGA = 0x8000; const val PHYSR_100 = 0x4000
        const val PHYSR_FULL = 0x2000; const val PHYSR_LINK = 0x0400
        /** RX aggregation per speed: [0] Gigabit on USB 3, [1] Gigabit on USB 2, [2] 100 Mbit/s, [3] other. */
        val BULKIN = arrayOf(
            byteArrayOf(7, 0x4F, 0, 0x12, 0xFF.toByte()), byteArrayOf(7, 0x20, 3, 0x16, 0xFF.toByte()),
            byteArrayOf(7, 0xAE.toByte(), 7, 0x18, 0xFF.toByte()), byteArrayOf(7, 0xCC.toByte(), 0x4C, 0x18, 8))
    }
}

/**
 * USB CDC Ethernet class drivers: ECM (one frame per transfer) and NCM (frames bundled in NTBs).
 * Covers many adapters, e.g. Realtek RTL8152/8153/8156 in their ECM configuration, docks and phones.
 */
class CdcEthernet(dev: UsbDevice, conn: UsbDeviceConnection, log: (String) -> Unit, private val ncm: Boolean) : UsbNic(dev, conn, log) {
    override val driverName = if (ncm) "CDC-NCM" else "CDC-ECM"
    override var mac: ByteArray = ByteArray(6)
    private lateinit var comm: UsbInterface
    private var notify: UsbEndpoint? = null
    private var seq = 0
    @Volatile private var connected: Boolean? = null
    @Volatile private var speed = 0
    private var filter = FILTER_DIRECTED or FILTER_BROADCAST or FILTER_ALL_MULTICAST

    override fun init() {
        val (config, c, data) = Drivers.findCdc(dev, if (ncm) SUB_NCM else SUB_ECM) ?: throw IOException("Keine $driverName-Konfiguration")
        if (!conn.setConfiguration(config)) log("$driverName: setConfiguration fehlgeschlagen (schon aktiv?)")
        comm = c
        claim(comm)
        claim(data)
        conn.setInterface(data)
        endpoints(data)
        notify = (0 until comm.endpointCount).map { comm.getEndpoint(it) }.firstOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_INT }
        mac = readMac() ?: byteArrayOf(0x02, 0x50, 0x4E, 0x53, (System.nanoTime() shr 8).toByte(), System.nanoTime().toByte())
        if (ncm) conn.controlTransfer(0x21, NCM_SET_NTB_FORMAT, 0, comm.id, null, 0, 1000)   // NTB16
        setFilter()
        log("$driverName: MAC ${mac.joinToString(":") { "%02x".format(it) }}")
    }

    /** iMACAddress string from the Ethernet functional descriptor (CS_INTERFACE 0x24, subtype 0x0F). */
    private fun readMac(): ByteArray? {
        val raw = conn.rawDescriptors ?: return null
        var p = 0
        while (p + 2 < raw.size) {
            val len = raw[p].toInt() and 255
            if (len == 0) break
            if (len >= 4 && (raw[p + 1].toInt() and 255) == 0x24 && (raw[p + 2].toInt() and 255) == 0x0F) {
                val idx = raw[p + 3].toInt() and 255
                val b = ByteArray(64)
                val n = conn.controlTransfer(0x80, 6, (3 shl 8) or idx, 0x0409, b, b.size, 1000)
                if (n >= 26) {
                    val s = String(b, 2, n - 2, Charsets.UTF_16LE)
                    return s.chunked(2).take(6).map { it.toInt(16).toByte() }.toByteArray()
                }
            }
            p += len
        }
        return null
    }

    private fun setFilter() { conn.controlTransfer(0x21, SET_ETHERNET_PACKET_FILTER, filter, comm.id, null, 0, 1000) }

    override fun setPromiscuous(on: Boolean) {
        filter = if (on) filter or FILTER_PROMISCUOUS else filter and FILTER_PROMISCUOUS.inv()
        setFilter()
    }

    override val rxBufferSize: Int get() = if (ncm) 16 * 1024 else 2048

    override fun decode(buf: ByteArray, len: Int): List<ByteArray> = if (ncm) Ncm.parse(buf, len) else listOf(buf.copyOf(len))
    override fun encode(frame: ByteArray): ByteArray = if (ncm) Ncm.build(listOf(frame), seq++) else frame

    override fun pollStatus(): LinkStatus? {
        val ep = notify ?: return null
        val b = ByteArray(16)
        // interrupt endpoint: NETWORK_CONNECTION (0x00) and CONNECTION_SPEED_CHANGE (0x2A)
        while (true) {
            val n = conn.bulkTransfer(ep, b, b.size, 50)
            if (n < 8) break
            when (b[1].toInt() and 255) {
                0x00 -> connected = (b[2].toInt() and 255) == 1
                0x2A -> if (n >= 16) speed = ((b[8].toLong() and 255) or ((b[9].toLong() and 255) shl 8) or ((b[10].toLong() and 255) shl 16) or ((b[11].toLong() and 255) shl 24)).let { (it / 1_000_000).toInt() }
            }
        }
        return connected?.let { LinkStatus(it, speed) }
    }

    companion object {
        const val SUB_ECM = 0x06; const val SUB_NCM = 0x0D
        const val SET_ETHERNET_PACKET_FILTER = 0x43; const val NCM_SET_NTB_FORMAT = 0x84
        const val FILTER_PROMISCUOUS = 1; const val FILTER_ALL_MULTICAST = 2; const val FILTER_DIRECTED = 4; const val FILTER_BROADCAST = 8
    }
}

/** Which driver for which adapter. */
object Drivers {
    class Match(val name: String, val create: (UsbDevice, UsbDeviceConnection, (String) -> Unit) -> UsbNic)

    /** Chip drivers by USB vendor:product. */
    private val byId: Map<Int, Match> = mapOf(
        0x0b951790 to Match("ASIX AX88179/179B") { d, c, l -> Ax88179(d, c, l) },
        0x0b95178a to Match("ASIX AX88178A") { d, c, l -> Ax88179(d, c, l) },
        0x0df60072 to Match("Sitecom (AX88179)") { d, c, l -> Ax88179(d, c, l) },
        0x04e8a100 to Match("Samsung (AX88179)") { d, c, l -> Ax88179(d, c, l) },
        0x17ef304b to Match("Lenovo (AX88179)") { d, c, l -> Ax88179(d, c, l) },
        0x2001_4a00 to Match("D-Link (AX88179)") { d, c, l -> Ax88179(d, c, l) },
    )

    /** Driver for a device: chip driver first, then a CDC class configuration (NCM before ECM). */
    fun match(dev: UsbDevice): Match? {
        byId[(dev.vendorId shl 16) or dev.productId]?.let { return it }
        if (findCdc(dev, CdcEthernet.SUB_NCM) != null) return Match("CDC-NCM (Standard)") { d, c, l -> CdcEthernet(d, c, l, true) }
        if (findCdc(dev, CdcEthernet.SUB_ECM) != null) return Match("CDC-ECM (Standard)") { d, c, l -> CdcEthernet(d, c, l, false) }
        return null
    }

    /** Configuration with a CDC communication interface of [subclass] and its data interface (alternate with 2 bulk endpoints). */
    fun findCdc(dev: UsbDevice, subclass: Int): Triple<android.hardware.usb.UsbConfiguration, UsbInterface, UsbInterface>? {
        for (ci in 0 until dev.configurationCount) {
            val cfg = dev.getConfiguration(ci)
            val itfs = (0 until cfg.interfaceCount).map { cfg.getInterface(it) }
            val comm = itfs.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_COMM && it.interfaceSubclass == subclass } ?: continue
            val data = itfs.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA && it.endpointCount >= 2 } ?: continue
            return Triple(cfg, comm, data)
        }
        return null
    }

    /** Text dump of all descriptors (for unsupported adapters: the user can send it). */
    fun describe(dev: UsbDevice): String = buildString {
        appendLine("USB %04x:%04x %s".format(dev.vendorId, dev.productId, dev.deviceName))
        appendLine("Klasse ${dev.deviceClass}/${dev.deviceSubclass}/${dev.deviceProtocol}, ${dev.configurationCount} Konfiguration(en)")
        for (ci in 0 until dev.configurationCount) {
            val cfg = dev.getConfiguration(ci)
            appendLine(" Konfiguration ${cfg.id} (${cfg.interfaceCount} Schnittstellen)")
            for (i in 0 until cfg.interfaceCount) {
                val itf = cfg.getInterface(i)
                appendLine("  IF ${itf.id} alt ${itf.alternateSetting}: Klasse ${itf.interfaceClass}/${itf.interfaceSubclass}/${itf.interfaceProtocol}")
                for (e in 0 until itf.endpointCount) {
                    val ep = itf.getEndpoint(e)
                    appendLine("   EP 0x%02x Typ %d max %d".format(ep.address, ep.type, ep.maxPacketSize))
                }
            }
        }
    }
}
