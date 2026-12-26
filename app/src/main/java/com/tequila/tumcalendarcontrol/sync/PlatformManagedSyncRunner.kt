/*
 * Aufgabe: Bestätigte Ziele, kurzlebige Token und eigene Kalender mit kontrollierter Ausgabe/Rücknahme verbinden.
 * Ein-/Ausgabe: Bestätigte Ziele, private Konfiguration und Sitzungstoken -> kontrollierte Ausgabe-/Rücknahmeergebnisse.
 * Nebenwirkungen: Bestätigte Plattformaktionen, private Zielbindungen, Unterbrechungsnachweise und Prüfpunkte.
 * Nicht zuständig: iCal-Lesen, Berechtigungen, OAuth-Oberfläche, Speicherung der Zusammenfassung, Fortschrittsdarstellung (nur Weitergabe
 *   von WriteControl) oder Hauptkalender.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message

import android.content.Context

data class PlatformManagedSyncOutcome(
    val result: ManagedSyncResult,
    val configuration: PrivateSyncConfiguration,
) {
    /** Nur bei Google HTTP 401; Oberfläche verwirft kurzlebigen Token und verlangt erneute ausdrückliche Verbindung. */
    val requiresGoogleReauthorization: Boolean get() = result.targetResults.any {
        it.target == OutputTarget.GOOGLE_CALENDAR && it.failureCode == TargetFailureCode.GOOGLE_AUTHORIZATION_EXPIRED
    }
}

/** Plattformaufrufe laufen je Vorgang nacheinander. Keine vorsorgliche Vorbereitung weiterer Ziele. */
class PlatformManagedSyncRunner internal constructor(private val platform: SyncPlatform) {
    constructor(context: Context) : this(AndroidSyncPlatform(context))
    private val executor = OwnedCalendarSyncExecutor()

    /** Ausdrücklich ausgelöste lesende Diagnose. */
    fun checkGoogleConnection(configuration: PrivateSyncConfiguration, googleAccessToken: String?): GoogleConnectionCheckResult {
        if (googleAccessToken.isNullOrBlank()) return GoogleConnectionCheckResult.Failed(message(108))
        return GoogleConnectionChecker(GoogleCalendarRestApi(googleAccessToken)).check(configuration.googleCalendarId)
    }

    private fun existing(
        target: OutputTarget, config: PrivateSyncConfiguration, token: String?, mappings: List<StoredEventMapping>,
    ): TargetBinding? {
        val id = config.calendarIdFor(target)
        if (id.isBlank() || mappings.needsRecovery(target, id)) return null
        val prepared = platform.prepare(target, config, token, WriteControl(), null)
        val ref = (prepared.resolution as? CalendarTargetResolution.Success)?.calendar ?: return null
        if (ref.target != target || ref.calendarId != id || mappings.ambiguousFor(ref)) return null
        return TargetBinding(ref, checkNotNull(prepared.gateway))
    }

    /** Alte Inhalte gezielt nachlesen, ohne einen Kalender anzulegen. */
    fun readCleanupCatalog(
        mappings: List<StoredEventMapping>, targets: Set<OutputTarget>, configuration: PrivateSyncConfiguration,
        googleAccessToken: String?,
    ): CleanupCatalogReadResult {
        platform.checkStorage(configuration, mappings)
        val bindings = targets.mapNotNull { existing(it, configuration, googleAccessToken, mappings) }
        val result = ManagedCleanupCatalog.read(mappings, bindings)
        val unavailable = mappings.count { it.target in targets && bindings.none { binding -> binding.calendar.target == it.target } }
        return result.copy(failedCount = result.failedCount + unavailable)
    }

    /** Nur lesende Inventur vor der endgültigen Bestätigung. Kein Teilinventar freigeben. */
    fun inspectCleanup(
        mappings: List<StoredEventMapping>, targets: Set<OutputTarget>, configuration: PrivateSyncConfiguration,
        googleAccessToken: String?, scope: ManagedEventCleanupScope,
    ): Map<OutputTarget, CleanupInventory> {
        platform.checkStorage(configuration, mappings)
        check(platform.journal.read() == null)
        return targets.associateWith { target ->
            val binding = checkNotNull(existing(target, configuration, googleAccessToken, mappings))
            VerifiedCleanup.inspect(binding.calendar, mappings, binding.gateway, scope)
        }
    }

