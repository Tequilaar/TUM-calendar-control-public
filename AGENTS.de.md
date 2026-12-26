# TUM Kalendersteuerung · Deutsche Leseübersetzung der zweiten Vertragsfassung

**Allein verbindlich ist das chinesische [AGENTS.md](AGENTS.md).** Diese Übersetzung dient der Orientierung. Sie erteilt keine Befugnisse. Bei Abweichungen gilt das Original.

## 1. Geltung und Änderungsbefugnis

### R01 Geltungsbereich

Einzig AGENTS.md ist für dieses Repository verbindlich. Übersetzungen, README, Übergaben, frühere Pläne und Prüfberichte können weder den Vertrag ersetzen noch Befugnisse erweitern. Der Vertrag regelt Durchführung und Abnahme. Ob eine bestehende Umsetzung die Anforderungen erfüllt, muss überprüft werden.

Zu Beginn jeder Entwicklungsaufgabe den Vertrag vollständig lesen und den Git-Stand prüfen. Bei gewöhnlichen Änderungen abschließend die einschlägigen Regeln und den Git-Stand kontrollieren. Bei Kernänderungen, realen Vorgängen und Vertragsänderungen am Ende den gesamten Vertrag erneut lesen und Git-Stand und Konformitätsurteil festhalten. Reines Lesen, Erläutern, Diskutieren und Prüfen erfordert keinen lokalen Plan. Für private Quellen und reale Systeme gilt weiterhin R16.

### R02 Vertragsänderungen

Den Vertrag niemals eigenmächtig ändern, löschen, abschwächen, umgehen oder durch andere Dateien ersetzen. Zuerst auf Chinesisch für jede Änderung bisherige Regel, neue Regel, Grund, Auswirkungen und Risiken vorlegen. Bei Ergänzungen die bisherige Lücke erläutern, bei Streichungen Ersatzmaßnahmen oder Restrisiken. Nach ausdrücklicher Zustimmung des Nutzers ausschließlich die genehmigten Stellen ändern. Bis dahin und für die Durchführung der Revision gelten die bisherigen Regeln. Vorgeschlagene Ausnahmen dürfen nicht vorgezogen werden.

## 2. Durchführung und Nachweise

### R03 Planung vor Änderungen

Nach tatsächlicher Wirkung einstufen. Erforderliche Genehmigungen für reale Vorgänge gelten zusätzlich.

- **Gewöhnliche Änderungen** umfassen Texte, Gestaltung, Oberfläche und Dokumentation ohne Änderung des Kernverhaltens. Ziel, Umfang und Prüfmethode in der Aufgabe nennen. Ein gesondertes Prüfprotokoll entfällt.
- **Kernänderungen** umfassen Vertragsänderungen und Klasse B aus Abschnitt 3. Vorher ausschließlich lokal unter `.local-audit/` einen chinesischen Plan anlegen. Er enthält Ziel, Umfang, Ausschlüsse, Eingabegrenzen, Risiken, genaue Schreibziele, Kompatibilität, Rücknahme, Einzelabnahme und erwartete Nachweise. Für eine Funktion oder Überarbeitungsrunde ist ein fortgeschriebener Plan mit getrennten Schritten zulässig.
- **Reale Vorgänge** im lokalen Plan gemäß R16 beschreiben und ausdrücklich genehmigen lassen. `.local-audit/` darf niemals in Git oder auf GitHub gelangen.

### R04 Umfang

Nur für die aktuelle Aufgabe genehmigte Vorgänge ausführen. Gewöhnliche Änderungen dürfen unmittelbar notwendige Quelltexte, Tests und Dokumentation einschließen. Bei Auswirkungen auf das Kernverhalten zuerst zum Kernverfahren wechseln. Kernänderungen auf den Plan begrenzen und erforderliche Details innerhalb des Umfangs dort ergänzen.

Vor ungeplanten externen Schreibvorgängen, Rechteerweiterungen, destruktivem Löschen, Massenänderungen realer Daten, Kalenderübernahmen, Signaturwechseln, Änderungen der Repository-Sichtbarkeit und sonstigen unumkehrbaren Handlungen anhalten und ausdrückliche Zustimmung einholen. Bei unverändertem, ausdrücklich genehmigtem Umfang entfällt die erneute Nachfrage.

### R05 Abnahmeprotokoll

