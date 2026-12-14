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
import app.pocketnetscan.stack.Rtl8153Format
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
 * Realtek RTL8153 / RTL8153B (USB 3 Gigabit) in vendor mode. Register access (PLA/USB OCP, PHY via
 * OCP), init and start sequences after the Linux driver r8152.c (r8153_init, r8153_first_init,
 * rtl8153_enable). PHY firmware patches and power saving (U1/U2, ALDPS, UPS) are left out.
 */
class Rtl8153(dev: UsbDevice, conn: UsbDeviceConnection, log: (String) -> Unit) : UsbNic(dev, conn, log) {
    override val driverName = "RTL8153"
    override var mac: ByteArray = ByteArray(6)
    private var ocpBase = -1
    private var rcr = 0L
    private var version = 0
    private var lastSpeed = -1
    /** RTL8153B (VER_08/09/14) uses partly other registers and units. */
    private val isB get() = version == 0x6000 || version == 0x6010 || version == 0x6400

    // --- register access: request 0x05, value = address (dword aligned), index = MCU type | byte enables
    private fun getRegs(addr: Int, type: Int, len: Int): ByteArray {
        val b = ByteArray(len)
        val n = conn.controlTransfer(0xC0, 0x05, addr, type, b, len, 1000)
        if (n < len) throw IOException("RTL8153: Lesen %04x fehlgeschlagen ($n)".format(addr))
        return b
    }
    private fun setRegs(addr: Int, index: Int, data: ByteArray) {
        val n = conn.controlTransfer(0x40, 0x05, addr, index, data, data.size, 1000)
        if (n < 0) throw IOException("RTL8153: Schreiben %04x fehlgeschlagen".format(addr))
    }
    private fun le32(v: Long) = ByteArray(4) { (v shr (8 * it)).toByte() }
    private fun rd32(type: Int, addr: Int): Long = getRegs(addr and 3.inv(), type, 4).let { b -> (0..3).fold(0L) { a, i -> a or ((b[i].toLong() and 255) shl (8 * i)) } }
    private fun rd16(type: Int, addr: Int): Int = ((rd32(type, addr) shr ((addr and 2) * 8)) and 0xFFFF).toInt()
    private fun rd8(type: Int, addr: Int): Int = ((rd32(type, addr) shr ((addr and 3) * 8)) and 0xFF).toInt()
    private fun wr32(type: Int, addr: Int, v: Long) = setRegs(addr, type or 0xFF, le32(v))
    private fun wr16(type: Int, addr: Int, v: Int) {
        val shift = addr and 2
        setRegs(addr and 3.inv(), type or (0x33 shl shift), le32((v.toLong() and 0xFFFF) shl (shift * 8)))
    }
    private fun wr8(type: Int, addr: Int, v: Int) {
        val shift = addr and 3
        setRegs(addr and 3.inv(), type or (0x11 shl shift), le32((v.toLong() and 0xFF) shl (shift * 8)))
    }
    private fun set16(type: Int, addr: Int, bits: Int) = wr16(type, addr, rd16(type, addr) or bits)
    private fun clr16(type: Int, addr: Int, bits: Int) = wr16(type, addr, rd16(type, addr) and bits.inv())
    private fun set8(type: Int, addr: Int, bits: Int) = wr8(type, addr, rd8(type, addr) or bits)
    private fun clr8(type: Int, addr: Int, bits: Int) = wr8(type, addr, rd8(type, addr) and bits.inv())

    /** PHY registers through the OCP window at 0xB000. */
    private fun ocpPhyAddr(addr: Int): Int {
        val base = addr and 0xF000
        if (base != ocpBase) { wr16(PLA, PLA_OCP_GPHY_BASE, base); ocpBase = base }
        return (addr and 0x0FFF) or 0xB000
    }
    private fun phyRead(addr: Int) = rd16(PLA, ocpPhyAddr(addr))
    private fun phyWrite(addr: Int, v: Int) = wr16(PLA, ocpPhyAddr(addr), v)
    private fun mdioRead(reg: Int) = phyRead(OCP_BASE_MII + reg * 2)
    private fun mdioWrite(reg: Int, v: Int) = phyWrite(OCP_BASE_MII + reg * 2, v)

    private fun waitFor(what: String, tries: Int = 500, ms: Long = 20, ok: () -> Boolean) {
        repeat(tries) { if (ok()) return; Thread.sleep(ms) }
        log("RTL8153: Zeitüberschreitung bei $what")
    }