    /** Das bestätigte Inventar wird unmittelbar vor der Bereinigung je Ziel erneut verglichen. */
    fun rollback(
        mappings: List<StoredEventMapping>, targets: Set<OutputTarget>, configuration: PrivateSyncConfiguration,
        googleAccessToken: String?, scope: ManagedEventCleanupScope = ManagedEventCleanupScope.AllManagedEvents,
        confirmed: Map<OutputTarget, CleanupInventory> = emptyMap(),
    ): PlatformManagedSyncOutcome = synchronized(operationLock) {
        platform.checkStorage(configuration, mappings)
        check(platform.journal.read() == null && targets.isNotEmpty() && confirmed.keys == targets && confirmed.values.any { it.count > 0 })
        var saved = mappings
        var blocked = false
        val results = targets.map { target ->
            fun rejected() = TargetSyncResult(target, saved, emptyList(), message(965))
            if (blocked) return@map rejected()
            val binding = existing(target, configuration, googleAccessToken, saved) ?: return@map rejected()
            val result = executor.rollback(binding.calendar, saved, binding.gateway, scope, confirmed.getValue(target))
            if (result.mappings != saved) {
                try {
                    platform.checkpoint(saved, result.mappings)
                    saved = result.mappings
                } catch (_: Exception) {
                    blocked = true
                    return@map result.copy(mappings = saved, failureSummary = message(967))
                }
            }
            result
        }
        PlatformManagedSyncOutcome(ManagedSyncResult(saved, results), configuration)
    }

    /** Prüfung der bestätigten Kandidaten erfolgt vor jedem potentiell erzeugenden Aufruf. */
    fun execute(
        desired: List<DesiredCalendarEvent>, mappings: List<StoredEventMapping>, targets: Set<OutputTarget>,
        configuration: PrivateSyncConfiguration, googleAccessToken: String?, control: WriteControl = WriteControl(),
        preview: ManagedSyncPreview? = null,
    ): PlatformManagedSyncOutcome = synchronized(operationLock) {
        platform.checkStorage(configuration, mappings)
        if (desired.isEmpty() || targets.isEmpty()) {
            return@synchronized PlatformManagedSyncOutcome(ManagedSyncResult(mappings, emptyList()), configuration)
        }
        val identities = desired.map { it.identity }.toSet()
        check(preview != null && preview.candidates == desired && identities.size == desired.size &&
            identities.distinctBy { it.opaqueKey() }.size == desired.size)
        check(targets.all { target ->
            val id = configuration.calendarIdFor(target)
            val changes = preview.targetChanges[target].orEmpty()
            preview.calendarIds[target] == id && target !in preview.recoveryTargets && !mappings.needsRecovery(target, id) &&
                (target in preview.createTargets) == id.isEmpty() && changes.size == desired.size &&
                changes.map { it.identity }.toSet() == identities && changes.none { it.type == SyncChangeType.REMOVE || it.reminders?.conflict == true } &&
                (id.isNotEmpty() || changes.all { it.type == SyncChangeType.CREATE })
        })

        if (preview.needsIdentityReview(targets)) {
            val review = LegacyTargetReview.inspect(platform, preview, targets, mappings, configuration, googleAccessToken, control)
            return@synchronized PlatformManagedSyncOutcome(review, configuration)
        }
        val run = WriteSession(configuration, mappings, control, googleAccessToken)
        control.approved = preview.targetChanges
        control.targetCount = targets.size
        // Einen unterbrochenen Vorgang vor jeder neuen Mutation desselben Bestands auswerten.
        val ordered = OutputTarget.entries.filter { it in targets }.sortedBy { it != run.pending?.target }
        val results = ordered.mapIndexed { index, target ->
            control.targetIndex = index
            run.write(target, desired)
        }
        PlatformManagedSyncOutcome(ManagedSyncResult(run.saved, results), run.config)
    }

