# Funktionsliste

Jede Funktion hat eine feste Nummer. Vor jeder Version laufen **alle** Prüfungen (JUnit, Lint), nicht nur die der neuen Funktion. Eine neue Funktion bekommt eine Zeile und einen Test. Entfernt wird nur auf Wunsch des Nutzers.

Prüfungen: `junit:` = Testklasse in `app/src/test`, `host:` = Test in `tests/run_all.sh` (echtes ICMP im eigenen Testnetz), `gerät` = Punkt in [GERAETETEST.md](GERAETETEST.md).

## W – WLAN

| Nr. | Funktion | Prüfung | Gerätetest |
|---|---|---|---|
| W-01 | WLAN-Liste mit Signal, SSID, BSSID | gerät | ja |
| W-02 | Kanal und Band aus der Frequenz (2,4/5/6 GHz) | junit: WifiMathTest.channels, .bands | ja |
| W-03 | Verschlüsselung lesbar (Offen, WEP, WPA, WPA2, WPA3, Enterprise, OWE) | junit: WifiMathTest.security | ja |
| W-04 | Signalqualität %, Balken, Farbe | junit: WifiMathTest.qualityAndBars | ja |
| W-05 | Kanalbreite, WLAN-Standard, WPS in den Details | gerät | ja |
| W-06 | Filter nach Band, Sortierung Signal/Name/Kanal | gerät | ja |
| W-07 | Kanal-Grafik je Band | junit: WifiMathTest.span | ja |
| W-08 | Auto-Scan alle 10 s, Hinweis bei Android-Drosselung | gerät | ja |
| W-09 | Hinweise: Berechtigung, Standort aus, WLAN aus | gerät | ja |
| W-10 | Hersteller der BSSID, auch abgeleitete BSSIDs (vermutet) | junit: DeviceTypeTest.derivedBssidVendor | ja |

## N – Netzwerk

| Nr. | Funktion | Prüfung | Gerätetest |
|---|---|---|---|
| N-01 | Netzwerke des Handys mit IP, Netz, Gateway, DNS, DHCP-Server, MTU, IPv6 | gerät | ja |
| N-02 | USB-LAN-Adapter erscheint als „LAN (USB)“, wenn Android ihn erkennt | gerät | ja |
| N-03 | Auswahl des Netzwerks für alle Scans | gerät | ja |
| N-04 | Bereich: Subnetz, Bereich a-b, einzelne Adresse; Grenze 4096 | junit: Ipv4Test | ja |
| N-05 | Gerätesuche per Ping und TCP-Proben | junit: ScannerTest.hostScanFindsListeningHost | ja |
| N-06 | Name per Reverse-DNS, Markierung Gateway/DNS/eigenes Handy | gerät | ja |
| N-07 | Vom Gerät direkt zum Portscan | gerät | ja |

| N-08 | ARP-Tabelle lesen, falls Android es erlaubt; sonst Hinweis | junit: MacOuiTest.neighborTables | ja |
| N-09 | NetBIOS: Name, Arbeitsgruppe, MAC | junit: NetBiosTest | ja |
| N-10 | mDNS/Bonjour-Name | junit: DnsMdnsTest | ja |
| N-11 | SSDP/UPnP: Name, Hersteller, Modell, System | junit: SsdpTest | ja |
| N-12 | Hersteller aus der MAC (IEEE-Liste), private MAC erkannt | junit: MacOuiTest.vendors, .normalize | ja |
| N-13 | Geräte, die nur auf NetBIOS/mDNS/SSDP/ARP antworten, werden ergänzt (nur im Bereich) | junit: MergeTest | ja |
| N-14 | USB-Geräte mit VID:PID und Chip | junit: MacOuiTest.usbChips | ja |
| N-15 | mDNS-Dienste pro Gerät (DNS-SD) mit Port und TXT, Apple-Modell | junit: DnsSdTest | ja |
| N-16 | SNMP im Scan: Name, Beschreibung, Standort; Community einstellbar | junit: SnmpTest.scanMany, DeviceTypeTest.mergeSetsTypeAndSnmp | ja |
| N-17 | Gerätetyp mit Symbol (vermutet) | junit: DeviceTypeTest.guesses | ja |
| N-18 | Netzkarte: Handy, Netze, Router, Internet und Geräte als Graph (Ziehen, Zoomen, Antippen) | junit: NetMapTest, LayoutAuditTest | offen |

## P – Ports

| Nr. | Funktion | Prüfung | Gerätetest |
|---|---|---|---|
| P-01 | TCP-Portscan offen/geschlossen/gefiltert | junit: ScannerTest.portScanLocalhost | ja |
| P-02 | Vorlagen und eigene Liste („22,80,8000-8100“) | junit: PortsTest.parse, .presetsAreValid | ja |
| P-03 | Dienstnamen | junit: PortsTest | ja |
| P-04 | Banner (SSH, HTTP-Server) | junit: PortsTest.banner, ScannerTest.portScanLocalhost | ja |
| P-05 | Ziel per Name (DNS) über das gewählte Netzwerk | gerät | ja |