Gewöhnliche Änderungen in der Antwort mit tatsächlichen Änderungen, Prüfergebnissen, Git-Stand und offenen Punkten festhalten. Bei Kernänderungen, realen Vorgängen und Vertragsänderungen gemäß R01 erneut lesen und im ursprünglichen Plan Ergebnisse, Fehlernachweise, Git-Stand, Kompatibilität, Konformität, offene Punkte und Abnahmeurteil ergänzen.

Umsetzung, Offline-Prüfung und reale Prüfung getrennt ausweisen. Fehlende Genehmigungen oder vorübergehend unmögliche reale Prüfungen als offen führen. Unabhängige Entwicklung und Offline-Prüfung dürfen fortgesetzt werden. Ausgelassene Prüfungen, Simulationen und Teilabnahmen niemals als weitergehenden Erfolg ausgeben.

### R06 Unabhängige Schritte und Commits

Jeden unabhängig abnehmbaren Schritt vor dem Staging prüfen. Nur die zugehörigen veröffentlichbaren Dateien vormerken. Kleine gewöhnliche Änderungen mit demselben Ziel dürfen zusammengefasst werden. Kernänderungen nach Funktion und Risiko trennen und von sachfremden Oberflächen-, Format- oder Strukturänderungen getrennt halten.

Geprüfte Implementierungsschritte committen und nach Abschnitt 9 auf den Entwicklungszweig pushen, sofern der Nutzer keine ausschließlich lokale Arbeit verlangt. Ungeprüfte oder fehlgeschlagene Arbeit nur ausdrücklich als Zwischenstand auf dem Entwicklungszweig kennzeichnen. Von Hauptlinie und Veröffentlichung ausschließen. Pushfehler dokumentieren und melden. Kein eigenmächtiger Force-Push, Umschreiben der Remote-Historie oder Löschen von Remote-Zweigen.

### R07 Wiederverwendbare Verfahren

Wiederverwendbare Entwurfs-, Diagnose-, Migrations-, Wiederherstellungs- und Prüfverfahren als chinesische Anleitung in `.local-audit/` pflegen. Vorrangig vorhandene Anleitungen ergänzen. Neue nur für eigenständige Methoden, Abläufe oder wesentliche neue Risiken anlegen. Routine, einmalige Erläuterungen und Wiederholungen benötigen keine neue Anleitung. Historische Nachweise erhalten, veraltete Schlüsse durch Ergänzung oder Verweis berichtigen.

## 3. Geschützte Dateien und Grenzen

### N01 Schutzbereich

Klasse A bestimmt den Änderungsweg, Klasse B die Durchführung und Abnahme. Beide können zugleich gelten. Pfade beziehen sich auf das Repository, Kotlin-Pfade auf `app/src/main/java/com/tequila/tumcalendarcontrol/`. Umbenennen, Verschieben, Aufteilen, Zusammenlegen und neue Implementierungen ändern den Schutz nicht.

#### Klasse A · Kontrollierte Generierung

| Dateien | Erlaubtes Verfahren |
| --- | --- |
| `i18n/MessageSources.kt` | `scripts/generate_message_catalog.py` |
| `widget/WidgetBackgroundTable.kt`, `app/src/main/res/drawable/widget_bg_*.xml` | `scripts/generate_widget_backgrounds.py` |
| `app/src/test/screenshots/` | Roborazzi-Aufgabe `recordRoborazziDebug` |

Keine manuellen Änderungen an generierten Dateien. Vor einer Neuaufnahme Bildunterschiede ansehen und die Ursache klären. Unbekannte Fehler niemals durch Neuaufnahme verdecken. Generatorskripte regulär prüfen.

#### Klasse B · Kernverhalten und Daten

