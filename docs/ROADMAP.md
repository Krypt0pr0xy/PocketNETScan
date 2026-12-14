# Projektplan PocketNETScan

Stand: 01.12.2026 · aktuelle Version 1.0.0 · alle Phasen umgesetzt, Gerätetest durch den Nutzer offen

**Ziel:** Netzwerk-Werkzeugkasten für Systemtechniker und ITler am Rack, nur mit dem Handy: WLAN direkt im Handy, LAN über USB-C-Netzwerkadapter (OTG), auch mehrere Adapter. Vorerst nur Android.

Grundsätze:
1. **Lokal zuerst, Internet erlaubt.** Lokale Funktionen laufen ohne Internet; Werkzeuge, die das Internet prüfen, brauchen es.
2. **Erst testen, dann ausliefern.** JUnit (107 Tests), `tests/run_all.sh` (echtes ICMP im eigenen Testnetz), Lint 0.
3. **Nichts geht verloren.** Jede Funktion steht mit Nummer und Prüfung in [FUNKTIONSLISTE.md](FUNKTIONSLISTE.md).
4. **Noch kein GitHub-Repository** – erst auf Wunsch des Nutzers.
5. **Nur, was man darf:** Scans nur in eigenen bzw. beauftragten Netzen (Hinweis in der App).

## Phasen

| Phase | Inhalt | Version |
|---|---|---|
| 1 | WLAN-Scanner, Netzwerkscanner, Portscanner; Geräte erkennen (NetBIOS, mDNS, SSDP, ARP-Tabelle, Hersteller), USB-Adapter-Info | ✅ 0.1.0–0.1.1, Gerätetest ok |
| 2 | Werkzeuge: Ping/Dauer-Ping, Internet-Check, Traceroute, MTU, DNS, Web/TLS, Subnetz-Rechner, Wake-on-LAN (natives ICMP-Modul) | ✅ 0.2.0 |
| 3 | Bonjour-Dienste, SNMP mit Switch-Port-Tabelle, Gerätetyp-Symbole, Hersteller der BSSIDs | ✅ 0.3.0 |
| 4 | **Eigener USB-LAN-Treiber** (Tab LAN): AX88179/179B, Realtek RTL8153/8153B (ab 1.8.0), CDC-ECM/NCM; eigener IP-Stack (ARP, IPv4 mit Fragmentierung, ICMP, UDP, TCP); DHCP/feste IP, VLAN, **LLDP/CDP**, DHCP-Test (Rogue-DHCP), ARP-Scan, doppelte IPs, Mitschnitt pcap, mehrere Adapter; alle Werkzeuge über den Adapter | ✅ 0.9.0 |
| 5 | **Konsole**: USB-Seriell (FTDI, CP210x, CH340, PL2303, CDC-ACM), SSH (JSch), Telnet; gespeicherte Verbindungen (Passwort im Android-Keystore verschlüsselt) | ✅ 0.9.0 |
| 6 | **Durchsatz** kompatibel zu iperf3 (Client/Server, TCP); WLAN: Signalverlauf, Kanalempfehlung, „Signal verfolgen“ mit Ton | ✅ 0.9.0 |
| 7 | **Berichte und Profile**: CSV, PDF-Bericht, Profile pro Kunde/Standort mit Gerätenotizen | ✅ 0.9.0 |
| 7b | **WLAN-Karte** (Wunsch vom 30.11.2026, eigener Tab „Karte“): Grundriss zeichnen, an Punkten messen, Farbkarte (Interpolation mit Wanddämpfung), mehrere Pläne, Export als Bild | ✅ 1.0.0 |
| 7c | **Grundriss-Editor neu** (Wunsch vom 01.12.2026: „schrecklich, nicht benutzerfreundlich“): Meter und Raster, Zoom/Verschieben, Werkzeuge Raum/Wand/Tür/Bearbeiten/Messen/Maßstab/Bild, Einrasten, Lupe, Materialien, Länge eingeben, Vorlage-Bild (Foto vom Fluchtplan), Rückgängig/Wiederholen | ✅ 1.1.0 |
| 7d | **Maße direkt eingeben** (wie magicplan/RoomScan): Maßzahl antippen, Raum mit Maßen, Wandzug mit Richtung + Länge | ✅ 1.2.0 |
| 7e | **IPv6** (Wunsch vom 01.12.2026): Ping/Traceroute/MTU über ICMPv6, Internet-Check IPv6, Werkzeug IPv6 mit Nachbarsuche; eigener USB-Stack noch ohne IPv6 | ✅ 1.3.0 |
| 7f | **IPv6 im eigenen USB-Stack**: RA, SLAAC, NDP, MLDv2, ICMPv6 (Ping/Traceroute/MTU/Nachbarn) | ✅ 1.4.0 |
| 7g | **TCP/UDP über IPv6 und DHCPv6 im eigenen USB-Stack**: Web, Portscan, SSH, DNS über IPv6, Path-MTU („Packet too big“), DHCPv6 (Adresse und DNS) | ✅ 1.5.0 |
| 7h | **UI-Aufräumen und Layout-Test**: Navigation passt auf alle Bildschirme, eindeutige Symbole, umbrechende Chip-Reihen, Layout-Test auf 7 Bildschirmen vor jedem Release (docs/RELEASE.md) | ✅ 1.5.1 |
| 8 | Polishing: Englisch (Sprache wählbar), Querformat mit Navigationsleiste links, eigener Signaturschlüssel, Lint 0, Bedienungsanleitung | ✅ 1.0.0 |

## Aufbau für weitere Treiber

Jeder Chip ist ein Treibermodul (`usb/Drivers.kt`, Klasse `UsbNic`: Initialisierung, Rahmenformat, Link-Status). Die Liste `Drivers` ordnet USB-Kennungen (VID:PID) bzw. CDC-Klassen dem Modul zu. Stack, VLAN, LLDP/CDP, ARP, DHCP-Test und Mitschnitt (`stack/`) kennen nur die Schnittstelle `FrameLink`. Neuer Treiber = neue `UsbNic`-Klasse + Eintrag in `Drivers` + Eintrag in `res/xml/usb_devices.xml`. USB-Seriell genauso in `usb/Serial.kt`.

## Bekannte Grenzen

- WLAN-Scans: Android erlaubt 4 Scans / 2 min (Entwickleroptionen → WLAN-Scan-Drosselung).
- Ohne eigenen Treiber: keine MACs (ARP-Tabelle gesperrt), USB-LAN nur DHCP.
- Eigener TCP: ohne Staukontrolle und Fensterskalierung (für LAN-Werkzeuge ausreichend, ~450 Mbit/s gegen Linux im Test).
- iperf3: nur TCP. Englisch: Statusmeldungen mit eingesetzten Werten bleiben teilweise deutsch.
- USB-Treiber sind ohne Hardware geschrieben (nach den Linux-Treibern) und erst im Gerätetest geprüft. Realtek im ECM-Modus braucht `setConfiguration`; ob Android das zulässt, zeigt der Test.

## Später / Ideen

- iPhone-Version (eingeschränkt: keine WLAN-Liste, keine USB-Treiber); Netzwerklogik ist dafür ohne Android-Teile geschrieben.
- Weitere Treiber: Realtek RTL8152/8153 im Herstellermodus, ASIX AX88772.
