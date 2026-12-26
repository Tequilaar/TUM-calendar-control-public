/*
 * Aufgabe: Vor dem ersten Schreibzugriff den Bestand für Altidentitäten und verwaltete Erinnerungen lesend prüfen.
 * Ein-/Ausgabe: Freigegebene Zielmenge und Sollstand -> aktuelle Differenz je Ziel.
 * Nebenwirkungen: Ausschließlich lesende Plattformzugriffe über vorhandene Bindungen.
 * Nicht zuständig: Anlage, Änderung, Bereinigung, Zuordnungsspeicherung oder Bestätigung.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message

internal fun ManagedSyncPreview.needsIdentityReview(targets: Set<OutputTarget>): Boolean =
    candidates.any { it.legacySingle || it.reminderMinutes != null } && targets.any { it !in createTargets && it !in observedTargets }

internal object LegacyTargetReview {
    /** Ein gemeinsamer Prüfauftrag darf auch bei leeren oder neuen Teilzielen nichts anlegen. */
    fun inspect(
        platform: SyncPlatform, preview: ManagedSyncPreview, targets: Set<OutputTarget>,
        mappings: List<StoredEventMapping>, config: PrivateSyncConfiguration, token: String?, control: WriteControl,
    ): ManagedSyncResult {
        val results = targets.map { target ->
            val count = preview.candidates.size
            fun skipped() = TargetSyncResult(target, mappings, emptyList(), skippedCount = count)
            if (control.halted || target in preview.createTargets) return@map skipped()
            try {
                control.guard()
                val prepared = platform.prepare(target, config, token, control, null)
                val resolution = prepared.resolution
                if (resolution is CalendarTargetResolution.Failure) {
                    return@map skipped().copy(failureSummary = message(1011), failureCode = resolution.failureCode, unverifiedCount = count)
                }
                val calendar = (resolution as CalendarTargetResolution.Success).calendar
                val gateway = checkNotNull(prepared.gateway)
                control.guard()
                check(calendar.target == target && calendar.calendarId == config.calendarIdFor(target) &&
                    calendar.ownershipMarker == AppOwnedCalendarContract.OWNERSHIP_MARKER && !mappings.ambiguousFor(calendar))
                check(gateway.verifyInventoryOwnership(calendar))
                val changes = WriteInspection.inspect(calendar, preview.candidates, gateway, control, SyncDiffPlanner(), mappings)
                skipped().copy(revisedChanges = changes)
            } catch (_: WritePaused) {
                skipped()
            } catch (error: Exception) {
                skipped().copy(failureSummary = message(1011), failureCode = error.targetFailureCode(), unverifiedCount = count)
            }
        }
        return ManagedSyncResult(mappings, results, reviewOnly = true)
    }
}
