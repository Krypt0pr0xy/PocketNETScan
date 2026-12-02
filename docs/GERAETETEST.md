# Gerätetest 1.5.1

Installieren: `releases/PocketNETScan-1.5.1.apk`. Installiert sich als Update über die alten Testversionen (Schlüssel-Rotation: alter Debug-Schlüssel → eigener Schlüssel). Release-APKs immer mit `scripts/sign_release.sh` signieren.

## WLAN
- [ ] **W-09** Beim ersten Öffnen erscheint der Hinweis zur Berechtigung; nach „Berechtigung erteilen“ kommt die Liste. Standort aus → Hinweis mit Knopf.
- [ ] **W-01** Liste zeigt die Netze in der Umgebung, das verbundene ist umrandet und mit „verbunden“ markiert.
- [ ] **W-02** Kanal und Band stimmen (mit Router-Oberfläche vergleichen).
- [ ] **W-03** Verschlüsselung stimmt (eigenes Netz, Gastnetz, offenes Netz).
- [ ] **W-04** Signal ändert sich beim Weggehen vom Router (Auto einschalten).
- [ ] **W-05** Tippen auf ein Netz zeigt BSSID, Frequenz, Kanalbreite, Standard.
- [ ] **W-06** Filter 2,4 / 5 / 6 GHz und Sortierung funktionieren.
- [ ] **W-07** „Kanäle“ zeigt die Grafik, Netze liegen auf dem richtigen Kanal.
- [ ] **W-08** Mehrmals schnell „Scannen“: nach dem 4. Mal kommt der Drosselungs-Hinweis.

## Netzwerk
- [ ] **N-01** WLAN-Karte zeigt IP, Netz, Gateway, DNS, DHCP-Server richtig.
- [ ] **N-02** USB-C-Adapter mit Kabel einstecken: erscheint eine Karte „LAN (USB)“ mit IP? (Wenn nicht: notieren, welcher Adapter.)
- [ ] **N-03** Bei WLAN + USB-LAN: Auswahl umschalten, Bereich passt sich an.
- [ ] **N-04** Eigener Bereich (z. B. 192.168.1.1-20) und ungültige Eingabe (Fehlermeldung).
- [ ] **N-05** Scan findet Router, PCs, Drucker, Handys; Dauer für /24 notieren.
- [ ] **N-06** Namen erscheinen (sofern der Router Reverse-DNS kann), Gateway/eigenes Handy markiert.
- [ ] **N-07** Gerät antippen → „Ports scannen →“ öffnet den Ports-Tab mit dieser IP.

## Geräte erkennen (neu in 0.1.1)
- [ ] **N-08** Nach dem Scan: steht unter dem Knopf der Hinweis „Dieses Android lässt Apps die ARP-Tabelle nicht lesen“? (Notieren: ja/nein und Android-Version.)
- [ ] **N-09** Windows-PC oder NAS zeigt Computername, Arbeitsgruppe und MAC.
- [ ] **N-10** Mac/iPhone/Linux/Drucker zeigen ihren Bonjour-Namen.
- [ ] **N-11** Router/TV/NAS zeigen UPnP-Name und Modell.
- [ ] **N-12** Hersteller steht bei Geräten mit MAC; Handys mit privater MAC zeigen „private (zufällige) MAC“.
- [ ] **N-13** Werden mehr Geräte gefunden als mit 0.1.0?
- [ ] **N-14** Goobay-Adapter einstecken: Unter „USB-Geräte“ stehen Chip und Kennung (z. B. 0bda:8153). **Bitte die Kennung melden.**

## Ports
- [ ] **P-01** Router scannen: offene Ports (z. B. 53, 80, 443) erscheinen, Zahlen offen/geschlossen/gefiltert.
- [ ] **P-02** Vorlage wechseln, eigene Liste eingeben, ungültige Liste → Fehlermeldung.
- [ ] **P-04** Banner bei SSH (Linux/NAS) und HTTP sichtbar.
- [ ] **P-05** Ziel als Name (z. B. google.ch, Vorlage Web).
- [ ] Stopp bricht den Scan ab; Tab wechseln während des Scans, Scan läuft weiter.

