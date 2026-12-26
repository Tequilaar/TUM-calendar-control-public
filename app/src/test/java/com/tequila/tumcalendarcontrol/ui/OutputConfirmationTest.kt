/*
 * Aufgabe: Bindung einer Bestätigung an Auswahl, Ausgabeziele, Regeln und Inventur prüfen.
 * Ein-/Ausgabe: Testquelle und geänderte Zustände -> Anfragen oder gesperrte Aktion.
 * Nebenwirkungen: Nur flüchtige Zustände.
 * Nicht zuständig: Gerät, echte Plattformaufrufe und Anmeldungen.
 */
package com.tequila.tumcalendarcontrol.ui

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import com.tequila.tumcalendarcontrol.sync.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class OutputConfirmationTest {
    private val local = OutputTarget.LOCAL_CALENDAR
    private val item = SourceCalendarOccurrence("u", "one", "Test", Instant.EPOCH, Instant.EPOCH.plusSeconds(60), false)
    private val owned = PrivateSyncConfiguration(localCalendarId = "a")

    private fun state(event: SourceCalendarOccurrence? = item, selected: Boolean = true) = CalendarControlState(
        initialSourceSnapshots = if (event == null) SavedSourceSnapshots() else
            SavedSourceSnapshots(SavedSourceSnapshot(Instant.EPOCH, 1, emptyMap(), listOf(event))),
        initialSyncDestinations = SyncDestinations(localCalendarEnabled = true, googleCalendarEnabled = true),
        initialPrivateSyncConfiguration = owned,
    ).also {
        it.refreshLocalCalendarPermission(true)
        if (selected && event != null) it.toggleSourceOccurrenceSelection(event.identity)
        it.prepareCalendarWrite()
    }

    @Test fun shortcutsAndPartialConsentCannotCreateEmptyTargets() {
        for (s in listOf(state(null), state(item.copy(isCancelled = true)), state(selected = false))) {
            assertFalse(s.actionablePreview)
            assertTrue(s.managedSyncPreview?.createTargets.orEmpty().isEmpty())
            s.requestReadyManagedSyncExecution()
            s.requestManagedSyncExecution()
            assertFalse(s.managedSyncRequested)
        }
        val s = state()
        s.currentWriteTargets.toList().forEach(s::toggleCurrentWriteTarget)
        s.requestReadyManagedSyncExecution()
        s.requestManagedSyncExecution()
        assertFalse(s.managedSyncRequested)
    }

    @Test fun interruptedCalendarCreationAndUnreadableJournalBlockNewConsent() {
        val s = state()
        s.privateSyncConfiguration = PrivateSyncConfiguration()
        s.prepareCalendarWrite()
        s.outputWorkflow.pending = PendingWrite(local)
        s.requestReadyManagedSyncExecution()
        assertFalse(s.managedSyncRequested)
        s.outputWorkflow.pending = null
        var blocked = true
        val journal = object : WriteJournal {
            override fun read(): PendingWrite? {
                if (blocked) throw StorageBlocked(StorageStatus.UNSUPPORTED)
                return null
            }
            override fun replace(expected: PendingWrite?, value: PendingWrite?) = error("read only")
        }
        s.readPendingWrite(journal)
        assertEquals(StorageStatus.UNSUPPORTED, s.outputWorkflow.journalError)
        s.requestReadyManagedSyncExecution()
        assertFalse(s.managedSyncRequested)
        blocked = false
        s.readPendingWrite(journal)
        assertNull(s.outputWorkflow.journalError)
        assertFalse(s.managedSyncRequested)
    }

    @Test fun changedInputsBlockBothConfirmationPathsAndQueuedWork() {
        val edits: List<(CalendarControlState) -> Unit> = listOf(
            { it.calendarReminderMinutes = 15 },
            { it.privateSyncConfiguration = owned.copy(localCalendarId = "another") },
            { it.ruleLedger = RuleLedger(rules = listOf(SyncRule("u", true, AttendanceState.MUST_ATTEND))) },
            { it.syncDestinations = SyncDestinations() },
            { it.clearSourceCourseSelection() },
        )
        for (edit in edits) {
            val s = state()
            edit(s)
            s.requestReadyManagedSyncExecution()
            s.requestManagedSyncExecution()
            assertFalse(s.managedSyncRequested)
            val queued = state()
            queued.requestReadyManagedSyncExecution()
            val plan = checkNotNull(queued.outputWorkflow.confirmed)
            assertTrue(plan.matches(queued))
            edit(queued)
            assertFalse(plan.matches(queued))
        }
    }

    @Test fun newImpactRequiresAnotherConfirmationWithObservedChanges() {
        val s = state()
        s.requestReadyManagedSyncExecution()
        val actual = listOf(SyncChange(SyncChangeType.KEEP, s.currentDesiredEvents().single().identity, "event"))
        val changed = TargetSyncResult(local, emptyList(), emptyList(), "changed", skippedCount = 1, revisedChanges = actual)
        s.resolveManagedOperation(s.currentManagedOperationToken(), ManagedSyncResult(emptyList(), listOf(changed)), owned)
        assertFalse(s.managedSyncRequested)
        assertEquals(setOf(local), s.currentWriteTargets)
        assertEquals(setOf(local), s.managedSyncPreview!!.observedTargets)
        s.requestManagedSyncExecution()
        assertEquals(actual, s.outputWorkflow.confirmed!!.preview.targetChanges[local])
    }

    @Test fun unboundAndConflictingMappingsCannotBeConfirmed() {
        val original = StoredEventMapping(local, ManagedEventIdentity("u", "one"), "e", "f")
        for (mappings in listOf(listOf(original), listOf(original.copy(calendarId = "a"), original.copy(calendarId = "a", targetEventId = "e2")))) {
            val s = state()
            s.ruleLedger = RuleLedger(mappings = mappings)
            s.prepareCalendarWrite()
            assertTrue(local in s.managedSyncPreview!!.recoveryTargets)
            s.requestReadyManagedSyncExecution()
            assertFalse(s.managedSyncInProgress)
        }
    }

    @Test fun partialStaleOrReplayedInventoriesNeverDispatchCleanup() {
        val s = state()
        val ref = OwnedCalendarRef(local, "a", AppOwnedCalendarContract.OWNERSHIP_MARKER)
        val proof = mapOf(local to CleanupInventory(ref, mapOf("a".repeat(64) to "x"), emptyMap()))
        fun ask() = s.requestCleanupInspection(ManagedEventCleanupScope.AllManagedEvents, setOf(local))
        ask()
        val original = checkNotNull(s.outputWorkflow.cleanupRequest)
        s.requestManagedRollback(original)
        assertFalse(s.managedRollbackRequested)
        s.finishCleanupInspection(original.token, emptyMap())
        assertNull(s.outputWorkflow.cleanupRequest)
        ask()
        s.finishCleanupInspection(original.token, proof)
        assertNull(s.outputWorkflow.cleanupRequest!!.inventory)
        s.finishCleanupInspection(s.outputWorkflow.cleanupToken, proof)
        val checked = checkNotNull(s.outputWorkflow.cleanupRequest)
        s.privateSyncConfiguration = owned.copy(localCalendarId = "b")
        s.requestManagedRollback(checked)
        s.requestManagedRollback(checked)
        assertFalse(s.managedRollbackRequested)
    }
}
