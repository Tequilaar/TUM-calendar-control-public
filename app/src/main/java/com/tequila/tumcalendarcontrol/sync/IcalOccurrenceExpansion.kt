/*
 * Aufgabe: Zeitlich begrenzte iCal4j-Expansion und halboffene Fenster für laufende und ganztägige Termine.
 * Ein-/Ausgabe: Geparstes VEVENT -> sichtbare Perioden mit Originalzeit.
 * Nebenwirkungen: Ergänzt nur den Standardwert lokaler iCal4j-RDATE-Objekte.
 * Nicht zuständig: Zusammenführen von Ausnahmen, Auswahl, Persistenz und Ausgabe.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message
import net.fortuna.ical4j.model.DateTime
import net.fortuna.ical4j.model.Period
import net.fortuna.ical4j.model.component.VEvent
import net.fortuna.ical4j.model.parameter.Value
import net.fortuna.ical4j.model.property.RDate
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

internal class IcalOccurrenceExpansion(private val from: Instant, private val until: Instant) {
    private val zone = ZoneId.of("Europe/Berlin")

    /** DATE basiert in iCal4j auf UTC-Tagesgrenzen. Nur die Anzeige folgt Berliner Mitternacht. */
    fun expand(uid: String, event: VEvent): List<SourceCalendarOccurrence> {
        val dateOnly = event.startDate.date !is DateTime
        // iCal4j 3.1.0 wertet RDATE nur mit explizitem VALUE aus. RFC-Standard ist DATE-TIME.
        event.properties.filterIsInstance<RDate>().forEach { property ->
            if (property.parameters.none { it.name == "VALUE" }) property.parameters.add(Value.DATE_TIME)
        }
        val margin = if (dateOnly) 1L else 0L
        val range = Period(DateTime(from.minus(margin, ChronoUnit.DAYS).toEpochMilli()),
            DateTime(until.plus(margin, ChronoUnit.DAYS).toEpochMilli()))
        val rows = event.calculateRecurrenceSet(range).mapNotNull { period ->
            val original = period.start.toInstant()
            val start = if (dateOnly) midnight(original) else original
            val end = when {
                !dateOnly -> period.end.toInstant()
                period.end.toInstant() == original -> midnight(original.plus(1, ChronoUnit.DAYS))
                else -> midnight(period.end.toInstant())
            }
            if (end < start) throw IcalSourceConflict()
            if (!overlaps(start, end)) return@mapNotNull null
            SourceCalendarOccurrence(uid, original.toString(), event.summary?.value.orEmpty().ifBlank { message(85) },
                start, end, event.cancelled, event.location?.value.orEmpty())
        }.distinct()
        if (rows.distinctBy { it.instanceKey }.size != rows.size) throw IcalSourceConflict()
        return rows
    }

    /** Ohne Master verbleibt nur der Originalzeitpunkt als nicht auswählbarer Absagenachweis. */
    fun cancelledAt(uid: String, original: Instant): SourceCalendarOccurrence? =
        if (overlaps(original, original)) SourceCalendarOccurrence(uid, original.toString(), message(85), original, original, true)
        else null

    private fun midnight(value: Instant) = value.atZone(ZoneOffset.UTC).toLocalDate().atStartOfDay(zone).toInstant()

    private fun overlaps(start: Instant, end: Instant) =
        start < until && (end > from || (start == end && start >= from))
}
