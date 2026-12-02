# Release-Ablauf

Für jedes größere Release (neue Version mit UI-Änderungen):

1. **Version** in `app/build.gradle.kts` erhöhen (`versionCode`, `versionName`), README und Dokumente nachziehen.
2. **Prüfung:** `scripts/release_check.sh`
   - alle JUnit-Tests, darunter der **Layout-Test** `LayoutAuditTest`: jeder Tab, jedes Werkzeug und die Einstellungen
     auf 7 Bildschirmen (320 dp klein, mit großer Schrift 130 %, Telefon 393/411 dp, Querformat, Tablet; Deutsch und Englisch).
     Er schlägt fehl, wenn ein UI-Text abgeschnitten (…, abgeschnitten, Wort mitten getrennt) ist, etwas über den
     Bildschirmrand ragt oder ein Knopf keine Beschriftung für TalkBack hat.
   - Lint und Release-Build.
3. **Sichtprüfung:** Screenshots in `app/build/layout-audit/<bildschirm>/` durchsehen (Symbole, Abstände, Texte).
4. **README-Bilder** neu erzeugen: `./gradlew :app:testDebugUnitTest --tests '*GalleryTest*' -Proborazzi.test.record=true`
5. **Signieren:** `scripts/sign_release.sh app/build/outputs/apk/release/app-release.apk releases/PocketNETScan-<version>.apk`
6. **Git:** Commit, Tag `v<version>`, Push; Release auf GitHub mit dem APK.

## Regeln für neue UI

- Reihen mit Chips, Tags oder Knöpfen: `ChipRow` (bricht um statt abzuschneiden).
- Kurze Beschriftungen in engen Flächen (Navigation, große Knöpfe): `FitText` (verkleinert die Schrift statt abzuschneiden).
- Schalter und Kontrollkästchen mit Text: `LabeledToggle` (ganze Zeile tippbar, TalkBack liest den Text).
- Keine festen Höhen für Elemente mit Text (`heightIn(min = …)` statt `height(…)`).
- Symbol-Knöpfe immer mit `contentDescription`.
- Neue Seiten oder Werkzeuge erscheinen automatisch im Layout-Test, wenn sie ein Tab oder ein `Tool`-Eintrag sind;
  Beispieldaten dafür in `app/src/test/.../screens/Samples.kt`.
