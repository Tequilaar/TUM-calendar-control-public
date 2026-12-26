# TUM Kalendersteuerung

Die Android-App liest einen privaten TUM-iCal-Feed. Du wählst Termine, bearbeitest die Teilnahme und prüfst die Ausgabe in einen eigenen lokalen Kalender, einen eigenen Google-Zweitkalender oder beide. HONOR Kalender kann diese Kalender anzeigen.

**Entwicklungsstand 1.4.2 (Build 63)** auf `next-1.4`. Die Versionsnummer allein bezeichnet keinen geprüften Installationsstand. Für die Zuordnung eines Testbaus gehören auch Buildtyp und Git-Commit dazu. Tests mit synthetischen Daten decken keine reale Kalenderausgabe oder Geräteabnahme ab.

## Von der Quelle zur Ausgabe

1. Trage unter **Einstellungen & Synchronisierung** die private HTTPS-Adresse ein. Wähle den Zeitraum und starte **Kurse lesen**. Vergleiche die neue Lesung mit der vorherigen Version. Alternativ kannst du mit gespeicherten Kursen fortfahren.
2. Wähle die konkreten Termine. Beim Versionswechsel bleibt nur die gültige Schnittmenge der Auswahl erhalten. Ein erfolgreich gelesener, nicht abgesagter Termin braucht keinen nachgewiesenen Fixplatz. Eine unbekannte Anmeldung bleibt unbekannt.
3. Lege die Teilnahme fest. **Grün** steht für verbindliche Teilnahme, **Blau** für frei gewählte Teilnahme und **Grau** für Nichtteilnahme. Neue Kurse starten blau. Favoriten beeinflussen die Ausgabe nicht.
4. Öffne die Vorschau. Prüfe ausgewählte Kurse, Termine, eigene Campustermine und Ziele. Für jedes Ziel siehst du geplante Ergänzungen, Änderungen, unveränderte Termine und gegebenenfalls neue Kalender, Konflikte oder noch ausstehende Prüfungen. Bei alten Zuordnungen oder verwalteten Erinnerungen kann zuerst eine lesende Zielprüfung nötig sein.
5. Bestätige erst die aktuelle Vorschau. Änderungen an der Auswahl oder am Ziel können eine neue Prüfung erfordern. Lesen, Speichern, Verbinden und Aktivieren eines Ziels starten keine Ausgabe.

**Teilnahme und Historie.** Du kannst eine einzelne Instanz, diese und spätere Instanzen, alle Termine ab einem Datum oder den gesamten Kurs bearbeiten. Maßgeblich für die Regeln ist `Europe/Berlin`. Eine Änderung ab einer Instanz lässt frühere Termine am selben Tag unberührt. Für Grau ist ein Beginn nötig. Eine nachträgliche Änderung einer bereits begonnenen Instanz erfordert eine einzelne Auswahl und zusätzliche Bestätigung. Grau kann im Kalender sichtbar bleiben. Abgesagte Termine werden von der normalen Ausgabe ausgeschlossen.

**Zuordnung.** Die Kursansicht gruppiert nach Name und Lehrtyp. Für die Ausgabe zählt die Quell-UID mit dem ursprünglichen Wiederholungsschlüssel. Einzeltermine behalten ihren Schlüssel bei einer Verschiebung. Alte Zuordnungen werden bei unklarer Identität zur Prüfung zurückgestellt. Namen, Raum, Farbe oder Uhrzeit reichen für eine Zuordnung nicht aus.

### Kalender, Unterbrechungen und Bereinigung

- Die App verwaltet nur selbst erstellte und überprüfbare Ziele mit Schreibrecht. Prüfe vor dem ersten Anlegen das Ziel. Bei unklarer Bindung, fehlender Berechtigung oder mehreren möglichen Zielen stoppt die Ausgabe für dieses Ziel. Es wird kein gleichnamiger Ersatz übernommen.
- Lokaler Kalender und Google werden getrennt ausgewählt, autorisiert und geprüft. Zeigt HONOR beide gleichzeitig an, kann derselbe Termin zweimal erscheinen. Blende bei Bedarf einen der beiden Kalender aus. Eine lokale Bearbeitung in HONOR garantiert keine Rückübertragung zu Google.
- **Anhalten** lässt einen begonnenen Aufruf abschließen. Die App sichert Zuordnungen schrittweise. Nach einer Unterbrechung prüfst du den letzten Stand und die neue Vorschau. Wenn ein Prüfpunkt fehlt oder ein Ergebnis unklar ist, kann die nächste Ausgabe bis zur Klärung blockiert bleiben.
- Die normale Ausgabe löscht keine abgewählten, entfallenen oder abgesagten Termine. Für eine Bereinigung wählst du Ziel und Umfang gesondert, prüfst die Menge und bestätigst abschließend. Bereits fehlende Termine, erfolgreiche Löschungen, Fehler und offene Nachprüfungen sind zu unterscheiden. Eine Löschung stellt frühere Inhalte nicht wieder her.