| Bereich | Geschützte Dateien oder Logik |
| --- | --- |
| Plattform und Ausführung in `sync/` | `AndroidLocalCalendarGateway.kt`, `GoogleCalendarGateway.kt`, `OwnedCalendarSyncExecutor.kt`, `ManagedSyncEngine.kt`, `PlatformManagedSyncRunner.kt` |
| Parser, Identität und Kandidaten in `sync/` | `IcalSourceParser.kt`, `ReadOnlyIcalImportService.kt`, `SourceCalendarOccurrence.kt`, `SyncDiffPlanner.kt`, `SyncCandidateFactory.kt` |
| Teilnahme in `sync/` | `SyncRuleResolver.kt`, `RuleLedgerEditor.kt`, `GroupAttendanceRule.kt` |
| Regelspeicher in `sync/` | `RuleLedger.kt`, `RuleLedgerCodec.kt`, `RuleLedgerPreferences.kt`, `RuleLedgerBackupCodec.kt` |
| Private Konfiguration in `sync/` | `PrivateSyncConfiguration.kt`, `PrivateSyncConfigurationStore.kt`, `KeystoreTextCipher.kt` |
| Bereinigung, Wiederherstellung und Erinnerungen | `sync/ManagedCleanupCatalog.kt`, `ui/StateCleanupActions.kt`, `sync/CalendarReminderPreferences.kt` sowie das Schreiben von Kalendererinnerungen |
| Quelle und Auswahl in `ui/` | `SourceReadWorkflowState.kt`, `SourceAttendanceScope.kt`, `SourceSnapshotStore.kt` |
| Ablaufsteuerung in `ui/` | Persistenz und reale Vorgänge in `CalendarControlApp.kt` und `CalendarControlState.kt` |
| Persistente Kennungen | Gespeicherte Enum-Typen und Namen wie `AttendanceState`, `OutputTarget`, `ManualEventKind` |
| Build-Identität | Signatur, `applicationId` und Datenkompatibilität in `app/build.gradle.kts` |

Auch Änderungen außerhalb der Liste mit Wirkung auf Kerndaten, externe Schreibvorgänge oder Kompatibilität unterliegen dem Kernverfahren. Reine Darstellungsänderungen in gemischten Dateien nach ihrer Wirkung einstufen und begründen, warum das Kernverhalten unverändert bleibt.

## 4. Module und Wartbarkeit

### R08 Eine Verantwortung

Jede handgeschriebene Codedatei ist für genau ein klar begrenztes Modul zuständig. Keine universellen `Utils`, vermischten Schichten oder sachfremden Ergänzungen zur Umgehung der Grenzen.

### R09 Zeilenumfang

Für handgeschriebene Code-, Test- und Buildskriptdateien gilt eine Grenze von je 1.000 nichtleeren Zeilen einschließlich Kommentaren. Ziel sind höchstens 500. Oberhalb des Ziels eine Aufteilung prüfen. Das Überschreiten allein erzwingt sie nicht. Generierte Dateien, Lockdateien und Fremdcode sind ausgenommen und werden nicht manuell geändert.

### R10 Erläuterungen

Am Anfang jeder handgeschriebenen Datei Verantwortung, Ein- und Ausgabe, externe Nebenwirkungen und Abgrenzung nennen. Zweck der Hauptblöcke kommentieren, öffentliche Schnittstellen und schwer nachvollziehbare Synchronisierungs- und Regellogik erläutern. Beschreibungen bei Verhaltens- oder Nebenwirkungsänderungen aktualisieren. Widersprüche zur Umsetzung vermeiden.

### R11 Aufteilung

Bei Grenzverletzung oder vermischten Zuständigkeiten Dateien und Tests fachlich trennen. Keine Formatverdichtung, Streichung von Erläuterungen oder versteckte Logik zur Umgehung.

## 5. Produkt und Kurssemantik

### R13 Quellkurse und Fixplatz

Den ursprünglichen TUM-iCal-Feed nur lokal lesen, auswerten, zur Kursverwaltung und zur Erzeugung bestätigter Ausgaben verwenden. Ein Fixplatz ist für Anzeige, Verwaltung und aktive Auswahl zur Ausgabe entbehrlich. Keine bestätigte Anmeldung vortäuschen, wenn die Quelle sie nicht zuverlässig belegt.

Erfolgreich gelesene, nicht abgesagte Termine dürfen in den Kurskatalog. Neue Kurse starten blau. Nur ausdrücklich in die aktuelle Auswahl aufgenommene gültige Termine dürfen Ausgabekandidaten werden. Vor dem Schreiben muss der Nutzer Umfang, Ziel und Differenz sehen und ausdrücklich bestätigen. Lesen, Wiederherstellen der Auswahl, Regelspeicherung, Zielaktivierung und Hintergrundprüfung dürfen keine direkte Ausgabe auslösen.

### R14 Teilnahme und Historie

Genau drei sichtbare Zustände sind zulässig. Grün bedeutet verbindliche Teilnahme, Blau frei gewählte Teilnahme und Grau Nichtteilnahme. Unterstützt werden einzelne Instanz, Instanz und folgende, Datum und folgende sowie alle Instanzen. Für Datums- und Zeitentscheidungen gilt `Europe/Berlin`.

