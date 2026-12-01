# PocketNETScan – Bedienungsanleitung

Version 1.5.0. Oben rechts ⚙ öffnet **Mehr** (Profile, Export, Sprache, Über). Im Querformat liegen die Tabs links.

## WLAN
- **Scannen / Auto**: alle Netze mit Signal, Kanal, Band, Breite, Standard, Verschlüsselung, Hersteller. Android erlaubt nur 4 Scans in 2 Minuten.
- **Liste / Kanäle**: Kanal-Grafik je Band und **empfohlene Kanäle**.
- Netz antippen: Details, **Signalverlauf**, **Signal verfolgen** (große Anzeige + Piepton, schneller bei besserem Signal – zum Suchen der besten Stelle oder des Access Points).

## Karte (WLAN-Ausleuchtung)
**Maßzahl antippen = Länge eingeben:** An jeder Wand steht ihre Länge als kleines Schild. Tippst du darauf (in den Werkzeugen Raum, Wand, Tür, Bearbeiten, Maßstab), öffnet sich sofort die Eingabe mit Tastatur. Die neue Zahl einfach eintippen, z. B. `4,5`, `4.5` oder `450 cm`. Die Wand wird nach rechts bzw. unten verlängert und angeschlossene Wände ziehen mit, die rechten Winkel bleiben. Mit dem Haken ändert sich stattdessen die linke bzw. obere Seite.

Der Plan ist in **Metern**, mit Raster und Maßstab unten links. **Zwei Finger** verschieben und zoomen den Plan in jedem Werkzeug, der Knopf unten rechts zeigt den ganzen Plan. Beim Zeichnen erscheint oben eine **Lupe**: Sie zeigt, was unter dem Finger liegt.

1. **Neuer Plan**: Name eingeben und wählen, womit du beginnst:
   - **Leer**: selbst zeichnen.
   - **Bild als Vorlage**: Grundriss als Bild oder Screenshot eines PDFs.
   - **Foto aufnehmen**: z. B. den Fluchtplan an der Wand.
2. Den Grundriss zeichnen. Für die Farbkarte ist er freiwillig, macht sie aber genauer.
   - **Raum**: von Ecke zu Ecke diagonal ziehen ergibt einen Raum mit 4 Wänden. Breite, Länge und Fläche werden live angezeigt. Ecken rasten an bestehenden Ecken und Wänden ein. Ein angrenzender Raum teilt die gemeinsame Wand, sie zählt dann nur einmal. **Mit Maßen:** auf den Plan tippen (dort liegt die linke obere Ecke) oder „Maße eingeben“ (neuer Raum rechts angebaut), dann Breite und Tiefe eintippen.
   - **Wand**: eine einzelne Wand ziehen, oder Ecke für Ecke antippen. Die Wand rastet bei 0°, 45° und 90° ein, die Länge auf das Raster. Der Zug endet an einer bestehenden Ecke oder mit „Fertig“. **Mit Längen:** Startpunkt antippen, dann „Länge eingeben“: Richtung (8 Pfeile) wählen und Länge eintippen, z. B. → 4,20 / ↓ 3,10 / ← 4,20. So lässt sich ein ausgemessener Raum genau nachzeichnen.
   - **Material** vor dem Zeichnen wählen, die Dämpfung steht dabei:

     | Material | Dämpfung |
     |---|---|
     | Leichtbau/Holz | 3 dB |
     | Mauer | 6 dB |
     | Beton | 12 dB |
     | Glas | 2 dB |
     | Metall | 20 dB |

   - **Tür**: auf eine Wand tippen setzt dort eine Tür mit 0,90 m ein. Sie dämpft weniger als die Wand.
   - **Bearbeiten**:
     - Antippen wählt eine Wand oder einen Messpunkt aus. Unten stehen dann Länge, Material, **Länge eingeben** und **Löschen**.
     - Eine **Ecke ziehen** verschiebt sie, angeschlossene Wände gehen mit.
     - Eine ausgewählte Wand oder einen Messpunkt ziehen verschiebt ihn.
     - Eine eingegebene Länge streckt den Raum, die rechten Winkel bleiben.
   - **Bild** (optional, Hintergrund): Ohne Bild bietet das Werkzeug **Bild wählen** und **Foto aufnehmen** an. Mit Bild verschiebt ein Finger die Vorlage, zwei Finger skalieren sie. Darunter wählst du die Deckkraft oder ein anderes Bild.
   - **Maßstab**: eine Linie über eine bekannte Strecke ziehen, z. B. eine Tür = 0,90 m, und die echte Länge eingeben. Der ganze Plan wird danach umgerechnet. Sind schon Wände gezeichnet, kannst du stattdessen **nur das Bild anpassen**.
3. **Messen** in zwei Schritten: an eine Stelle gehen und auf dem Plan dort tippen, wo du stehst. Ein Fadenkreuz markiert den Punkt. Du kannst nochmals tippen oder das Fadenkreuz ziehen. Dann den grossen Knopf **„Hier messen“** drücken. Das Handy misst etwa 2 Sekunden das **verbundene WLAN** und nimmt den Mittelwert. Ein vorhandener Messpunkt zeigt beim Antippen seine Werte, dort gibt es **„Neu messen“** und **„Löschen“**.
4. Aus den Messungen entsteht die **Farbkarte**:
   - grün = gut
   - gelb ≈ -67 dBm, die Grenze für Telefonie und Video
   - rot = schwach

   Zwischen den Punkten wird geschätzt, dabei dämpft jede Wand je nach Material.
