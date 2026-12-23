package app.pocketnetscan.net

/** Rough kind of a device, guessed from everything the scan learned about it. */
enum class DeviceType(val label: String) {
    ROUTER("Router / Gateway"), NETWORK("Switch / Access Point"), PRINTER("Drucker"), NAS("NAS / Speicher"),
    CAMERA("Kamera"), CHROMECAST("Chromecast / Google TV"), MEDIA("TV / Medien"), WINDOWS("Windows-PC"), APPLE_COMPUTER("Mac"), PHONE("Handy / Tablet"),
    IOT("Smart Home"), SERVER("Linux / Server"), VIRTUAL("Virtuelle Maschine"), UNKNOWN("unbekannt");

    companion object {
        private val networkVendors = listOf("cisco", "ubiquiti", "mikrotik", "routerboard", "juniper", "aruba", "hewlett packard enterprise",
            "netgear", "tp-link", "zyxel", "d-link", "lancom", "avm", "draytek", "fortinet", "extreme networks", "ruckus", "allied telesis",
            "meraki", "huawei", "edimax", "linksys", "netgate", "sophos", "watchguard", "palo alto")
        private val iotVendors = listOf("espressif", "tuya", "shelly", "sonoff", "itead", "signify", "philips lighting", "nanoleaf",
            "tado", "netatmo", "ecobee", "eq-3", "bosch smart", "amazon technologies", "google", "xiaomi", "aqara", "lifx", "meross")
        private val cameraVendors = listOf("hikvision", "hangzhou hikvision", "dahua", "axis communications", "reolink", "uniview",
            "mobotix", "hanwha", "vivotek", "foscam", "amcrest")
        private val printerVendors = listOf("brother", "canon", "epson", "seiko epson", "lexmark", "kyocera", "ricoh", "xerox",
            "konica", "sharp", "oki")
        private val nasVendors = listOf("synology", "qnap", "western digital", "buffalo", "asustor", "terramaster", "netapp")
        private val mediaVendors = listOf("sonos", "roku", "lg electronics", "sony", "samsung electronics", "panasonic", "bose",
            "denon", "yamaha", "philips", "tcl", "vestel", "hisense", "nvidia")
        private val vmVendors = listOf("vmware", "microsoft", "xensource", "parallels", "qemu", "red hat")

        fun guess(h: Host, isGateway: Boolean = false): DeviceType {
            val v = h.vendor.lowercase()
            val types = h.services.map { it.type }.toSet()
            val upnp = "${h.upnpName} ${h.upnpModel} ${h.server}".lowercase()
            val snmp = h.snmpDescr.lowercase()
            val model = h.services.firstOrNull { it.type == "_device-info._tcp" }?.txt?.get("model")?.lowercase() ?: ""
            fun anyOf(list: List<String>, s: String) = list.any { s.contains(it) }
            val names = "${h.displayName} ${h.name} ${h.netbios}".lowercase()
            // Samba (Linux, NAS) answers NetBIOS too and calls itself "MacSamba" in _device-info
            val apple = h.appleModel.lowercase()
            val samba = model.startsWith("macsamba") || "samba" in upnp || "samba" in snmp

            return when {
                isGateway -> ROUTER
                anyOf(listOf("switch", "cisco ios", "procurve", "aruba", "junos", "routeros", "edgeswitch", "unifi", "comware",
                    "access point", "fortigate", "lancom"), snmp) -> NETWORK
                types.any { it in setOf("_ipp._tcp", "_ipps._tcp", "_printer._tcp", "_pdl-datastream._tcp", "_ipp-tls._tcp") } ||
                    h.probePort == 9100 || "printer" in upnp || "printer" in snmp || "jetdirect" in snmp -> PRINTER
                anyOf(listOf("synology", "qnap", "diskstation", "nas", "truenas", "readynas", "zimaos", "zimacube", "unraid", "openmediavault"), upnp) ||
                    "_adisk._tcp" in types || model.startsWith("timecapsule") || anyOf(listOf("zimaos", "truenas", "unraid"), names) ||
                    anyOf(nasVendors, v) -> NAS
                "_axis-video._tcp" in types || anyOf(listOf("camera", "ipcam", "nvr", "hikvision", "dahua"), upnp) ||
                    anyOf(cameraVendors, v) -> CAMERA
                // Smart-Home devices by name (Shelly, Tasmota, ESPHome …) before NetBIOS: Shelly Gen3 answers NetBIOS as well
                anyOf(listOf("shelly", "tasmota", "esphome", "sonoff", "tuya", "espressif", "wled", "hue-bridge", "philips-hue"), names) -> IOT
                // "Chromecast/1.x" in the SSDP server header or a _googlecast service: Chromecast, Google/Android TV with Cast
                "chromecast" in upnp || "_googlecast._tcp" in types -> CHROMECAST
                // Apple: model from _device-info or AirPlay, else the Bonjour name ("MacBook-Air-von-…") – before MEDIA,
                // because every Mac offers AirPlay
                apple.startsWith("appletv") || apple.startsWith("audioaccessory") -> MEDIA
                apple.startsWith("iphone") || apple.startsWith("ipad") || apple.startsWith("ipod") || "_apple-mobdev2._tcp" in types ||
                    Regex("iphone|ipad").containsMatchIn(names) -> PHONE
                apple.isNotEmpty() || Regex("macbook|imac|mac-?mini|mac-?pro|mac-?studio").containsMatchIn(names) -> APPLE_COMPUTER
                types.any { it in setOf("_googlecast._tcp", "_airplay._tcp", "_raop._tcp", "_spotify-connect._tcp", "_sonos._tcp",
                    "_amzn-wplay._tcp", "_androidtvremote2._tcp", "_nvstream._tcp") } ||
                    anyOf(listOf("mediarenderer", "tv", "television", "chromecast", "sonos", "fire tv", "roku"), upnp) -> MEDIA
                (h.netbios.isNotEmpty() && !samba && "_ssh._tcp" !in types && 22 !in h.openPorts) || h.probePort == 3389 ||
                    3389 in h.openPorts || "windows" in snmp -> WINDOWS
                types.any { it in setOf("_hap._tcp", "_hap._udp", "_matter._tcp", "_hue._tcp", "_shelly._tcp", "_esphomelib._tcp",
                    "_home-assistant._tcp", "_mqtt._tcp") } || anyOf(iotVendors, v) -> IOT
                anyOf(networkVendors, v) || anyOf(listOf("router", "gateway", "fritz!box", "access point"), upnp) -> NETWORK
                anyOf(vmVendors, v) -> VIRTUAL
                h.randomMac || "_companion-link._tcp" in types -> PHONE
                anyOf(mediaVendors, v) -> MEDIA
                anyOf(printerVendors, v) -> PRINTER   // weak hint: only when no service or port said otherwise
                samba || "_ssh._tcp" in types || "_workstation._tcp" in types || h.probePort == 22 || 22 in h.openPorts || "linux" in snmp ||
                    v.contains("raspberry") || v.contains("super micro") || v.contains("dell") -> SERVER
                else -> UNKNOWN
            }
        }
    }
}
