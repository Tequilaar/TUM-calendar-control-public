/*
 * Aufgabe: Vorschau, Bestätigung und Ausführung an denselben fachlichen Stand binden.
 * Ein-/Ausgabe: Auswahl, Quellstand und Einstellungen -> unveränderlicher Auftrag für den Hintergrund.
 * Nebenwirkungen: Nur flüchtige Zustände. Keine Protokollierung oder Speicherung.
 * Nicht zuständig: Google-Token, Plattformaufrufe und Löschbestätigungen.
 */
package com.tequila.tumcalendarcontrol.ui

import com.tequila.tumcalendarcontrol.domain.CourseLocalOverride
import com.tequila.tumcalendarcontrol.sync.ManagedSyncEngine
import com.tequila.tumcalendarcontrol.sync.WriteJournal
import com.tequila.tumcalendarcontrol.sync.StorageBlocked
import com.tequila.tumcalendarcontrol.sync.StorageStatus
import com.tequila.tumcalendarcontrol.sync.calendarIdFor
import com.tequila.tumcalendarcontrol.sync.opaqueKey
import com.tequila.tumcalendarcontrol.sync.ManagedSyncPreview
import com.tequila.tumcalendarcontrol.sync.ManagedSyncResult
import com.tequila.tumcalendarcontrol.sync.OutputTarget
import com.tequila.tumcalendarcontrol.sync.PrivateSyncConfiguration
import com.tequila.tumcalendarcontrol.sync.RuleLedger
import com.tequila.tumcalendarcontrol.sync.SourceCalendarOccurrence
import com.tequila.tumcalendarcontrol.sync.SourceOccurrenceIdentity

/** Die kurzlebige Berechtigung wird beim Start gesondert geprüft. */
internal data class WriteInputs(
    val selection: Set<SourceOccurrenceIdentity>,
    val occurrences: List<SourceCalendarOccurrence>,
    val snapshots: SavedSourceSnapshots,
    val ledger: RuleLedger,
    val overrides: Map<String, CourseLocalOverride>,
    val reminder: Int?,
    val configuration: PrivateSyncConfiguration,
    val destinations: SyncDestinations,
)

internal fun CalendarControlState.writeInputs() = WriteInputs(
    selectedSourceOccurrences.toSet(), currentSourceOccurrences.toList(), savedSourceSnapshots,
    ruleLedger.copy(lastSummary = null), courses.associate { it.id to it.localOverride },
    calendarReminderMinutes, privateSyncConfiguration, syncDestinations,
)

internal data class ManagedWritePlan(
    val inputs: WriteInputs, val preview: ManagedSyncPreview, val targets: Set<OutputTarget>,
) {
    fun matches(state: CalendarControlState): Boolean = targets.isNotEmpty() &&
        preview == state.managedSyncPreview && inputs == state.writeInputs() && targets.all { it in state.readyWriteTargets }
}

/** Ein geänderter Eingriff wird vor einer neuen Bestätigung angezeigt. Erledigte Ziele nicht erneut auswählen. */
internal fun CalendarControlState.refreshAfterOutput(result: ManagedSyncResult) {
    val revised = result.targetResults.mapNotNull { row -> row.revisedChanges?.let { row.target to it } }.toMap()
    val targets = if (revised.isEmpty()) currentWriteTargets else result.targetResults
        .filter { it.revisedChanges != null || it.skippedCount > 0 && it.failureSummary == null }
        .mapTo(linkedSetOf()) { it.target }
    val estimate = ManagedSyncEngine().preview(currentDesiredEvents(), ruleLedger.mappings, targets, privateSyncConfiguration)
    managedSyncPreview = estimate.copy(targetChanges = estimate.targetChanges + revised, observedTargets = revised.keys)
    outputWorkflow.inputs = writeInputs()
}

/** Nach Neustart nicht erneut die Anlage eines womöglich bereits existierenden Kalenders anbieten. */
internal fun CalendarControlState.readPendingWrite(journal: WriteJournal) {
    val result = runCatching { journal.read() }
    outputWorkflow.journalError = result.exceptionOrNull()?.let { (it as? StorageBlocked)?.status ?: StorageStatus.UNAVAILABLE }
    outputWorkflow.pending = result.getOrNull()
}

internal fun CalendarControlState.canResume(targets: Set<OutputTarget>): Boolean {
    if (outputWorkflow.journalError != null) return false
    val pending = outputWorkflow.pending ?: return true
    if (pending.target !in targets || privateSyncConfiguration.calendarIdFor(pending.target).isBlank()) return false
    return pending.event == null || currentDesiredEvents().any { it.identity.opaqueKey() == pending.event }
}

/** Nur vollständig geprüfte Ziele als beobachtet markieren. Alte Ergebnisse bei Abbruch verwerfen. */
internal fun CalendarControlState.applyIdentityReview(result: ManagedSyncResult) {
    val estimate = ManagedSyncEngine().preview(currentDesiredEvents(), ruleLedger.mappings, currentWriteTargets, privateSyncConfiguration)
    val observed = result.targetResults.mapNotNull { row -> row.revisedChanges?.let { row.target to it } }.toMap()
    managedSyncPreview = estimate.copy(targetChanges = estimate.targetChanges + observed, observedTargets = observed.keys)
    outputWorkflow.inputs = writeInputs()
}