    /** Switches to the vendor configuration (interface class 0xFF), like rtl8152_cfgselector in Linux. */
    private fun selectVendorConfig(): UsbInterface {
        val cfg = (0 until dev.configurationCount).map { dev.getConfiguration(it) }
            .firstOrNull { it.interfaceCount > 0 && it.getInterface(0).interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC }
            ?: throw IOException("RTL8153: keine Hersteller-Konfiguration (nur ECM?)")
        val cur = ByteArray(1)
        conn.controlTransfer(0x80, 0x08, 0, 0, cur, 1, 1000)   // GET_CONFIGURATION
        if ((cur[0].toInt() and 255) != cfg.id) {
            // interfaces of the active configuration must be free before switching
            for (ci in 0 until dev.configurationCount) {
                val c = dev.getConfiguration(ci)
                if (c.id != (cur[0].toInt() and 255)) continue
                for (i in 0 until c.interfaceCount) c.getInterface(i).let { if (conn.claimInterface(it, true)) conn.releaseInterface(it) }
            }
            if (!conn.setConfiguration(cfg)) throw IOException("RTL8153: Umschalten auf Konfiguration ${cfg.id} fehlgeschlagen")
            log("RTL8153: Konfiguration ${cur[0].toInt() and 255} → ${cfg.id}")
            Thread.sleep(200)
        }
        return (0 until cfg.interfaceCount).map { cfg.getInterface(it) }.first { it.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC && it.endpointCount >= 2 }
    }

