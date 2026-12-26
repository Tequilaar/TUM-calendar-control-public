/*
 * Aufgabe: Gewählten Anker und Bereich in konkrete gespeicherte Termine auflösen.
 * Ein-/Ausgabe: Quelltermine, Auswahlidentitäten und Bereich -> konkrete unveränderte Instanzen.
 * Nebenwirkungen: Keine externen Aktionen; reine Berechnung/Darstellung oder bestehende Aufrufrückmeldung.
 * Nicht zuständig: Direkte Netzwerke, eigene Quellenanalyse oder eigenmächtige Kalenderoperationen.
 */
package com.tequila.tumcalendarcontrol.ui

import com.tequila.tumcalendarcontrol.sync.SourceCalendarOccurrence
import com.tequila.tumcalendarcontrol.sync.SourceOccurrenceIdentity
import com.tequila.tumcalendarcontrol.sync.SourceCourseGroupKey
import com.tequila.tumcalendarcontrol.sync.AttendanceHistory

internal object SourceAttendanceScope {
    /** Originaltitel behält Typ/Gruppe; nur Mitgliedsauswahl, niemals Terminidentität. */
    fun resolve(
        occurrences: List<SourceCalendarOccurrence>,
        selection: Set<SourceOccurrenceIdentity>,
        scope: AttendanceEditScope,
        dateText: String,
    ): List<SourceCalendarOccurrence>? {
        val selected = occurrences.filter { it.identity in selection && it.isEligible }
        if (selected.map { it.identity }.toSet() != selection || selected.size != selection.size) return emptyList()
        if (scope == AttendanceEditScope.ONLY_THIS_OCCURRENCE) return selected
        val date = if (scope == AttendanceEditScope.SPECIFIED_AND_FUTURE) {
            AttendanceEffectiveDateParser.parseOrNull(dateText) ?: return null
        } else null
        // Nur eindeutige, vollständige Originaltitel bilden Gruppen. UID-Anker sind immer enger.
        val keys = occurrences.filter { it.isEligible }.groupBy { it.sourceUid }.mapValues { (_, rows) ->
            rows.map { SourceCourseGroupKey.fromTitle(it.title) }.distinct().singleOrNull()
                ?.takeIf { rows.first().title.isNotBlank() }
        }
        val anchors = selected.filter { keys[it.sourceUid] != null }.groupBy { keys[it.sourceUid] }.mapValues { (_, items) -> items.minOf { it.startsAt } }
        val explicitAnchors = selected.groupBy { it.sourceUid }.mapValues { (_, items) -> items.minOf { it.startsAt } }
        return occurrences.filter { item ->
            val anchor = explicitAnchors[item.sourceUid] ?: anchors[keys[item.sourceUid]]
            item.isEligible && anchor != null && when (scope) {
                AttendanceEditScope.ALL_OCCURRENCES -> true
                AttendanceEditScope.CURRENT_AND_FUTURE -> item.startsAt >= anchor
                AttendanceEditScope.SPECIFIED_AND_FUTURE -> !item.startsAt.atZone(AttendanceHistory.zone).toLocalDate().isBefore(date)
                AttendanceEditScope.ONLY_THIS_OCCURRENCE -> false
            }
        }
    }
}