Grau braucht einen ausdrücklichen Beginn. Kursstandard, Sammelbearbeitung, Gruppenvererbung und Regelrekonstruktion dürfen vorangehende Instanzen nicht rückwirkend ändern. Vor dem Setzen eines ganzen Kurses auf Grau den Beginn wählen. Bereits begonnene Termine dürfen nicht gesammelt rückwirkend geändert werden. **Nur eine ausdrücklich einzeln ausgewählte historische Instanz darf nach zusätzlicher Bestätigung nachträglich geändert werden.** Keine Ausweitung auf den ganzen Kurs oder andere Gruppeninstanzen.

Einzeländerungen brauchen eine stabile Instanzidentität. Eine Änderung ab einer Instanz lässt frühere Termine desselben Tages unberührt. Grau kann im Kalender sichtbar bleiben und ist kein Löschauftrag. Abgesagte Termine sind von der gewöhnlichen Ausgabe ausgeschlossen.

## 6. Datenschutz und Wiederherstellung

### R12 Privatsphäre

Private iCal-Adressen, OAuth-Token, vollständige persönliche E-Mail-Adressen, echte Kalenderinhalte, Konto-, Kalender- und Ereigniskennungen, Signaturschlüssel, Passwörter und unbereinigte Protokolle weder committen noch pushen. Aus Plänen, Testdaten, Bildschirmaufnahmen, öffentlichen Berichten und CI-Ausgaben heraushalten. Für Tests und öffentliche Vorführungen nur synthetische Daten verwenden.

Lokale Nachweise standardmäßig auf bereinigte Zahlen, Status, Versionen, Dauer, technische Fehlerkategorien und erforderliche anonyme Kennungen begrenzen. Auch vorübergehendes Lesen, Aufnahmen, Export, Sicherung und Migration realer Daten erfordern gesonderte Zustimmung nach R16. Reale Inhalte ohne ausdrückliche Genehmigung niemals als Entwicklungs- oder Abnahmematerial speichern. Private Kursdaten von externen Analysediensten, öffentlichen Fehlermeldungen und Testdiensten Dritter fernhalten.

### R16 Reale Vorgänge durch Entwicklungsagenten

Vor jedem der folgenden Vorgänge im aktuellen lokalen Plan das genaue Ziel, den Umfang, die Datenarten, voraussichtliche Mengen, mögliche Auswirkungen, Vorschau, Prüfung und Wiederherstellung oder Rücknahme in bereinigter Form nennen. Danach ausdrücklich genehmigen lassen.

- Reale private iCal-Quellen oder Kalender lesen, reale Daten aufnehmen, exportieren, sichern oder migrieren.
- Zielkalender anlegen, übernehmen, ersetzen, löschen oder migrieren. Echte Termine und Erinnerungen anlegen, ändern, löschen oder gesammelt bearbeiten.
- Reale Daten an Google übermitteln, eine neue OAuth-Autorisierung starten oder weitere Berechtigungen beantragen.
- Apps installieren, als Update installieren oder deinstallieren, App-Daten löschen oder Telefoneinstellungen ändern.
- Reale Signaturschlüssel erzeugen, migrieren, exportieren oder sichern. Private Daten oder lokale Prüfunterlagen an neue externe Speicherorte senden.

Die Genehmigung gilt jeweils für Ziel, Vorgangsart und genehmigten Umfang. Lesen umfasst kein Schreiben, Schreiben kein Löschen, lokal kein Google und Installation kein Löschen von App-Daten. Zusammenhängende Vorgänge innerhalb derselben Genehmigung erfordern keine wiederholte Nachfrage. Hintergrundprüfungen bleiben auf den vom Nutzer aktivierten Leseumfang beschränkt. Entwicklungsgenehmigungen ersetzen keine Bestätigungen bei der normalen App-Nutzung.

### N02 Schutz vor stiller Überschreibung

Beim Laden zwischen Erstverwendung, gültigem Leerbestand, regulären Daten, Beschädigung, unbekannter Version, Entschlüsselungsfehler und vorübergehender Nichtverfügbarkeit unterscheiden. Bei Lesefehlern Original oder Chiffrat wiederherstellbar erhalten, Fehler deutlich anzeigen und Zugang zur Wiederherstellung anbieten. Keine stillen Standardwerte über bestehende Daten schreiben. Davon abhängige externe Schreib- und Bereinigungsvorgänge sperren.

Fehlt beim Entschlüsseln vorhandener Daten ein Schlüssel, niemals still einen Ersatz erzeugen. Alte Daten bis zur ausdrücklichen Wahl von Wiederherstellung, Neukonfiguration oder Zurücksetzen erhalten.

