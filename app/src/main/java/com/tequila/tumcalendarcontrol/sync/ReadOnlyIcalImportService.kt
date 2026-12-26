/*
 * Aufgabe: Eine freigegebene Quelle über HTTPS abrufen und innerhalb des tatsächlichen Zeitfensters auswerten.
 * Ein-/Ausgabe: Leseauftrag oder aktivierte Quellenprüfung -> private Kurse, Termine und Lesebereich oder Fehler.
 * Nebenwirkungen: Der Abruf nutzt die private Adresse. Nur der Aufrufer kann die Vorschau oder den Prüfstand speichern.
 * Nicht zuständig: Fixplatz-Ableitung, Quellentitel/URLs in Logs, Kalenderberechtigungen oder lokale/Google-Kalenderänderungen.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message

import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

data class IcalReadOnlyPreview(
    val sourceEventCount: Int,
    val manageableOccurrenceCount: Int,
    val skippedByReason: Map<IcalSkipReason, Int>,
    val firstManageableStart: Instant?,
    val lastManageableEnd: Instant?,
    /** Standardmäßig nur im Speicher. Nach ausdrücklichem Behalten private Katalogmomentaufnahme für Versionswahl; keine Original-ICS, Adressen, Logs oder Auditdateien. */
    val courses: List<SourceCourse>,
    /** Synchronisierungskandidaten; nach ausdrücklichem Behalten UID, Instanz und Anzeige privat speicherbar, niemals in Logs, Plänen oder Git. */
    val occurrences: List<SourceCalendarOccurrence> = emptyList(),
    val scope: SourceReadScope? = null,
)

sealed interface IcalReadOnlyImportResult {
    data class Success(val preview: IcalReadOnlyPreview) : IcalReadOnlyImportResult
    data class Failure(val message: String, val conflictingIdentities: Boolean = false) : IcalReadOnlyImportResult
}

class ReadOnlyIcalImportService(
    private val fetcher: HttpsIcalSourceFetcher = HttpsIcalSourceFetcher(),
    private val parser: IcalSourceParser = IcalSourceParser(),
    private val clock: Clock = Clock.systemUTC(),
) {
    /** Vergangene 120 bis kommende 180 Tage expandieren; unendliche RRULE-Auswertung verhindern. */
    fun preview(url: String): IcalReadOnlyImportResult = preview(url, SourceOutputDateWindow())

    fun preview(url: String, window: SourceOutputDateWindow): IcalReadOnlyImportResult {
        val bounds = sourceReadBounds(window, clock.instant())
            ?: return IcalReadOnlyImportResult.Failure(message(118))
        val text = when (val fetched = fetcher.fetch(url)) {
            is IcalFetchResult.Success -> fetched.text
            is IcalFetchResult.Failure -> return IcalReadOnlyImportResult.Failure(fetched.reason)
        }
        val parsed = runCatching {
            parser.parse(
                icsText = text,
                windowStart = bounds.first,
                windowEnd = bounds.second,
            )
        }.getOrElse { error ->
            return if (error is IcalSourceConflict) IcalReadOnlyImportResult.Failure(message(1010), conflictingIdentities = true)
            else IcalReadOnlyImportResult.Failure(message(119))
        }
        val occurrences = parsed.occurrences
        val eligible = occurrences.filter(SourceCalendarOccurrence::isEligible)
        val courses = SourceCourseCatalog.from(occurrences)
        return IcalReadOnlyImportResult.Success(
            IcalReadOnlyPreview(
                sourceEventCount = occurrences.size + parsed.skipped.size,
                manageableOccurrenceCount = eligible.size,
                skippedByReason = parsed.skipped.groupingBy { it.reason }.eachCount(),
                firstManageableStart = eligible.minOfOrNull(SourceCalendarOccurrence::startsAt),
                lastManageableEnd = eligible.maxOfOrNull(SourceCalendarOccurrence::endsAt),
                courses = courses,
                occurrences = occurrences,
                scope = SourceReadScope(bounds.first, bounds.second, sourceDigest(url)),
            ),
        )
    }
}

/** Unendliche Wiederholungen begrenzen; explizite Datumswahl bevorzugen, leere Grenze passend zum Standardfenster ergänzen. */
internal fun sourceReadBounds(window: SourceOutputDateWindow, now: Instant): Pair<Instant, Instant>? {
    val zone = java.time.ZoneId.of("Europe/Berlin")
    val start = window.startsOn?.atStartOfDay(zone)?.toInstant()
        ?: window.endsOn?.minusDays(300)?.atStartOfDay(zone)?.toInstant() ?: now.minus(120, ChronoUnit.DAYS)
    val end = window.endsOn?.plusDays(1)?.atStartOfDay(zone)?.toInstant()
        ?: window.startsOn?.plusDays(300)?.atStartOfDay(zone)?.toInstant() ?: now.plus(180, ChronoUnit.DAYS)
    return (start to end).takeIf { end.isAfter(start) && java.time.Duration.between(start, end).toDays() <= 1830 }
}
