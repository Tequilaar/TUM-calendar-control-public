/*
 * Aufgabe: Schreibvorschau, Zielwahl, Freigabe und Rückmeldung im CalendarControlState koordinieren.
 * Ein-/Ausgabe: Auswahl, Regeln, Zielzustand und Ergebnis -> gebundene Vorschau, Auftrag und Anzeige.
 * Nebenwirkungen: Ändert den Sitzungszustand und übergibt bestätigte Aufträge an die Ausgabesteuerung.
 * Nicht zuständig: Kalenderzugriff, dauerhafte Prüfpunkte, Bereinigungsplanung oder OAuth.
 */
package com.tequila.tumcalendarcontrol.ui

import com.tequila.tumcalendarcontrol.i18n.joinMessages
import com.tequila.tumcalendarcontrol.i18n.message
import com.tequila.tumcalendarcontrol.sync.DesiredCalendarEvent
import com.tequila.tumcalendarcontrol.sync.ManagedEventIdentity
import com.tequila.tumcalendarcontrol.sync.ManagedSyncEngine
import com.tequila.tumcalendarcontrol.sync.ManagedSyncResult
import com.tequila.tumcalendarcontrol.sync.OutputTarget
import com.tequila.tumcalendarcontrol.sync.PrivateSyncConfiguration
import com.tequila.tumcalendarcontrol.sync.SourceCalendarOccurrence
import com.tequila.tumcalendarcontrol.sync.SyncCandidateFactory
import com.tequila.tumcalendarcontrol.sync.SyncRunSummary
import com.tequila.tumcalendarcontrol.sync.boundTo
import com.tequila.tumcalendarcontrol.sync.needsIdentityReview
import java.time.Instant

private var CalendarControlState.managedDesiredEvents: List<DesiredCalendarEvent>
    get() = outputWorkflow.desiredEvents
    set(value) { outputWorkflow.desiredEvents = value }

/** Kandidaten über die beim Erstellen der Vorschau gebundene Auswahl zuordnen. */
val CalendarControlState.managedSourceCandidateCount: Int get() = outputCounts().occurrences
val CalendarControlState.managedManualCandidateCount: Int get() = outputCounts().manual
/** Explizit abgesagte zuvor geschriebene Termine; normale Ausgabe behandelt Abwahl nicht als Löschung. */
val CalendarControlState.managedCancelledMappedCount: Int get() {
    val cancelled = currentSourceOccurrences.filter(SourceCalendarOccurrence::isCancelled)
        .map { ManagedEventIdentity(it.sourceUid, it.instanceKey) }
        .toSet()
    val targets = managedSyncPreview?.targetChanges?.keys ?: enabledOutputTargets()
    return ruleLedger.mappings.boundTo(privateSyncConfiguration).filter { it.identity in cancelled && it.target in targets }
        .distinctBy { it.identity to it.target }
        .size
}

/** Öffnet ausschließlich die Vorschau. Die Ausführung braucht eine eigene Bestätigung. */
fun CalendarControlState.requestSync() {
    prepareCalendarWrite()
}

/** Vorbereitung nach „In Kalender schreiben“ berechnet nur Bestätigungsinformationen; kein Schreiben. */
fun CalendarControlState.prepareCalendarWrite() = requestManagedSyncPreview()

/** Differenz aus Quelle und Regeln berechnen; keine Zielabfrage, Erstellung oder Ausgabe. */
fun CalendarControlState.requestManagedSyncPreview() {
    if (managedSyncInProgress) { feedback = message(297); return }
    if (sourceWorkflow.identityReview != null || (sourceWorkflow.identityBlocked && selectedSourceOccurrences.isNotEmpty())) {
        invalidateWritePreview()
        navigation.openManagedSyncPreview()
        feedback = message(1018)
        return
    }
    if (currentSourceOccurrences.isEmpty() && ruleLedger.manualEvents.isEmpty()) {
        invalidateWritePreview()
        feedback = message(298)
        return
    }
    val projection = sourceWorkflow.ruleProjection(ruleLedger)
    if (projection.conflicts.any { it in selectedSourceOccurrences }) {
        invalidateWritePreview()
        feedback = null
        navigation.openManagedSyncPreview()
        return
    }
    val targets = enabledOutputTargets()
    managedDesiredEvents = SyncCandidateFactory().build(
        occurrences = currentSourceOccurrences,
        selectedSourceOccurrences = selectedSourceOccurrences,
        rules = projection.rules,
        manualEvents = ruleLedger.manualEvents,
        overrides = courses.associate { it.id to it.localOverride },
        mustAttendReminder = calendarReminderMinutes,
    )
    managedSyncPreview = ManagedSyncEngine().preview(managedDesiredEvents, ruleLedger.mappings, targets, privateSyncConfiguration)
    outputWorkflow.inputs = writeInputs()
    navigation.openManagedSyncPreview()
}

