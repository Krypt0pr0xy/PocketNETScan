# PocketNETScan

Netzwerk-Werkzeugkasten für Android: für Systemtechniker und ITler, die vor dem Rack stehen und nur das Handy dabeihaben. WLAN direkt im Handy, kabelgebundenes LAN über einen USB-C-Netzwerkadapter (OTG).

Version 1.5.1 · Android 9+ · Deutsch/English · Projektplan: [docs/ROADMAP.md](docs/ROADMAP.md) · Bedienung: [docs/BEDIENUNGSANLEITUNG.md](docs/BEDIENUNGSANLEITUNG.md) · Funktionen und Tests: [docs/FUNKTIONSLISTE.md](docs/FUNKTIONSLISTE.md) · Gerätetest: [docs/GERAETETEST.md](docs/GERAETETEST.md)

<p>
  <img src="docs/screens/01_wlan.png" width="19%" alt="WLAN">
  <img src="docs/screens/02_netzwerk.png" width="19%" alt="Netzwerk">
  <img src="docs/screens/03_ports.png" width="19%" alt="Ports">
  <img src="docs/screens/04_karte.png" width="19%" alt="Karte">
  <img src="docs/screens/05_werkzeuge.png" width="19%" alt="Werkzeuge">
</p>

Download: APK unter [Releases](https://github.com/Krypt0pr0xy/PocketNETScan/releases).

## Funktionen

| Tab | Was es kann |
|---|---|
| **WLAN** | alle Netze (Signal, Kanal, Band, Breite, Standard, Verschlüsselung, Hersteller), Kanal-Grafik und -Empfehlung, Signalverlauf, „Signal verfolgen“ mit Ton |
| **Karte** | WLAN-Ausleuchtung: Grundriss in Metern (Räume aufziehen, Wände, Türen, Materialien, Foto vom Fluchtplan als Vorlage), an Punkten messen, Farbkarte mit Wanddämpfung, Pläne, Bild teilen |
| **Netzwerk** | Netzwerke des Handys und eigene Adapter; Gerätesuche mit Name, MAC, Hersteller, Typ, Bonjour, SNMP, UPnP, Notizen |
| **LAN** | eigener USB-LAN-Treiber (AX88179/179B, CDC-ECM/NCM) mit eigenem IP-Stack (IPv4 und IPv6 mit SLAAC/DHCPv6): DHCP/feste IP, VLAN, LLDP/CDP-Switch-Port, DHCP-Test, ARP-Scan, doppelte IPs, pcap-Mitschnitt, mehrere Adapter |
| **Ports** | TCP-Portscan mit Vorlagen, Dienstnamen, Banner |
| **Werkzeuge** | Konsole (USB-Seriell, SSH, Telnet), Ping, Internet-Check, Traceroute, MTU, iperf3 (Client/Server), DNS, Web/TLS, SNMP-Port-Tabelle, Subnetz-Rechner, Wake-on-LAN |
| **Mehr (⚙)** | Profile pro Kunde/Standort, CSV- und PDF-Export, Sprache, Lizenzen |

## Bauen und testen

```
./gradlew :app:testDebugUnitTest      # JUnit: WLAN, IPv4, Ports, Erkennung, DNS, Web/TLS, Traceroute/MTU-Logik …
tests/run_all.sh                      # echtes ICMP (Ping, Traceroute, MTU) in einem privaten Testnetz mit Router
./gradlew :app:testDebugUnitTest --tests '*GalleryTest*' -Proborazzi.test.record=true   # Bilder in docs/screens
scripts/release_check.sh              # vor jedem Release: Tests, Layout-Test (7 Bildschirme), Lint, Build – siehe docs/RELEASE.md
./gradlew :app:assembleRelease        # -> app/build/outputs/apk/release/app-release.apk
```

Die Umgebung (JDK 17+, Android SDK mit NDK 27 und CMake 3.22.1, gcc, util-linux `unshare`) ist dieselbe wie bei Pocket Spectra. Release-APKs werden mit `keystore/pocketnetscan-release.jks` signiert (Passwörter in `keystore.properties`; beides nicht in Git – **sicher aufbewahren**, ohne den Schlüssel lassen sich keine Updates installieren). Das fertige Release-APK danach mit `scripts/sign_release.sh <in.apk> <out.apk>` signieren: Schlüssel-Rotation (`keystore/lineage.bin`, alter Debug-Schlüssel `keystore/old-debug.keystore` → eigener Schlüssel), damit Updates über die frühen Testversionen klappen. Ohne `keystore.properties` wird mit dem Debug-Schlüssel signiert. APKs liegen lokal in `releases/`. Neue UI-Texte: `tools/i18n_en_source.txt` ergänzen, dann `tools/i18n_build.py`.

## Projektordner

```
app/src/main/java/app/pocketnetscan/
├── net/        WLAN-Scan, Netzwerke, Scanner, Erkennung, ICMP, DNS, Web/TLS, Rechner
├── tools/      Zustand der Werkzeuge
├── ui/         Bildschirme (Jetpack Compose)
├── AppState.kt Zustand, der beim Tab-Wechsel weiterläuft
└── MainActivity.kt
app/src/main/cpp/ natives Modul (ICMP; später USB-Treiber und IP-Stack)
app/src/test/   JUnit-Tests
tests/          PC-Tests mit echtem ICMP (run_all.sh)
assets/oui.txt.gz Herstellerliste (scripts/update_oui.py)
docs/           Projektplan, Funktionsliste, Gerätetest
releases/       fertige APKs (nur lokal)
```
