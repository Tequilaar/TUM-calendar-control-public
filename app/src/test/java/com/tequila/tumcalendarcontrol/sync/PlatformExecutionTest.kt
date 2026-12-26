/*
 * Aufgabe: Plattformreihenfolge und Fortsetzung mit injizierten Zielen und Speichern testen.
 * Ein-/Ausgabe: Testplan und Unterbrechungen -> Aufrufspur, persistierte Mengen und Ergebnisse.
 * Nebenwirkungen: Nur Testobjekte im Speicher.
 * Nicht zuständig: Gerät, echte Kalender, Anmeldung oder private Konfiguration.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class PlatformExecutionTest {
    private val local = OutputTarget.LOCAL_CALENDAR
    private val google = OutputTarget.GOOGLE_CALENDAR
    private val both = setOf(local, google)
    private val events = (1..12).map { DesiredCalendarEvent(ManagedEventIdentity("u", "$it"), "X", Instant.EPOCH,
        Instant.EPOCH.plusSeconds(60), AttendanceState.MUST_ATTEND) }

    private inner class Fixture : SyncPlatform, WriteJournal {
        var config = PrivateSyncConfiguration(localCalendarId = "a", googleCalendarId = "b")
        var saved = emptyList<StoredEventMapping>()
        val trace = mutableListOf<String>()
        val store = FakeOwnedCalendarGateway(setOf("a", "b"))
        var denied: OutputTarget? = null
        var preparation: (WriteControl) -> Unit = {}
        var rejectFirst = false
        var saveFails = false
        var interruptAt = 0
        var pending: PendingWrite? = null
        override val journal: WriteJournal get() = this
        override fun read(): PendingWrite? = pending
        override fun replace(expected: PendingWrite?, value: PendingWrite?) {
            check(pending == expected)
            pending = value
        }

        override fun checkStorage(configuration: PrivateSyncConfiguration, mappings: List<StoredEventMapping>) {
            check(configuration == config && mappings == saved)
        }

        override fun save(expected: PrivateSyncConfiguration, next: PrivateSyncConfiguration) {
            trace += "save"
            check(config == expected && !saveFails)
            config = next
        }

        override fun checkpoint(expected: List<StoredEventMapping>, next: List<StoredEventMapping>) {
            trace += "checkpoint"
            check(saved == expected && next.size != interruptAt.takeIf { it != 0 })
            saved = next
        }

        override fun prepare(
            target: OutputTarget, configuration: PrivateSyncConfiguration, token: String?,
            control: WriteControl, beforeCreate: (() -> Unit)?,
        ): PreparedTarget {
            val id = if (target == local) "a" else "b"
            trace += "prepare-$id"
            if (target == denied) return PreparedTarget(CalendarTargetResolution.Failure("denied",
                if (target == google) TargetFailureCode.GOOGLE_AUTHORIZATION_EXPIRED else null))
            if (beforeCreate != null) {
                beforeCreate()
                trace += "new-$id"
                if (rejectFirst && target == local) return PreparedTarget(CalendarTargetResolution.Failure("denied", creationDenied = true))
            }
            preparation(control)
            return PreparedTarget(CalendarTargetResolution.Success(OwnedCalendarRef(target, id,
                AppOwnedCalendarContract.OWNERSHIP_MARKER)), store)
        }

        fun preview(items: List<DesiredCalendarEvent>, targets: Set<OutputTarget> = both) =
            ManagedSyncEngine().preview(items, saved, targets, config)

        fun write(items: List<DesiredCalendarEvent> = events.take(1), targets: Set<OutputTarget> = both,
                  control: WriteControl = WriteControl(), plan: ManagedSyncPreview? = preview(items, targets)) =
            PlatformManagedSyncRunner(this).execute(items, saved, targets, config, null, control, plan)
    }

    @Test fun noCandidatesNoTargetsMissingConsentOrHistoryNeverStartPreparation() {
        val f = Fixture()
        f.config = PrivateSyncConfiguration()
        f.write(emptyList())
        f.write(targets = emptySet())
        assertThrows(IllegalStateException::class.java) { f.write(plan = null) }
        assertThrows(IllegalStateException::class.java) { f.write(plan = f.preview(events.take(1)).copy(createTargets = emptySet())) }
        assertThrows(IllegalStateException::class.java) { f.write(items = events.take(1).map { it.copy(title = "Y") }, plan = f.preview(events.take(1))) }
        f.saved = listOf(StoredEventMapping(local, events.first().identity, "x", "old"))
        assertThrows(IllegalStateException::class.java) { f.write() }
        assertTrue(f.trace.isEmpty())
        assertTrue(f.store.operations.isEmpty())
    }

    @Test fun firstCreationAndCheckpointPrecedePreparationOfSecondTarget() {
        val f = Fixture()
        f.config = PrivateSyncConfiguration()
        assertEquals(2, f.write().result.createdCount)
        assertEquals(listOf("prepare-a", "new-a", "save", "checkpoint", "prepare-b", "new-b", "save", "checkpoint"), f.trace)
        assertNull(f.pending)
        assertEquals(2, f.saved.size)
    }

    @Test fun stopBeforeDuringAndAfterPreparationProtectsAllRemainingTargets() {
        val f = Fixture()
        f.write(control = WriteControl().apply { requestStop() })
        assertTrue(f.trace.isEmpty())
        f.preparation = { it.requestStop() }
        f.write()
        assertEquals(listOf("prepare-a"), f.trace)
        assertTrue(f.store.operations.isEmpty())
        f.config = PrivateSyncConfiguration()
        f.write()
        assertEquals(PendingWrite(local), f.pending)
        assertFalse("save" in f.trace)
        assertFalse("prepare-b" in f.trace)
    }

    @Test fun stopAfterFirstBetweenTargetsAndOnLastKeepsCompletedCheckpoints() {
        for (size in listOf(1, 12)) {
            val f = Fixture()
            lateinit var control: WriteControl
            control = WriteControl { if (it.done == 1) control.requestStop() }
            val result = f.write(events.take(size), control = control).result
            assertEquals(1, result.createdCount)
            assertEquals(1, f.saved.size)
            assertEquals(listOf("prepare-a", "checkpoint"), f.trace)
            assertEquals(2 * size - 1, result.targetResults.sumOf { it.skippedCount })
            assertNull(f.pending)
        }
    }

    @Test fun lostConfigurationCannotCauseAnotherCreationAfterRestart() {
        val f = Fixture()
        f.config = PrivateSyncConfiguration()
        f.saveFails = true
        assertEquals(1, f.write().result.targetResults.first().unverifiedCount)
        f.saveFails = false
        f.write()
        assertEquals(listOf("prepare-a", "new-a", "save"), f.trace)
        assertTrue(f.store.operations.isEmpty())
        assertEquals(PrivateSyncConfiguration(), f.config)
    }

    @Test fun definiteDenialReleasesOnlyTheAttemptedCreation() {
        val f = Fixture()
        f.config = PrivateSyncConfiguration()
        f.rejectFirst = true
        assertEquals(1, f.write().result.createdCount)
        assertNull(f.pending)
        assertEquals("", f.config.localCalendarId)
        assertEquals("b", f.config.googleCalendarId)
    }

    @Test fun independentDenialPreservesOtherTarget() {
        for (target in both) {
            val f = Fixture()
            f.denied = target
            val outcome = f.write()
            assertEquals(1, outcome.result.createdCount)
            assertEquals(target == google, outcome.requiresGoogleReauthorization)
            assertNotEquals(target, f.saved.single().target)
            assertNotNull(outcome.result.failureSummary)
        }
    }

    @Test fun interruptedCheckpointReopensOnlyAfterReadbackAndRenewedConsent() {
        for (position in listOf(1, 10, 12)) {
            val f = Fixture()
            f.interruptAt = position
            val first = f.write(events)
            assertEquals(position - 1, first.result.mappings.size)
            assertEquals(position, first.result.createdCount)
            assertEquals(position, f.store.operations.size)
            assertNotNull(f.pending)
            assertFalse("prepare-b" in f.trace)
            f.interruptAt = 0
            val read = f.write(events).result.targetResults.first()
            assertEquals(position, f.store.operations.size)
            val reviewed = f.preview(events, setOf(local)).copy(targetChanges = mapOf(local to read.revisedChanges!!))
            val resumed = f.write(events, setOf(local), plan = reviewed)
            assertEquals(12 - position, resumed.result.createdCount)
            assertEquals(12, f.store.operations.size)
            assertEquals(12, f.saved.size)
            assertNull(f.pending)
        }
    }

    @Test fun unresolvedAttemptDoesNotRepeatCreateOnEmptyReadback() {
        val f = Fixture()
        f.pending = PendingWrite.event(OwnedCalendarRef(local, "a", AppOwnedCalendarContract.OWNERSHIP_MARKER), events.first().identity)
        assertNotNull(f.write().result.failureSummary)
        assertTrue(f.store.operations.isEmpty())
        assertNotNull(f.pending)
        assertEquals(listOf("prepare-a"), f.trace)
    }

    @Test fun cleanupCheckpointFailureRetainsMappingsAndStopsBeforeSecondTarget() {
        val f = Fixture()
        f.write()
        val runner = PlatformManagedSyncRunner(f)
        val all = ManagedEventCleanupScope.AllManagedEvents
        val proof = runner.inspectCleanup(f.saved, both, f.config, null, all)
        f.interruptAt = 1
        f.trace.clear()
        val first = runner.rollback(f.saved, both, f.config, null, all, proof)
        assertEquals(1, first.result.removedCount)
        assertEquals(2, first.result.mappings.size)
        assertNotNull(first.result.failureSummary)
        assertEquals(listOf("prepare-a", "checkpoint"), f.trace)
        assertEquals(1, f.store.operations.count { it.startsWith("remove:") })
        f.interruptAt = 0
        val fresh = runner.inspectCleanup(f.saved, both, f.config, null, all)
        val resumed = runner.rollback(f.saved, both, f.config, null, all, fresh)
        assertEquals(1, resumed.result.removedCount)
        assertEquals(1, resumed.result.targetResults.first().cleanupSummary!!.alreadyAbsentCount)
        assertTrue(resumed.result.mappings.isEmpty())
    }

    @Test fun cleanupRequiresFreshInventoryAndCheckpointsEachTarget() {
        val f = Fixture()
        f.write()
        val runner = PlatformManagedSyncRunner(f)
        val all = ManagedEventCleanupScope.AllManagedEvents
        assertThrows(IllegalStateException::class.java) { runner.rollback(f.saved, both, f.config, null) }
        val proof = runner.inspectCleanup(f.saved, both, f.config, null, all)
        assertEquals(2, proof.values.sumOf { it.count })
        val result = runner.rollback(f.saved, both, f.config, null, all, proof)
        assertEquals(2, result.result.removedCount)
        assertTrue(f.saved.isEmpty())
        assertEquals(4, f.trace.count { it == "checkpoint" })
        assertFalse(f.trace.any { it.startsWith("new") })
    }
}