/** Auch Schnelleinstiege und Teilziele benötigen genau dieselbe aktuelle Bestätigung. */
fun CalendarControlState.requestManagedSyncExecution() = confirmWrite(readyOnly = false)
fun CalendarControlState.requestReadyManagedSyncExecution() = confirmWrite(readyOnly = true)

internal val CalendarControlState.freshPreview: Boolean get() = managedSyncPreview != null && outputWorkflow.inputs == writeInputs()
internal val CalendarControlState.actionablePreview: Boolean get() = freshPreview && managedDesiredEvents.isNotEmpty() &&
    cleanupCatalogReadTargets.isEmpty() && outputWorkflow.cleanupRequest == null && !managedSyncInProgress
val CalendarControlState.currentWriteTargets: Set<OutputTarget> get() = managedSyncPreview?.targetChanges?.keys.orEmpty()
val CalendarControlState.readyWriteTargets: Set<OutputTarget> get() = currentWriteTargets.filterTo(mutableSetOf()) {
    it !in managedSyncPreview?.recoveryTargets.orEmpty() &&
        (if (it == OutputTarget.LOCAL_CALENDAR) localCalendarPermissionGranted else hasGoogleAuthorization)
}

private fun CalendarControlState.confirmWrite(readyOnly: Boolean) {
    if (managedSyncInProgress) return
    val preview = managedSyncPreview ?: run { feedback = message(300); return }
    if (!freshPreview) { invalidateWritePreview(); feedback = message(978); return }
    if (cleanupCatalogReadTargets.isNotEmpty() || outputWorkflow.cleanupRequest != null) { feedback = message(299); return }
    val targets = if (readyOnly) readyWriteTargets else currentWriteTargets
    if (targets.isEmpty()) { feedback = if (readyOnly) message(305) else message(301); return }
    if (!canResume(targets)) { feedback = message(991); return }
    if (targets.any { target -> preview.targetChanges[target].orEmpty().any { it.reminders?.conflict == true } }) {
        feedback = message(1042)
        return
    }
    if (targets.any { it in preview.recoveryTargets }) { feedback = message(974); return }
    if (OutputTarget.LOCAL_CALENDAR in targets && !localCalendarPermissionGranted) { feedback = message(302); return }
    if (OutputTarget.GOOGLE_CALENDAR in targets && !hasGoogleAuthorization) { feedback = message(303); return }
    if (managedDesiredEvents.isEmpty() || preview.candidates != managedDesiredEvents) { feedback = message(969); return }
    outputWorkflow.confirmed = ManagedWritePlan(checkNotNull(outputWorkflow.inputs), preview, targets.toSet())
    if (outputWorkflow.beginSync() != null) feedback = when {
        preview.needsIdentityReview(targets) -> if (calendarReminderMinutes == null) message(1017) else message(1034)
        readyOnly -> message(306)
        else -> message(304)
    }
}

/** Zielwahl ändert nur die aktuelle Ausgabe. Veraltete Eingaben nie durch Umschalten neu freigeben. */
fun CalendarControlState.toggleCurrentWriteTarget(target: OutputTarget) {
    if (managedSyncInProgress || managedSyncPreview == null) return
    if (!freshPreview) { invalidateWritePreview(); feedback = message(978); return }
    val targets = if (target in currentWriteTargets) currentWriteTargets - target else currentWriteTargets + target
    managedSyncPreview = ManagedSyncEngine().preview(managedDesiredEvents, ruleLedger.mappings, targets, privateSyncConfiguration)
}

