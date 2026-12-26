/*
 * Aufgabe: Den Wechsel von Zeitankern auf stabile Einzelidentitäten bis zur Ausgabevorschau wiedergeben.
 * Ein-/Ausgabe: Synthetische v1-Slots, v2-Regeln, Auswahl und iCal4j-Lesungen -> Zustands- und Differenzprüfung.
 * Nebenwirkungen: Nur Testzustand im Arbeitsspeicher.
 * Nicht zuständig: Private Daten, Anmeldung, Gerät und Kalenderzugriff.
 */
package com.tequila.tumcalendarcontrol.ui

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import com.tequila.tumcalendarcontrol.sync.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

/** Auch im Oberflächentest dieselbe alte Lesung, Einzelausnahme und konkrete Zuordnung verwenden. */
internal object IdentityFixture {
    val old = SourceCalendarOccurrence("fixed-course", IcalFixtures.KEY, "Sample",
        Instant.parse(IcalFixtures.KEY), Instant.parse("2026-01-28T09:00:00Z"), false)
    val config = PrivateSyncConfiguration(localCalendarId = "a")
    val local = OutputTarget.LOCAL_CALENDAR
    val original = SavedSourceSnapshots(SavedSourceSnapshot(Instant.EPOCH, 1, emptyMap(), listOf(old)))
    val mapping = StoredEventMapping(local, ManagedEventIdentity(old.sourceUid, old.instanceKey), "old-row", "old", "a")
    val ledger = RuleLedger(rules = listOf(SyncRule(old.sourceUid,
        instanceOverrides = mapOf(old.instanceKey to AttendanceState.MUST_ATTEND))), mappings = listOf(mapping))

    fun state(snapshots: SavedSourceSnapshots = original, rules: RuleLedger = ledger) = CalendarControlState(
        initialSourceSnapshots = SourceSnapshotCodec.read(SourceSnapshotCodec.encode(snapshots)).required(),
        initialRuleLedger = RuleLedgerCodec.decode(RuleLedgerCodec.encode(rules)),
        initialPrivateSyncConfiguration = config,
        initialSyncDestinations = SyncDestinations(localCalendarEnabled = true),
    ).also { it.restorePageMemory(PageMemory(selection = setOf(old.identity))) }

    fun read(state: CalendarControlState, data: String = "DTSTART:20260204T100000Z\nDTEND:20260204T110000Z\nSUMMARY:Sample") {
        val token = state.sourceWorkflow.beginRead().token
        val rows = IcalFixtures.read(data).occurrences
        val preview = SavedSourceSnapshot(Instant.EPOCH, rows.size, emptyMap(), rows).toPreview()
        state.resolveSourcePreview(token, IcalReadOnlyImportResult.Success(preview))
    }
}

class IdentityMigrationTest {
    private val f = IdentityFixture
    private val original = f.old

    @Test fun previousVersionRemainsAuthoritativeUntilLocalConfirmation() {
        val state = f.state()
        f.read(state)
        val proposal = state.sourceWorkflow.identityReview!!
        assertEquals(f.original, state.savedSourceSnapshots)
        assertEquals(f.ledger, state.ruleLedger)
        assertEquals(setOf(original.identity), state.selectedSourceOccurrences)
        assertTrue(proposal.transition.proposals.single().let { it.selected && it.exception && it.targets == setOf(f.local) })
        assertFalse(state.managedSyncRequested)
        state.resolveIdentityReview(proposal, false)
        state.resolveIdentityReview(proposal, true)
        assertEquals(f.original, state.savedSourceSnapshots)
        assertEquals(f.ledger, state.ruleLedger)
        assertNull(state.sourceWorkflow.identityReview)
    }

    @Test fun staleSelectionOrSupersededPlanNeverCommits() {
        val state = f.state()
        f.read(state)
        val first = state.sourceWorkflow.identityReview!!
        f.read(state)
        val second = state.sourceWorkflow.identityReview!!
        state.resolveIdentityReview(first, true)
        assertSame(second, state.sourceWorkflow.identityReview)
        state.toggleSourceOccurrenceSelection(original.identity)
        state.resolveIdentityReview(second, true)
        assertEquals(f.original, state.savedSourceSnapshots)
        assertTrue(state.selectedSourceOccurrences.isEmpty())
    }

