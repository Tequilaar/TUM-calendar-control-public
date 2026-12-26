/*
 * Aufgabe: Graue Regeln vor der Änderung an einen geprüften Beginn bzw. genau eine Ausnahme binden.
 * Ein-/Ausgabe: Festgehaltener Zeitpunkt, Quellinstanzen und Befehl -> zulässige Zeitgrenzen und Freigabe.
 * Nebenwirkungen: Keine. Die aktuelle Uhrzeit kommt nur vom Aufrufer.
 * Nicht zuständig: UI-Bestätigung, Regelablage, Identitätsbildung oder Kalenderzugriff.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Dieselbe Uhrgrenze für UID und Gruppe. Ein bereits begonnener Termin gehört zur Historie. */
class AttendanceHistory(
    val now: Instant,
    val occurrences: List<SourceCalendarOccurrence> = emptyList(),
    private val confirmed: SourceOccurrenceIdentity? = null,
) {
    companion object {
        val zone: ZoneId = ZoneId.of("Europe/Berlin")
    }

    /** Am heutigen Tag kein Rücksprung auf Mitternacht, auch an Tagen mit Zeitumstellung. */
    fun earliest(start: Instant): Instant = if (start > now) start else now.plusNanos(1)

    fun allows(command: RuleEditCommand): Boolean {
        if (command.state != AttendanceState.STOP_ATTENDING) return true
        if (command.sourceUids.isEmpty()) return false
        return when (command) {
            is RuleEditCommand.WholeCourse -> false
            is RuleEditCommand.FromDate -> command.effectiveFrom.atStartOfDay(zone).toInstant() > now
            is RuleEditCommand.FromOccurrence -> command.startsBySource.values.all { it > now }
            is RuleEditCommand.Instances -> permitsInstances(command.sourceUids.associateWith { command.instanceKeys })
            is RuleEditCommand.InstancesBySource -> command.instanceKeysBySourceUid.keys == command.sourceUids &&
                permitsInstances(command.instanceKeysBySourceUid)
        }
    }

    /** Beim Wechsel eines Kursstandards frühere graue Termine als solche erhalten. */
    fun preserveStartedGray(original: SyncRule, edited: SyncRule): SyncRule {
        val retained = occurrences.asSequence()
            .filter { it.sourceUid == original.sourceUid && it.startsAt <= now }
            .filter { SyncRuleResolver.resolve(original, it, zone) == AttendanceState.STOP_ATTENDING }
            .filter { SyncRuleResolver.resolve(edited, it, zone) != AttendanceState.STOP_ATTENDING }
            .associate { it.instanceKey to AttendanceState.STOP_ATTENDING }
        return if (retained.isEmpty()) edited else edited.copy(instanceOverrides = edited.instanceOverrides + retained)
    }

    private fun permitsInstances(keys: Map<String, Set<String>>): Boolean {
        if (keys.values.any { it.isEmpty() }) return false
        val ids = keys.flatMap { (uid, instances) -> instances.map { SourceOccurrenceIdentity(uid, it) } }.toSet()
        val known = occurrences.filter { it.identity in ids }
        return known.size == ids.size && known.map { it.identity }.toSet() == ids && known.all {
            it.isEligible && (it.startsAt > now || (ids.size == 1 && it.identity == confirmed))
        }
    }

    /** Bei Ersetzung keine alte graue Regel löschen oder eine ungeprüfte graue Historie einspielen.
     * Fehlende Instanzzeiten (z. B. beschädigte Ablage) berechtigen nicht zu einer Rückdatierung. */
    fun permitsReplacement(before: RuleLedger, after: RuleLedger): Boolean {
        val byId = occurrences.groupBy { it.identity }
        fun protectedRules(ledger: RuleLedger) = ledger.rules.mapNotNull { rule ->
            val past = rule.instanceOverrides.filter { (key, state) ->
                val instances = byId[SourceOccurrenceIdentity(rule.sourceUid, key)]
                state == AttendanceState.STOP_ATTENDING &&
                    (instances.isNullOrEmpty() || instances.any { !it.isEligible || it.startsAt <= now })
            }
            if (past.isEmpty() && !affectsPast(rule.defaultState, rule.futureStateOverrides, rule.futureInstantOverrides, rule.stopAttendingFrom)) null
            else rule.sourceUid to rule.copy(instanceOverrides = past)
        }.toMap()
        fun protectedGroups(ledger: RuleLedger) = ledger.groupRules.filter {
            affectsPast(it.defaultState, it.futureStateOverrides, it.futureInstantOverrides, null)
        }.associateBy { it.groupKey }
        if (protectedRules(before) != protectedRules(after) || protectedGroups(before) != protectedGroups(after)) return false
        // Auch das Entfernen einer vorrangigen UID-Regel kann eine alte Gruppenregel sichtbar machen.
        fun history(ledger: RuleLedger): Set<SourceOccurrenceIdentity> {
            val rules = GroupAttendanceRuleResolver.materialize(ledger, occurrences, now).associateBy { it.sourceUid }
            return occurrences.filter { it.startsAt <= now &&
                SyncRuleResolver.resolve(rules[it.sourceUid], it, zone) == AttendanceState.STOP_ATTENDING
            }.map { it.identity }.toSet()
        }
        return history(before) == history(after)
    }

    private fun affectsPast(
        default: AttendanceState?,
        dates: Map<LocalDate, AttendanceState>,
        instants: Map<Instant, AttendanceState>,
        stop: LocalDate?,
    ): Boolean {
        val today = now.atZone(zone).toLocalDate()
        return default == AttendanceState.STOP_ATTENDING || (stop != null && stop <= today) ||
            dates.any { (date, state) -> date <= today && state == AttendanceState.STOP_ATTENDING } ||
            instants.any { (at, state) -> at <= now && state == AttendanceState.STOP_ATTENDING }
    }
}
