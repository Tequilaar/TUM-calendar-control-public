/*
 * Aufgabe: Alte Markierungen und die Bestätigung pro gebundenem Kalender im Speicher wiedergeben.
 * Ein-/Ausgabe: Synthetische Eingaben -> geprüfte Ergebnisse.
 * Nebenwirkungen: Nur lokaler Testprozess.
 * Nicht zuständig: Private Quellen, echte Kalender und Geräte.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class LegacyTargetReviewTest {
    private val local = OutputTarget.LOCAL_CALENDAR
    private val google = OutputTarget.GOOGLE_CALENDAR
    private val key = ManagedEventIdentity("fixed-course", IcalFixtures.KEY)
    private val old = DesiredCalendarEvent(key, "Before", Instant.parse(IcalFixtures.KEY),
        Instant.parse("2026-01-28T09:00:00Z"), AttendanceState.MUST_ATTEND)
    private val moved = old.copy(title = "After", startsAt = Instant.parse("2026-02-04T10:00:00Z"),
        endsAt = Instant.parse("2026-02-04T11:00:00Z"), legacySingle = true)
    private val settings = PrivateSyncConfiguration(localCalendarId = "a", googleCalendarId = "b")

    private inner class Fixture(val targets: Set<OutputTarget> = setOf(local)) : SyncPlatform, WriteJournal {
        val records = targets.associateWith { old }.toMutableMap()
        var saved = targets.map {
            StoredEventMapping(it, key, settings.calendarIdFor(it) + "-row", "before", settings.calendarIdFor(it), old)
        }
        var pending: PendingWrite? = null
        var inaccessible: OutputTarget? = null
        var badOwner = false
        var wrongReadback = false
        var interrupted = false
        var allowFresh = false
        var visits = 0
        var checkpoints = 0
        var writes = 0
        var creates = 0
        var inventory: (Map<String, List<ManagedEventSnapshot>>) -> Map<String, List<ManagedEventSnapshot>> = { it }
        override val journal: WriteJournal get() = this
        override fun read(): PendingWrite? = pending
        override fun replace(expected: PendingWrite?, value: PendingWrite?) {
            check(expected == pending)
            pending = value
        }

        // Der produktive Speicher sortiert die Zuordnungen beim Kodieren unabhängig von der Zielreihenfolge.
        private fun canonical(rows: List<StoredEventMapping>) = RuleLedgerCodec.encode(RuleLedger(mappings = rows))

        override fun checkStorage(configuration: PrivateSyncConfiguration, mappings: List<StoredEventMapping>) {
            check(configuration == settings && canonical(mappings) == canonical(saved))
        }

        override fun save(expected: PrivateSyncConfiguration, next: PrivateSyncConfiguration) = error("no calendar changes")

        override fun checkpoint(expected: List<StoredEventMapping>, next: List<StoredEventMapping>) {
            check(!interrupted && canonical(saved) == canonical(expected))
            checkpoints++
            saved = RuleLedgerCodec.decode(RuleLedgerCodec.encode(RuleLedger(mappings = next))).mappings
        }

        private val gateway = object : OwnedCalendarGateway by FakeOwnedCalendarGateway(setOf("a", "b")) {
            override fun verifyInventoryOwnership(calendar: OwnedCalendarRef) = !badOwner
            override fun verifyOwnership(calendar: OwnedCalendarRef) = !badOwner
            override fun snapshotManagedEvents(calendar: OwnedCalendarRef): Map<String, List<ManagedEventSnapshot>> {
                val item = records[calendar.target] ?: return inventory(emptyMap())
                val content = ManagedEventContent(item.title, item.startsAt, item.endsAt, item.attendanceState, item.location)
                return inventory(mapOf(item.identity.opaqueKey() to listOf(ManagedEventSnapshot(calendar.calendarId + "-row", content))))
            }
            override fun findEventIdsByIdentity(calendar: OwnedCalendarRef, identity: ManagedEventIdentity) =
                snapshotManagedEvents(calendar)[identity.opaqueKey()].orEmpty().map { it.eventId }
            override fun readEvent(calendar: OwnedCalendarRef, eventId: String, identity: ManagedEventIdentity) =
                if (wrongReadback) null else records[calendar.target]
            override fun create(calendar: OwnedCalendarRef, event: DesiredCalendarEvent): String {
                creates++
                check(allowFresh && event.identity.instanceKey == SINGLE_KEY && calendar.target !in records)
                records[calendar.target] = event
                return calendar.calendarId + "-row"
            }
            override fun update(calendar: OwnedCalendarRef, eventId: String, event: DesiredCalendarEvent) {
                check(event.identity == records.getValue(calendar.target).identity && eventId == calendar.calendarId + "-row")
                records[calendar.target] = event.copy(legacySingle = false)
                writes++
            }
        }

        override fun prepare(
            target: OutputTarget, configuration: PrivateSyncConfiguration, token: String?,
            control: WriteControl, beforeCreate: (() -> Unit)?,
        ): PreparedTarget {
            visits++
            check(beforeCreate == null)
            if (inaccessible == target) return PreparedTarget(CalendarTargetResolution.Failure("unavailable"))
            return PreparedTarget(CalendarTargetResolution.Success(OwnedCalendarRef(target,
                configuration.calendarIdFor(target), AppOwnedCalendarContract.OWNERSHIP_MARKER)), gateway)
        }

        fun preview(item: DesiredCalendarEvent = moved) = ManagedSyncEngine().preview(listOf(item), saved, targets, settings)
        fun run(plan: ManagedSyncPreview = preview(), control: WriteControl = WriteControl()) =
            PlatformManagedSyncRunner(this).execute(plan.candidates, saved, targets, settings, null, control, plan).result

        fun review(): ManagedSyncPreview {
            val plan = preview()
            val observed = run(plan)
            assertTrue(observed.reviewOnly)
            assertEquals(0, observed.createdCount + observed.updatedCount)
            val changes = observed.targetResults.associate { it.target to checkNotNull(it.revisedChanges) }
            return plan.copy(targetChanges = changes, observedTargets = changes.keys)
        }
    }

    @Test fun reminderOnlyReviewBindsExactRowsBeforeMutation() {
        val fixture = Fixture(setOf(google))
        var minutes = 9
        fixture.inventory = { rows -> rows.mapValues { (_, entries) ->
            entries.map { it.copy(reminders = ReminderInventory.single(minutes)) }
        } }
        val plan = fixture.preview(old.copy(reminderMinutes = RESTORE_DEFAULT))
        val review = fixture.run(plan)
        assertTrue(review.reviewOnly)
        assertEquals(0, fixture.writes + fixture.checkpoints)
        val changes = checkNotNull(review.targetResults.single().revisedChanges)
        assertTrue(checkNotNull(changes.single().reminders).risk)
        val confirmed = plan.copy(targetChanges = mapOf(google to changes), observedTargets = setOf(google))
        minutes = 12
        val revised = fixture.run(confirmed)
        assertEquals(0, fixture.writes + fixture.checkpoints)
        assertTrue(revised.targetResults.single().revisedChanges != null)
    }

    @Test fun bothCalendarsAreReadBeforeAnyWriteAndKeepTheirOriginalMarkers() {
        val f = Fixture(setOf(local, google))
        val before = f.saved
        val confirmed = f.review()
        assertEquals(2, f.visits)
        assertEquals(0, f.writes + f.creates + f.checkpoints)
        assertEquals(before, f.saved)
        assertTrue(confirmed.targetChanges.values.all { it.single().legacyReview?.restoreMapping == false })
        val result = f.run(confirmed)
        assertEquals(2, result.updatedCount)
        assertEquals(2, f.checkpoints)
        assertEquals(before.map { it.calendarId to it.targetEventId }, f.saved.map { it.calendarId to it.targetEventId })
        assertTrue(f.saved.all { it.identity == key && it.writtenEvent == moved.copy(legacySingle = false) })
        assertNull(f.pending)
        val again = f.run(f.review())
        assertEquals(0, again.createdCount + again.updatedCount)
        assertTrue(again.targetResults.all { it.changes.single().type == SyncChangeType.KEEP })
        assertEquals(0, f.creates)
    }

    @Test fun exactMarkerWithoutMappingRequiresExplicitRecoveryAndCanBeKept() {
        val f = Fixture()
        f.saved = emptyList()
        f.records[local] = moved.copy(legacySingle = false)
        val plan = f.review()
        assertTrue(plan.targetChanges.getValue(local).single().legacyReview!!.restoreMapping)
        assertTrue(f.saved.isEmpty())
        f.run(plan)
        assertEquals("a-row", f.saved.single().targetEventId)
        assertEquals(0, f.creates + f.writes)
    }

    @Test fun rejectedEvidenceNeverCreatesOrOverwrites() {
        val alter: List<Fixture.() -> Unit> = listOf(
            { badOwner = true }, { inaccessible = local }, { records.remove(local) },
            { saved = saved.map { it.copy(targetEventId = "other") } },
            { saved = saved.map { it.copy(calendarId = "former") } +
                StoredEventMapping(local, ManagedEventIdentity("different", "other"), "another", "fp", "a") },
            { inventory = { it + (key.copy(instanceKey = SINGLE_KEY).opaqueKey() to listOf(ManagedEventSnapshot("new", null))) } },
            { inventory = { it.mapValues { (_, rows) -> rows + rows } } },
            { inventory = { it + ("unlinked" to listOf(ManagedEventSnapshot("orphan", null))) } },
        )
        for (change in alter) {
            val f = Fixture().apply(change)
            val before = f.saved
            val result = f.run().targetResults.single()
            assertNull(result.revisedChanges)
            assertEquals(1, result.unverifiedCount)
            assertEquals(0, f.writes + f.creates + f.checkpoints)
            assertEquals(before, f.saved)
        }
    }

    @Test fun newSingleCannotDuplicateOldMappedOrOrphanMarker() {
        val fresh = moved.copy(identity = key.copy(instanceKey = SINGLE_KEY), legacySingle = false)
        val f = Fixture()
        repeat(2) {
            assertEquals(1, f.run(f.preview(fresh)).targetResults.single().unverifiedCount)
            f.saved = emptyList()
        }
        assertEquals(0, f.creates + f.writes)
    }

    @Test fun changesAfterReviewAndUnavailableTargetAreNotConfirmed() {
        val f = Fixture(setOf(local, google))
        f.inaccessible = google
        val results = f.run().targetResults
        assertNotNull(results.first { it.target == local }.revisedChanges)
        assertNull(results.first { it.target == google }.revisedChanges)
        f.inaccessible = null
        val plan = f.review()
        f.records[local] = old.copy(title = "different")
        val result = f.run(plan)
        assertNotNull(result.targetResults.first().revisedChanges)
        assertEquals(0, f.creates + f.writes + f.checkpoints)
    }

    @Test fun failedReadbackOrCheckpointStopsSecondTargetAndRetryDoesNotDuplicate() {
        for (failRead in listOf(true, false)) {
            val f = Fixture(setOf(local, google))
            val plan = f.review()
            val previous = f.saved
            f.interrupted = !failRead
            f.wrongReadback = failRead
            val failed = f.run(plan)
            assertEquals(1, failed.targetResults.first().unverifiedCount)
            assertEquals(1, f.writes)
            assertEquals(previous, f.saved)
            assertNotNull(f.pending)
            f.wrongReadback = false
            f.interrupted = false
            val retry = f.run(f.review())
            assertEquals(1, retry.updatedCount)
            assertEquals(0, f.creates)
            assertEquals(2, f.writes)
            assertNull(f.pending)
        }
    }

    @Test fun parserToBothTargetsCreatesOnceUpdatesOnceThenKeeps() {
        val f = Fixture(setOf(local, google))
        f.records.clear()
        f.saved = emptyList()
        f.allowFresh = true
        val first = IcalFixtures.read(IcalFixtures.single).occurrences.single()
        val changed = first.copy(startsAt = moved.startsAt, endsAt = moved.endsAt)
        fun write(item: SourceCalendarOccurrence): ManagedSyncResult {
            val event = SyncCandidateFactory().build(listOf(item), setOf(first.identity), emptyList(), emptyList()).single()
            return f.run(f.preview(event))
        }
        assertEquals(2, write(first).createdCount)
        val ids = f.saved.map { it.targetEventId }
        assertEquals(2, write(changed).updatedCount)
        val again = write(changed)
        assertTrue(again.targetResults.all { it.changes.single().type == SyncChangeType.KEEP })
        assertEquals(2, f.creates)
        assertEquals(2, f.writes)
        assertEquals(ids, f.saved.map { it.targetEventId })
    }

    @Test fun stoppedReviewDoesNotPrepareAnyTarget() {
        val f = Fixture()
        f.run(control = WriteControl().apply { requestStop() })
        assertEquals(0, f.visits + f.checkpoints + f.creates + f.writes)
    }
}
