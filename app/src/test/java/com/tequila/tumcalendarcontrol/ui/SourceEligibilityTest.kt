/*
 * Aufgabe: Quellzulassung und gleichartige Regelauflösung über alle Ansichten prüfen.
 * Ein-/Ausgabe: Synthetische Termine und Regeln -> überprüfbare App-Zustände.
 * Nebenwirkungen: Nur lokale JUnit- und Robolectric-Tests.
 * Nicht zuständig: Echte Kalender, Konten, Netzwerke oder Geräte.
 */
package com.tequila.tumcalendarcontrol.ui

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
class SourceEligibilityTest {
    private val t = Instant.parse("2026-10-10T08:00:00Z")
    private val first = SourceCalendarOccurrence("a", "1", "Synthetic", t, t.plusSeconds(3600), false)
    private fun state(ledger: RuleLedger, vararg items: SourceCalendarOccurrence) = CalendarControlState(
        initialCourses = emptyList(),
        initialRuleLedger = ledger,
        initialSyncDestinations = SyncDestinations(localCalendarEnabled = true),
        initialSourceSnapshots = SavedSourceSnapshots(SavedSourceSnapshot(t, items.size, emptyMap(), items.toList())),
    )

    @Test fun activeUnknownIsBlueAndRequiresSelectionWhileCancellationStaysInRawSnapshot() {
        val cancelled = first.copy(sourceUid = "b", isCancelled = true)
        val state = state(RuleLedger(), first, cancelled)
        val preview = SavedSourceSnapshot(t, 2, emptyMap(), listOf(first, cancelled)).toPreview()
        assertEquals(2, preview.occurrences.size)
        assertEquals(1, preview.manageableOccurrenceCount)
        assertEquals("a", preview.courses.single().sourceUid)
        assertEquals(TumEventStatus.UNKNOWN, state.displayedCourses.single().sourceStatus)
        assertEquals(AttendanceState.CHOOSE_TO_ATTEND, state.displayedCourses.single().attendance)
        assertTrue(state.selectedSourceOccurrences.isEmpty())
        assertTrue(state.currentDesiredEvents().isEmpty())
        state.selectAllSourceOccurrences()
        state.prepareCalendarWrite()
        assertEquals("a", state.currentDesiredEvents().single().identity.sourceUid)
        assertEquals(AttendanceState.CHOOSE_TO_ATTEND, state.currentDesiredEvents().single().attendanceState)
        assertFalse(state.managedSyncInProgress)
    }

    @Test fun emptyImportRemovesOldGreenFromFavoriteDetailSearchAndCandidateButKeepsPresentation() {
        val state = state(RuleLedger(rules = listOf(SyncRule("a", false, AttendanceState.MUST_ATTEND))), first)
        assertTrue(state.openCourse(first.sourceUid))
        state.toggleFavorite("a")
        state.updateSelectedCourseOverride(CourseLocalOverride(title = "Edited"))
        state.selectAllSourceOccurrences()
        state.prepareCalendarWrite()
        assertEquals(AttendanceState.MUST_ATTEND, state.currentDesiredEvents().single().attendanceState)
        state.previewRuleImport(RuleLedger().portableRules())
        state.confirmRuleBackupImport()
        assertEquals("Edited", state.selectedCourse.displayTitle)
        val blue = AttendanceState.CHOOSE_TO_ATTEND
        assertEquals(blue, state.displayedCourses.single().attendance)
        assertEquals(blue, state.favoriteCourses.single().attendance)
        assertEquals(blue, state.searchedCourses.single().attendance)
        assertEquals(blue, state.selectedCourse.attendance)
        state.prepareCalendarWrite()
        assertEquals(blue, state.currentDesiredEvents().single().attendanceState)
        assertFalse(state.managedSyncInProgress)
    }

    @Test fun legacyFlagsRoundTripWithoutChangingPriorityOrGrantingSelection() {
        val green = AttendanceState.MUST_ATTEND
        val blue = AttendanceState.CHOOSE_TO_ATTEND
        val explicit = SyncRule("a", true, blue,
            futureStateOverrides = mapOf(LocalDate.parse("2026-10-10") to green),
            futureInstantOverrides = mapOf(t.plusSeconds(600) to blue),
            instanceOverrides = mapOf("3" to green))
        val group = GroupAttendanceRule(SourceCourseGroupKey.fromTitle("  SYNTHETIC "), green)
        val ledger = RuleLedger(rules = listOf(explicit, SyncRule("b")), groupRules = listOf(group))
        assertEquals(ledger, RuleLedgerCodec.decode(RuleLedgerCodec.encode(ledger)))
        val items = listOf(first, first.copy(instanceKey = "2", startsAt = t.plusSeconds(600)),
            first.copy(instanceKey = "3", startsAt = t.plusSeconds(900)), first.copy(sourceUid = "b"),
            first.copy(sourceUid = "c"), first.copy(sourceUid = "d", title = "Synthetic lab"))
        val state = state(ledger, *items.toTypedArray())
        assertTrue(state.selectedSourceOccurrences.isEmpty())
        val expected = listOf(green, blue, green, blue, green, blue)
        state.selectAllSourceOccurrences()
        state.prepareCalendarWrite()
        items.zip(expected).forEach { (item, color) ->
            val course = state.courses.single { it.id == item.sourceUid && it.instanceKey == item.instanceKey }
            assertTrue(state.openCourse(course.browseKey))
            assertEquals(color, state.selectedCourse.attendance)
            assertEquals(color, state.currentDesiredEvents().single {
                it.identity == ManagedEventIdentity(item.sourceUid, item.instanceKey)
            }.attendanceState)
        }
    }
}
