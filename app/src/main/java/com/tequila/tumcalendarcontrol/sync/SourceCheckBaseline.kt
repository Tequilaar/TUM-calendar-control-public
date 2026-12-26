/*
 * Aufgabe: Änderungen gegenüber der letzten erfolgreichen Prüfung im tatsächlichen Zeitfenster bestimmen.
 * Ein-/Ausgabe: Gelesene Zeitgrenzen, Schlüssel und Feldprüfsummen -> eindeutige Änderungen und versionierter Stand.
 * Nebenwirkungen: Nur Arbeitsspeicher. Enthält keine Klartexttitel, Orte oder Adressen.
 * Nicht zuständig: Verschlüsselung, WorkManager, Kalenderausgabe und Regelübernahme.
 */
package com.tequila.tumcalendarcontrol.sync

import java.time.Instant

/** Bestätigte Alt-Aliase eines Einzeltermins verändern den fachlichen Prüfschlüssel nicht. */
internal fun SourceCalendarOccurrence.checkKey() =
    ManagedEventIdentity(sourceUid, if (kind == SourceInstanceKind.SINGLE) SINGLE_KEY else instanceKey).opaqueKey()

internal data class CheckedOccurrence(
    val start: Instant, val end: Instant, val cancelled: Boolean, val title: String, val location: String,
) {
    fun differences(previous: CheckedOccurrence) = buildSet {
        if (cancelled != previous.cancelled) add(if (cancelled) SourceChangeKind.CANCELLED else SourceChangeKind.RESTORED)
        if (start != previous.start || end != previous.end) add(SourceChangeKind.TIME)
        if (title != previous.title) add(SourceChangeKind.TITLE)
        if (location != previous.location) add(SourceChangeKind.LOCATION)
    }
}

internal data class SourceCheckComparison(
    val status: SourceCheckStatus,
    val changes: Map<String, Set<SourceChangeKind>>,
) {
    /** Nicht mehr vorhandene Termine werden mitgezählt. Keine Titel aus einer anderen Lesung ergänzen. */
    fun currentDetails(rows: List<SourceCalendarOccurrence>) = SourceChangeSummary(rows.mapNotNull { item ->
        changes[item.checkKey()]?.let { SourceOccurrenceChange(item.identity, it, null, item) }
    })
}

internal data class SourceCheckBaseline(val scope: SourceReadScope, val rows: Map<String, CheckedOccurrence>) {
    fun compare(previous: SourceCheckBaseline?, now: Instant): SourceCheckComparison {
        val span = scope.common(previous?.scope)
        val changes = mutableMapOf<String, Set<SourceChangeKind>>()
        if (span != null && previous != null) {
            for ((key, row) in rows) {
                val old = previous.rows[key]
                if (old != null) {
                    val kinds = row.differences(old)
                    if (kinds.isNotEmpty()) changes[key] = kinds
                } else if (span.includes(row.start, row.end)) changes[key] = setOf(SourceChangeKind.ADDED)
            }
            for ((key, old) in previous.rows) {
                if (key !in rows && span.includes(old.start, old.end)) changes[key] = setOf(SourceChangeKind.REMOVED)
            }
        }
        val result = when {
            span == null -> SourceCheckResult.INITIAL
            changes.isEmpty() -> SourceCheckResult.UNCHANGED
            else -> SourceCheckResult.CHANGED
        }
        return SourceCheckComparison(SourceCheckStatus(now, result, scope, span, changes.size), changes)
    }

    companion object {
        fun from(scope: SourceReadScope, events: List<SourceCalendarOccurrence>): SourceCheckBaseline {
            val rows = events.associate { item ->
                require(item.endsAt >= item.startsAt && scope.includes(item.startsAt, item.endsAt))
                item.checkKey() to CheckedOccurrence(item.startsAt, item.endsAt, item.isCancelled,
                    sourceDigest(item.title.trim()), sourceDigest(item.location.trim()))
            }
            require(rows.size == events.size)
            return SourceCheckBaseline(scope, rows)
        }
    }
}

/** Status und letzter Erfolg bilden eine atomare, verschlüsselte Einheit. Fehler ersetzen niemals die Referenz. */
internal data class SourceCheckRecord(val status: SourceCheckStatus, val baseline: SourceCheckBaseline?) {
    fun encode(): String = buildList {
        add(listOf("v2", status.checkedAt, status.result.name, status.affected, status.compared?.encode().orEmpty(),
            baseline?.scope?.encode().orEmpty()).joinToString("|"))
        baseline?.rows?.toSortedMap()?.forEach { (key, row) ->
            add(listOf(key, row.start, row.end, row.cancelled, row.title, row.location).joinToString("|"))
        }
    }.joinToString("\n")

    companion object {
        fun decode(raw: String): SourceCheckRecord {
            val lines = raw.split('\n')
            val header = lines.first().split('|')
            if (header.first() != "v2" || header.size > 6) throw StorageBlocked(StorageStatus.UNSUPPORTED)
            require(header.size == 6)
            val kind = SourceCheckResult.entries.singleOrNull { it.name == header[2] }
                ?: throw StorageBlocked(StorageStatus.UNSUPPORTED)
            val scope = header[5].takeIf(String::isNotEmpty)?.let(SourceReadScope::decode)
            val compared = header[4].takeIf(String::isNotEmpty)?.let(SourceReadScope::decode)
            val count = header[3].toInt()
            val failed = kind == SourceCheckResult.FAILED || kind == SourceCheckResult.NEEDS_CONFIGURATION
            require(kind != SourceCheckResult.NEVER && (failed || scope != null))
            require(count >= 0 && (count > 0) == (kind == SourceCheckResult.CHANGED))
            require((compared != null) == (!failed && kind != SourceCheckResult.INITIAL))
            if (compared != null) require(compared.common(scope) == compared)
            val rows = lines.drop(1).associate { line ->
                val fields = line.split('|')
                if (fields.size > 6) throw StorageBlocked(StorageStatus.UNSUPPORTED)
                require(fields.size == 6 && listOf(0, 4, 5).all { fields[it].isManagedKey() })
                val row = CheckedOccurrence(Instant.parse(fields[1]), Instant.parse(fields[2]), fields[3].toBooleanStrict(), fields[4], fields[5])
                require(row.end >= row.start && scope?.includes(row.start, row.end) == true)
                fields[0] to row
            }
            val status = SourceCheckStatus(Instant.parse(header[1]), kind, if (failed) null else scope, compared, count)
            val record = SourceCheckRecord(status, scope?.let { SourceCheckBaseline(it, rows) })
            require(record.encode() == raw)
            return record
        }
    }
}