    override fun init() {
        val itf = selectVendorConfig()
        claim(itf)
        endpoints(itf)
        version = ((rd32(PLA, PLA_TCR0) shr 16) and VERSION_MASK.toLong()).toInt()
        val known = version in listOf(0x5c00, 0x5c10, 0x5c20, 0x5c30, 0x6000, 0x6010, 0x6400)
        log("RTL8153: Chip-Version 0x%04x%s".format(version, if (isB) " (RTL8153B)" else " (RTL8153)"))
        if (!known) throw IOException("RTL8153: Chip-Version 0x%04x wird noch nicht unterstützt (RTL8152/8156?)".format(version))

        // --- r8153_init / r8153b_init (essential part)
        u1u2(false)
        waitFor("Autoload") { rd16(PLA, PLA_BOOT_CTRL) and AUTOLOAD_DONE != 0 }
        waitFor("PHY") { (phyRead(OCP_PHY_STATUS) and 7).let { it == PHY_LAN_ON || it == PHY_PWRDN || it == PHY_EXT_INIT } }
        mdioRead(MII_BMCR).let { if (it and BMCR_PDOWN != 0) mdioWrite(MII_BMCR, it and BMCR_PDOWN.inv()) }
        waitFor("PHY an") { (phyRead(OCP_PHY_STATUS) and 7) == PHY_LAN_ON }
        clr16(USB, USB_U2P3_CTRL, 1)
        clr16(USB, USB_POWER_CUT, if (isB) PWR_EN else PWR_EN or PHASE2_EN)
        clr16(USB, USB_MISC_0, PCUT_STATUS)
        if (isB) { clr8(USB, USB_POWER_CUT, UPS_EN or USP_PREWAKE); clr8(USB, USB_MISC_2, UPS_FORCE_PWR_DOWN) }
        clr16(USB, USB_USB_CTRL, RX_AGG_DISABLE or RX_ZERO_EN)   // RX aggregation on

        // --- rtl8153_up → r8153_first_init
        phyWrite(OCP_POWER_CFG, phyRead(OCP_POWER_CFG) and EN_ALDPS.inv())   // ALDPS off
        set16(PLA, PLA_MISC_1, RXDY_GATED_EN)
        if (isB) wr8(PLA, PLA_TEREDO_CFG, 0xFF) else clr16(PLA, PLA_TEREDO_CFG, TEREDO_SEL or TEREDO_RS_EVENT_MASK or OOB_TEREDO_EN)
        wr16(PLA, PLA_WDT6_CTRL, WDT6_SET_MODE)
        wr16(PLA, PLA_REALWOW_TIMER, 0)
        wr32(PLA, PLA_TEREDO_TIMER, 0)
        wr32(PLA, PLA_RCR, rd32(PLA, PLA_RCR) and RCR_ACPT_ALL.inv())
        nicReset()
        resetBmu()
        clr8(PLA, PLA_OOB_CTRL, NOW_IS_OOB)
        clr16(PLA, PLA_SFF_STS_7, MCU_BORW_EN)
        waitFor("Link-Liste", 1000, 2) { rd8(PLA, PLA_OOB_CTRL) and LINK_LIST_READY != 0 }
        set16(PLA, PLA_SFF_STS_7, RE_INIT_LL)
        waitFor("Link-Liste", 1000, 2) { rd8(PLA, PLA_OOB_CTRL) and LINK_LIST_READY != 0 }
        clr16(PLA, PLA_CPCR, CPCR_RX_VLAN)                        // VLAN tags stay in the frame
        wr16(PLA, PLA_RMS, 1500 + 18 + 4)
        wr8(PLA, PLA_MTPS, MTPS_JUMBO)
        set16(PLA, PLA_TCR0, TCR0_AUTO_FIFO)
        nicReset()
        wr32(PLA, PLA_RXFIFO_CTRL0, RXFIFO_THR1_NORMAL)
        wr16(PLA, PLA_RXFIFO_CTRL1, RXFIFO_THR2_NORMAL)
        wr16(PLA, PLA_RXFIFO_CTRL2, RXFIFO_THR3_NORMAL)
        wr32(PLA, PLA_TXFIFO_CTRL, TXFIFO_THR_NORMAL2)
        if (isB) { wr32(USB, USB_RX_BUF_TH, RX_THR_B); clr16(PLA, PLA_MAC_PWR_CTRL3, PLA_MCU_SPDWN_EN) }
        set8(PLA, PLA_CONFIG6, LANWAKE_CLR_EN)
        clr8(PLA, PLA_LWAKE_CTRL_REG, LANWAKE_PIN)
        clr16(USB, USB_SSPHYLINK1, DELAY_PHY_PWR_CHG)

        // --- MAC: PLA_BACKUP holds the factory address, PLA_IDR the active one
        var m = getRegs(PLA_BACKUP, PLA, 8).copyOf(6)
        if (m.all { it == 0.toByte() } || m[0].toInt() and 1 != 0) m = getRegs(PLA_IDR, PLA, 8).copyOf(6)
        if (m.all { it == 0.toByte() } || m.all { it == 0xFF.toByte() } || m[0].toInt() and 1 != 0)
            m = byteArrayOf(0x02, 0x50, 0x4E, 0x53, (System.nanoTime() shr 8).toByte(), System.nanoTime().toByte())
        mac = m
        wr8(PLA, PLA_CRWECR, CRWECR_CONFIG)
        setRegs(PLA_IDR, PLA or 0xFF, mac.copyOf(4))
        setRegs(PLA_IDR + 4, PLA or 0x33, byteArrayOf(mac[4], mac[5], 0, 0))
        wr8(PLA, PLA_CRWECR, CRWECR_NORAML)

        // --- RX early settings (rtl8153_enable), receive filter, then RX/TX on (rtl_enable)
        val early = RX_BUF - (1500 + 18 + 4 + Rtl8153Format.RX_DESC + 8)
        if (isB) {
            wr16(USB, USB_RX_EARLY_TIMEOUT, 128 / 8); wr16(USB, USB_RX_EXTRA_AGGR_TMR, 15000 / 8); wr16(USB, USB_RX_EARLY_SIZE, early / 8)
        } else {
            wr16(USB, USB_RX_EARLY_TIMEOUT, 85000 / 8); wr16(USB, USB_RX_EARLY_SIZE, early / 4)
        }
        rcr = RCR_APM or RCR_AB or RCR_AM
        setRegs(PLA_MAR, PLA or 0xFF, ByteArray(8) { 0xFF.toByte() })   // all multicast (LLDP, mDNS, IPv6)
        wr32(PLA, PLA_RCR, rcr)
        clr16(PLA, PLA_FMC, FMC_FCR_MCU_EN); set16(PLA, PLA_FMC, FMC_FCR_MCU_EN)
        set8(PLA, PLA_CR, CR_RE or CR_TE)
        if (isB) wr8(USB, USB_UPT_RXDMA_OWN, OWN_UPDATE or OWN_CLEAR)
        clr16(PLA, PLA_MISC_1, RXDY_GATED_EN)

        // auto-negotiation
        mdioWrite(MII_BMCR, BMCR_ANENABLE or BMCR_ANRESTART)
        log("RTL8153: MAC ${mac.joinToString(":") { "%02x".format(it) }}")
    }

    private fun u1u2(on: Boolean) {
        if (isB) { if (on) set16(USB, USB_LPM_CONFIG, 1) else clr16(USB, USB_LPM_CONFIG, 1) }
        else { val v = if (on) 0xFFFFFFFFL else 0L; wr32(USB, USB_TOLERANCE, v); setRegs(USB_TOLERANCE + 4, USB or 0x33, le32(v)) }
    }

