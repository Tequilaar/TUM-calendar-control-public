/*
 * Aufgabe: Regelumfang, Quellkurse, konkrete Kandidaten und Einträge je Ziel getrennt zählen.
 * Ein-/Ausgabe: Entwurf oder bestätigungsfähige Vorschau -> Zähler für Auswahl- und Ausgabeseiten.
 * Nebenwirkungen: Nur Berechnung auf bestehenden lokalen Daten, keine Statusänderung.
 * Nicht zuständig: Speichern, Zielzugriffe oder Durchführung einer Synchronisierung.
 */
package com.tequila.tumcalendarcontrol.ui

import com.tequila.tumcalendarcontrol.sync.SourceOccurrenceIdentity
import com.tequila.tumcalendarcontrol.sync.SyncChangeType

/** Vorschau beschreibt die Eingaben, auf denen die Differenz beruht, selbst während eines laufenden Schreibens. */
internal data class SourceSelectionCounts(
    val courses: Int,
    val occurrences: Int,
    val manual: Int,
    val targetRecords: Int?,
    val expectedChanges: Int?,
)

internal fun CalendarControlState.outputCounts(): SourceSelectionCounts {
    val selection = outputWorkflow.inputs?.selection ?: selectedSourceOccurrences
    val candidates = currentDesiredEvents()
    val fromSource = candidates.filter {
        SourceOccurrenceIdentity(it.identity.sourceUid, it.identity.instanceKey) in selection
    }
    val changes = managedSyncPreview?.takeIf { it.recoveryTargets.isEmpty() }?.targetChanges?.values
    return SourceSelectionCounts(
        courses = fromSource.map { it.identity.sourceUid }.distinct().size,
        occurrences = fromSource.size,
        manual = candidates.size - fromSource.size,
        targetRecords = changes?.sumOf { it.size },
        expectedChanges = changes?.sumOf { rows ->
            rows.count { it.type == SyncChangeType.CREATE || it.type == SyncChangeType.UPDATE }
        },
    )
}

/** Der Editor rechnet mit derselben reinen Regelprüfung wie beim Speichern, ohne den Entwurf anzuwenden. */
internal fun CalendarControlState.attendanceScopeCount(): Int? {
    if (pendingSourceAttendanceScope == AttendanceEditScope.SPECIFIED_AND_FUTURE &&
        AttendanceEffectiveDateParser.parseOrNull(pendingSourceEffectiveDate) == null) return null
    if (!individualAttendanceMode) {
        val attendance = if (sourceAttendanceChanged || !sourceEditorOpened) pendingSourceAttendance else null
        return when (val result = sourceWorkflow.applyAttendanceRules(ruleLedger, attendance = attendance)) {
            is SourceAttendanceRuleResult.History -> 1
            is SourceAttendanceRuleResult.Invalid -> 0
            is SourceAttendanceRuleResult.Applied -> result.affectedOccurrences.size
        }
    }

    val affected = mutableSetOf<SourceOccurrenceIdentity>()
    for (result in individualEdits()) {
        when (result) {
            is SourceAttendanceRuleResult.Invalid -> return 0
            is SourceAttendanceRuleResult.History -> return 1
            is SourceAttendanceRuleResult.Applied -> affected += result.affectedOccurrences
        }
    }
    return affected.size
}