### Erinnerungen im Kalender

| Einstellung | Wirkung bei bestätigter Ausgabe |
| --- | --- |
| Nicht verwalten | Vorhandene Erinnerungen bleiben erhalten. |
| 10, 15 oder 30 Minuten | Grüne Termine erhalten den gewählten Vorlauf. Bei Blau und Grau entfällt nur eine nachweislich verwaltete App-Erinnerung. |
| App-Erinnerungen aus | Entfernt nur zuordenbare App-Erinnerungen. Persönliche Einträge und Kalendervorgaben können weiter wirken. |
| Kalendervorgabe | Fordert die Vorgabe des Ziels an. Bei Google kann das individuelle Erinnerungen ersetzen. |

Prüfe die betroffene Teilmenge je Ziel und bestätige mögliche Ersetzungen ausdrücklich. Identische persönliche Erinnerungen werden nicht allein wegen ihrer Uhrzeit übernommen. Auf dem Gerät wird die einzelne Erinnerungszeile geprüft. Bei Google sind Änderungen an der Erinnerungsliste und der Ereignisversion relevant. Konflikte können eine erneute Vorschau erfordern.

## Eigene Termine und schnelle Einstiege

Lege einen Termin, eine Prüfung oder eine Frist an. Eine Frist erscheint als 30-Minuten-Block vor der Fälligkeit. **Demnächst** zeigt bis zu drei anstehende Prüfungen oder Fristen der nächsten 30 Tage. Gespeicherte eigene Termine werden in der Ausgabevorschau gesondert gezählt.

- **Teilen** mit `text/plain` öffnet einen Entwurf. Prüfe Titel, Art, Datum und Uhrzeit, bevor du ihn speicherst. Zum Schreiben in den Kalender ist danach eine bestätigte Ausgabe nötig.
- **Langes Drücken auf das App-Symbol** bietet „Neu lesen“, „Prüfung hinzufügen“, „Ausgabe prüfen“ und „Widgets“. Die Verknüpfungen öffnen Seiten oder eine Vorschau.
- **Öffentliche Links** führen zu `tumcal://overview`, `tumcal://events` (optional `?kind=exam` oder `?kind=deadline`), `tumcal://check`, `tumcal://widgets`, `tumcal://live` und `tumcal://course/<UID>`. Sie lösen keine Lesung oder Kalenderänderung aus. Private Kennungen gehören nicht in veröffentlichte Links.

## Sieben Startbildschirm-Widgets

Die ersten fünf Widgets verwenden den **letzten eindeutig bestätigten Ausgabestand** auf dem Gerät. Sie fragen beim Zeichnen keinen Kalender ab. Bei unterschiedlichen Versionen zählt die jüngste Bestätigung der gültigen Bindungen. Offene oder widersprüchliche Einträge werden zurückgestellt und können einen Prüfhinweis auslösen.

| Widget | Anzeige und Datenquelle |
| --- | --- |
| Nächster Termin | Laufender oder nächster bestätigter Termin, optional mit Raum |
| Heute | Bestätigte Termine des Tages als Zeitleiste |
| Diese Woche | Bestätigte Termine in der Wochenübersicht |
| Stundenplan | Bestätigte Termine im Zeitraster, am Wochenende ohne weitere Termine bereits die Folgewoche |
| Morgen | Erster Termin oder Liste für morgen, bei freiem Tag der nächste spätere Termin |
| Countdown | Lokal gespeicherte eigene Prüfungen und Fristen, auch vor der Kalenderausgabe. Ein Ziel lässt sich anheften. |
| Auf Änderungen prüfen | Gespeicherter Prüfstatus. Antippen fordert bei aktivierter und eingerichteter Prüfung einen einmaligen Lesevorgang an, sonst öffnet es die Einstellungen. |

Für jedes platzierte Widget kannst du Größe und Darstellung wählen. Dazu gehören die Systemoptik, der Hintergrund und die Blockgröße innerhalb der belegten Zellen. In Kurs-Widgets lassen sich blaue oder graue Termine ausblenden. Unter **Einstellungen → Startbildschirm-Widgets** siehst du die Vorschau für die gewählte Instanz. Kursnamen, Kurznamen, Räume und eigene Termine können auf dem Startbildschirm sichtbar sein.