## Werkzeuge (neu in 0.2.0) – am besten einmal über WLAN und einmal über den USB-Adapter
- [ ] **T-01/T-02** Ping auf das Gateway: Zeiten, TTL, Grafik; Dauer-Ping läuft weiter beim Tab-Wechsel; Stopp. Ziel 192.0.2.1 → Zeitüberschreitungen und Verlust.
- [ ] **T-03** Internet-Check im normalen WLAN: alles grün. In einem Hotel-/Gast-WLAN vor der Anmeldung: „Anmeldeseite“.
- [ ] **T-04** Traceroute nach google.ch: Router mit Namen, endet beim Ziel.
- [ ] **T-05** MTU-Test nach 1.1.1.1: zu Hause meist 1500 (Glasfaser/Kabel) oder 1492 (DSL/PPPoE); über VPN weniger.
- [ ] **T-10** IPv6 (WLAN mit IPv6, z. B. zu Hause bei Swisscom/Sunrise/UPC): Netzwerk-Tab zeigt „IPv6“ (öffentlich), „IPv6 Link“ und „IPv6-Router“.
- [ ] **T-10** Ping mit „IPv6“ auf google.ch und auf 2606:4700:4700::1111: Antworten, Hop-Limit statt TTL. Traceroute IPv6 nach google.ch. MTU-Test IPv6 (meist 1500, bei DSL 1492).
- [ ] **T-10** Internet-Check: unten IPv6-Schritte grün, „Öffentliche IPv6“ = Adresse wie auf test-ipv6.com. In einem Netz ohne IPv6: nur ein Hinweis „nur IPv4“.
- [ ] **T-10** Werkzeug IPv6 → Nachbarn suchen: Router oben (Tag „Router“), dieses Handy markiert, weitere Geräte (PCs, TV …); bei manchen MAC + Hersteller. Gerät antippen → Ping.
- [ ] **L-10** USB-LAN mit eigenem Treiber an einem Router mit IPv6: Tab LAN zeigt nach wenigen Sekunden „IPv6“ (2…), „IPv6 Link“ (fe80::…), IPv6-Router mit MAC, DNS (IPv6). Ohne IPv6 im Netz: Hinweis „nur IPv4“.
- [ ] **L-10** Mit dem eigenen Adapter als Netz: Ping IPv6 auf google.ch, Traceroute IPv6, MTU-Test IPv6, Werkzeug IPv6 → Nachbarn suchen (Router, PCs).
- [ ] **L-10** Über den eigenen Adapter: Web-Check `http://[IPv6 des Routers]/`, Portscan auf eine IPv6-Adresse, Internet-Check „Öffentliche IPv6“. Router mit DHCPv6: Tab LAN zeigt „DHCPv6“ mit Adresse oder „DNS-Server erhalten“.
- [ ] **T-06** DNS: google.ch A und AAAA, firma.ch MX, eine IP mit PTR, Server 1.1.1.1 gegenüber dem Netz-DNS.
- [ ] **T-07/T-08** Web: https://google.ch (gültig, Weiterleitung), Router-Oberfläche per IP (http), Switch/Drucker mit https (selbst signiert → Details angezeigt, „Seite nicht abgerufen“).
- [ ] **T-09** Subnetz-Rechner: 10.0.0.5 255.255.252.0 und 2001:db8::1/48.
- [ ] **T-10** Wake-on-LAN: PC mit aktiviertem WoL ausschalten, aufwecken; Gerät speichern und wieder löschen.
- [ ] **T-11** Im Netzwerkscan Gerät antippen → Ping / Web / Wake-on-LAN öffnen das Werkzeug mit dem Ziel.

## Geräte erkennen (neu in 0.3.0)
- [ ] **N-17** Netzwerkscan: Haben Router, Drucker, PCs, Handys, TVs das passende Symbol? Falsche Typen bitte mit Hersteller/Diensten melden.
- [ ] **N-15** Drucker, Mac/iPhone, Chromecast/TV: Unter „Dienste (Bonjour)“ stehen die Dienste; beim Mac das Apple-Modell.
- [ ] **N-16** Switch/Drucker mit SNMP: SNMP-Name und System im Detail; Knopf „SNMP-Ports“.
- [ ] **T-12** Werkzeuge → SNMP / Switch-Ports: am Switch (Community anpassen) Systeminfo und Port-Liste; „nur aktive“; abgeschaltete Ports grau, down rot.
- [ ] **W-10** WLAN-Liste: Hersteller hinter dem Kanal; Zusatz-SSIDs desselben Access Points zeigen „vermutet“.