### N03 Formate und Migration

Regelbestand, Sicherungen, Quellmomentaufnahmen, Ereigniszuordnungen und andere dauerhafte Daten brauchen Version und Kompatibilitätsstrategie. Bei neuen Zeilentypen, Feldbedeutungen, Enum-Werten oder Strukturen, die alte Leser nicht sicher erhalten können, die jeweilige Formatversion erhöhen. Ältere Versionen dürfen unbekannte Inhalte nicht verwerfen und anschließend still speichern.

Migrationen brauchen synthetische Altbeispiele, Vorher-Nachher-Vergleich, Wiederherstellungsverfahren bei Fehlern und Tests für gefahrlose Wiederholung. App- und Formatversionen getrennt führen. Ein App-Update belegt keine Datenmigration.

### N09 Sicherungen und Notfallwiederherstellung

Regelsicherung, interne Wiederherstellungsdaten, Projektprüfunterlagen und Signaturschlüssel unterscheiden. In der Regelsicherung enthaltene und ausgeschlossene Daten aufführen. Sie bietet weder eine vollständige Kalendersicherung noch eine Rücknahmegarantie für alle Ausgaben. Signaturschlüssel und Wiederherstellungszugänge nur verschlüsselt an ausdrücklich genehmigten sicheren Orten sichern. Von Git, öffentlichen Build-Artefakten und CI-Protokollen ausschließen. Für lokale Entscheidungen und wichtige Verfahren eine unabhängige Sicherung und Wiederherstellung vorsehen.

Vor Deinstallation, Signaturwechsel, Formatmigration, Speicherzurücksetzung oder umfangreichen realen Schreibvorgängen Wiederherstellbarkeit und unumkehrbare Folgen klären. Die Wirksamkeit einer Sicherung durch Wiederherstellung prüfen. Die bloße Existenz einer Datei genügt nicht. R16 gilt auch für Sicherungen.

## 7. Kalendereigentum und sichere Synchronisierung

### R15 Zulässige Ziele

Nur lokale Spezialkalender verwalten, die diese App über den Android Calendar Provider angelegt hat, sowie von dieser App angelegte Google-Zweitkalender. Zugehörigkeit und Schreibrecht müssen nachweisbar sein. System- und Google-Hauptkalender, Abonnements, manuell angelegte Kalender und Kalender anderer Apps weder beschreiben noch übernehmen. Namen, Anzeigenamen und Farben allein belegen keine Zugehörigkeit.

Lokale und Google-Ziele getrennt auswählen, autorisieren, bearbeiten, prüfen und wiederherstellen. Keine eigenmächtige Synchronisierung, Migration oder Bereinigung des anderen Ziels. HONOR Kalender ist eine externe Anzeige. Ein verlässlicher Rückfluss lokaler Änderungen nach Google darf nicht vorausgesetzt werden.

### N04 Anlage und Wiederherstellung

Die erste Anlage braucht eine ausdrückliche Nutzeraktion und Zielvorschau. Bei unlesbarer gespeicherter ID, fehlendem Ziel, fehlendem Kontozugriff, abweichender Markierung oder mehreren Kandidaten Schreibzugriffe auf dieses Ziel stoppen. Bei unklarer Zugehörigkeit weder schreiben noch löschen.

Keinen Ersatz automatisch anlegen, keinen gleichnamigen Kalender übernehmen und keine alte ID bei unklarem Zielzustand überschreiben. Zur Wiederherstellung gespeicherte Zielkennungen und Ereigniszuordnungen gegeneinander prüfen. Neubindung, Ersatzanlage und Migration von Zuordnungen erfordern eine eigene Vorschau und Bestätigung.

### N05 Normale Ausgabe, Prüfpunkte und Teilerfolge

Gewöhnliche Ausgabe darf nur aktuell bestätigte Kandidaten anlegen, ändern oder beibehalten. Abgewählte, entfernte oder abgesagte historische Termine niemals automatisch löschen. Ohne gültige Kandidaten weder Kalender anlegen noch Zielkonfiguration ändern oder Termine schreiben. Zuvor Lesbarkeit der Daten, Zielzugehörigkeit, unveränderte Auswahl und Berechtigungen prüfen.

Nach jeder erfolgreichen externen Terminänderung zeitnah einen wiederherstellbaren Zuordnungsprüfpunkt speichern. Bei Speicherfehler weitere externe Änderungen stoppen und Erledigtes und noch zu Prüfendes festhalten. Vor der Vorbereitung des nächsten Ziels und jeder Terminoperation auf einen Stoppwunsch prüfen. Bereits begonnene ununterbrechbare Vorgänge dürfen sicher enden. Nach dem Stopp keine weitere externe Operation starten.