fun CalendarControlState.currentDesiredEvents(): List<DesiredCalendarEvent> = managedDesiredEvents

/** Nur zurückgegebene Zuordnungen und bereinigte Zahlen übernehmen; keine Token/Quellinhalte im Bestand. */
fun CalendarControlState.resolveManagedOperation(token: Long, result: ManagedSyncResult, configuration: PrivateSyncConfiguration) {
    if (!outputWorkflow.finishOperation(token)) return
    val confirmed = outputWorkflow.confirmed
    // Eine erst für den nächsten Lesevorgang bearbeitete Zeitspanne ändert den aktiven Quellstand nicht.
    val before = confirmed?.inputs
    val wasCurrent = before != null && before.copy(configuration = before.configuration.copy(
        sourceRangeStartDate = privateSyncConfiguration.sourceRangeStartDate,
        sourceRangeEndDate = privateSyncConfiguration.sourceRangeEndDate,
    )) == writeInputs()
    outputWorkflow.confirmed = null
    confirmedCleanup = null
    writeProgress.finish()
    if (result.reviewOnly) {
        if (outputWorkflow.previewChangedDuringWrite || !wasCurrent) invalidateWritePreview()
        else applyIdentityReview(result)
        feedback = when {
            !wasCurrent || outputWorkflow.previewChangedDuringWrite -> message(978)
            result.failureSummary != null -> result.failureSummary
            result.targetResults.any { it.revisedChanges != null } -> message(1016)
            else -> message(1011)
        }
        return
    }
    ruleLedger = ruleLedger.copy(
        mappings = result.mappings,
        lastSummary = SyncRunSummary(
            Instant.now(),
            result.createdCount,
            result.updatedCount,
            result.removedCount,
            result.targetResults.sumOf { target -> target.changes.count { it.type == com.tequila.tumcalendarcontrol.sync.SyncChangeType.KEEP } },
            result.failureSummary,
            result.cleanupDetailSummary ?: result.writeDetailSummary,
        ),
    )
    privateSyncConfiguration = privateSyncConfiguration.copy(localCalendarId = configuration.localCalendarId, googleCalendarId = configuration.googleCalendarId)
    if (outputWorkflow.previewChangedDuringWrite || !wasCurrent) invalidateWritePreview()
    else refreshAfterOutput(result)
    val pending = result.targetResults.sumOf { it.unverifiedCount }
    val totals = if (confirmed == null || result.targetResults.isEmpty()) null else
        message(990, result.targetResults.sumOf { it.changes.size }, result.targetResults.sumOf { it.skippedCount }, pending)
    feedback = listOfNotNull(totals, result.cleanupDetailSummary ?: result.writeDetailSummary, result.failureSummary,
        if (confirmed != null && pending > 0) message(991) else null)
        .takeIf(List<String>::isNotEmpty)
        ?.let { joinMessages(it) }
        ?: message(314, (result.createdCount), (result.updatedCount), (result.removedCount))
}

/** Verspätete Fehler dürfen keine neuere Ausgabe abbrechen. */
fun CalendarControlState.failManagedOperation(token: Long, summary: String) {
    if (outputWorkflow.finishOperation(token)) {
        writeProgress.finish()
        outputWorkflow.confirmed = null
        confirmedCleanup = null
        invalidateWritePreview()
        feedback = summary
    }
}

private fun CalendarControlState.enabledOutputTargets(): Set<OutputTarget> = buildSet {
    if (syncDestinations.localCalendarEnabled) add(OutputTarget.LOCAL_CALENDAR)
    if (syncDestinations.googleCalendarEnabled) add(OutputTarget.GOOGLE_CALENDAR)
}

/** Eine laufende Bestätigung bis zur Rückmeldung behalten, dabei die Vorschau entwerten. */
internal fun CalendarControlState.invalidateWritePreview() {
    if (managedSyncInProgress) { outputWorkflow.previewChangedDuringWrite = true; return }
    outputWorkflow.previewChangedDuringWrite = false
    managedSyncPreview = null
    outputWorkflow.inputs = null
    managedDesiredEvents = emptyList()
}
