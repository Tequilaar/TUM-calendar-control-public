/*
 * Aufgabe: Ausgabedifferenzen je Ziel berechnen und bestätigte Aktionen/Rücknahmen nacheinander ausführen.
 * Ein-/Ausgabe: Kandidaten, aktivierte Ziele und Zuordnungen -> Vorschau und isolierte Zielergebnisse.
 * Nebenwirkungen: Die Vorschau bleibt lokal. Die Ausführung ruft das Gateway und übergebene Prüfpunkt-Rückrufe auf.
 * Nicht zuständig: Quellenlesen, Berechtigungsanfragen, OAuth, Zielbindungserstellung, Bestandsspeicherung oder UI-Darstellung.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message
import com.tequila.tumcalendarcontrol.i18n.joinMessages
import com.tequila.tumcalendarcontrol.i18n.concatenateMessages

data class ManagedSyncPreview(
    val desiredEventCount: Int,
    val targetChanges: Map<OutputTarget, List<SyncChange>>,
    val recoveryTargets: Set<OutputTarget> = emptySet(),
    val createTargets: Set<OutputTarget> = emptySet(),
    val observedTargets: Set<OutputTarget> = emptySet(),
    internal val candidates: List<DesiredCalendarEvent> = emptyList(),
    internal val calendarIds: Map<OutputTarget, String> = emptyMap(),
)

/** Erinnerungen sind eine Teilmenge, keine zusätzlichen Termine. Ohne Inventur bleibt die Zahl offen. */
internal data class TargetImpact(val calendars: Int, val conflicts: Int, val unchecked: Int, val reminders: Int?, val risk: Int)

internal fun ManagedSyncPreview.impact(target: OutputTarget): TargetImpact {
    val blocked = target in recoveryTargets
    val known = !blocked && (target in observedTargets || target in createTargets)
    val rows = targetChanges[target].orEmpty()
    return TargetImpact(
        if (target in createTargets) 1 else 0,
        if (blocked) 1 else rows.count { it.reminders?.conflict == true },
        if (known) 0 else desiredEventCount,
        if (known) rows.count { it.reminders?.changed == true } else null,
        rows.count { it.reminders?.risk == true },
    )
}

data class TargetBinding(val calendar: OwnedCalendarRef, val gateway: OwnedCalendarGateway)

data class ManagedSyncResult(
    val mappings: List<StoredEventMapping>,
    val targetResults: List<TargetSyncResult>,
    /** Reine Inventur, kein Schreiblauf und kein neues letztes Ausgabeergebnis. */
    val reviewOnly: Boolean = false,
) {
    val createdCount: Int get() = targetResults.sumOf { result -> result.changes.count { it.type == SyncChangeType.CREATE } }
    val updatedCount: Int get() = targetResults.sumOf { result -> result.changes.count { it.type == SyncChangeType.UPDATE } }
    /** Nur vom Ziel bestätigte erfolgreiche Löschungen zählen; 404/410 zählen nicht als neu gelöscht. */
    val removedCount: Int get() = targetResults.sumOf { result ->
        result.cleanupSummary?.removedNowCount ?: result.changes.count { it.type == SyncChangeType.REMOVE }
    }
    val failureSummary: String? get() = targetResults.mapNotNull(TargetSyncResult::failureSummary).takeIf(List<String>::isNotEmpty)?.let { joinMessages(it) }
    val writeDetailSummary: String get() = joinMessages(targetResults.map { result ->
        val label = if (result.target == OutputTarget.LOCAL_CALENDAR) message(89) else message(90)
        concatenateMessages(message(91, (label), (result.changes.count { it.type == SyncChangeType.CREATE }), (result.changes.count { it.type == SyncChangeType.UPDATE }), (result.changes.count { it.type == SyncChangeType.KEEP }), (result.failedCount)),
            if (result.changes.any { it.reminders?.changed == true }) message(1041, result.changes.count { it.reminders?.changed == true }) else "",
            if (result.restoredMissingCount > 0) message(92, (result.restoredMissingCount)) else "",
            when {
                result.skippedCount == 0 -> ""
                failureSummary == null -> message(780, result.skippedCount)
                else -> message(980, result.skippedCount)
            },
            if (result.unverifiedCount > 0) message(968, result.unverifiedCount) else "")
    })
    /** Ausgabe wurde angehalten (mindestens ein Termin nicht bearbeitet). */
    val stoppedEarly: Boolean get() = targetResults.any { it.skippedCount > 0 }
    val cleanupDetailSummary: String? get() = targetResults
        .mapNotNull { result -> result.cleanupSummary?.toUserSummary(result.target) }
        .takeIf(List<String>::isNotEmpty)
        ?.let { joinMessages(it) }
}