## Benachrichtigungen und Datenschutz

**Quellenprüfung.** Sie ist anfangs ausgeschaltet. Nach deiner Aktivierung prüft WorkManager den gewählten Feed täglich oder wöchentlich. „Jetzt prüfen“ und das Prüf-Widget fordern eine einmalige Prüfung an. Voraussetzung sind eine eingerichtete Quelle und eine aktivierte Prüfung. Die App speichert Prüfzeit und Ergebnis. Sie vergleicht dieselbe Quelle im gemeinsamen Zeitfenster mit dem letzten erfolgreichen Stand. Die erste Prüfung, ein Quellenwechsel oder zwei getrennte Fenster liefern eine neue Vergleichsbasis. Ein fehlgeschlagener Abruf verwirft den letzten erfolgreichen Vergleichsstand nicht. Weder der gespeicherte Kurskatalog noch Kalender werden dadurch automatisch geändert.

Die **öffentliche Fassung** der Änderungsmeldung zeigt nur Zahlen. Die private, ausgeklappte Fassung kann Kursnamen und Änderungsarten enthalten. Welche Fassung auf dem Sperrbildschirm erscheint, hängt von den Systemeinstellungen ab. Antippen öffnet „Kurse lesen“.

**Live-Kurse.** Diese Funktion ist unabhängig von Kalendererinnerungen und anfangs aus. Sie verwendet denselben bestätigten Stand wie die Kurs-Widgets. Sie zeigt einen bevorstehenden oder laufenden grünen Termin, auf Wunsch auch blaue. Wähle 10, 15 oder 30 Minuten Vorlauf. Die Meldung kann Name, Raum, Zeit und Fortschritt anzeigen. Ein hervorgehobenes Live-Update hängt vom System ab. Fehlen Benachrichtigungsrechte oder ist der Kanal gesperrt, pausieren die Hinweise.

Nach einem Neustart, einem App-Update, einer Zeit-, Zeitzonen- oder Sprachänderung plant die App Live-Hinweise neu. Bei der Darstellung von Widgets und Live-Zeiten gilt die Gerätezeitzone. Ungenaue Alarme können den Hinweis früher auslösen, Energiesparregeln und fehlende Verbindung können Aufgaben verzögern. Eine minutengenaue Zustellung ist nicht garantiert.

### Berechtigungen und lokale Daten

- Internetzugriff wird für den freigegebenen Feed und verbundene Google-Funktionen benötigt. Die lokale Ausgabe verwendet Androids Kalender-Lese- und Schreibrechte. Das Google-Ziel erfordert eine getrennte Verbindung mit `calendar.app.created` und eine passende Google-Cloud-Konfiguration für App und Signatur.
- Die App deklariert Rechte für Benachrichtigungen, hervorgehobene Live-Updates und den Empfang des Systemstarts. Eine Berechtigung erteilt keine Zustimmung zur Kalenderausgabe. Erst beim Antippen eines Raumlinks wird der Ort an den TUM-Raumfinder im Browser übergeben.
- Verbindungsdaten und Prüfstand werden verschlüsselt gespeichert. Der private App-Speicher enthält außerdem Kursmomentaufnahmen, Auswahl, Regeln und Zielzuordnungen. Diese können Titel, Zeiten, Orte, Zielkennungen und Erinnerungsnachweise enthalten. Private Adressen, Kalenderinhalte, Schlüssel und Token gehören weder in Git noch in öffentliche Fehlerberichte.
- Eine **Regelsicherung** enthält Einzel- und Gruppenregeln, Ausnahmen und eigene Campustermine. Sie enthält keine Quellmomentaufnahmen, Identitätsaliase, Kalenderbindungen, Ereigniszuordnungen, Ergebnisprotokolle, Zugangsdaten, Signaturschlüssel oder Widget-Einstellungen. Der Text kann persönliche Daten enthalten. Die Prüfsumme der aktuellen Formate schützt vor Übertragungsfehlern und bietet keine Verschlüsselung.
- Beim Import prüfst du den Umfang vor dem Ersetzen der enthaltenen Daten. Inkompatible oder historisch unzulässige Änderungen können den Import stoppen. Eine Regelsicherung kann kein vollständiges Kalenderabbild wiederherstellen und keine externen Änderungen rückgängig machen.

## Darstellung

