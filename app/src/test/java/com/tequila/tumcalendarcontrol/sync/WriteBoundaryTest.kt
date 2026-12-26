/*
 * Aufgabe: Unterbrechung, Prüfpunkte, Ist-Vergleich und unabhängige Fehler prüfen.
 * Ein-/Ausgabe: Testtermine und Fehlerpositionen -> Aufrufe, Zähler und Wiederanlauf.
 * Nebenwirkungen: Nur synthetische Daten im Testprozess.
 * Nicht zuständig: Gerät, Netzwerk, Zugriff auf echte Daten.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class WriteBoundaryTest {
    private val first = OwnedCalendarRef(OutputTarget.LOCAL_CALENDAR, "a", AppOwnedCalendarContract.OWNERSHIP_MARKER)
    private val second = first.copy(target = OutputTarget.GOOGLE_CALENDAR, calendarId = "b")
    private val events = (1..12).map { DesiredCalendarEvent(ManagedEventIdentity("u", "$it"), "X", Instant.EPOCH,
        Instant.EPOCH.plusSeconds(60), AttendanceState.MUST_ATTEND) }

    @Test fun failedCheckpointStopsAllTargetsAndRestartsByMarker() {
        for (nth in listOf(1, 10, 12)) {
            val a = FakeOwnedCalendarGateway(setOf("a"))
            val b = FakeOwnedCalendarGateway(setOf("b"))
            var onDisk = emptyList<StoredEventMapping>()
            val result = ManagedSyncEngine().execute(events, emptyList(), listOf(TargetBinding(first, a), TargetBinding(second, b))) {
                if (it.size == nth) error("disk")
                onDisk = it
            }
            assertEquals(nth, result.createdCount)
            assertEquals(nth, a.operations.size)
            assertTrue(b.operations.isEmpty())
            assertEquals(0, result.targetResults.first().failedCount)
            assertEquals(1, result.targetResults.first().unverifiedCount)
            assertEquals(12 - nth, result.targetResults.first().skippedCount)
            assertEquals(12, result.targetResults.last().skippedCount)
            assertNotNull(result.failureSummary)
            assertEquals(nth - 1, onDisk.size)
            val retry = OwnedCalendarSyncExecutor().execute(first, events, onDisk, a)
            assertEquals(12, retry.mappings.size)
            assertEquals(12, a.operations.count { it.startsWith("create") })
            assertEquals(nth, retry.changes.count { it.type == SyncChangeType.KEEP })
        }
    }

    @Test fun responseLostAfterCreateDoesNotLeadToSecondCreate() {
        val store = FakeOwnedCalendarGateway(setOf("a"))
        val lost = object : OwnedCalendarGateway by store {
            override fun create(calendar: OwnedCalendarRef, event: DesiredCalendarEvent): String {
                store.create(calendar, event)
                throw java.net.SocketTimeoutException()
            }
        }
        val failed = OwnedCalendarSyncExecutor().execute(first, events, emptyList(), lost)
        assertEquals(1, failed.unverifiedCount)
        assertEquals(11, failed.skippedCount)
        assertTrue(failed.changes.isEmpty())
        val retry = OwnedCalendarSyncExecutor().execute(first, events, failed.mappings, store)
        assertEquals(SyncChangeType.KEEP, retry.changes.first().type)
        assertEquals(12, store.operations.size)
    }

    @Test fun stopDuringReadNeverReachesMutation() {
        val control = WriteControl()
        val fake = FakeOwnedCalendarGateway(setOf("a"))
        val gateway = object : OwnedCalendarGateway by fake {
            override fun snapshotManagedEvents(calendar: OwnedCalendarRef): Map<String, List<ManagedEventSnapshot>>? {
                control.requestStop()
                return null
            }
        }
        val result = OwnedCalendarSyncExecutor().execute(first, events, emptyList(), gateway, control)
        assertEquals(12, result.skippedCount)
        assertTrue(fake.operations.isEmpty())
    }

    @Test fun changedTargetSuppliesNewDiffWithoutMutation() {
        val fake = FakeOwnedCalendarGateway(setOf("a"))
        val event = events.first()
        val control = WriteControl().apply {
            approved = mapOf(first.target to listOf(SyncChange(SyncChangeType.KEEP, event.identity, "gone")))
        }
        val result = OwnedCalendarSyncExecutor().execute(first, listOf(event), emptyList(), fake, control)
        assertEquals(SyncChangeType.CREATE, result.revisedChanges!!.single().type)
        assertEquals(1, result.skippedCount)
        assertTrue(fake.operations.isEmpty())
    }

    @Test fun duplicateInputsAndIncompleteSnapshotFailClosed() {
        val fake = FakeOwnedCalendarGateway(setOf("a"))
        val broken = object : OwnedCalendarGateway by fake {
            override fun snapshotManagedEvents(calendar: OwnedCalendarRef): Map<String, List<ManagedEventSnapshot>> = error("page")
        }
        assertNotNull(OwnedCalendarSyncExecutor().execute(first, events, emptyList(), broken).failureSummary)
        assertNotNull(OwnedCalendarSyncExecutor().execute(first, events + events.first(), emptyList(), fake).failureSummary)
        assertTrue(fake.operations.isEmpty())
    }

    @Test fun stopInsideLastCallAllowsItsCheckpointOnly() {
        val control = WriteControl()
        val fake = FakeOwnedCalendarGateway(setOf("a", "b"))
        val gateway = object : OwnedCalendarGateway by fake {
            override fun create(calendar: OwnedCalendarRef, event: DesiredCalendarEvent): String {
                if (event == events.last()) control.requestStop()
                return fake.create(calendar, event)
            }
        }
        var commits = 0
        val result = ManagedSyncEngine().execute(events, emptyList(), listOf(TargetBinding(first, gateway), TargetBinding(second, gateway)), control) { commits++ }
        assertEquals(12, result.createdCount)
        assertEquals(12, commits)
        assertEquals(listOf(0, 12), result.targetResults.map { it.skippedCount })
    }
}
