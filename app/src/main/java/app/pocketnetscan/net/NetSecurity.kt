package app.pocketnetscan.net

import app.pocketnetscan.tr

/**
 * Is the network the phone is in (hotel WLAN, foreign router) safe? Same checks and risk stages as
 * the network security of PocketAP (pocketapd/netcheck.py), in plain words: WLAN encryption, a second
 * access point with the same name but weaker security (fake hotspot), the router's MAC changing or
 * shared by several addresses (ARP spoofing), DNS answers that are faked or redirected, HTTPS
 * connections that are intercepted, several IPv6 routers, login page, VPN and Private DNS.
 *
 * Pure Kotlin: the Android side (Tools.runSecurity) collects the facts and passes the network
 * functions in, so every rule is tested with fakes.
 */
object NetSecurity {
    enum class Level { OK, INFO, WARN, BAD }

    data class Item(val id: String, val level: Level, val title: String, val text: String = "")

    /** Names with well-known fixed addresses: other answers mean the DNS server lies. */
    val DNS_KNOWN = mapOf("one.one.one.one" to setOf("1.1.1.1", "1.0.0.1"), "dns.google" to setOf("8.8.8.8", "8.8.4.4"))
    val TLS_HOSTS = listOf("www.google.com", "www.cloudflare.com", "www.wikipedia.org")

    // ------------------------------------------------------------------ WLAN
    /** Rank of a [WifiMath.security] text: higher = safer. */
    fun secRank(sec: String): Int {
        val s = sec.uppercase()
        return when {
            s.endsWith("-ENTERPRISE") -> 5
            s == "WPA3" || s == "OWE" -> 5
            s == "WPA2/WPA3" -> 4
            s == "WPA2" -> 3
            s == "WPA/WPA2" || s == "WPA" -> 2
            s == "WEP" -> 1
            else -> 0   // Offen
        }
    }

    fun secLabel(sec: String): String = when (secRank(sec)) {
        0 -> if (sec.uppercase() == "OWE") "OWE" else tr("offen (unverschlüsselt)")
        1 -> tr("WEP (geknackt)")
        2 -> tr("{0} (veraltet)", sec)
        else -> sec
    }

    /** TKIP only (no CCMP/GCMP) or plain WPA: old encryption that can be attacked. */
    fun weak(caps: String): Boolean {
        val c = caps.uppercase()
        return secRank(WifiMath.security(caps)) == 2 || ("TKIP" in c && "CCMP" !in c && "GCMP" !in c)
    }

    /** Other access points with the same name but weaker security than the connected one (fake hotspot). */
    fun twins(aps: List<WifiAp>, cur: WifiAp?): List<WifiAp> {
        if (cur == null || cur.ssid.isEmpty()) return emptyList()
        val rank = secRank(cur.security)
        return aps.filter { it.ssid == cur.ssid && !it.bssid.equals(cur.bssid, true) && secRank(it.security) < rank }
    }

    fun wifiItems(aps: List<WifiAp>, ssid: String, bssid: String, vpn: Boolean): List<Item> {
        val cur = aps.firstOrNull { it.connected } ?: aps.firstOrNull { it.bssid.equals(bssid, true) } ?: aps.firstOrNull { it.ssid == ssid && ssid.isNotEmpty() }
            ?: return listOf(Item("wifi", Level.INFO, tr("WLAN-Verschlüsselung unbekannt"), tr("Keine Scan-Daten. Standort-Berechtigung erteilen und im Tab WLAN scannen.")))
        val out = ArrayList<Item>()
        val sec = cur.security
        val rank = secRank(sec)
        when {
            rank <= 1 && sec.uppercase() != "OWE" -> out += Item("wifi", if (vpn) Level.WARN else Level.BAD, tr("WLAN {0}", secLabel(sec)),
                tr("Alles, was nicht per HTTPS läuft, können andere im WLAN mitlesen.") + if (vpn) tr(" Das VPN schützt den Verkehr.") else tr(" VPN einschalten."))
            weak(cur.capabilities) -> out += Item("wifi", Level.WARN, tr("WLAN {0}", secLabel(sec)) + if ("TKIP" in cur.capabilities.uppercase()) tr(" mit TKIP") else "",
                tr("Veraltete Verschlüsselung, lässt sich angreifen."))
            else -> out += Item("wifi", Level.OK, tr("WLAN verschlüsselt ({0})", secLabel(sec)),
                if (rank == 3 && !vpn) tr("Wer das WLAN-Passwort kennt (z. B. andere Hotelgäste), kann bei WPA2 trotzdem mitlesen – ein VPN schützt davor.") else "")
        }
        twins(aps, cur).firstOrNull()?.let { t ->
            out += Item("twin", Level.BAD, tr("Möglicher Fake-Hotspot"),
                tr("Ein zweites WLAN „{0}“ ({1}) ist {2} – nur mit dem echten verbinden.", cur.ssid, t.bssid, secLabel(t.security)))
        }
        return out
    }

