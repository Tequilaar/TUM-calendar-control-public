/*
 * Aufgabe: Aktionen des CalendarControlState zur Sicherung der Teilnahmeregeln und eigenen Termine (Export-/Importabsicht,
 *   Entwurf, Revisionskontrolle und Bestätigung).
 * Ein-/Ausgabe: Nutzerabsichten und SAF-Ergebnisse -> Entwurf, Regelbestand, Rückmeldungen.
 * Nebenwirkungen: Nur über commitUserData (private Präferenzen); Dateizugriff führt CalendarControlApp aus.
 * Nicht zuständig: Kodierung der Sicherung (RuleLedgerBackupCodec), Dateiauswahl oder Darstellung.
 */
package com.tequila.tumcalendarcontrol.ui

import com.tequila.tumcalendarcontrol.i18n.message
import com.tequila.tumcalendarcontrol.sync.RuleLedgerBackupCodec
import com.tequila.tumcalendarcontrol.sync.AttendanceHistory

/** SAF-Ausgabe erst nach Dateiwahl; hier nur Oberflächenabsicht. */
fun CalendarControlState.requestRuleBackupExport() { ruleBackupExportRequested = true }

fun CalendarControlState.consumeRuleBackupExportRequest() { ruleBackupExportRequested = false }

fun CalendarControlState.resolveRuleBackupExport(saved: Boolean) { feedback = if (saved) message(265) else message(266) }

/** SAF-Inhalt nur als zu bestätigender Entwurf im Speicher; Regelbestand vor Bestätigung unverändert. */
fun CalendarControlState.requestRuleBackupImport() {
    cancelRuleBackupImport()
    ruleBackupImportRequested = true
}

fun CalendarControlState.consumeRuleBackupImportRequest() { ruleBackupImportRequested = false }

fun CalendarControlState.resolveRuleBackupImport(text: String?) {
    previewRuleImport(text?.let(RuleLedgerBackupCodec::decode))
}

internal fun CalendarControlState.previewRuleImport(backup: com.tequila.tumcalendarcontrol.sync.RuleLedgerBackup?) {
    ruleBackupBase = backup?.let { ruleLedger.portableRules() }
    pendingRuleBackup = backup
    feedback = if (pendingRuleBackup == null) message(267) else message(268)
}

fun CalendarControlState.cancelRuleBackupImport() {
    ruleImportRequest++
    ruleBackupBase = null
    pendingRuleBackup = null
}

fun CalendarControlState.confirmRuleBackupImport() {
    val backup = pendingRuleBackup ?: return
    if (managedSyncInProgress || cleanupCatalogReadTargets.isNotEmpty() || ruleBackupBase != ruleLedger.portableRules()) {
        cancelRuleBackupImport()
        feedback = message(961)
        return
    }
    val nextLedger = ruleLedger.copy(rules = backup.rules, manualEvents = backup.manualEvents, groupRules = backup.groupRules)
    // Beide gespeicherten Versionen prüfen, selbst wenn gerade der ältere Stand angezeigt wird.
    val known = listOfNotNull(savedSourceSnapshots.latest, savedSourceSnapshots.previous).flatMap { it.occurrences }
    if (!com.tequila.tumcalendarcontrol.sync.LegacyIdentityMigration.rulesCompatible(
            backup.rules, known, savedSourceSnapshots.singleAliases,
        )) {
        cancelRuleBackupImport()
        feedback = message(1027)
        return
    }
    if (!AttendanceHistory(attendanceClock.instant(), known).permitsReplacement(ruleLedger, nextLedger)) {
        cancelRuleBackupImport()
        feedback = message(1000)
        return
    }
    val nextCourses = projectedCourses(nextLedger)
    if (!commitUserData(nextLedger, nextCourses)) return
    invalidateWritePreview()
    cancelRuleBackupImport()
    feedback = message(269)
}
