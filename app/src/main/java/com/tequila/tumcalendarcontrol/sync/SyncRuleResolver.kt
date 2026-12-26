/*
 * Aufgabe: Dreizustandsregeln, künftige Stichtage und Einzelterminausnahmen auf Quelltermine anwenden.
 * Ein-/Ausgabe: Quellinstanz und Dreizustandsregel -> aufgelöster Status oder Ausschluss.
 * Nebenwirkungen: Keine externen Aktionen; reine Berechnung/Darstellung oder bestehende Aufrufrückmeldung.
 * Nicht zuständig: iCalendar-Parsing, Fixplatz-Ableitung, Regelspeicherung, Differenzberechnung oder Kalenderausgabe.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.time.LocalDate
import java.time.ZoneId

data class SyncRule(
    val sourceUid: String,
    /** Historisches Feld nur zur Kompatibilität privater Regeln; keine Import-/Ausgabesperre mehr. */
    val legacyFixplatzFlag: Boolean = false,
    val defaultState: AttendanceState = AttendanceState.CHOOSE_TO_ATTEND,
    val stopAttendingFrom: LocalDate? = null,
    /** Datumsregeln für Grün/Blau/Grau; Vorrang vor Standardregel, nach Einzelterminausnahme. */
    val futureStateOverrides: Map<LocalDate, AttendanceState> = emptyMap(),
    val instanceOverrides: Map<String, AttendanceState> = emptyMap(),
    val futureInstantOverrides: Map<java.time.Instant, AttendanceState> = emptyMap(),
)

object SyncRuleResolver {
    /** Einzelterminausnahme zuerst; grauer Stichtag betrifft nur diesen und folgende Tage. Abgesagte Termine bleiben ausgeschlossen. */
    fun resolve(rule: SyncRule?, occurrence: SourceCalendarOccurrence, zoneId: ZoneId): AttendanceState? {
        if (!occurrence.isEligible) return null
        if (rule == null) return AttendanceState.CHOOSE_TO_ATTEND
        require(rule.sourceUid == occurrence.sourceUid) { message(134) }
        rule.instanceOverrides[occurrence.instanceKey]?.let { return it }
        return timelineAt(rule, occurrence.startsAt, zoneId)
    }

    /** Gruppenvererbung prüft denselben zeitlichen Status ohne fiktive Instanz oder Einzelausnahme. */
    internal fun timelineAt(rule: SyncRule, at: java.time.Instant, zoneId: ZoneId): AttendanceState {
        val date = at.atZone(zoneId).toLocalDate()
        (rule.futureStateOverrides.mapKeys { it.key.atStartOfDay(zoneId).toInstant() } + rule.futureInstantOverrides)
            .filterKeys { !it.isAfter(at) }
            .maxByOrNull { it.key }
            ?.value
            ?.let { return it }
        return if (rule.stopAttendingFrom != null && !date.isBefore(rule.stopAttendingFrom)) {
            AttendanceState.STOP_ATTENDING
        } else {
            rule.defaultState
        }
    }
}