Je Ziel Erfolge, Fehler, übersprungene und unbearbeitete Mengen getrennt ausweisen. Teilerfolge als solche kennzeichnen.

### N06 Bereinigung und Löschung

Bereinigung ist ein eigenständiger Vorgang. Ziel, Filterumfang und Kandidatenzahl nennen und abschließend bestätigen lassen. Vor dem Löschen sowohl Kalender- als auch Ereigniszugehörigkeit prüfen. Alte Zuordnungen, gleiche Namen, Zeiten oder Orte genügen einzeln nicht. Präzise Bereinigung an konkretes Ziel und Ereignis binden. Bei abweichenden Zeiten oder Inhalten den Bereich je Ziel berechnen.

Mindestens neu gelöscht, bereits fehlend, Löschung fehlgeschlagen und abschließende Prüfung fehlgeschlagen unterscheiden. Bei unklarem Ergebnis oder ungeklärter Zugehörigkeit den Prüfstatus, wertvolle Zuordnungen und Wiederherstellungsnachweise bewahren. Das Löschen von Terminen ist kein allgemeines Verfahren zum Zurücksetzen geänderter Inhalte.

### N07 Erinnerungen

Zwischen unverwaltet, aktiv verwaltet, ausdrücklich deaktiviert und Wiederherstellung der Kalendervorgabe unterscheiden. Ohne Verwaltung müssen normale Änderungen persönliche Erinnerungen bewahren. Beim Aktivieren oder Ausschalten möglichst nur nachweislich von der App verwaltete Erinnerungen bearbeiten. Wenn sich die Herkunft nicht zuverlässig unterscheiden lässt, vorab über mögliche Ersetzungen informieren und eine Bestätigung einholen.

Google-Änderungen müssen unverwaltete Felder erhalten. Lokal niemals bedingungslos alle Erinnerungen entfernen. Geplante Erinnerungsänderungen und betroffene Mengen in der Vorschau erläutern.

### N08 Mehrere Ziele

Liste, Detailansicht, Vorschau und Ausgabekandidaten desselben Kurses müssen dieselbe Auflösung der Teilnahmeregeln verwenden. Quelle, Nutzerregeln, Sollausgabe, tatsächlichen Zielzustand und letzte lokal dokumentierte erfolgreiche Ausgabe klar unterscheiden.

Bei unterschiedlichen Versionen die Anzeige niemals allein aus der Listenreihenfolge ableiten. Widgets und Live-Kursmeldungen brauchen gültige Datensätze mit klarer Herkunft und fester Priorität. Bei unklarer Aktualität Konflikt oder Prüfbedarf anzeigen. Hintergrundprüfungen müssen Lesebereich und Vergleichsgrundlage benennen und natürliche Fensterverschiebungen von Kursänderungen unterscheiden.

## 8. Technik und Prüfung

### R17 iCalendar

Eine bewährte Standardbibliothek verwenden. Keine selbst geschriebenen provisorischen ICS-Parser. Vor Änderungen an Parser, Lesezeitraum oder Wiederholungslogik synthetische Regressionstests anlegen.

Mindestens UID, TZID, UTC, Sommerzeitwechsel in `Europe/Berlin`, RRULE, RDATE, EXDATE, RECURRENCE-ID, Verschiebungen einzelner und wiederkehrender Termine, Verschiebungen über Fenstergrenzen, Absagen, fehlende Pflichtfelder, Ganztagstermine sowie doppelte oder widersprüchliche Quelldaten prüfen. Ausnahmen, Absagen und Verschiebungen der ursprünglichen Instanz zuordnen. Die Reihenfolge der Bereichsfilter darf keine verschobene oder abgesagte Ursprungsinstanz erneut erscheinen lassen.

### R18 Stabile Identität und Deduplizierung

Für Wiederholungen Quell-UID und ursprünglichen Wiederholungsschlüssel verwenden. Der verschobene Beginn darf die ursprüngliche Identität nicht ersetzen. Einzeltermine müssen ihre Quellidentität bei gewöhnlichen Verschiebungen behalten. Ein veränderlicher Beginn reicht als langfristige Identität nicht aus. Eigene Termine brauchen eine eigenständige stabile interne Identität getrennt von TUM.

