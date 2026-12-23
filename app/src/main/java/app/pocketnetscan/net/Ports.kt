package app.pocketnetscan.net

/** Port presets and names of well-known services (built in, offline). */
object Ports {
    val names: Map<Int, String> = mapOf(
        20 to "FTP-Daten", 21 to "FTP", 22 to "SSH", 23 to "Telnet", 25 to "SMTP", 53 to "DNS",
        67 to "DHCP", 69 to "TFTP", 80 to "HTTP", 88 to "Kerberos", 102 to "S7 (Siemens)", 110 to "POP3",
        111 to "RPC", 123 to "NTP", 135 to "MS-RPC", 137 to "NetBIOS-NS", 139 to "NetBIOS/SMB", 143 to "IMAP",
        161 to "SNMP", 162 to "SNMP-Trap", 179 to "BGP", 389 to "LDAP", 443 to "HTTPS", 445 to "SMB",
        465 to "SMTPS", 500 to "IKE", 502 to "Modbus", 514 to "Syslog", 515 to "LPD", 548 to "AFP",
        554 to "RTSP", 587 to "SMTP-Submission", 623 to "IPMI", 631 to "IPP", 636 to "LDAPS",
        873 to "rsync", 902 to "VMware", 993 to "IMAPS", 995 to "POP3S", 1080 to "SOCKS",
        1194 to "OpenVPN", 1433 to "MS-SQL", 1521 to "Oracle", 1723 to "PPTP", 1883 to "MQTT",
        1900 to "SSDP/UPnP", 2049 to "NFS", 2222 to "SSH (alt)", 2375 to "Docker", 2376 to "Docker TLS",
        3000 to "HTTP (Dev/Grafana)", 3128 to "Proxy", 3260 to "iSCSI", 3306 to "MySQL", 3389 to "RDP",
        3478 to "STUN", 4443 to "HTTPS (alt)", 4840 to "OPC UA", 5000 to "Web/UPnP (Synology DSM, AirPlay am Mac)",
        5001 to "Synology HTTPS", 5060 to "SIP", 5061 to "SIP-TLS", 5353 to "mDNS", 5432 to "PostgreSQL",
        5671 to "AMQPS", 5672 to "AMQP", 5900 to "VNC", 5985 to "WinRM", 5986 to "WinRM HTTPS",
        6379 to "Redis", 6443 to "Kubernetes", 6667 to "IRC", 7547 to "TR-069", 8000 to "HTTP (alt)",
        8006 to "Proxmox", 8008 to "HTTP (alt)", 8080 to "HTTP-Proxy", 8081 to "HTTP (alt)",
        8086 to "InfluxDB", 8123 to "Home Assistant", 8291 to "MikroTik Winbox", 8443 to "HTTPS (alt)",
        8883 to "MQTT TLS", 8888 to "HTTP (alt)", 9000 to "HTTP (alt)", 9090 to "Prometheus/Cockpit",
        9100 to "Drucker (RAW)", 9200 to "Elasticsearch", 9443 to "HTTPS (alt)", 10000 to "Webmin",
        11211 to "Memcached", 27017 to "MongoDB", 32400 to "Plex", 47808 to "BACnet", 49152 to "UPnP",
    )

    fun name(port: Int): String = names[port] ?: ""

    /**
     * Name of a port on a known device: 5000/7000 is AirPlay on Macs (macOS AirPlay receiver),
     * 5000/5001 the web interface on a Synology, else the generic name.
     */
    fun name(port: Int, h: Host?): String = when {
        h == null -> name(port)
        port in setOf(5000, 7000) && h.isApple -> "AirPlay"
        port == 5000 && h.isSynology -> "Synology DSM"
        port == 5001 && h.isSynology -> "Synology HTTPS"
        port == 5001 -> "HTTPS (alt)"
        port == 5000 -> "Web/UPnP"
        else -> name(port)
    }

    /** Short tag for a port on a known device (see [name] with host). */
    fun short(port: Int, h: Host?, translate: (String) -> String = { it }): String =
        name(port, h).takeIf { it.isNotEmpty() }?.let(translate)?.substringBefore(" (")?.substringAfterLast('/')?.takeIf { it.length <= 12 } ?: port.toString()

    /** Like [action], but nothing to open for AirPlay on a Mac. */
    fun action(port: Int, host: String, h: Host?): Action? =
        if (h != null && port in setOf(5000, 7000) && h.isApple) null else action(port, host)