    private fun nicReset() {
        wr8(PLA, PLA_CR, CR_RST)
        waitFor("Reset", 1000, 1) { rd8(PLA, PLA_CR) and CR_RST == 0 }
    }

    private fun resetBmu() {
        clr8(USB, USB_BMU_RESET, BMU_RESET_EP_IN or BMU_RESET_EP_OUT)
        set8(USB, USB_BMU_RESET, BMU_RESET_EP_IN or BMU_RESET_EP_OUT)
    }

    override fun setPromiscuous(on: Boolean) {
        rcr = if (on) rcr or RCR_AAP else rcr and RCR_AAP.inv()
        try { wr32(PLA, PLA_RCR, rcr) } catch (e: IOException) { log(e.message ?: "promisc") }
    }

    override fun pollStatus(): LinkStatus {
        val s = rd16(PLA, PLA_PHYSTATUS)
        val up = s and LINK_STATUS != 0
        val mbps = when { s and S1000 != 0 -> 1000; s and S100 != 0 -> 100; else -> 10 }
        val full = s and FULL_DUP != 0
        val key = if (up) s and 0xFF else -1
        if (key != lastSpeed) {
            lastSpeed = key
            if (up) {
                // inter-frame gap after rtl_set_ifg: 144 ns for half duplex 10/100
                val tcr1 = rd16(PLA, PLA_TCR1) and IFG_MASK.inv()
                wr16(PLA, PLA_TCR1, tcr1 or if (mbps < 1000 && !full) IFG_144NS else IFG_96NS)
                log("RTL8153: Link $mbps Mbit/s ${if (full) "voll" else "halb"}duplex")
            }
        }
        return LinkStatus(up, if (up) mbps else 0, full)
    }

    override val rxBufferSize = RX_BUF
    override fun decode(buf: ByteArray, len: Int) = Rtl8153Format.parseRx(buf, len)
    override fun encode(frame: ByteArray) = Rtl8153Format.buildTx(frame)
    override fun needsZlp() = false   // r8152 in Linux sends no zero-length packets either