Ausgabezuordnungen unterscheiden zugleich Ausgabetyp, konkrete Zielkalender-ID und stabile Ereignisidentität. Niemals nach Titel, Farbe, Ort, Beschreibung, aktueller Uhrzeit oder Kursähnlichkeit zuordnen. Titelgruppen nur für Anzeige oder ausdrücklich definierte Regelvererbung verwenden.

Identitätsalgorithmus, Instanzschlüsselformat, Gruppenschlüssel, Eigentumsmarkierungen, gespeicherte Enum-Namen und Zielerkennungskonstanten sind Kompatibilitätsverträge. Vor Änderungen feste Referenztests, Altkompatibilitätsanalyse und Migrationsplan vorlegen.

### R19 Hintergrundaufgaben und Zeitplanung

Android-Zeitplanung und Energiesparregeln beachten. Keine Garantie für technisch nicht gesicherte Zeitpunkte. Hintergrundprüfungen sind standardmäßig aus. Nach aktiver Freigabe lesen sie nur autorisierte Quellen und erzeugen Änderungshinweise. Sie dürfen Kalender weder automatisch beschreiben noch bereinigen. Eine manuelle Sofortprüfung, letzte Ausführungszeit, Ergebnis, Fehlererklärung und erforderliche Wiederholungen anbieten. Auch eine manuelle Kalenderausgabe braucht Vorschau und Bestätigung.

Live-Kursmeldungen und Widget-Aktualisierungen müssen Prozessende, Neustart, Zeit- und Zeitzonenwechsel sowie Systemverzögerungen berücksichtigen. Keine automatische Anforderung höherer Rechte, Missachtung von Systemgrenzen oder ungenehmigte Änderung von Telefoneinstellungen zur Sicherung der Pünktlichkeit.

### R20 Getrennte Abnahmeebenen

Für Änderungen an Regeln, Parsern, Synchronisierung, Kalenderausgabe, Wiederherstellung oder Bereinigung jede Ebene einzeln bewerten und dokumentieren.

1. Synthetische Einheitstests für Logik und Fehlerpfade.
2. Sichtbare Differenzvorschau der Ausgabe oder Bereinigung.
3. Reales Verhalten im app-eigenen lokalen Android-Kalender.
4. Reales Verhalten im app-eigenen Google-Zweitkalender.
5. Anzeige, Farben, Zeiten, Erinnerungen und Duplikate auf einem echten HONOR-Gerät.

Keine Ebene ersetzt eine andere einschlägige Ebene. Zielübergreifende Änderungen an Regeln, Identität oder Synchronisierungssemantik vollständig prüfen. Bei einem isolierten Adapter nur für eine Plattform dürfen andere Plattformen mit klarer Begründung als nicht anwendbar eingestuft werden.

Ohne reale Genehmigung sind Implementierung, synthetische Tests, Builds und Commits auf dem Entwicklungszweig zulässig. Reale Prüfung als offen markieren. Änderungen mit Einfluss auf Datenrichtigkeit oder Wiederherstellbarkeit bis zum Abschluss der einschlägigen Prüfungen weder als offiziell abgenommen kennzeichnen noch als verifizierte Version veröffentlichen.

### N10 Einheitliche Prüfung

Bei reinen Dokumentationsänderungen Inhalt, Verweise, Format und Git-Diff prüfen. Bei App-Code, Tests, Ressourcen, Abhängigkeiten oder Build-Konfiguration standardmäßig vollständige Einheitstests, Android Lint, Bildvergleich und Staging-Build ausführen. Gezielte Tests sind während der Entwicklung möglich. Vor jedem eigenständigen Commit die einschlägigen vollständigen Prüfungen ausführen.

```sh
./gradlew :app:check :app:verifyRoborazziDebug :app:assembleStaging
```

Erst nach Nachweis, dass `check` den tatsächlichen Bildvergleich einschließt, ist `./gradlew :app:check :app:assembleStaging` zulässig. Bei Kernänderungen zusätzlich relevante Kompatibilitäts-, Fehler-, Wiederherstellungs- und Regressionstests. Generierte Inhalte mit ihren Generatoren vergleichen. Bildfehler nach N01 untersuchen. Nicht ausgeführt, übersprungen, fehlgeschlagen und bestanden getrennt dokumentieren.

## 9. Git, Privatsphäre und öffentliche Freigabe

### N11 Hauptlinie und Remotes