/** Nur Ergebnisse je Ziel anzeigen; keine Zuordnungen, Marker, Termin-IDs oder Inhalte. */
private fun ManagedCleanupSummary.toUserSummary(target: OutputTarget): String {
    val label = when (target) {
        OutputTarget.LOCAL_CALENDAR -> message(89)
        OutputTarget.GOOGLE_CALENDAR -> message(90)
    }
    val remaining = remainingManagedCount?.let { message(93, (it)) } ?: message(94)
    val totals = message(95, label, requestedCount, removedNowCount, alreadyAbsentCount, remaining)
    return if (unverifiedCount + failedCount == 0) totals else concatenateMessages(totals, message(966, failedCount, unverifiedCount))
}

class ManagedSyncEngine(
    private val executor: OwnedCalendarSyncExecutor = OwnedCalendarSyncExecutor(),
    private val planner: SyncDiffPlanner = SyncDiffPlanner(),
) {
    /** Vorschau greift nicht auf Zielkalender zu; berechnet Änderungen anhand gespeicherter App-Zuordnungen. */
    fun preview(desired: List<DesiredCalendarEvent>, mappings: List<StoredEventMapping>, targets: Set<OutputTarget>, configuration: PrivateSyncConfiguration = PrivateSyncConfiguration()): ManagedSyncPreview =
        ManagedSyncPreview(
            desiredEventCount = desired.size,
            candidates = desired.toList(),
            calendarIds = targets.associateWith(configuration::calendarIdFor),
            recoveryTargets = targets.filterTo(mutableSetOf()) { mappings.hasConflict(it, configuration) },
            createTargets = targets.filterTo(mutableSetOf()) { target ->
                desired.isNotEmpty() && configuration.calendarIdFor(target).isEmpty() && mappings.none { it.target == target }
            },
            targetChanges = targets.associateWith { target ->
                if (mappings.hasConflict(target, configuration)) return@associateWith emptyList()
                val byIdentity = desired.associateBy { it.identity }
                val existing = mappings.boundTo(configuration).filter { it.target == target }
                planner.plan(desired, existing.map { ManagedEventMapping(it.identity, it.targetEventId, it.fingerprint) })
                    .map { change ->
                        if (change.type != SyncChangeType.CREATE) change
                        else change.copy(reminders = byIdentity.getValue(change.identity).newReminders(target))
                    }
            },
        )

    /** Bei Fehler eines Ziels erfolgreiche Zuordnungen behalten und andere unabhängige Ziele weiter bearbeiten. */
    fun execute(
        desired: List<DesiredCalendarEvent>,
        mappings: List<StoredEventMapping>,
        bindings: List<TargetBinding>,
        control: WriteControl = WriteControl(),
        onCheckpoint: (List<StoredEventMapping>) -> Unit = {},
    ): ManagedSyncResult {
        var currentMappings = mappings
        control.targetCount = bindings.size
        val results = bindings.mapIndexed { index, binding ->
            control.targetIndex = index
            // Angehalten vor diesem Ziel: nichts anfassen (auch keine Eigentumsprüfung), alles als nicht bearbeitet melden.
            if (control.halted) {
                return@mapIndexed TargetSyncResult(binding.calendar.target, currentMappings, emptyList(), skippedCount = desired.distinctBy { it.identity }.size)
            }
            val result = runCatching { executor.execute(binding.calendar, desired, currentMappings, binding.gateway, control, onCheckpoint) }
                .getOrElse { error ->
                    TargetSyncResult(
                        target = binding.calendar.target,
                        mappings = currentMappings,
                        changes = emptyList(),
                        failureSummary = error.googleSafeSummary(message(96, (binding.calendar.target.name))),
                        failureCode = error.targetFailureCode(),
                        failedCount = desired.size,
                    )
                }
            currentMappings = result.mappings
            result
        }
        return ManagedSyncResult(currentMappings, results)
    }

    /** Rücknahme je Ziel isoliert; nur zugeordnete App-Termine löschen. */
    fun rollback(
        mappings: List<StoredEventMapping>,
        bindings: List<TargetBinding>,
        scope: ManagedEventCleanupScope = ManagedEventCleanupScope.AllManagedEvents,
    ): ManagedSyncResult {
        var currentMappings = mappings
        val results = bindings.map { binding ->
            val result = runCatching { executor.rollback(binding.calendar, currentMappings, binding.gateway, scope) }
                .getOrElse { TargetSyncResult(binding.calendar.target, currentMappings, emptyList(), message(97, (binding.calendar.target.name))) }
            // Teilweise Bereinigung speichern: bestätigte Löschungen übernehmen; fehlgeschlagene/verbliebene Zuordnungen erhalten.
            currentMappings = result.mappings
            result
        }
        return ManagedSyncResult(currentMappings, results)
    }
}