    companion object {
        const val PLA = 0x0100; const val USB = 0x0000
        const val RX_BUF = 16 * 1024
        const val VERSION_MASK = 0x7cf0
        const val PLA_IDR = 0xc000; const val PLA_RCR = 0xc010; const val PLA_RMS = 0xc016; const val PLA_RXFIFO_CTRL0 = 0xc0a0
        const val PLA_RXFIFO_CTRL1 = 0xc0a4; const val PLA_RXFIFO_CTRL2 = 0xc0a8; const val PLA_FMC = 0xc0b4; const val PLA_TEREDO_CFG = 0xc0bc
        const val PLA_MAR = 0xcd00; const val PLA_BACKUP = 0xd000; const val PLA_TEREDO_TIMER = 0xd2cc; const val PLA_REALWOW_TIMER = 0xd2e8
        const val PLA_BOOT_CTRL = 0xe004; const val PLA_LWAKE_CTRL_REG = 0xe007; const val PLA_MAC_PWR_CTRL3 = 0xe0cc; const val PLA_WDT6_CTRL = 0xe428
        const val PLA_TCR0 = 0xe610; const val PLA_TCR1 = 0xe612; const val PLA_MTPS = 0xe615; const val PLA_TXFIFO_CTRL = 0xe618
        const val PLA_CR = 0xe813; const val PLA_CRWECR = 0xe81c; const val PLA_OOB_CTRL = 0xe84f; const val PLA_CPCR = 0xe854; const val PLA_MISC_1 = 0xe85a
        const val PLA_OCP_GPHY_BASE = 0xe86c; const val PLA_SFF_STS_7 = 0xe8de; const val PLA_PHYSTATUS = 0xe908; const val PLA_CONFIG6 = 0xe90a
        const val USB_LPM_CONFIG = 0xcfd8; const val USB_USB_CTRL = 0xd406; const val USB_RX_BUF_TH = 0xd40c; const val USB_RX_EARLY_TIMEOUT = 0xd42c
        const val USB_RX_EARLY_SIZE = 0xd42e; const val USB_RX_EXTRA_AGGR_TMR = 0xd432; const val USB_UPT_RXDMA_OWN = 0xd437; const val USB_TOLERANCE = 0xd490
        const val USB_BMU_RESET = 0xd4b0; const val USB_POWER_CUT = 0xd80a; const val USB_MISC_0 = 0xd81a; const val USB_MISC_2 = 0xcfff
        const val USB_SSPHYLINK1 = 0xb426; const val USB_U2P3_CTRL = 0xb460
        const val OCP_BASE_MII = 0xa400; const val OCP_PHY_STATUS = 0xa420; const val OCP_POWER_CFG = 0xa430
        const val RCR_AAP = 1L; const val RCR_APM = 2L; const val RCR_AM = 4L; const val RCR_AB = 8L; const val RCR_ACPT_ALL = 15L
        const val CR_RST = 0x10; const val CR_RE = 0x08; const val CR_TE = 0x04; const val CRWECR_NORAML = 0x00; const val CRWECR_CONFIG = 0xc0
        const val NOW_IS_OOB = 0x80; const val LINK_LIST_READY = 0x02; const val MCU_BORW_EN = 0x4000; const val RE_INIT_LL = 0x8000
        const val RXFIFO_THR1_NORMAL = 0x00080002L; const val RXFIFO_THR2_NORMAL = 0x00a0; const val RXFIFO_THR3_NORMAL = 0x0110; const val TXFIFO_THR_NORMAL2 = 0x01000008L
        const val RXDY_GATED_EN = 0x0008; const val FMC_FCR_MCU_EN = 0x0001; const val TCR0_AUTO_FIFO = 0x0080; const val MTPS_JUMBO = 12 * 1024 / 64
        const val TEREDO_SEL = 0x8000; const val TEREDO_RS_EVENT_MASK = 0x00fe; const val OOB_TEREDO_EN = 0x0001; const val WDT6_SET_MODE = 0x0010
        const val CPCR_RX_VLAN = 0x0040; const val RX_THR_B = 0x00010001L; const val PLA_MCU_SPDWN_EN = 1 shl 14
        const val LANWAKE_CLR_EN = 1; const val LANWAKE_PIN = 0x80; const val DELAY_PHY_PWR_CHG = 2
        const val BMU_RESET_EP_IN = 1; const val BMU_RESET_EP_OUT = 2; const val AUTOLOAD_DONE = 2
        const val PWR_EN = 1; const val PHASE2_EN = 8; const val PCUT_STATUS = 1; const val UPS_EN = 1 shl 4; const val USP_PREWAKE = 1 shl 5; const val UPS_FORCE_PWR_DOWN = 1
        const val RX_AGG_DISABLE = 0x0010; const val RX_ZERO_EN = 0x0080; const val OWN_UPDATE = 1; const val OWN_CLEAR = 2
        const val PHY_EXT_INIT = 2; const val PHY_LAN_ON = 3; const val PHY_PWRDN = 5; const val EN_ALDPS = 0x0004
        const val MII_BMCR = 0; const val BMCR_PDOWN = 0x0800; const val BMCR_ANENABLE = 0x1000; const val BMCR_ANRESTART = 0x0200
        const val FULL_DUP = 1; const val LINK_STATUS = 2; const val S100 = 0x08; const val S1000 = 0x10
        const val IFG_MASK = (1 shl 3) or (1 shl 9) or (1 shl 8); const val IFG_144NS = 1 shl 9; const val IFG_96NS = (1 shl 9) or (1 shl 8)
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
        0x0bda8153 to Match("Realtek RTL8153") { d, c, l -> Rtl8153(d, c, l) },
        0x0bda8053 to Match("Realtek RTL8153 (Typ 2)") { d, c, l -> Rtl8153(d, c, l) },
        0x0bda8155 to Match("Realtek RTL8153 (Typ 3)") { d, c, l -> Rtl8153(d, c, l) },
        0x23570601 to Match("TP-Link UE300 (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x23570602 to Match("TP-Link (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x17ef720c to Match("Lenovo (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x17ef7205 to Match("Lenovo (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x17ef3069 to Match("Lenovo (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x17ef3082 to Match("Lenovo (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x17ef304f to Match("Lenovo (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x17ef3062 to Match("Lenovo (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x17efa387 to Match("Lenovo (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x045e07ab to Match("Microsoft (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x045e07c6 to Match("Microsoft (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x045e0927 to Match("Microsoft (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x04e8a101 to Match("Samsung (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x13b10041 to Match("Linksys (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x095509ff to Match("Nvidia (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x2001b301 to Match("D-Link (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
        0x413cb097 to Match("Dell (RTL8153)") { d, c, l -> Rtl8153(d, c, l) },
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
