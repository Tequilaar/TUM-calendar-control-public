/*
 * Aufgabe: Kalender mit iCal4j lesen und alle Ausnahmen vor der Zeitfilterung eindeutig zuordnen.
 * Ein-/Ausgabe: Kalendertext und Zeitfenster -> Instanzen und Gründe für fehlende Pflichtfelder.
 * Nebenwirkungen: Lokaler iCal4j-Zeitzonencache, keine Speicherung oder Netzabfrage.
 * Nicht zuständig: Regeln, Auswahl, Zielzuordnungen und Kalenderausgabe.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message
import net.fortuna.ical4j.data.CalendarBuilder
import net.fortuna.ical4j.model.component.VEvent
import net.fortuna.ical4j.model.property.Status
import java.io.StringReader
import java.time.Instant

/** Niemals UID, DTSTART oder Rohdaten in Fehlermeldungen aufnehmen. */
internal class IcalSourceConflict : IllegalArgumentException()

class IcalSourceParser {
    fun parse(icsText: String, windowStart: Instant, windowEnd: Instant): IcalImportResult {
        require(windowEnd > windowStart) { message(84) }
        Ical4jRuntimeConfiguration.configureOfflineCache()
        val calendar = CalendarBuilder().build(StringReader(icsText))
        val window = IcalOccurrenceExpansion(windowStart, windowEnd)
        val skipped = mutableListOf<IcalSkippedEvent>()
        val groups = linkedMapOf<String, MutableList<VEvent>>()
        calendar.components.filterIsInstance<VEvent>().forEach { event ->
            val uid = event.uid?.value
            when {
                uid.isNullOrBlank() -> skipped += IcalSkippedEvent(null, IcalSkipReason.MISSING_UID)
                uid.startsWith("manual:") || '\u0000' in uid -> throw IcalSourceConflict()
                else -> {
                    event.validateFields()
                    if (event.startDate == null && event.recurrenceId == null && !event.cancelled) {
                        skipped += IcalSkippedEvent(uid, IcalSkipReason.MISSING_TIME)
                    } else {
                        groups.getOrPut(uid) { mutableListOf() } += event
                    }
                }
            }
        }
        val occurrences = groups.flatMap { (uid, rows) -> resolve(uid, rows, window, skipped) }
        return IcalImportResult(occurrences.sortedWith(compareBy({ it.startsAt }, { it.sourceUid }, { it.instanceKey })), skipped)
    }

    /** Gleiche Dokumentteile nur einmal auswerten. Kein Gewinner durch die Reihenfolge im Dokument. */
    private fun resolve(
        uid: String, rows: List<VEvent>, window: IcalOccurrenceExpansion, skipped: MutableList<IcalSkippedEvent>,
    ): List<SourceCalendarOccurrence> {
        val records = rows.distinctBy { it.toString() }.groupBy { it.recurrenceId?.date?.toInstant() }
        if (records.values.any { it.size != 1 }) throw IcalSourceConflict()
        val master = records[null]?.single()
        // Schon eine einzelne RDATE oder eine Ausnahme außerhalb des Fensters kennzeichnet die Serie.
        val series = master?.hasRepeatProperties == true || records.keys.any { it != null }
        val cancelled = master?.cancelled == true
        if (cancelled && master.startDate == null) skipped += IcalSkippedEvent(uid, IcalSkipReason.MISSING_TIME)
        val originals = master?.takeIf { it.startDate != null }?.let { window.expand(uid, it) }.orEmpty()
        val merged = originals.associateBy { it.instanceKey }.toMutableMap()
        records.forEach { (originalTime, versions) ->
            if (originalTime == null) return@forEach
            val key = originalTime.toString()
            // Auch ein außerhalb liegender Ersatz unterdrückt die Originalinstanz.
            val original = merged.remove(key)
            val exception = versions.single()
            if (exception.hasRepeatProperties) throw IcalSourceConflict()
            val replacement = when {
                exception.startDate != null -> window.expand(uid, exception).singleOrNull()
                exception.cancelled || cancelled -> original ?: window.cancelledAt(uid, originalTime)
                else -> throw IcalSourceConflict()
            }
            if (replacement != null) {
                merged[key] = replacement.copy(instanceKey = key, isCancelled = cancelled || exception.cancelled)
            }
        }
        return merged.values.map { occurrence ->
            if (series) occurrence.copy(kind = SourceInstanceKind.SERIES)
            else occurrence.copy(instanceKey = SINGLE_KEY, kind = SourceInstanceKind.SINGLE)
        }
    }

    /** Mehrdeutige Einzelwerte und nicht implementierte Bereichsausnahmen nicht als Einzelfall anwenden. */
    private fun VEvent.validateFields() {
        val fields = properties.map { it.name }
        if (fields.filter { it in singular }.groupingBy { it }.eachCount().any { it.value > 1 } ||
            ("DTEND" in fields && "DURATION" in fields) ||
            recurrenceId?.parameters?.any { it.name == "RANGE" } == true
        ) throw IcalSourceConflict()
    }

    private companion object {
        val singular = setOf("UID", "DTSTART", "DTEND", "DURATION", "STATUS", "RECURRENCE-ID", "RRULE")
    }
}

internal val VEvent.cancelled: Boolean
    get() = status?.value.equals(Status.VEVENT_CANCELLED.value, ignoreCase = true)

private val repeatFields = setOf("RRULE", "RDATE", "EXRULE", "EXDATE")

internal val VEvent.hasRepeatProperties: Boolean
    get() = properties.any { it.name in repeatFields }
