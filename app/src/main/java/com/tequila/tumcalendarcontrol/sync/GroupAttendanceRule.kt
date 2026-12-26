/*
 * Aufgabe: Gruppenregeln speichern und sicher auf neue Quell-UIDs projizieren.
 * Ein-/Ausgabe: Gruppenschlüssel und Zeitlinie -> Anfangsregeln für neue Quell-UIDs.
 * Nebenwirkungen: Keine externen Aktionen; reine Berechnung/Darstellung oder bestehende Aufrufrückmeldung.
 * Nicht zuständig: Titelerkennung von Zielterminen, Zusammenlegen von Instanzidentitäten, Quellenzugriffe oder Synchronisierung.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.util.Locale

/** Gruppenschlüssel ist irreversibler Hash des vollständigen Originaltitels; Typen/Gruppen erben nicht voneinander. */
data class GroupAttendanceRule(
    val groupKey: String,
    val defaultState: AttendanceState? = null,
    val futureStateOverrides: Map<LocalDate, AttendanceState> = emptyMap(),
    val futureInstantOverrides: Map<Instant, AttendanceState> = emptyMap(),
)

object SourceCourseGroupKey {
    fun fromTitle(title: String): String {
        val normalized = title.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)
        return MessageDigest.getInstance("SHA-256")
            .digest(normalized.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
    }
}

object GroupAttendanceRuleResolver {
    /** Vorhandene UID-Regeln haben Vorrang; Gruppenregeln initialisieren nur neue UIDs ohne eigene Regel. */
    fun materialize(
        ledger: RuleLedger,
        occurrences: List<SourceCalendarOccurrence>,
        capturedAt: Instant = Instant.now(),
    ): List<SyncRule> {
        val existing = ledger.rules.associateBy(SyncRule::sourceUid)
        val groups = ledger.groupRules.associateBy(GroupAttendanceRule::groupKey)
        if (groups.isEmpty()) return ledger.rules
        val written = ledger.mappings.mapNotNull { it.writtenEvent }.associateBy { it.identity }
        val generated = occurrences.filter(SourceCalendarOccurrence::isEligible).groupBy(SourceCalendarOccurrence::sourceUid).mapNotNull { (uid, items) ->
            if (uid in existing) return@mapNotNull null
            // Bei mehrdeutigen oder leeren Gruppentiteln keine UID-weite Regel ableiten.
            val key = items.map { SourceCourseGroupKey.fromTitle(it.title) }.distinct().singleOrNull()
                ?.takeIf { items.first().title.isNotBlank() } ?: return@mapNotNull null
            val group = groups[key] ?: return@mapNotNull null
            val inherited = SyncRule(
                sourceUid = uid,
                defaultState = group.defaultState?.takeUnless { it == AttendanceState.STOP_ATTENDING }
                    ?: AttendanceState.CHOOSE_TO_ATTEND,
                futureStateOverrides = group.futureStateOverrides,
                futureInstantOverrides = group.futureInstantOverrides,
            )
            // Die gespeicherte Lesung ist die Grenze für neue UIDs, nicht eine mitwandernde Wanduhr.
            // Bereits ausgegebene Zustände und explizite UID-Regeln bleiben erhalten.
            val withoutGray = inherited.copy(
                futureStateOverrides = inherited.futureStateOverrides.filterValues { it != AttendanceState.STOP_ATTENDING },
                futureInstantOverrides = inherited.futureInstantOverrides.filterValues { it != AttendanceState.STOP_ATTENDING },
            )
            val keep = items.filter { it.startsAt <= capturedAt }.mapNotNull { item ->
                val previous = written[ManagedEventIdentity(uid, item.instanceKey)]?.attendanceState
                val value = SyncRuleResolver.resolve(inherited, item, AttendanceHistory.zone)
                when {
                    previous == AttendanceState.STOP_ATTENDING -> item.instanceKey to previous
                    value == AttendanceState.STOP_ATTENDING -> item.instanceKey to
                        (previous ?: requireNotNull(SyncRuleResolver.resolve(withoutGray, item, AttendanceHistory.zone)))
                    else -> null
                }
            }.toMap()
            inherited.copy(instanceOverrides = keep)
        }
        return ledger.rules + generated
    }
}

object GroupAttendanceRuleEditor {
    fun apply(
        rules: List<GroupAttendanceRule>,
        titles: Set<String>,
        command: RuleEditCommand,
        startsByTitle: Map<String, Instant> = emptyMap(),
        history: AttendanceHistory = AttendanceHistory(Instant.now()),
    ): List<GroupAttendanceRule> {
        if (command is RuleEditCommand.Instances || command is RuleEditCommand.InstancesBySource) return rules
        require(history.allows(command))
        if (command.state == AttendanceState.STOP_ATTENDING && command is RuleEditCommand.FromOccurrence) {
            require(titles.all { title -> startsByTitle[title]?.let { it > history.now } == true })
        }
        val keys = titles.filter { it.isNotBlank() }.associateWith(SourceCourseGroupKey::fromTitle)
        val current = rules.associateBy(GroupAttendanceRule::groupKey).toMutableMap()
        keys.forEach { (title, key) ->
            val rule = current[key] ?: GroupAttendanceRule(key)
            current[key] = when (command) {
                is RuleEditCommand.WholeCourse -> rule.copy(
                    defaultState = command.state,
                    futureStateOverrides = emptyMap(),
                    futureInstantOverrides = emptyMap(),
                )
                is RuleEditCommand.FromDate -> rule.copy(
                    futureStateOverrides = rule.futureStateOverrides + (command.effectiveFrom to command.state),
                )
                is RuleEditCommand.FromOccurrence -> startsByTitle[title]?.let { start ->
                    rule.copy(futureInstantOverrides = rule.futureInstantOverrides + (start to command.state))
                } ?: rule
                is RuleEditCommand.Instances,
                is RuleEditCommand.InstancesBySource,
                -> rule
            }
        }
        return current.values.sortedBy(GroupAttendanceRule::groupKey)
    }
}