    @Test fun oldSelectionRuleChangeDetailsAndCleanupAnchorSurviveRestartAndSlotSwitch() {
        val state = f.state()
        f.read(state)
        state.resolveIdentityReview(state.sourceWorkflow.identityReview!!, true)
        assertEquals(mapOf(original.sourceUid to original.instanceKey), state.savedSourceSnapshots.singleAliases)
        assertEquals(setOf(SourceChangeKind.TIME), state.sourceChanges.changes.single().kinds)
        assertEquals(1, state.sourceSnapshotDifference!!.changedOccurrenceCount)
        assertEquals(setOf(original.identity), state.selectedSourceOccurrences)
        assertEquals(f.ledger, state.ruleLedger)
        assertFalse(state.managedSyncRequested)
        assertNull(state.managedSyncPreview)
        assertTrue(state.cleanupOccurrences.any { it.identity == original.identity })
        val next = f.state(state.savedSourceSnapshots, state.ruleLedger)
        next.restorePageMemory(state.persistedPageMemory)
        listOf(SourceSnapshotSlot.PREVIOUS, SourceSnapshotSlot.LATEST).forEach {
            next.selectSourceSnapshot(it)
            assertEquals(setOf(original.identity), next.selectedSourceOccurrences)
            next.prepareCalendarWrite()
            val candidate = next.currentDesiredEvents().single()
            assertEquals(f.mapping.identity, candidate.identity)
            assertTrue(candidate.legacySingle)
            assertEquals(AttendanceState.MUST_ATTEND, candidate.attendanceState)
            assertEquals(SyncChangeType.UPDATE, next.managedSyncPreview!!.targetChanges.getValue(f.local).single().type)
        }
        f.read(next)
        assertNull(next.sourceWorkflow.identityReview)
        assertTrue(next.sourceChanges.isEmpty)
        assertEquals(state.savedSourceSnapshots.singleAliases, next.savedSourceSnapshots.singleAliases)
        assertEquals(setOf(original.identity), next.selectedSourceOccurrences)
    }

    @Test fun aliasesOutliveBothSlotsWithoutReactivatingSelection() {
        val state = f.state()
        f.read(state)
        state.resolveIdentityReview(state.sourceWorkflow.identityReview!!, true)
        repeat(2) { f.read(state, "DTSTART:20260604T100000Z\nDTEND:20260604T110000Z") }
        val again = f.state(state.savedSourceSnapshots)
        f.read(again)
        assertNull(again.sourceWorkflow.identityReview)
        assertEquals(original.identity, again.currentSourceOccurrences.single().identity)
        assertTrue(again.selectedSourceOccurrences.isEmpty())
        assertFalse(again.managedSyncRequested)
    }

    @Test fun cancellationRemovesEligibilityButKeepsMappingForSeparateCleanup() {
        val state = f.state()
        f.read(state, IcalFixtures.single + "\nSTATUS:CANCELLED")
        state.resolveIdentityReview(state.sourceWorkflow.identityReview!!, true)
        assertTrue(state.selectedSourceOccurrences.isEmpty())
        assertEquals(1, state.managedCancelledMappedCount)
        assertTrue(state.currentSourceOccurrences.single().isCancelled)
        assertEquals(f.ledger, state.ruleLedger)
    }

    @Test fun unrelatedSameTitleOrTimeNeverRestoresAnotherUid() {
        val state = f.state()
        val item = original.copy(sourceUid = "other", instanceKey = SINGLE_KEY, kind = SourceInstanceKind.SINGLE)
        val token = state.sourceWorkflow.beginRead().token
        state.resolveSourcePreview(token, IcalReadOnlyImportResult.Success(
            SavedSourceSnapshot(Instant.EPOCH, 1, emptyMap(), listOf(item)).toPreview()))
        assertNull(state.sourceWorkflow.identityReview)
        assertTrue(state.savedSourceSnapshots.singleAliases.isEmpty())
        assertTrue(state.selectedSourceOccurrences.isEmpty())
    }