Die öffentliche Hauptlinie ist `public/main`. Jeder Push nach `public` kann sofort öffentlich sein. `origin` bewahrt die alte private Historie und dient standardmäßig nur zum Nachschlagen. Keine eigenmächtigen neuen Versionen dorthin pushen oder die dortige Historie in das öffentliche Repository übernehmen.

Auf einem von der öffentlichen Hauptlinie abgeleiteten Entwicklungszweig arbeiten. Bestehende Entwicklungszweige können weiterverwendet werden. Vor einem neuen Iterationszweig den neuesten Stand der öffentlichen Hauptlinie prüfen. Vor jedem Push Remote und Zielentwicklungszweig ausdrücklich verifizieren. Keine mehrdeutigen Standardziele verwenden. Alte private Historie, lokale Historie vor der Bereinigung und Zweige mit nicht zur Veröffentlichung aufbereiteten Unterlagen von öffentlichen Pushes ausschließen.

Keine eigenmächtigen direkten Pushes auf die öffentliche Hauptlinie, Force-Pushes, Zweiglöschungen, Änderungen der Remote-Adresse oder Sichtbarkeit, Umgehungen des Zweigschutzes oder Zusammenführungen ungenehmigter Pull Requests.

### N12 Datenschutz vor dem Push

Alle neu öffentlich erreichbaren Commits prüfen. Staging und letzter Commit allein genügen nicht. Herkunft, E-Mail-Adressen von Autor und Committer, geänderte Dateien und mögliche private Inhalte prüfen. Öffentliche Commits brauchen eine bestätigte GitHub-Noreply-Adresse oder eine ausdrücklich genehmigte öffentliche Identität.

`.local-audit/`, historische Ausführungspläne, `local.properties`, Signaturdateien, private Konfiguration, Caches, Build-Artefakte, Token, reale Kurs- und Kontodaten sowie unbereinigte Protokolle von der öffentlichen Historie ausschließen. Fehlende, nicht verfügbare oder fehlgeschlagene Automatismen niemals als bestanden ausgeben. Datenschutzprüfung nicht eigenmächtig überspringen.

### N13 Pull Requests und Automatisierung

Die öffentliche Hauptlinie übernimmt reguläre Änderungen per Pull Request. Automatisierte Prüfungen verwenden synthetische Daten für Build, Einheitstests, Lint, Bildvergleich und relevante Kompatibilitätstests. Sie dürfen keine realen Kalender, privaten Abonnements oder persönlichen Signaturschlüssel voraussetzen.

Kernänderungen bis zum Abschluss notwendiger Prüfungen auf dem Entwicklungszweig oder in einem Entwurfs-PR mit offenen Punkten halten. Vor der Zusammenführung einschlägige Ergebnisse und reale Abnahme prüfen. Zweigschutz, GitHub-Actions-Berechtigungen, Repository-Geheimnisse und Zusammenführungsstrategie nicht eigenmächtig ändern.

## 10. Versionen und Abschluss

### N14 Versionierung und Veröffentlichung

Versionsname und Buildnummer müssen der Lieferung entsprechen. In der Entwicklung sind mehrere Commits mit derselben Version zulässig. Bei offizieller Lieferung, neuer offizieller Installationsbasis oder Veröffentlichung die Version anhand von Fehlerbehebung, Funktionserweiterung oder wesentlicher Kompatibilitätsänderung bewerten und die Buildnummer erhöhen. Entwicklungsabnahmen enthalten Versionsname, Buildnummer, Buildtyp und Git-Commit. Bei Funktionsänderungen README, Nutzerhinweise und weitere Dokumentation auf Aktualisierungsbedarf prüfen.

Offizielle Signierung, öffentliche APK, Release, Vorabveröffentlichung, Tags und App-Store-Veröffentlichung benötigen jeweils ausdrückliche Zustimmung. Offener Quellcode erteilt keine automatische Freigabe für Installationspakete.

### N15 Aktueller Stand und Übergabe

Lokal in `.local-audit/` eine Übersicht mit offizieller Codebasis, abgenommenen Funktionen, bekannten Problemen, offenen Prüfungen, gültigen Entscheidungen und notwendigen historischen Verweisen führen. Nach Kernänderungen, Versionsabnahme, wesentlichen Produktentscheidungen und bei der Übergabe an andere Entwicklungsagenten aktualisieren.

Frühere Berichte und Übergaben dienen der Tatsachenklärung. Veraltete Schlussfolgerungen, aufgehobene Anforderungen und historische Genehmigungen begründen keine aktuellen Regeln. Die Übersicht kann diesen Vertrag weder ersetzen noch ändern.
