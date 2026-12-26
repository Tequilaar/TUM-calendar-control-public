/*
 * Aufgabe: Tatsächliche Löschung und abschließende Prüfung bei Fehlern trennen.
 * Ein-/Ausgabe: Testinventar und nachgestellte Zieländerungen -> Zähler und verbliebene Zuordnungen.
 * Nebenwirkungen: nur Aufruflisten im Speicher.
 * Nicht zuständig: Gerät, Netzwerk oder echte Bereinigung.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class VerifiedCleanupTest {
    private val ref = OwnedCalendarRef(OutputTarget.LOCAL_CALENDAR, "a", AppOwnedCalendarContract.OWNERSHIP_MARKER)
    private val id = ManagedEventIdentity("u", "slot")
    private val old = StoredEventMapping(ref.target, id, "old", "f", ref.calendarId)
    private val precise = ManagedEventCleanupScope.SelectedIdentities(setOf(id))
    private fun remove(gateway: OwnedCalendarGateway) =
        OwnedCalendarSyncExecutor().rollback(ref, listOf(old), gateway, precise)

    @Test fun reusedEventIdWithDifferentIdentityCannotTransferTheMapping() {
        val other = ManagedEventIdentity("different", "slot")
        val fake = FakeOwnedCalendarGateway(setOf("a"))
        val gateway = object : OwnedCalendarGateway by fake {
            override fun snapshotManagedEvents(calendar: OwnedCalendarRef) =
                mapOf(other.opaqueKey() to listOf(ManagedEventSnapshot(old.targetEventId, null)))
        }
        val executor = OwnedCalendarSyncExecutor()
        val cleanup = executor.rollback(ref, listOf(old), gateway, ManagedEventCleanupScope.AllManagedEvents)
        assertNotNull(cleanup.failureSummary)
        assertEquals(listOf(old), cleanup.mappings)
        val candidate = DesiredCalendarEvent(id, "X", Instant.EPOCH, Instant.EPOCH.plusSeconds(60), AttendanceState.MUST_ATTEND)
        val output = executor.execute(ref, listOf(candidate), listOf(old), gateway)
        assertNotNull(output.failureSummary)
        assertEquals(listOf(old), output.mappings)
        assertTrue(fake.operations.isEmpty())
    }

    @Test fun failedFinalReadDoesNotReleaseMappingOrDeclareSuccess() {
        val fake = FakeOwnedCalendarGateway(setOf("a"), mapOf(id to listOf("changed")))
        var reads = 0
        val gateway = object : OwnedCalendarGateway by fake {
            override fun findEventIdsByIdentity(calendar: OwnedCalendarRef, identity: ManagedEventIdentity): List<String> {
                if (++reads == 2) error("final read")
                return fake.findEventIdsByIdentity(calendar, identity)
            }
        }
        val result = remove(gateway)
        assertEquals(listOf("remove:changed"), fake.operations)
        assertEquals(listOf(old), result.mappings)
        assertNull(result.cleanupSummary!!.remainingManagedCount)
        assertEquals(0, result.cleanupSummary.removedNowCount)
        assertEquals(1, result.unverifiedCount)
        assertNotNull(result.failureSummary)
        assertTrue(result.changes.isEmpty())
    }

    @Test fun changedEventIdCountsOnceAndIsNotAlsoAbsent() {
        val result = remove(FakeOwnedCalendarGateway(setOf("a"), mapOf(id to listOf("current"))))
        assertEquals(1, result.cleanupSummary!!.requestedCount)
        assertEquals(1, result.cleanupSummary.removedNowCount)
        assertEquals(0, result.cleanupSummary.alreadyAbsentCount)
        assertEquals("current", result.changes.single().targetEventId)
        assertTrue(result.mappings.isEmpty())
    }

    @Test fun failureRetainsEvenWhenReadbackIsEmpty() {
        val fake = FakeOwnedCalendarGateway(setOf("a"), mapOf(id to listOf("current")))
        val gateway = object : OwnedCalendarGateway by fake {
            override fun removeChecked(calendar: OwnedCalendarRef, eventId: String, expectedKey: String?): ManagedEventRemovalOutcome {
                fake.remove(calendar, eventId)
                throw java.io.IOException()
            }
        }
        val result = remove(gateway)
        assertEquals(listOf(old), result.mappings)
        assertEquals(1, result.failedCount)
        assertEquals(0, result.cleanupSummary!!.removedNowCount)
    }

    @Test fun duplicatesAndWrongOwnerNeverRemove() {
        for (api in listOf(FakeOwnedCalendarGateway(setOf("a"), mapOf(id to listOf("1", "2"))),
            FakeOwnedCalendarGateway(emptySet(), mapOf(id to listOf("1"))))) {
            assertNotNull(remove(api).failureSummary)
            assertTrue(api.operations.isEmpty())
        }
    }

    @Test fun changedInventoryRequiresAnotherConfirmationEvenAtSameCount() {
        val first = FakeOwnedCalendarGateway(setOf("a"), mapOf(id to listOf("first")))
        val preview = VerifiedCleanup.inspect(ref, listOf(old), first, precise)
        val later = FakeOwnedCalendarGateway(setOf("a"), mapOf(id to listOf("later")))
        val result = OwnedCalendarSyncExecutor().rollback(ref, listOf(old), later, precise, preview)
        assertNotNull(result.failureSummary)
        assertTrue(later.operations.isEmpty())
        assertEquals(listOf(old), result.mappings)
    }

    @Test fun eventMovedOutsideDateScopeCannotBeRemoved() {
        val api = FakeOwnedCalendarGateway(setOf("a"))
        api.create(ref, DesiredCalendarEvent(id, "X", Instant.EPOCH, Instant.EPOCH.plusSeconds(60), AttendanceState.MUST_ATTEND))
        val scope = precise.copy(startsOn = LocalDate.of(2026, 1, 1))
        val result = OwnedCalendarSyncExecutor().rollback(ref, listOf(old), api, scope)
        assertNotNull(result.failureSummary)
        assertTrue(api.operations.none { it.startsWith("remove") })
    }

    @Test fun returnedSameIdentityWithNewIdStaysPending() {
        val fake = FakeOwnedCalendarGateway(setOf("a"))
        var reads = 0
        val gateway = object : OwnedCalendarGateway by fake {
            override fun findEventIdsByIdentity(calendar: OwnedCalendarRef, identity: ManagedEventIdentity) =
                listOf(if (++reads == 1) "old" else "new")
        }
        val result = remove(gateway)
        assertEquals(listOf(old), result.mappings)
        assertEquals(1, result.unverifiedCount)
        assertEquals(0, result.cleanupSummary!!.removedNowCount)
    }
}
