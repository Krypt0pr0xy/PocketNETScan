package app.pocketnetscan.data

import app.pocketnetscan.net.Host
import app.pocketnetscan.net.Ipv4
import app.pocketnetscan.net.Json
import app.pocketnetscan.net.PortResult
import app.pocketnetscan.net.WifiAp
import app.pocketnetscan.net.WifiMath
import java.io.File

/** Note for one device (matched by MAC, else by IP). */
data class DeviceNote(val key: String, val name: String, val note: String)

/** Settings per customer or site. */
data class Profile(
    val name: String,
    val notes: String = "",
    val ip: String = "", val prefix: Int = 24, val gateway: String = "", val dns: String = "", val vlan: Int = 0,
    val snmpCommunity: String = "public",
    val devices: List<DeviceNote> = emptyList(),
) {
    fun noteFor(h: Host): DeviceNote? = devices.firstOrNull { (h.mac.isNotEmpty() && it.key.equals(h.mac, true)) || it.key == h.address }

    fun toMap() = mapOf("name" to name, "notes" to notes, "ip" to ip, "prefix" to prefix, "gateway" to gateway, "dns" to dns, "vlan" to vlan,
        "snmp" to snmpCommunity, "devices" to devices.map { mapOf("key" to it.key, "name" to it.name, "note" to it.note) })

    companion object {
        fun from(m: Map<*, *>) = Profile(
            m["name"]?.toString() ?: "?", m["notes"]?.toString() ?: "", m["ip"]?.toString() ?: "", Json.num(m["prefix"]).toInt().takeIf { it > 0 } ?: 24,
            m["gateway"]?.toString() ?: "", m["dns"]?.toString() ?: "", Json.num(m["vlan"]).toInt(), m["snmp"]?.toString() ?: "public",
            (m["devices"] as? List<*>)?.mapNotNull { d -> (d as? Map<*, *>)?.let { DeviceNote(it["key"].toString(), it["name"]?.toString() ?: "", it["note"]?.toString() ?: "") } } ?: emptyList())
    }
}

/** Profiles as JSON in one file; the active one is remembered by name. */
class ProfileStore(private val file: File) {
    data class Data(val profiles: List<Profile> = emptyList(), val active: String = "")

    fun load(): Data = try {
        val m = Json.parse(file.readText()) as Map<*, *>
        Data((m["profiles"] as List<*>).map { Profile.from(it as Map<*, *>) }, m["active"]?.toString() ?: "")
    } catch (_: Exception) { Data() }

    fun save(d: Data) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(Json.write(mapOf("active" to d.active, "profiles" to d.profiles.map { it.toMap() })))
        tmp.renameTo(file)
    }
}

/** CSV exports (semicolon separated: opens directly in Excel with German settings). */
object Csv {
    private fun cell(v: Any?): String {
        val s = v?.toString() ?: ""
        return if (s.any { it == ';' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }

    fun table(header: List<String>, rows: List<List<Any?>>): String =
        "\uFEFF" + (listOf(header) + rows).joinToString("\r\n") { r -> r.joinToString(";") { cell(it) } } + "\r\n"

    fun wifi(aps: List<WifiAp>, vendor: (String) -> String) = table(
        listOf("SSID", "BSSID", "Hersteller", "Signal dBm", "Kanal", "Band", "Breite MHz", "Standard", "Sicherheit", "WPS", "verbunden"),
        aps.map { listOf(it.ssid, it.bssid, vendor(it.bssid), it.rssi, it.channel, it.band.label, it.widthMhz, WifiMath.standardLabel(it.standard),
            it.security, if (it.wps) "ja" else "", if (it.connected) "ja" else "") })

    fun hosts(hosts: List<Host>, note: (Host) -> DeviceNote?) = table(
        listOf("IP", "Name", "MAC", "Hersteller", "Typ", "Antwort ms", "NetBIOS", "Bonjour", "UPnP", "SNMP", "Dienste", "Offene Ports", "Notiz"),
        hosts.map { h -> listOf(h.address, note(h)?.name?.ifEmpty { null } ?: h.displayName, h.mac, h.vendor, h.type.label, h.millis, h.netbios, h.mdns,
            listOf(h.upnpName, h.upnpModel).filter { it.isNotEmpty() }.joinToString(" "), listOf(h.snmpName, h.snmpDescr).filter { it.isNotEmpty() }.joinToString(" "),
            h.services.filter { it.type != "_device-info._tcp" }.joinToString(", ") { it.label }, h.openPorts.joinToString(" "), note(h)?.note ?: "") })

    fun ports(target: String, results: List<PortResult>) = table(listOf("Ziel", "Port", "Dienst", "Antwort ms", "Banner"),
        results.map { listOf(target, it.port, it.service, it.millis, it.banner) })

    fun arp(rows: List<Triple<Long, String, String>>) = table(listOf("IP", "MAC", "Hersteller"), rows.map { listOf(Ipv4.format(it.first), it.second, it.third) })
}