5. ↶ ↷ machen Schritte rückgängig oder wiederholen sie. Im Menü ⋮ findest du:
   - Vorlage-Bild laden oder entfernen
   - Maße und Farbkarte ein- oder ausblenden
   - **Als Bild teilen**
   - Umbenennen
   - alle Messpunkte oder Wände löschen

   Pläne werden automatisch gespeichert. Pläne aus 1.0 werden als 12 m breit übernommen, danach am besten mit „Maßstab“ korrigieren.

## Netzwerk
- Netzwerke des Handys (WLAN, USB-LAN, eigene Adapter „LAN (eigener Treiber)“); antippen wählt das Netz für **alle** Scans und Werkzeuge.
- **Scan starten**: Geräte mit Name, MAC, Hersteller, Typ-Symbol, Bonjour-Diensten, SNMP. Gerät antippen: Details, eigener Name und Notiz (im aktiven Profil), Knöpfe Ports, SSH, Ping, Web, SNMP-Ports, Wake-on-LAN.

## LAN (eigener Treiber)
- Adapter einstecken → **Übernehmen** → Berechtigung erlauben. Android gibt den Adapter ab (WLAN bleibt).
- Karte des Adapters: Link-Geschwindigkeit, MAC, IP. **DHCP** oder **Feste IP**, **VLAN** setzen.
- **Switch-Port**: LLDP/CDP zeigt Switch, Port, Beschreibung, VLAN, Voice-VLAN, PoE, Management-IP (Switches senden alle 30–60 s).
- **LAN-Werkzeuge**: DHCP-Test (warnt bei mehreren DHCP-Servern), ARP-Scan, doppelte IPs, „Ist diese IP frei?“, **Mitschnitt** (pcap für Wireshark, Filter, Promiscuous).
- **Freigeben** gibt den Adapter zurück (danach neu einstecken). Bei Problemen: **Protokoll teilen**.

## Ports
Ziel, Vorlage oder eigene Liste (`22,80,8000-8100`), offen/geschlossen/gefiltert, Dienst, Banner.

## Werkzeuge
Konsole (Seriell/SSH/Telnet), Ping, Internet-Check, Traceroute, MTU-Test, IPv6, Durchsatz (iperf3, auch als Server), DNS-Abfrage, Web und Zertifikat, SNMP / Switch-Ports, Subnetz-Rechner, Wake-on-LAN.

**IPv6**
- Ping, Traceroute und MTU-Test haben die Wahl **IPv4 / IPv6**. Eine eingegebene IPv6-Adresse (z. B. `2606:4700:4700::1111`) wird immer über IPv6 geprüft. Bei IPv6 ist die kleinste MTU 1280, ein Router meldet „Paket zu groß“ statt fragmentieren.
- **Internet-Check** prüft zusätzlich IPv6: öffentliche IPv6-Adresse, IPv6-Router, Cloudflare und Google über IPv6, öffentliche IPv6-Adresse bei Cloudflare. Hat das Netz kein IPv6, steht dort ein Hinweis statt Fehlern.
- Werkzeug **IPv6**: eigene Adressen (öffentlich, lokal ULA, Link-lokal), IPv6-Router, IPv6-DNS. **Nachbarn suchen** pingt alle Geräte (ff02::1) und alle Router (ff02::2) im lokalen Netz. Bei EUI-64-Adressen werden MAC und Hersteller angezeigt. Ein Gerät antippen startet einen Ping.
- Portscan, SSH, Web, SNMP und iperf3 nehmen auch IPv6-Adressen.
- Über den **eigenen USB-Treiber** (Tab LAN) holt sich die App die IPv6-Adresse selbst aus der Router-Ankündigung (SLAAC). Im Tab LAN stehen dann IPv6-Adresse, Link-Adresse, IPv6-Router mit MAC, IPv6-DNS und MTU. Fehlt die Ankündigung, steht dort „Netz hat wohl nur IPv4“. Ping, Traceroute, MTU-Test, Internet-Check (Ping-Schritte) und Nachbarsuche laufen dann auch über IPv6. Auch Verbindungen gehen über IPv6 (Web, Portscan, SSH, DNS). Meldet der Router DHCPv6, holt die App dort die Adresse oder nur die DNS-Server; das Ergebnis steht unter „DHCPv6“.
- **Konsole seriell**: Konsolenkabel einstecken, Vorlage (Cisco 9600, MikroTik 115200 …), Verbinden. Tasten: ⏎, Tab, ?, Leer (für „--More--“), ^C, ^Z, Esc, Pfeile, Break. **Log** schreibt mit.

## Mehr
- **Profile**: feste IP, VLAN, SNMP-Community, Notizen, Gerätenotizen pro Kunde/Standort; **Aktivieren** setzt sie auf den LAN-Adapter.
- **Export**: WLAN, Geräte, Ports, ARP als CSV; **Bericht als PDF**.
- **Sprache**: Deutsch / English.
