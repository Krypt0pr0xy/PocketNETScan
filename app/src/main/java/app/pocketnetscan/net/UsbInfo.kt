package app.pocketnetscan.net

import android.content.Context
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager

/** A USB device plugged into the phone, with what we know about network adapters. */
data class UsbItem(val vid: Int, val pid: Int, val name: String, val chip: String, val kind: String) {
    val id: String get() = "%04x:%04x".format(vid, pid)
}

/** Attached USB devices with readable chip names and device kinds (for the LAN tab and the console). */
object UsbInfo {
    /** Known USB network chips (VID:PID). Phase 4 adds own drivers for them. */
    val chips: Map<Int, String> = mapOf(
        0x0bda8152 to "Realtek RTL8152 (100 Mbit/s)",
        0x0bda8153 to "Realtek RTL8153 (1 Gbit/s)",
        0x0bda8156 to "Realtek RTL8156 (2,5 Gbit/s)",
        0x0bda8157 to "Realtek RTL8157 (5 Gbit/s)",
        0x0b951790 to "ASIX AX88179 (1 Gbit/s)",
        0x0b957720 to "ASIX AX88772 (100 Mbit/s)",
        0x0b95772a to "ASIX AX88772A (100 Mbit/s)",
        0x0b95772b to "ASIX AX88772B (100 Mbit/s)",
        0x23570601 to "TP-Link UE300 (Realtek RTL8153)",
        0x17ef720c to "Lenovo (Realtek RTL8153)",
        0x04247500 to "Microchip LAN7500 (1 Gbit/s)",
        0x04247800 to "Microchip LAN7800 (1 Gbit/s)",
        0x0424ec00 to "Microchip LAN9512/9514 (100 Mbit/s)",
    )

    fun chip(vid: Int, pid: Int): String = chips[(vid shl 16) or pid] ?: ""

    /** Kind from the USB interface classes (CDC-ECM/NCM are standard network classes). */
    fun kind(dev: UsbDevice): String {
        var k = ""
        for (i in 0 until dev.interfaceCount) {
            val itf = dev.getInterface(i)
            if (itf.interfaceClass == UsbConstants.USB_CLASS_COMM) when (itf.interfaceSubclass) {
                0x06 -> k = "Netzwerk (CDC-ECM)"
                0x0d -> k = "Netzwerk (CDC-NCM)"
                0x02 -> if (k.isEmpty()) k = "Seriell (CDC-ACM)"
            }
            if (k.isEmpty() && itf.interfaceClass == UsbConstants.USB_CLASS_VENDOR_SPEC) k = "herstellerspezifisch"
            if (k.isEmpty() && itf.interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE) k = "Speicher"
            if (k.isEmpty() && itf.interfaceClass == UsbConstants.USB_CLASS_HID) k = "Eingabegerät"
        }
        return k
    }

    fun list(ctx: Context): List<UsbItem> {
        val um = ctx.getSystemService(Context.USB_SERVICE) as? UsbManager ?: return emptyList()
        return um.deviceList.values.map { d ->
            // product/manufacturer strings need USB permission on Android 10+; without it they throw
            val name = try { listOfNotNull(d.manufacturerName, d.productName).joinToString(" ") } catch (_: SecurityException) { "" }
            val chip = chip(d.vendorId, d.productId)
            UsbItem(d.vendorId, d.productId, name, chip, if (chip.isNotEmpty()) "Netzwerk" else kind(d))
        }.sortedBy { it.id }
    }
}