Die Oberfläche unterstützt Deutsch, Englisch und Chinesisch. **Einstellungen → Sprache** wirkt sofort. Beim ersten Start folgt die App der Systemsprache, mit Englisch als Rückfall. Eigene Texte und Kursnamen werden nicht übersetzt. Unter **Darstellung** lassen sich Hell- und Dunkelmodus, je zwei Farbpaletten und die Glasstufen Aus, Weich, Standard und Klar wählen. Die Oberfläche nutzt Jetpack Compose, Miuix und backdrop.

## Entwicklung und Prüfung

Die App läuft ab Android 8 (API 26). Für den Entwicklungsbuild verwenden wir JDK 21, das Android SDK für API 37, den mitgelieferten Gradle-Wrapper, Python 3 und Git. Das Java-Ziel ist 17. Ein sauberer Checkout benötigt das passende SDK und Zugriff auf die öffentlichen Build-Abhängigkeiten.

```sh
python3 -B scripts/test_pre_push.py
./gradlew :app:check :app:assembleStaging
```

`:app:check` führt die JVM- und Robolectric-Tests einschließlich Formatkompatibilität, Android Lint, die Generatorprüfung und den Roborazzi-Vergleich samt Abdeckungsprüfung aus. Ktlint und Detekt sind separate Diagnoseberichte. Der [Android-Workflow](.github/workflows/android.yml) prüft Pushes auf `next-*` und Pull Requests nach `main`. Er veröffentlicht weder APKs noch Testbilder. Die [lokale Push-Prüfung](scripts/hooks/pre-push) wird bei einem neuen Klon nicht automatisch aktiviert. Sie ist auf das vorgesehene öffentliche Remote und den aktuellen Entwicklungszweig beschränkt. Bildinhalte müssen zusätzlich von Hand geprüft werden.

### Generierte Dateien

Prüfe zuerst die Eingaben. Nur die jeweiligen Skripte dürfen den Nachrichtenkatalog, die Widget-Tabelle und die Hintergrunddateien aktualisieren.

```sh
python3 -B scripts/generate_message_catalog.py
python3 -B scripts/generate_widget_backgrounds.py
python3 -B scripts/verify_generated.py
```

### Bildvergleich

Bei einer Abweichung zuerst das Vergleichsbild unter `app/build/outputs/roborazzi/` und die Ursache prüfen. Nur die betroffene, beabsichtigte Änderung mit synthetischen Testdaten neu aufnehmen. Ersetze den Filter durch den vollständigen Namen der Testmethode. Prüfe danach den Git-Diff und führe den vollständigen Check aus.

```sh
./gradlew :app:compareRoborazziDebug --tests 'paket.Testklasse.testmethode'
./gradlew :app:recordRoborazziDebug --tests 'paket.Testklasse.testmethode'
./gradlew :app:check :app:verifyRoborazziDebug :app:assembleStaging
```

### Installation und Freigabe

`staging` ist nicht debuggbar und verwendet wie `debug` den lokalen Debug-Schlüssel und dieselbe App-ID. Ein kompatibel signierter Build kann eine vorhandene Installation ersetzen und ihre Daten verwenden. Ein anderer Debug-Schlüssel kann ein Update verhindern. Vor Wechsel, Deinstallation oder Rückkehr zu einer älteren Version müssen Signatur und Datenwiederherstellung geklärt sein. Ein erfolgreicher Staging-Build ist keine Freigabe für eine Installation oder einen offiziell signierten Release.

Seit 1.2.0 hat Claude (Anthropic) zur Weiterentwicklung und Neugestaltung der Oberfläche beigetragen. Anforderungen, Abnahme und Freigabe liegen beim Entwickler.

Verbindlich ist ausschließlich [AGENTS.md](AGENTS.md). Ergänzend gibt es eine [deutsche Leseübersetzung](AGENTS.de.md), die [Lokalisierungshinweise](docs/LOKALISIERUNG.md) und das [historische Textinventar](docs/TEXTINVENTAR.md).

## Lizenz und Beiträge

Der eigene Quellcode steht unter **GPL-3.0-only** mit einer zusätzlichen Erlaubnis für die benötigten Google-Play-services-Bibliotheken. Siehe [LICENSE](LICENSE) und [LICENSE-NOTICE.md](LICENSE-NOTICE.md). Wer geänderte Versionen weitergibt, muss den zugehörigen Quellcode nach GPLv3 bereitstellen. Fremdbibliotheken behalten ihre eigenen Lizenzbedingungen; die verbindlichen Lizenztexte bleiben im Original.

Beiträge können als Pull Request eingereicht werden. Über die Aufnahme in `main` entscheidet der Maintainer. Ein Fork oder Klon verleiht keine Schreibberechtigung für dieses Repository.