    // ------------------------------------------------------------------ router / ARP
    /**
     * [firstMac] = MAC the router had when this network was first checked (stored by the caller),
     * [neighbours] = ARP table if readable. Null [mac] = the phone cannot see the router's MAC.
     */
    fun gatewayItem(gw: String, mac: String?, firstMac: String?, neighbours: Map<Long, String>?, gwIp: Long?): Item {
        if (mac.isNullOrEmpty()) return Item("gateway", Level.INFO, tr("Router-MAC nicht prüfbar"),
            tr("Android lässt Apps die ARP-Tabelle nicht lesen. Mit dem USB-LAN-Adapter im Tab LAN (eigener Treiber) wird ARP-Spoofing erkannt."))
        if (firstMac != null && !firstMac.equals(mac, true)) return Item("gateway", Level.BAD, tr("Router-Adresse hat sich geändert"),
            tr("Der Router {0} hatte {1}, jetzt {2} – typisch für einen Angriff (ARP-Spoofing), bei dem sich ein Gerät als Router ausgibt.", gw, firstMac, mac))
        val same = neighbours.orEmpty().filter { (ip, m) -> m.equals(mac, true) && ip != gwIp }.keys.map(Ipv4::format)
        if (same.isNotEmpty()) return Item("gateway", Level.WARN, tr("Router-Adresse doppelt"),
            tr("{0} hat dieselbe MAC wie der Router ({1}) – möglicher Angriff (ARP-Spoofing).", same.take(3).joinToString(", "), mac))
        return Item("gateway", Level.OK, tr("Router unverändert"), "$gw · $mac")
    }

    // ------------------------------------------------------------------ DNS
    /** Answer of one DNS question: rcode and IPv4 addresses, null = no answer. */
    data class DnsAnswer(val rcode: Int, val ips: List<String>)

    /**
     * Known names must give their known addresses; a name that does not exist must not get an
     * address (some providers redirect typos to advertising).
     */
    suspend fun checkDns(server: String?, query: suspend (String) -> DnsAnswer?, randomName: String): Item {
        if (server == null) return Item("dns", Level.WARN, tr("DNS auffällig"), tr("Kein DNS-Server des Netzes gefunden"))
        val lied = ArrayList<String>()
        var answered = false
        for ((name, want) in DNS_KNOWN) {
            val r = query(name) ?: continue
            answered = true
            if (r.ips.isNotEmpty() && r.ips.none { it in want }) lied += "$name → ${r.ips.take(2).joinToString(", ")}"
        }
        if (!answered) return Item("dns", Level.WARN, tr("DNS auffällig"), tr("DNS-Server {0} antwortet nicht", server))
        if (lied.isNotEmpty()) return Item("dns", Level.BAD, tr("DNS manipuliert"),
            tr("DNS-Server {0} liefert falsche Adressen ({1}) – Anfragen werden umgeleitet oder gefälscht", server, lied.joinToString("; ")))
        val nx = query(randomName)
        if (nx != null && nx.rcode == 0 && nx.ips.isNotEmpty()) return Item("dns", Level.WARN, tr("DNS auffällig"),
            tr("DNS-Server {0} leitet nicht vorhandene Namen auf {1} um (Werbung oder Login-Seite)", server, nx.ips[0]))
        return Item("dns", Level.OK, tr("DNS echt"), tr("DNS-Server {0} antwortet richtig", server))
    }

    // ------------------------------------------------------------------ HTTPS
    /** Result of one TLS handshake with the system's certificate check. */
    sealed class Tls { data class Ok(val issuer: String) : Tls(); data class Bad(val reason: String) : Tls(); data class Fail(val reason: String) : Tls() }

    suspend fun checkTls(check: suspend (String) -> Tls, hosts: List<String> = TLS_HOSTS): Item {
        val res = hosts.associateWith { check(it) }
        val bad = res.filterValues { it is Tls.Bad }
        val ok = res.count { it.value is Tls.Ok }
        if (bad.isNotEmpty()) {
            val reason = (bad.values.first() as Tls.Bad).reason
            if (Regex("not yet valid|expired|abgelaufen|noch nicht gültig", RegexOption.IGNORE_CASE).containsMatchIn(reason))
                return Item("tls", Level.WARN, tr("HTTPS nicht prüfbar"), tr("Zertifikate passen nicht zur Uhrzeit des Handys – Uhrzeit prüfen, dann neu prüfen"))
            return Item("tls", Level.BAD, tr("HTTPS wird abgefangen"),
                tr("Das Zertifikat von {0} ist nicht gültig ({1}). Jemand im Netz liest verschlüsselte Verbindungen mit (oder ein Firmen-Proxy).", bad.keys.joinToString(", "), reason))
        }
        if (ok == 0) return Item("tls", Level.WARN, tr("HTTPS nicht prüfbar"), tr("Keine HTTPS-Verbindung ins Internet möglich"))
        return Item("tls", Level.OK, tr("HTTPS echt"), tr("HTTPS-Zertifikate echt ({0} von {1} Seiten geprüft)", ok, hosts.size))
    }

