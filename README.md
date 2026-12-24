<p align="center">
  <img src="docs/icon.png" width="96" alt="PocketNETScan-Icon">
</p>

<h1 align="center">PocketNETScan</h1>

<p align="center">
  <b>Netzwerk-Werkzeugkasten fürs Handy, für alle, die vor dem Rack stehen.</b><br>
  WLAN direkt im Handy, LAN über einen USB-C-Netzwerkadapter, mit eigenem Treiber und IP-Stack.
</p>

<p align="center">
  <a href="https://github.com/Krypt0pr0xy/PocketNETScan/raw/apk/PocketNETScan.apk"><img src="https://img.shields.io/badge/Download-APK-2EC4B6?style=for-the-badge&logo=android&logoColor=white" alt="APK herunterladen"></a>
  <img src="https://img.shields.io/badge/Android-9%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 9+">
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin">
</p>

<p align="center">
  <img src="docs/screens.png" alt="WLAN, Ausleuchtungskarte, Netzwerkscan, Portscan und Werkzeuge">
</p>

## Funktionen

| | |
|---|---|
| 📶 **WLAN** | Alle Netze mit Signal, Kanal, Band, Breite, Standard, Verschlüsselung und Hersteller. Kanal-Grafik, Kanal-Empfehlung, Signalverlauf, *Signal verfolgen* mit Ton |
| 🗺️ **Ausleuchtungskarte** | Grundriss in Metern (Räume, Wände, Türen, Materialien, Foto vom Fluchtplan als Vorlage), an Punkten messen, Farbkarte mit Wanddämpfung |
| 🔎 **Netzwerkscan** | Geräte im Netz mit Name, MAC, Hersteller und Typ, dazu Bonjour, SNMP, UPnP, NetBIOS und eigene Notizen |
| 🔌 **USB-LAN mit eigenem Treiber** | AX88179/179B, Realtek RTL8153/8153B und CDC-ECM/NCM mit eigenem IP-Stack (IPv4 und IPv6): DHCP oder feste IP, VLAN, LLDP/CDP-Switch-Port, DHCP-Test, ARP-Scan, doppelte IPs, pcap-Mitschnitt |
| 🎯 **Portscan** | TCP-Ports mit Vorlagen, Dienstnamen und Bannern |
| 🖥️ **Konsole** | USB-Seriell, SSH und Telnet für Switches und Router |
| 🛠️ **Werkzeuge** | Netzwerk komplett testen (mit Bericht), Speedtest, Ping, Internet-Check, Netz-Sicherheit, Traceroute, MTU-Test, IPv6, iperf3 (Client und Server), DNS, Web/TLS, SNMP-Port-Tabelle, Subnetz-Rechner, Wake-on-LAN |
| 📋 **Profile und Berichte** | Profile pro Kunde oder Standort, Export als CSV und PDF |
| 🎨 **5 Designs** | Standard, Kontrast, Feuilleton, Magazin, Terminal, jeweils hell und dunkel, gleich wie in allen Pocket-Apps |
| ⬆️ **Update in der App** | *⚙ → Nach Updates suchen* lädt die neue Version direkt herunter |
| 🌐 **Deutsch / English** | Sprache in den Einstellungen umschaltbar |

> Getestet mit dem Goobay USB-C-Adapter (ASIX AX88179B). Android gibt den Adapter an den eigenen Treiber ab,
> WLAN bleibt dabei aktiv. Ohne Adapter funktionieren alle Werkzeuge über WLAN oder Mobilfunk.

## Designs

<p align="center">
  <img src="docs/themes.png" alt="Die fünf Designs in hell und dunkel">
</p>

## Installation

1. [**PocketNETScan.apk**](https://github.com/Krypt0pr0xy/PocketNETScan/raw/apk/PocketNETScan.apk) auf dem Handy herunterladen und öffnen.
2. Falls gefragt: *Installation aus unbekannten Quellen* erlauben.
3. Spätere Versionen bietet die App selbst an.

Bedienung: [docs/BEDIENUNGSANLEITUNG.md](docs/BEDIENUNGSANLEITUNG.md)

## 🐧 PC-Version (Linux)

Dieselben Prüfungen mit eigener Oberfläche für den PC: Geräte und Netzkarte, WLAN-Liste (NetworkManager), Portscan,
Werkzeuge, *Netzwerk komplett testen* und PDF-Berichte. Java ist im Paket enthalten (x86_64). Nicht dabei: Konsole,
SNMP, iperf3, WLAN-Karte und der eigene USB-LAN-Treiber.

```bash
# Debian, Ubuntu, Mint
sudo apt install ./PocketNETScan.deb
# Arch, Manjaro, EndeavourOS
sudo pacman -U PocketNETScan.pkg.tar.zst
```

Bauen: `scripts/build-linux.sh` (Ergebnis in `desktop/build/dist/`).

## Datenschutz

Alles läuft und bleibt auf dem Handy. Internet nutzen nur die Werkzeuge, die es prüfen (Internet-Check,
Web/TLS, DNS). Keine Werbung, kein Tracking, kein Konto.

## Für Entwickler

```bash
./gradlew :app:testDebugUnitTest      # JUnit: WLAN, Scanner, Erkennung, DNS, TLS, IP-Stack, Layout
tests/run_all.sh                      # echtes ICMP und IP-Stack gegen Linux in einem privaten Testnetz
scripts/release_check.sh              # vor jedem Release: Tests, Layout-Test (7 Bildschirme), Lint, Build
scripts/publish-apk.sh                # bauen, signieren und auf Branch apk veröffentlichen (version.json fürs Update)
./gradlew :app:testDebugUnitTest --tests '*GalleryTest*' -Proborazzi.test.record=true && tools/readme_images.py   # README-Bilder
```

```
app/src/main/java/app/pocketnetscan/
  net/     WLAN, Netzwerke, Scanner, Erkennung, ICMP, DNS, Web/TLS, SNMP
  usb/     USB-LAN-Treiber (AX88179, RTL8153, CDC-ECM/NCM)
  stack/   eigener IP-Stack (ARP, IPv4/IPv6, TCP, UDP, DHCP, LLDP/CDP)
  term/    Konsole (Seriell, SSH, Telnet)
  ui/      Bildschirme (Jetpack Compose), Designs
  update/  Update in der App
app/src/main/cpp/   ICMP (Ping-Sockets)
docs/               Roadmap, Funktionsliste, Gerätetest, Release-Ablauf
```

Umgebung wie bei Pocket Spectra (JDK 17, Android SDK mit NDK 27 und CMake 3.22.1). Release-APKs werden mit
`keystore/pocketnetscan-release.jks` und Schlüssel-Rotation (`scripts/sign_release.sh`) signiert; Schlüssel und
`keystore.properties` sind nicht in Git und müssen **sicher aufbewahrt** werden. Neue UI-Texte:
`tools/i18n_en_source.txt` ergänzen, dann `tools/i18n_build.py`.
