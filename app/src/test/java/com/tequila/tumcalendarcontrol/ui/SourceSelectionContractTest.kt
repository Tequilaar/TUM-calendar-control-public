/*
 * Aufgabe: Auswahlgrenzen vom gelesenen Datenstand bis zur Zielvorschau nachweisen.
 * Ein-/Ausgabe: Synthetische Termine und Regeln -> überprüfbare App-Zustände.
 * Nebenwirkungen: Nur lokale JUnit- und Robolectric-Tests.
 * Nicht zuständig: Echte Kalender, Konten, Netzwerke oder Geräte.
 */
package com.tequila.tumcalendarcontrol.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tequila.tumcalendarcontrol.domain.*
import com.tequila.tumcalendarcontrol.sync.*
import java.time.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SourceSelectionContractTest {
    private val now = Instant.parse("2026-03-01T10:00:00Z")
    private fun item(index: Int): SourceCalendarOccurrence {
        val at = now.plusSeconds(index * 86400L)
        return SourceCalendarOccurrence("uid-${index % 7}", "instance-$index", "Synthetic ${index % 7}",
            at, at.plusSeconds(3600), false)
    }
    private fun snapshot(items: List<SourceCalendarOccurrence>) = SavedSourceSnapshot(now, items.size, emptyMap(), items)
    private fun state(items: List<SourceCalendarOccurrence>, ledger: RuleLedger = RuleLedger()) = CalendarControlState(
        initialSourceSnapshots = SavedSourceSnapshots(snapshot(items)),
        initialRuleLedger = ledger,
        initialSyncDestinations = SyncDestinations(localCalendarEnabled = true),
        attendanceClock = Clock.fixed(now.minusSeconds(1), ZoneOffset.UTC),
    )

    private fun CalendarControlState.assertNoDispatch() {
        assertFalse(managedSyncRequested)
        assertFalse(managedRollbackRequested)
        assertFalse(managedSyncInProgress)
        assertFalse(localCalendarPermissionRequestPending)
        assertFalse(googleAuthorizationRequested)
        assertFalse(googleConnectionCheckRequested)
        assertFalse(sourceReadRequested)
        assertTrue(cleanupCatalogReadTargets.isEmpty())
        assertNull(outputWorkflow.confirmed)
    }

    @Test fun all133SurviveSaveFilterRestartAndDateDraftUntilSuccessfulReadOf28() {
        val all = (0 until 133).map(::item)
        val state = state(all)
        state.selectAllSourceOccurrences()
        state.openSourceAttendanceEditor()
        state.pendingSourceAttendance = AttendanceState.MUST_ATTEND
        assertEquals(133, state.sourceAttendanceAffectedCount)
        state.confirmSourceAttendance()
        assertEquals(133, state.selectedSourceOccurrences.size)
        assertTrue(state.courses.all { it.attendance == AttendanceState.MUST_ATTEND })
        state.assertNoDispatch()

        // Unabhängige Roundtrips von Auswahl, Regelbestand und gespeicherten Terminen.
        val memory = PageMemoryPreferences(ApplicationProvider.getApplicationContext<Context>())
        memory.save(state.persistedPageMemory)
        val restored = state(SourceSnapshotCodec.decode(SourceSnapshotCodec.encode(state.savedSourceSnapshots)).active!!.occurrences,
            RuleLedgerCodec.decode(RuleLedgerCodec.encode(state.ruleLedger)))
        restored.restorePageMemory(memory.load())
        assertNotNull(restored.sourceWorkflow.selectionNotice)
        restored.updateSourceBrowserQuery("unmatched")
        restored.updateSourceBrowserFilter(SourceCourseFilter.SELECTED)
        assertTrue(restored.saveSourceOutputRange("2026-03-01", "2026-03-28").isEmpty())
        restored.continueWithSavedCourses()
        assertEquals(133, restored.sourcePreview!!.manageableOccurrenceCount)
        restored.prepareCalendarWrite()
        assertEquals(133, restored.currentDesiredEvents().size)
        restored.assertNoDispatch()

        // Das Testdouble liefert eine fehlgeschlagene, eine überholte und schließlich die gültige Lesung.
        val error = restored.sourceWorkflow.beginRead()
        restored.resolveSourcePreview(error.token, IcalReadOnlyImportResult.Failure("Synthetic"))
        assertEquals(133, restored.selectedSourceOccurrences.size)
        val success = IcalReadOnlyImportResult.Success(snapshot(all.take(28)).toPreview())
        val request = restored.sourceWorkflow.beginRead()
        restored.resolveSourcePreview(error.token, success)
        assertEquals(133, restored.selectedSourceOccurrences.size)
        restored.resolveSourcePreview(request.token, success)
        assertEquals(all.take(28).map { it.identity }.toSet(), restored.selectedSourceOccurrences)
        assertEquals(105, restored.sourceWorkflow.lastSelectionRemovedCount)
        assertEquals(28, restored.currentSourceOccurrences.size)
        assertNull(restored.managedSyncPreview)
        assertTrue(restored.currentDesiredEvents().isEmpty())
        restored.prepareCalendarWrite()
        assertEquals(28, restored.currentDesiredEvents().size)
        restored.selectSourceSnapshot(SourceSnapshotSlot.PREVIOUS)
        assertEquals(133, restored.currentSourceOccurrences.size)
        assertEquals(28, restored.selectedSourceOccurrences.size)
        assertNotNull(restored.sourceWorkflow.selectionNotice)
        assertNull(restored.managedSyncPreview)
        restored.assertNoDispatch()
    }

    @Test fun restoreAndSwitchRejectCancelledMissingAndNewIdentities() {
        val first = item(1)
        val cancelled = item(2).copy(isCancelled = true)
        val absent = item(3)
        val keys = setOf(first.identity, cancelled.identity, absent.identity)
        val state = state(listOf(first, cancelled, item(4)))
        state.selectAllSourceOccurrences()
        state.prepareCalendarWrite()
        state.restorePageMemory(PageMemory(selection = keys, cleanupMode = "COURSES",
            cleanupCourses = setOf(first.sourceUid), cleanupTargets = setOf("LOCAL_CALENDAR", "GOOGLE_CALENDAR")))
        assertNull(state.managedSyncPreview)
        assertEquals(setOf(first.identity), state.selectedSourceOccurrences)
        assertEquals(2, state.sourceWorkflow.lastSelectionRemovedCount)
        state.includeSourceOccurrences(keys)
        state.toggleSourceOccurrenceSelection(cancelled.identity)
        state.toggleSourceOccurrenceSelection(absent.identity)
        assertEquals(setOf(first.identity), state.selectedSourceOccurrences)
        val read = state.sourceWorkflow.beginRead()
        state.resolveSourcePreview(read.token, IcalReadOnlyImportResult.Success(snapshot(listOf(
            first.copy(instanceKey = "replacement"), cancelled.copy(isCancelled = false), absent,
        )).toPreview()))
        assertTrue(state.selectedSourceOccurrences.isEmpty())
        state.assertNoDispatch()
    }

    @Test fun ruleAnchorsDoNotReplaceOrExpandWriteSelection() {
        val a = item(1)
        val b = item(2).copy(title = a.title)
        val c = item(3)
        val state = state(listOf(a, b, c))
        state.includeSourceOccurrences(setOf(c.identity))
        state.openSourceAttendanceEditor(setOf(a.identity))
        state.pendingSourceAttendance = AttendanceState.MUST_ATTEND
        assertEquals(2, state.sourceAttendanceAffectedCount)
        state.confirmSourceAttendance()
        assertEquals(2, state.courses.count { it.attendance == AttendanceState.MUST_ATTEND })
        assertEquals(setOf(c.identity), state.selectedSourceOccurrences)
        state.prepareCalendarWrite()
        assertEquals(c.sourceUid, state.currentDesiredEvents().single().identity.sourceUid)
        state.assertNoDispatch()
    }

    @Test fun individualPreviewAndApplyIgnoreAbandonedUnifiedDraftAndOtherCourses() {
        val a = item(1)
        val b = item(2)
        val state = state(listOf(a, b))
        state.selectAllSourceOccurrences()
        state.openSourceAttendanceEditor()
        state.pendingSourceAttendance = AttendanceState.STOP_ATTENDING
        state.individualAttendanceMode = true
        assertEquals(0, state.sourceAttendanceAffectedCount)
        val group = state.individualAttendanceGroups.first { a.identity in it.selection }
        state.individualAttendanceDrafts = state.individualAttendanceDrafts +
            (group.key to IndividualAttendanceDraft(AttendanceState.MUST_ATTEND))
        assertEquals(1, state.sourceAttendanceAffectedCount)
        state.confirmSourceAttendance()
        assertEquals(a.sourceUid, state.ruleLedger.rules.single().sourceUid)
        assertEquals(AttendanceState.CHOOSE_TO_ATTEND, state.sourceAttendanceFor(b.sourceUid))
        assertEquals(setOf(a.identity, b.identity), state.selectedSourceOccurrences)
        state.assertNoDispatch()
    }

    @Test fun previewExcludesProtectedSingleAndIndependentCourseRule() {
        val first = item(1)
        val second = item(8)
        val other = item(2).copy(title = first.title)
        val ledger = RuleLedger(rules = listOf(
            SyncRule(first.sourceUid, instanceOverrides = mapOf(second.instanceKey to AttendanceState.CHOOSE_TO_ATTEND)),
            SyncRule(other.sourceUid),
        ))
        val state = state(listOf(first, second, other), ledger)
        state.openSourceAttendanceEditor(setOf(first.identity))
        state.pendingSourceAttendance = AttendanceState.MUST_ATTEND
        assertEquals(1, state.sourceAttendanceAffectedCount)
        state.confirmSourceAttendance()
        assertEquals(1, state.courses.count { it.attendance == AttendanceState.MUST_ATTEND })
        assertTrue(state.selectedSourceOccurrences.isEmpty())
    }

    @Test fun sameTimeSameKeyDifferentUidsAndManualItemCountOncePerTarget() {
        val a = item(0)
        val b = a.copy(sourceUid = "independent")
        val c = a.copy(instanceKey = "extra", startsAt = now.plusSeconds(600))
        val manual = ManualScheduleItem("one", "Synthetic manual", now, now.plusSeconds(3600), AttendanceState.MUST_ATTEND)
        val state = state(listOf(a, b, c), RuleLedger(manualEvents = listOf(manual)))
        state.selectAllSourceOccurrences()
        state.prepareCalendarWrite()
        assertEquals(SourceSelectionCounts(2, 3, 1, 4, 4), state.outputCounts())
        state.toggleCurrentWriteTarget(OutputTarget.GOOGLE_CALENDAR)
        assertEquals(SourceSelectionCounts(2, 3, 1, 8, 8), state.outputCounts())
        val preview = state.managedSyncPreview!!
        assertEquals(4, preview.desiredEventCount)
        val rows = preview.targetChanges.getValue(OutputTarget.LOCAL_CALENDAR)
        state.managedSyncPreview = preview.copy(targetChanges = preview.targetChanges +
            (OutputTarget.LOCAL_CALENDAR to rows.map { it.copy(type = SyncChangeType.KEEP) }))
        assertEquals(SourceSelectionCounts(2, 3, 1, 8, 4), state.outputCounts())
        state.managedSyncPreview = preview.copy(recoveryTargets = setOf(OutputTarget.GOOGLE_CALENDAR))
        assertNull(state.outputCounts().targetRecords)
        assertNull(state.outputCounts().expectedChanges)
        state.assertNoDispatch()
    }
}