    // ------------------------------------------------------------------ IPv6
    fun ipv6Item(routers: Int): Item? = if (routers > 1)
        Item("ipv6", Level.WARN, tr("Mehrere IPv6-Router"), tr("{0} Router melden sich – einer davon könnte ein Angreifer sein.", routers)) else null

    // ------------------------------------------------------------------ risk
    data class Advice(val id: String, val title: String, val need: String, val text: String)
    data class Risk(val stage: Int, val label: String, val text: String, val protectedStage: Int, val protectedLabel: String, val advice: List<Advice>)

    val STAGES = mapOf(
        1 to ("Gering" to "Bekanntes oder gut geschütztes Netz – normal surfen."),
        2 to ("Mittel" to "Fremdes Netz: Betreiber und andere Gäste mit dem Passwort können Verkehr sehen, der nicht verschlüsselt ist."),
        3 to ("Hoch" to "Offenes oder schwach geschütztes Netz: jeder in Reichweite kann mitlesen – nur mit VPN nutzen."),
        4 to ("Sehr hoch" to "Anzeichen für einen Angriff oder Manipulation im Netz – meiden oder nur mit VPN und „Verbindungen ohne VPN blockieren“, keine Anmeldungen."))

    /**
     * Risk stage 1–4 of the network (rules of PocketAP) and what is needed: VPN, blocking without VPN
     * (Android's kill switch), Private DNS, Tor. need: "nötig" | "empfohlen" | "optional" | "aktiv" | "nicht nötig".
     */
    fun assess(items: List<Item>, known: Boolean, vpn: Boolean, privateDns: Boolean): Risk {
        val lv = items.associate { it.id to it.level }
        val stage = when {
            Level.BAD in lv.values -> 4
            lv["wifi"] in setOf(Level.BAD, Level.WARN) || lv["ipv6"] == Level.WARN || lv["gateway"] == Level.WARN || lv["tls"] == Level.WARN -> 3
            !known || lv["dns"] == Level.WARN || lv["captive"] == Level.WARN -> 2
            else -> 1
        }
        // a VPN covers the traffic except an attack on the VPN itself (the kill switch blocks that; Android can't tell us if it is on)
        val prot = when {
            vpn -> if (stage < 4) 1 else 2
            privateDns && stage == 2 && lv["dns"] == Level.WARN -> 2
            else -> stage
        }
        fun need(on: Boolean, vararg byStage: String) = if (on) "aktiv" else byStage[stage - 1]
        val advice = listOf(
            Advice("vpn", "VPN", need(vpn, "nicht nötig", "empfohlen", "nötig", "nötig"),
                "Verschlüsselt den ganzen Verkehr bis zum VPN-Server – schützt vor Mitlesen im WLAN, gefälschtem DNS und ARP-Angriffen."),
            Advice("kill", "Verbindungen ohne VPN blockieren", if (vpn) "prüfen" else arrayOf("nicht nötig", "optional", "empfohlen", "nötig")[stage - 1],
                "Android-Einstellungen → VPN → Zahnrad → „Durchgehend aktives VPN“ und „Verbindungen ohne VPN blockieren“: fällt das VPN aus, geht nichts ungeschützt ins Netz."),
            Advice("dot", "Privates DNS", need(privateDns, "optional", "empfohlen", "empfohlen", "nötig"),
                "Namensauflösung verschlüsselt (DNS über TLS, z. B. one.one.one.one oder dns.google) – das Netz sieht nicht, welche Seiten aufgerufen werden, und kann sie nicht umleiten."),
            Advice("tor", "Tor", "optional",
                "Nur für Anonymität: Webseiten und VPN-Anbieter sehen nicht, wer du bist. Gegen ein unsicheres WLAN reicht ein VPN; Tor ist deutlich langsamer."),
        )
        val (label, text) = STAGES.getValue(stage)
        return Risk(stage, label, text, prot, STAGES.getValue(prot).first, advice)
    }

    fun worst(items: List<Item>): Level = items.maxOfOrNull { it.level } ?: Level.OK
}