    /** Ausschließlich bestätigte Prüfpunkte fließen in den nachfolgenden Zielstand und die Oberfläche ein. */
    private inner class WriteSession(
        var config: PrivateSyncConfiguration, var saved: List<StoredEventMapping>,
        val control: WriteControl, val token: String?,
    ) {
        var pending = platform.journal.read()
            private set

        private fun record(value: PendingWrite?) {
            try {
                platform.journal.replace(pending, value)
                pending = value
            } catch (error: Exception) {
                control.block()
                throw error
            }
        }

        init {
            control.beforeMutation = { ref, change ->
                control.guard()
                val next = PendingWrite.event(ref, change.identity)
                if (pending == null) record(next)
                else check(pending == next && change.type == SyncChangeType.UPDATE)
            }
            control.settled = { ref, identity ->
                if (pending == PendingWrite.event(ref, identity)) record(null)
            }
        }

        fun write(target: OutputTarget, desired: List<DesiredCalendarEvent>): TargetSyncResult {
            fun skipped(note: String? = null, code: TargetFailureCode? = null) =
                TargetSyncResult(target, saved, emptyList(), note, code, skippedCount = desired.size)
            fun uncertain(code: TargetFailureCode? = null): TargetSyncResult {
                control.block()
                return skipped(message(967), code).copy(unverifiedCount = 1)
            }
            if (control.halted) return skipped()
            val interrupted = pending
            val id = config.calendarIdFor(target)
            if (interrupted != null && (interrupted.target != target || id.isBlank())) return uncertain()
            val creating = id.isEmpty()
            control.report(target, 0, desired.size)
            val prepared = try {
                control.guard()
                platform.prepare(target, config, token, control, if (!creating) null else ({
                    control.guard()
                    record(PendingWrite(target))
                    control.guard()
                }))
            } catch (error: Exception) {
                if (pending != null || control.blocked) return uncertain(error.targetFailureCode())
                return if (control.stopRequested) skipped() else skipped(message(96, target.safeLabel()), error.targetFailureCode())
            }
            val resolution = prepared.resolution
            if (resolution is CalendarTargetResolution.Failure) {
                if (creating && resolution.creationDenied && pending == PendingWrite(target)) {
                    try { record(null) } catch (_: Exception) { return uncertain(resolution.failureCode) }
                }
                if (pending != null || control.blocked) return uncertain(resolution.failureCode)
                return if (control.stopRequested) skipped() else skipped(resolution.summary, resolution.failureCode)
            }
            val ref = (resolution as CalendarTargetResolution.Success).calendar
            if (ref.target != target || ref.calendarId.isBlank() || (!creating && ref.calendarId != id) ||
                ref.ownershipMarker != AppOwnedCalendarContract.OWNERSHIP_MARKER || prepared.gateway == null) {
                return if (pending != null) uncertain() else skipped(message(98))
            }
            if (creating) {
                if (control.halted || pending != PendingWrite(target)) return uncertain()
                val next = when (target) {
                    OutputTarget.LOCAL_CALENDAR -> config.copy(localCalendarId = ref.calendarId)
                    OutputTarget.GOOGLE_CALENDAR -> config.copy(googleCalendarId = ref.calendarId)
                }
                try {
                    control.guard()
                    platform.save(config, next)
                    config = next
                    record(null)
                } catch (_: Exception) {
                    return uncertain()
                }
            } else if (interrupted != null && interrupted.event == null) {
                // Prozessende zwischen bestätigter ID-Speicherung und Journalabschluss.
                if (control.halted) return skipped()
                try { record(null) } catch (_: Exception) { return uncertain() }
            }
            val ordered = if (pending == null) desired else {
                val first = desired.singleOrNull { PendingWrite.event(ref, it.identity) == pending } ?: return uncertain()
                listOf(first) + desired.filterNot { it == first }
            }
            if (control.halted) return skipped()
            val result = executor.execute(ref, ordered, saved, prepared.gateway, control) { next ->
                platform.checkpoint(saved, next)
                saved = next
                if (ordered.any { it.legacySingle }) platform.checkStorage(config, saved)
            }
            if (pending != null) control.block()
            return result.copy(mappings = saved)
        }
    }

    private companion object {
        val operationLock = Any()
    }
}