    @Test fun missingAmbiguousUnboundOrSeriesEvidenceCannotBeGuessed() {
        val another = original.copy(instanceKey = "2026-01-21T08:00:00Z")
        val bases = listOf(
            f.state(SavedSourceSnapshots()),
            f.state(f.original.copy(previous = SavedSourceSnapshot(Instant.EPOCH, 1, emptyMap(), listOf(another)))),
            f.state(f.original.copy(latest = SavedSourceSnapshot(Instant.EPOCH, 1, emptyMap(),
                listOf(original.copy(kind = SourceInstanceKind.SERIES))))),
            f.state(rules = f.ledger.copy(mappings = listOf(f.mapping.copy(calendarId = null)))),
            f.state(rules = f.ledger.copy(mappings = listOf(f.mapping, f.mapping.copy(target = OutputTarget.GOOGLE_CALENDAR,
                calendarId = "b", identity = f.mapping.identity.copy(instanceKey = SINGLE_KEY))))),
        )
        for (state in bases) {
            val before = state.savedSourceSnapshots
            f.read(state)
            assertTrue(state.sourceWorkflow.identityBlocked)
            assertNull(state.sourceWorkflow.identityReview)
            assertEquals(before, state.savedSourceSnapshots)
            state.prepareCalendarWrite()
            assertNull(state.managedSyncPreview)
            assertFalse(state.managedSyncRequested)
        }
    }

    @Test fun incompatibleRuleBackupAndSeriesReuseCannotUndoAlias() {
        val state = f.state()
        f.read(state)
        state.resolveIdentityReview(state.sourceWorkflow.identityReview!!, true)
        val alternate = SyncRule(original.sourceUid, instanceOverrides = mapOf(SINGLE_KEY to AttendanceState.MUST_ATTEND))
        state.previewRuleImport(RuleLedgerBackup(listOf(alternate), emptyList()))
        state.confirmRuleBackupImport()
        assertEquals(f.ledger, state.ruleLedger)
        f.read(state, IcalFixtures.series)
        assertTrue(state.sourceWorkflow.identityBlocked)
        assertEquals(original.identity, state.currentSourceOccurrences.single().identity)
    }

    @Test fun freshSingleKeepsTheSameSelectionAfterMoveAndAfterRestoration() {
        val state = f.state(SavedSourceSnapshots(), RuleLedger())
        f.read(state, IcalFixtures.single + "\nSUMMARY:Sample")
        state.selectAllSourceOccurrences()
        val selected = state.selectedSourceOccurrences.single()
        assertEquals(SINGLE_KEY, selected.instanceKey)
        val next = f.state(state.savedSourceSnapshots, RuleLedger())
        next.restorePageMemory(state.persistedPageMemory)
        f.read(next)
        assertEquals(setOf(selected), next.selectedSourceOccurrences)
        assertEquals(setOf(SourceChangeKind.TIME), next.sourceChanges.changes.single().kinds)
        assertNull(next.sourceWorkflow.identityReview)
        assertTrue(next.savedSourceSnapshots.singleAliases.isEmpty())
    }

    @Test fun changingWindowsAndOldSeriesSlotKeepTheOriginalOccurrence() {
        val oldPeriod = original.copy(title = "Before")
        val state = f.state(SavedSourceSnapshots(SavedSourceSnapshot(Instant.EPOCH, 1, emptyMap(), listOf(oldPeriod))))
        val rows = IcalFixtures.read(IcalFixtures.series, IcalFixtures.move, from = IcalFixtures.FEB).occurrences
        val preview = SavedSourceSnapshot(Instant.EPOCH, 1, emptyMap(), rows).toPreview()
        state.resolveSourcePreview(state.sourceWorkflow.beginRead().token, IcalReadOnlyImportResult.Success(preview))
        assertEquals(SourceInstanceKind.SERIES, state.currentSourceOccurrences.single().kind)
        assertNull(state.sourceWorkflow.identityReview)
        assertTrue(state.savedSourceSnapshots.singleAliases.isEmpty())
        assertEquals(1, state.sourceChanges.count(SourceChangeKind.TIME))
        for (slot in listOf(SourceSnapshotSlot.PREVIOUS, SourceSnapshotSlot.LATEST)) {
            state.selectSourceSnapshot(slot)
            assertEquals(setOf(original.identity), state.selectedSourceOccurrences)
            state.prepareCalendarWrite()
            val candidate = state.currentDesiredEvents().single()
            assertFalse(candidate.legacySingle)
            assertEquals(f.mapping.identity, candidate.identity)
            assertEquals(AttendanceState.MUST_ATTEND, candidate.attendanceState)
        }
    }
}