## Karte (Editor neu in 1.1.0)
- [ ] **D-06** Neuer Plan „Leer“: Raum diagonal aufziehen, Maße erscheinen live, Lupe oben zeigt den Punkt unter dem Finger.
- [ ] **D-06** Zweiten Raum direkt daneben aufziehen: Ecken rasten ein, gemeinsame Wand nur einmal.
- [ ] **D-06** Zwei Finger: verschieben/zoomen in jedem Werkzeug; Knopf unten rechts zeigt den ganzen Plan.
- [ ] **D-07** Wand: Ecke für Ecke antippen (Kette), rastet bei 90° ein, endet an bestehender Ecke oder mit „Fertig“.
- [ ] **D-07** Tür: auf Wand tippen → Tür mit Bogen.
- [ ] **D-07** Bearbeiten: Wand antippen → Material, Länge eingeben (Raum bleibt rechtwinklig), Löschen. Ecke ziehen verschiebt sie.
- [ ] **D-07** Rückgängig/Wiederholen.
- [ ] **D-09** Maßzahl-Schild einer Wand antippen (Werkzeug Raum und Bearbeiten): Eingabe öffnet sofort mit Tastatur, alter Wert markiert; `450 cm` → 4,50 m; Haken „Stattdessen nach links ändern“ verschiebt die andere Seite.
- [ ] **D-09** Werkzeug Raum: auf leere Stelle tippen → „Raum mit Maßen“ 4 × 3 → Raum dort; „Maße eingeben“ baut rechts an.
- [ ] **D-09** Werkzeug Wand: Startpunkt tippen, „Länge eingeben“ → → 4 / ↓ 3 / ← 4 / ↑ 3 → geschlossener Raum.
- [ ] **D-08** Werkzeug Bild ohne Bild: „Bild wählen“ / „Foto aufnehmen“. Plan mit Wänden + Bild: Maßstab mit „Nur das Bild anpassen“ → Wände bleiben, Bild passt.
- [ ] **D-08** Neuer Plan „Foto aufnehmen“ (Fluchtplan) oder „Bild als Vorlage“; Maßstab über eine Tür (0,90 m) setzen; Werkzeug Bild: verschieben/skalieren, Deckkraft.
- [ ] **D-06** Messen: Tippen setzt nur das Fadenkreuz (misst noch nicht), Fadenkreuz ziehen/neu tippen, „Hier messen“ misst; vorhandenen Punkt antippen → Details, „Neu messen“.
- [ ] **D-06** Messen an 6–10 Stellen in mehreren Räumen; Farbkarte erscheint, nah am Router grün, hinter Betonwänden schwächer als hinter Leichtbau.
- [ ] **D-06** ⋮ → Als Bild teilen; App schließen, Plan wieder öffnen; alter Plan aus 1.0 lässt sich öffnen.

## LAN mit eigenem Treiber (Goobay AX88179B)
- [ ] **L-01** Tab LAN: Adapter erscheint mit „Treiber: ASIX AX88179/179B“ → Übernehmen → Berechtigung. Karte zeigt MAC und Link (z. B. 1000 Mbit/s).
- [ ] **L-03** DHCP bekommt eine Adresse; Feste IP setzen; Warnung bei schon benutzter Adresse.
- [ ] **L-05** Am Switch mit LLDP/CDP: Switch-Name, Port, VLAN erscheinen (bis 60 s warten).
- [ ] **L-06/L-07** DHCP-Test, ARP-Scan (MACs + Hersteller), Doppelte IPs, „Ist diese IP frei?“.
- [ ] **L-04** VLAN setzen (Trunk-Port): DHCP aus dem VLAN.
- [ ] **L-09** „Im Netzwerk-Tab scannen“, Ports, Ping, Traceroute, Web über den Adapter.
- [ ] **L-08** Mitschnitt starten/stoppen, Teilen, in Wireshark öffnen.
- [ ] **L-10** Freigeben, Abziehen; bei Fehlern **Protokoll teilen** und schicken.

## Konsole, Durchsatz, Mehr
- [ ] **K-01/K-02** Konsolenkabel an Switch: Vorlage Cisco, Verbinden, Befehle, ?, Leer bei --More--, Break, Log teilen.
- [ ] **K-04/K-03** SSH zu Linux/Switch, Speichern, erneut verbinden; Telnet.
- [ ] **D-01** iperf3 gegen PC (`iperf3 -s`), Upload und Download; „Als Server“ und vom PC `iperf3 -c <Handy-IP>`.
- [ ] **D-02/D-03** WLAN: Signal verfolgen mit Ton; Kanäle → Empfehlung.
- [ ] **D-04/D-05** Profil anlegen, aktivieren (setzt IP/VLAN am Adapter), Gerätenotiz im Netzwerkscan; CSV und PDF teilen.
- [ ] **D-07/D-08** Sprache English; Handy quer drehen.
