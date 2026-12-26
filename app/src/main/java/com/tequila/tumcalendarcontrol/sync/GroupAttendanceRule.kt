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

/** Eine widersprüchliche Historie ist keine zusätzliche Teilnahmekategorie. */
internal data class GroupRuleProjection(
    val rules: List<SyncRule>,
    val conflicts: Set<SourceOccurrenceIdentity> = emptySet(),
)

object GroupAttendanceRuleResolver {
    /** Vorhandene UID-Regeln haben Vorrang; Gruppenregeln initialisieren nur neue UIDs ohne eigene Regel. */
    fun materialize(
        ledger: RuleLedger,
        occurrences: List<SourceCalendarOccurrence>,
        capturedAt: Instant = Instant.now(),
    ): List<SyncRule> = project(ledger, occurrences, capturedAt).rules

    /** Für alte Gruppentermine nur übereinstimmende Belege übernehmen, unabhängig von der Zielreihenfolge. */
    internal fun project(
        ledger: RuleLedger,
        occurrences: List<SourceCalendarOccurrence>,
        capturedAt: Instant,
    ): GroupRuleProjection {
        val existing = ledger.rules.associateBy(SyncRule::sourceUid)
        val groups = ledger.groupRules.associateBy(GroupAttendanceRule::groupKey)
        if (groups.isEmpty()) return GroupRuleProjection(ledger.rules)
        val written = ledger.mappings.groupBy { it.identity }
        val conflicts = mutableSetOf<SourceOccurrenceIdentity>()
        val generated = occurrences.filter(SourceCalendarOccurrence::isEligible).groupBy(SourceCalendarOccurrence::sourceUid).mapNotNull { (uid, items) ->
            // Bei mehrdeutigen oder leeren Gruppentiteln keine UID-weite Regel ableiten.
            val key = items.map { SourceCourseGroupKey.fromTitle(it.title) }.distinct().singleOrNull()
                ?.takeIf { items.first().title.isNotBlank() } ?: return@mapNotNull null
            val group = groups[key] ?: return@mapNotNull null
            val historical = items.filter { it.startsAt <= capturedAt }
            val evidence = historical.associate { item ->
                val states = written[ManagedEventIdentity(uid, item.instanceKey)].orEmpty()
                    .map { it.writtenEvent?.attendanceState }.distinct()
                // Das Bearbeiten eines anderen Termins derselben UID klärt diesen Widerspruch nicht.
                if (states.size > 1 && item.instanceKey !in existing[uid]?.instanceOverrides.orEmpty()) {
                    conflicts += item.identity
                }
                item.instanceKey to states.singleOrNull()
            }
            if (uid in existing) return@mapNotNull null
            val inherited = SyncRule(
                sourceUid = uid,
                defaultState = group.defaultState?.takeUnless { it == AttendanceState.STOP_ATTENDING }
                    ?: AttendanceState.CHOOSE_TO_ATTEND,
                futureStateOverrides = group.futureStateOverrides,
                futureInstantOverrides = group.futureInstantOverrides,
            )
            // Neue UIDs erben Grau frühestens nach der gespeicherten Lesung. Keine künstliche
            // Einzelausnahme erzeugen, die später wie eine Bestätigung eines Konflikts aussähe.
            val safe = inherited.fromSnapshot(capturedAt)
            val keep = historical.mapNotNull retained@ { item ->
                val previous = evidence[item.instanceKey] ?: return@retained null
                val value = SyncRuleResolver.resolve(inherited, item, AttendanceHistory.zone)
                if (previous == AttendanceState.STOP_ATTENDING || value == AttendanceState.STOP_ATTENDING) {
                    item.instanceKey to previous
                } else null
            }.toMap()
            safe.copy(instanceOverrides = keep)
        }
        return GroupRuleProjection(ledger.rules + generated, conflicts)
    }

    /** Nur die abgeleitete Regel begrenzen. Bestehende Zeitlinien bleiben unverändert in der Ablage. */
    private fun SyncRule.fromSnapshot(at: Instant): SyncRule {
        val zone = AttendanceHistory.zone
        val dates = futureStateOverrides.filterNot { (date, value) ->
            value == AttendanceState.STOP_ATTENDING && date.atStartOfDay(zone).toInstant() <= at
        }
        val instants = futureInstantOverrides.filterNot { (time, value) ->
            value == AttendanceState.STOP_ATTENDING && time <= at
        }
        if (dates.size == futureStateOverrides.size && instants.size == futureInstantOverrides.size) return this
        val start = at.plusNanos(1)
        val active = SyncRuleResolver.timelineAt(this, start, zone)
        val future = if (active == AttendanceState.STOP_ATTENDING) instants + (start to active) else instants
        return copy(futureStateOverrides = dates, futureInstantOverrides = future)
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