## T – Werkzeuge

| Nr. | Funktion | Prüfung | Gerätetest |
|---|---|---|---|
| T-01 | Ping über das gewählte Netz (ICMP ohne Root) | host: icmp (echo, TTL der Antwort) | ja |
| T-02 | Dauer-Ping / 4 Pakete, Paketgröße, Grafik, Verlust, Min/Mittel/Max, Jitter, System aus TTL | junit: PingStatsTest | ja |
| T-03 | Internet-Check: Gateway, DNS-Server, 1.1.1.1/8.8.8.8, google.ch, Anmeldeseite, öffentliche IP | junit: InternetCheckTest | ja |
| T-04 | Traceroute mit Namen der Router, Abbruch bei „nicht erreichbar“ | host: icmp (TTL abgelaufen, Netz nicht erreichbar); junit: TraceMtuTest.trace* | ja |
| T-05 | MTU-Test (DF), nutzt die vom Router gemeldete MTU, erkennt Black Holes | host: icmp (Frag needed 1400, eigene MTU); junit: TraceMtuTest.mtu* | ja |
| T-10 | IPv6: Ping/Traceroute/MTU (ICMPv6 ohne Root, „Paket zu groß“), Internet-Check IPv6, Werkzeug IPv6 mit Nachbarsuche (ff02::1/ff02::2, MAC aus EUI-64), IPv6-Ziele für Portscan/SSH/Web/iperf | host: icmp6 (echo, Hop-Limit, Time exceeded, Packet too big 1400, unreachable, ff02::1); junit: Ipv6Test | ja |
| L-10 | Eigener Stack IPv6: Router-Ankündigung, SLAAC (EUI-64), Nachbarauflösung (NDP), MLDv2-Anmeldung, Adresskonflikt, Ping/Traceroute/MTU/Nachbarsuche über ICMPv6, TCP/UDP über IPv6 (Web, Portscan, SSH, DNS, Path-MTU), DHCPv6 (Adresse oder nur DNS) | junit: KernelStackTest n–s (gegen Linux mit RA, DHCPv6, Router, MTU 1400) | ja |
| T-06 | DNS-Abfrage A/AAAA/CNAME/MX/TXT/NS/SOA/PTR/SRV/CAA, Server wählbar, TCP bei abgeschnittener Antwort, IPv4/IPv6-Reverse | junit: DnsToolTest | ja |
| T-07 | Web: Status, Weiterleitungen, Titel, Server | junit: HttpCheckTest.redirectAndTitle, .normalize | ja |
| T-08 | TLS-Zertifikat: Namen, Aussteller, Laufzeit, Schlüssel, Kette, gültig/ungültig mit Grund, Namensprüfung | junit: HttpCheckTest.tlsSelfSigned, .hostnameMatch | ja |
| T-09 | Subnetz-Rechner IPv4 (Präfix oder Maske) und IPv6 | junit: CalcTest.v4, .v6, .compress | ja |
| T-10 | Wake-on-LAN mit gespeicherten Geräten | junit: CalcTest.wol, .wolOverUdp | ja |
| T-11 | Aus dem Netzwerkscan direkt zu Ping, Web, SNMP-Ports, Wake-on-LAN | gerät | ja |
| T-12 | SNMP-Werkzeug: Systeminfo, Laufzeit, Port-Tabelle (up/down/abgeschaltet, Speed, MAC, Beschreibung), v1/v2c | junit: SnmpTest (Referenzpaket, simulierter Switch, GETBULK/GETNEXT, falsche Community) | ja |
| T-13 | Netz-Sicherheit (wie PocketAP): WLAN-Verschlüsselung, Fake-Hotspot, Router-MAC/ARP-Spoofing, DNS-Manipulation, abgefangenes HTTPS, mehrere IPv6-Router, Anmeldeseite, VPN/Privates DNS, Risikostufe 1–4 mit Empfehlungen | junit: NetSecurityTest | offen |
| T-14 | Speedtest (Cloudflare): Ping, Jitter, Download/Upload mit 4 Verbindungen, Tacho, auch über eigenen USB-Treiber | junit: SpeedTestTest (lokaler Server) | offen |
| T-15 | Netzwerk komplett testen: wählbare Tests nacheinander (Netz, Internet, Sicherheit, Speedtest, Geräte, Router-Ports, DNS, Traceroute, MTU, IPv6), Bericht als PDF/Text | gerät | offen |
| T-16 | PDF-Berichte in der App ansehen (PdfRenderer, Zoom), Liste gespeicherter Berichte mit Teilen/Löschen | gerät | offen |
| T-17 | PC-Version für Linux (desktop/, Compose Desktop, .deb und Arch-Paket) mit derselben Netzwerk-Logik | junit: DesktopTest; Start und Komplett-Test unter Arch (chroot, Xvfb) | offen |