    /**
     * Service ports checked on every device after the network scan, so the device list shows what
     * each device offers (web interface, SSH, file sharing, printer, remote desktop, camera stream …).
     */
    val quick = listOf(21, 22, 23, 53, 80, 139, 443, 445, 548, 554, 631, 1883, 3389, 5000, 5001, 5900, 8080, 8123, 8443, 9100)

    /**
     * Short label for a port tag: the (translated) service name without details in brackets and
     * only its last part ("NetBIOS/SMB" -> "SMB"), else the number.
     */
    fun short(port: Int, translate: (String) -> String = { it }): String =
        names[port]?.let(translate)?.substringBefore(" (")?.substringAfterLast('/')?.takeIf { it.length <= 12 } ?: port.toString()

    /** What can be opened on an open port: [url] goes to another app (browser, file manager, VNC …) or, if [inApp], to the SSH/Telnet console. */
    data class Action(val label: String, val url: String, val inApp: Boolean = false)

    private val httpPorts = setOf(80, 631, 3000, 5000, 8000, 8008, 8080, 8081, 8086, 8123, 8888, 9000, 9090, 10000, 32400)
    private val httpsPorts = setOf(443, 4443, 5001, 8006, 8443, 9443)

    /** Action for an open [port] on [host] (IPv4 address or name), null if there is nothing to open. */
    fun action(port: Int, host: String): Action? = when (port) {
        22, 2222 -> Action("SSH", "ssh://$host:$port", inApp = true)
        23 -> Action("Telnet", "telnet://$host:$port", inApp = true)
        80 -> Action("Im Browser", "http://$host/")
        443 -> Action("Im Browser", "https://$host/")
        in httpPorts -> Action("Im Browser", "http://$host:$port/")
        in httpsPorts -> Action("Im Browser", "https://$host:$port/")
        21 -> Action("FTP öffnen", "ftp://$host/")
        139, 445 -> Action("Freigaben", "smb://$host/")
        554 -> Action("Stream", "rtsp://$host:$port/")
        5900, 5901 -> Action("VNC", "vnc://$host:$port")
        3389 -> Action("Remotedesktop", "rdp://full%20address=s:$host:$port")
        else -> null
    }

    /** Ports used to find hosts that do not answer ping (TCP probe: open or refused = host exists). */
    val probe = listOf(80, 443, 22, 445, 139, 53, 8080, 3389, 554, 9100, 62078, 5353, 7000)

    enum class Preset(val label: String, val spec: String) {
        COMMON("Häufige Ports", (listOf(21, 22, 23, 25, 53, 80, 110, 111, 135, 139, 143, 161, 389, 443, 445, 465, 502, 514, 515, 548, 554,
            587, 623, 631, 636, 873, 993, 995, 1433, 1521, 1723, 1883, 2049, 2375, 3000, 3306, 3389, 4840, 5000, 5001, 5060, 5432,
            5900, 5985, 6379, 7547, 8000, 8006, 8080, 8081, 8123, 8291, 8443, 8883, 8888, 9000, 9090, 9100, 9443, 10000, 27017,
            32400, 49152)).joinToString(",")),
        WEB("Web", "80,443,8000,8008,8080,8081,8443,8888,9000,9443,3000,4443,5000,5001,8006,10000"),
        WINDOWS("Windows", "88,135,137,139,389,445,636,1433,3389,5985,5986"),
        DEVICES("Netzwerkgeräte", "22,23,80,161,443,514,623,830,8291,8443,7547,4840,502,102,47808"),
        LOW("1–1024", "1-1024"),
        ALL("Alle (1–65535)", "1-65535"),
    }

    /** Parses "22,80,8000-8100" into a sorted list of distinct ports; null on a syntax error. */
    fun parse(spec: String): List<Int>? {
        val out = sortedSetOf<Int>()
        for (raw in spec.split(',', ';', ' ')) {
            val t = raw.trim()
            if (t.isEmpty()) continue
            val d = t.indexOf('-')
            if (d < 0) {
                val p = t.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                out += p
            } else {
                val a = t.substring(0, d).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                val b = t.substring(d + 1).trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                if (b < a) return null
                for (p in a..b) out += p
            }
        }
        return if (out.isEmpty()) null else out.toList()
    }
}
