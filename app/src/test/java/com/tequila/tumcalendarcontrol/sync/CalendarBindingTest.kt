/*
 * Aufgabe: Identische Terminidentitäten in vier getrennten Kalendern isolieren.
 * Ein-/Ausgabe: feste synthetische Zuordnungen -> Vorschau, Katalog, Ausgabe und Rücknahme.
 * Nebenwirkungen: ausschließlich In-Memory-Gateways.
 * Nicht zuständig: Geräte, Netzwerk oder Migration echter Bindungen.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class CalendarBindingTest {
    private val id = ManagedEventIdentity("u", "slot")
    private val item = DesiredCalendarEvent(id, "X", Instant.EPOCH, Instant.EPOCH.plusSeconds(60), AttendanceState.MUST_ATTEND)
    private val config = PrivateSyncConfiguration(localCalendarId = "la", googleCalendarId = "ga")
    private val refs = OutputTarget.entries.flatMap { target ->
        listOf("a", "b").map { suffix ->
            OwnedCalendarRef(target, (if (target == OutputTarget.LOCAL_CALENDAR) "l" else "g") + suffix,
                AppOwnedCalendarContract.OWNERSHIP_MARKER)
        }
    }
    private val rows = refs.map { ref ->
        StoredEventMapping(ref.target, id, "e-" + ref.calendarId, "f", ref.calendarId, item)
    }

    @Test fun previewAndDisplayUseOnlyConfiguredDestinations() {
        val preview = ManagedSyncEngine().preview(listOf(item), rows.reversed(), OutputTarget.entries.toSet(), config)
        assertEquals("e-la", preview.targetChanges.getValue(OutputTarget.LOCAL_CALENDAR).single().targetEventId)
        assertEquals("e-ga", preview.targetChanges.getValue(OutputTarget.GOOGLE_CALENDAR).single().targetEventId)
        assertEquals(setOf("la", "ga"), rows.boundTo(config).map { it.calendarId }.toSet())
        assertTrue(rows.boundTo(PrivateSyncConfiguration()).isEmpty())
    }

    @Test fun writeAndCleanupPreserveOtherThreeCalendars() {
        refs.forEach { selected ->
            val api = FakeOwnedCalendarGateway(setOf(selected.calendarId))
            val other = rows.filterNot { it.belongsTo(selected) }
            val result = OwnedCalendarSyncExecutor().execute(selected, listOf(item), rows, api)
            assertEquals(other, result.mappings.filterNot { it.belongsTo(selected) })
            assertEquals(1, result.changes.size)
            val removed = OwnedCalendarSyncExecutor().rollback(selected, result.mappings, api)
            assertEquals(other, removed.mappings)
            assertEquals(1, removed.cleanupSummary!!.removedNowCount)
        }
    }

    @Test fun catalogNeverMigratesOrGuessesByTargetType() {
        val active = refs.first()
        val fake = FakeOwnedCalendarGateway(setOf(active.calendarId))
        val created = fake.create(active, item)
        val result = ManagedCleanupCatalog.read(rows, listOf(TargetBinding(active, fake)))
        assertEquals(1, result.checkedCount)
        assertEquals(created, result.mappings.single { it.belongsTo(active) }.targetEventId)
        assertEquals(rows.drop(1), result.mappings.drop(1))
        val duplicate = FakeOwnedCalendarGateway(setOf(active.calendarId), mapOf(id to listOf("a", "b")))
        val conflict = ManagedCleanupCatalog.read(rows, listOf(TargetBinding(active, duplicate)))
        assertEquals(1, conflict.failedCount)
        assertEquals(rows, conflict.mappings)
    }

    @Test fun catalogReadFailurePreservesTheHistoricalRowAndDoesNotTouchOtherTargets() {
        val active = refs.first()
        val fake = FakeOwnedCalendarGateway(setOf(active.calendarId))
        val blocked = object : OwnedCalendarGateway by fake {
            override fun findEventIdsByIdentity(calendar: OwnedCalendarRef, identity: ManagedEventIdentity): List<String> {
                throw java.io.IOException()
            }
        }
        val result = ManagedCleanupCatalog.read(rows, listOf(TargetBinding(active, blocked)))
        assertEquals(1, result.failedCount)
        assertEquals(0, result.checkedCount)
        assertEquals(rows, result.mappings)
        assertTrue(fake.operations.isEmpty())
    }

    @Test fun unboundHistoryCannotAuthorizeCreationOrDeletion() {
        val ref = refs.first()
        val legacy = listOf(rows.first().copy(calendarId = null))
        val gateway = FakeOwnedCalendarGateway(setOf(ref.calendarId), allManagedIds = listOf("e-la"))
        for (history in listOf(legacy, rows)) {
            val preview = ManagedSyncEngine().preview(listOf(item), history, setOf(ref.target))
            assertEquals(setOf(ref.target), preview.recoveryTargets)
            assertTrue(preview.createTargets.isEmpty())
        }
        val executor = OwnedCalendarSyncExecutor()
        assertTrue(executor.execute(ref, listOf(item), legacy, gateway).changes.isEmpty())
        assertEquals(legacy, executor.rollback(ref, legacy, gateway).mappings)
        assertTrue(gateway.operations.isEmpty())
    }
}