## L – LAN (eigener Treiber)

| Nr. | Funktion | Prüfung | Gerätetest |
|---|---|---|---|
| L-01 | Adapter übernehmen (Berechtigung, Treiber AX88179 / RTL8153 / CDC-ECM / CDC-NCM), Freigeben, Abziehen | junit: UsbFormatTest | ja |
| L-02 | Eigener IP-Stack: ARP, IPv4 mit Fragmentierung, ICMP, UDP, TCP | junit: StackTest, KernelStackTest (gegen Linux) | ja |
| L-03 | DHCP mit Verlängerung, feste IP mit Adressprüfung, Adresskonflikt-Warnung | junit: StackTest.dhcp*, .arpScanAndConflict, KernelStackTest.a_dhcp | ja |
| L-04 | VLAN-Tag 802.1Q | junit: StackTest.vlanSeparates | ja |
| L-05 | Switch-Port per LLDP und CDP (Port, VLAN, Voice-VLAN, PoE, Management-IP) | junit: StackTest.lldpCdpAndAdapter, KernelStackTest.k_lldpFromLinux | ja |
| L-06 | DHCP-Test mit Rogue-Erkennung | junit: StackTest.dhcpClientAndRogueServer, KernelStackTest.m_* | ja |
| L-07 | ARP-Scan, doppelte IPs, „Ist diese IP frei?“ | junit: StackTest.arpScanAndConflict, KernelStackTest.j_arpScan | ja |
| L-08 | Mitschnitt pcap mit Filter, Promiscuous | junit: StackTest.pcapFile | ja |
| L-09 | Alle Werkzeuge über den Adapter (Scan, Ports inkl. SYN, Ping, Traceroute, MTU, DNS, HTTP, iperf) | junit: KernelStackTest | ja |
| L-10 | Mehrere Adapter, USB-Protokoll teilen | gerät | ja |

## K – Konsole

| Nr. | Funktion | Prüfung | Gerätetest |
|---|---|---|---|
| K-01 | USB-Seriell FTDI, CP210x, CH340, PL2303, CDC-ACM mit Baud/Daten/Parität/Stop, Break | junit: ConsoleTest.baudDivisorsAsLinux, .lineCoding | ja |
| K-02 | Terminal (CR/LF, Backspace, ANSI entfernt), Sondertasten, Log | junit: ConsoleTest.termBuffer | ja |
| K-03 | Telnet mit Optionsverhandlung | junit: ConsoleTest.telnetNegotiation | ja |
| K-04 | SSH (Passwort/Schlüssel, Host-Schlüssel merken), gespeicherte Verbindungen verschlüsselt | gerät | ja |

## D – Durchsatz, WLAN-Ausbau, Berichte

| Nr. | Funktion | Prüfung | Gerätetest |
|---|---|---|---|
| D-01 | iperf3-Client und -Server (TCP, Upload/Download, parallel) | junit: IperfTest | ja |
| D-02 | WLAN-Signalverlauf, „Signal verfolgen“ mit Ton | gerät | ja |
| D-03 | Kanalempfehlung | junit: ProfileCsvTest.channelRecommendation | ja |
| D-04 | Profile mit Gerätenotizen, Aktivieren auf LAN-Adapter | junit: ProfileCsvTest.profiles | ja |
| D-05 | CSV-Export, PDF-Bericht | junit: ProfileCsvTest.csv; PDF: gerät | ja |
| D-06 | WLAN-Karte: Plan in Metern mit Raster, Zoom/Verschieben mit zwei Fingern, Räume aufziehen (gemeinsame Wände einmal), Lupe, messen, Farbkarte mit Wanddämpfung je Material, Pläne speichern, Bild teilen | junit: HeatmapTest | ja |
| D-07 | Grundriss bearbeiten: Wandkette mit Einrasten (Ecken, Wände, 0/45/90°, Raster), Türen, Ecken/Wände/Punkte verschieben, Länge eingeben (Raum bleibt rechtwinklig), Material, Rückgängig/Wiederholen | junit: HeatmapTest (snapping, roomsShareWalls, doors, editing) | ja |
| D-08 | Vorlage-Bild (Galerie oder Kamera, EXIF-Drehung), Maßstab setzen (ganzer Plan skaliert), Bild verschieben/skalieren, Deckkraft | junit: HeatmapTest (editing: scaled), Gerätetest | ja |
| D-09 | Maße direkt eingeben: Maßzahl antippen (beide Richtungen, „450 cm“), Raum mit Breite×Tiefe, Wandzug mit Richtung + Länge | junit: HeatmapTest (editing, typedLengths), Gerätetest | ja |
| D-07 | Sprache Deutsch/Englisch | junit: I18nTest | ja |
| D-08 | Querformat mit Navigationsleiste links | gerät | ja |
