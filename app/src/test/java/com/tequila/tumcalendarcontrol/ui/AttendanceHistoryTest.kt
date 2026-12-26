/*
 * Aufgabe: Zeitgrenzen, Bestätigung und Wiederherstellung der grauen Teilnahme testen.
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
class AttendanceHistoryTest {
    private val now = Instant.parse("2026-10-25T01:00:00Z")
    private val gray = AttendanceState.STOP_ATTENDING
    private val green = AttendanceState.MUST_ATTEND
    private val blue = AttendanceState.CHOOSE_TO_ATTEND
    private val past = item("a", "summer", -1800)
    private val atStart = item("a", "at", 0)
    private val next = item("a", "winter", 1800)
    private val tomorrow = item("a", "next", 86400)
    private val items = listOf(past, atStart, next, tomorrow)
    private fun item(uid: String, key: String, offset: Long) =
        SourceCalendarOccurrence(uid, key, "Synthetic VO", now.plusSeconds(offset), now.plusSeconds(offset + 3600), false)
    private fun state(
        rows: List<SourceCalendarOccurrence> = items,
        ledger: RuleLedger = RuleLedger(),
        clock: Instant = now,
    ) = CalendarControlState(
        initialCourses = emptyList(),
        initialSourceSnapshots = SavedSourceSnapshots(SavedSourceSnapshot(now, rows.size, emptyMap(), rows)),
        initialRuleLedger = ledger,
        initialSyncDestinations = SyncDestinations(localCalendarEnabled = true),
        attendanceClock = Clock.fixed(clock, ZoneOffset.UTC),
    )

    private fun CalendarControlState.edit(scope: AttendanceEditScope, vararg anchors: SourceCalendarOccurrence) {
        openSourceAttendanceEditor(anchors.map { it.identity }.toSet())
        pendingSourceAttendance = gray
        pendingSourceAttendanceScope = scope
    }

    @Test fun wholeCourseAndMixedHistoricalSinglesAreRejectedAtomically() {
        val state = state()
        state.edit(AttendanceEditScope.ALL_OCCURRENCES, next)
        state.confirmSourceAttendance()
        assertTrue(state.ruleLedger.rules.isEmpty())
        assertTrue(state.ruleLedger.groupRules.isEmpty())
        state.edit(AttendanceEditScope.ONLY_THIS_OCCURRENCE, next, atStart)
        state.pendingSourceFavoriteAction = SourceFavoriteAction.ADD
        state.confirmSourceAttendance()
        assertTrue(state.favoriteCourses.isEmpty())
        assertNull(state.historyConfirmation)
        assertTrue(state.ruleLedger.rules.isEmpty())
        assertFalse(state.managedSyncRequested)
    }

    @Test fun sameBerlinWallTimeBeforeAndAfterClockChangeUsesRealStartAndSurvivesReload() {
        assertEquals(past.startsAt.atZone(AttendanceHistory.zone).toLocalDateTime(),
            next.startsAt.atZone(AttendanceHistory.zone).toLocalDateTime())
        val state = state()
        state.edit(AttendanceEditScope.SPECIFIED_AND_FUTURE, past)
        state.pendingSourceEffectiveDate = "2026-10-25"
        assertEquals(2, state.sourceAttendanceAffectedCount)
        state.confirmSourceAttendance()
        val saved = RuleLedgerCodec.decode(RuleLedgerCodec.encode(state.ruleLedger))
        assertTrue(saved.rules.single().instanceOverrides.isEmpty())
        assertTrue(saved.groupRules.single().futureInstantOverrides.keys.single() > now)
        val restored = state(ledger = saved, clock = now.plusSeconds(172800))
        assertEquals(listOf(blue, blue, gray, gray), restored.courses.map { it.attendance })
        restored.selectAllSourceOccurrences()
        restored.prepareCalendarWrite()
        assertEquals(listOf(blue, blue, gray, gray), restored.currentDesiredEvents().map { it.attendanceState })
        assertFalse(restored.managedSyncRequested)
    }

    @Test fun nextBerlinDateStartsAtMidnightAndNeverCrossesTheEarlierDay() {
        val boundary = Instant.parse("2026-10-25T23:00:00Z")
        val rows = listOf(next.copy(startsAt = boundary.minusSeconds(1), endsAt = boundary.plusSeconds(3600)),
            tomorrow.copy(startsAt = boundary, endsAt = boundary.plusSeconds(3600)))
        val state = state(rows)
        state.edit(AttendanceEditScope.SPECIFIED_AND_FUTURE, rows.first())
        state.pendingSourceEffectiveDate = "2026-10-26"
        state.confirmSourceAttendance()
        assertEquals(listOf(blue, gray), state.courses.map { it.attendance })
    }

    @Test fun pastAnchorSkipsHistoryAndOtherExplicitUidAndOnlyExactGroupInherits() {
        val other = next.copy(sourceUid = "independent")
        val state = state(items + other, RuleLedger(rules = listOf(SyncRule(other.sourceUid, false, green))))
        state.edit(AttendanceEditScope.CURRENT_AND_FUTURE, past)
        state.confirmSourceAttendance()
        val new = listOf(past.copy(sourceUid = "new"), next.copy(sourceUid = "new"),
            next.copy(sourceUid = "different", title = "Synthetic UE"))
        val updated = state(items + other + new, state.ruleLedger)
        assertEquals(listOf(blue, blue, gray, gray), updated.courses.filter { it.id == "a" }.map { it.attendance })
        assertEquals(green, updated.sourceAttendanceFor("independent"))
        assertEquals(listOf(blue, gray), updated.courses.filter { it.id == "new" }.map { it.attendance })
        assertEquals(blue, updated.sourceAttendanceFor("different"))
    }

    @Test fun onlyExplicitPastSingleCanBeConfirmedAndCannotBeReplayed() {
        val state = state()
        state.edit(AttendanceEditScope.ONLY_THIS_OCCURRENCE, atStart)
        state.confirmSourceAttendance()
        val old = requireNotNull(state.historyConfirmation)
        assertTrue(state.ruleLedger.rules.isEmpty())
        state.pendingSourceAttendanceScope = AttendanceEditScope.CURRENT_AND_FUTURE
        state.confirmHistory(old)
        assertTrue(state.ruleLedger.rules.isEmpty())
        state.edit(AttendanceEditScope.ONLY_THIS_OCCURRENCE, past)
        state.confirmSourceAttendance()
        val live = requireNotNull(state.historyConfirmation)
        state.confirmHistory(old)
        assertTrue(state.ruleLedger.rules.isEmpty())
        state.confirmHistory(live)
        assertEquals(mapOf("summer" to gray), state.ruleLedger.rules.single().instanceOverrides)
        assertTrue(state.ruleLedger.groupRules.isEmpty())
        assertTrue(state.selectedSourceOccurrences.isEmpty())
        assertEquals(listOf(gray, blue, blue, blue), state.courses.map { it.attendance })
        state.confirmHistory(live)
        assertNull(state.historyConfirmation)
        assertFalse(state.managedSyncRequested)
    }

    @Test fun individualModeCannotBypassHistoryBySplittingTheBatch() {
        val later = next.copy(sourceUid = "b", title = "Other")
        val state = state(listOf(later, past))
        state.openSourceAttendanceEditor(setOf(later.identity, past.identity))
        state.individualAttendanceMode = true
        state.pendingSourceAttendanceScope = AttendanceEditScope.ONLY_THIS_OCCURRENCE
        state.individualAttendanceDrafts = state.individualAttendanceGroups.associate {
            it.key to IndividualAttendanceDraft(if (it.title == "Other") green else gray, SourceFavoriteAction.ADD)
        }
        state.confirmSourceAttendance()
        assertEquals(RuleLedger(), state.ruleLedger)
        assertTrue(state.favoriteCourses.isEmpty())
        assertNull(state.historyConfirmation)
    }

    @Test fun conflictingTargetHistoryNeverUsesMappingOrderAndBlocksOnlyAffectedSelection() {
        val key = ManagedEventIdentity(past.sourceUid, past.instanceKey)
        val event = DesiredCalendarEvent(key, past.title, past.startsAt, past.endsAt, gray)
        val local = StoredEventMapping(OutputTarget.LOCAL_CALENDAR, key, "local", "l", "cal-l", event)
        val remote = StoredEventMapping(OutputTarget.GOOGLE_CALENDAR, key, "other", "g", "cal-g",
            event.copy(attendanceState = green))
        val group = GroupAttendanceRule(SourceCourseGroupKey.fromTitle(past.title),
            futureInstantOverrides = mapOf(past.startsAt to gray))
        for (pair in listOf(listOf(local, remote), listOf(remote, local))) {
            val state = state(ledger = RuleLedger(mappings = pair, groupRules = listOf(group)))
            assertEquals(blue, state.courses.first().attendance)
            state.includeSourceOccurrences(setOf(next.identity))
            state.prepareCalendarWrite()
            assertNotNull(state.managedSyncPreview)
            state.includeSourceOccurrences(setOf(past.identity))
            state.prepareCalendarWrite()
            assertEquals(listOf(past), state.sourceWorkflow.selectedConflicts(state.ruleLedger))
            assertNull(state.managedSyncPreview)
            assertTrue(state.currentDesiredEvents().isEmpty())
            state.requestManagedSyncExecution()
            assertFalse(state.managedSyncRequested)
            state.openSourceAttendanceEditor(setOf(next.identity))
            state.pendingSourceAttendanceScope = AttendanceEditScope.ONLY_THIS_OCCURRENCE
            state.pendingSourceAttendance = green
            state.confirmSourceAttendance()
            state.prepareCalendarWrite()
            assertNull(state.managedSyncPreview)
            assertEquals(blue, state.courses.first().attendance)
            state.openSourceAttendanceEditor(setOf(past.identity))
            state.pendingSourceAttendanceScope = AttendanceEditScope.ONLY_THIS_OCCURRENCE
            state.pendingSourceAttendance = green
            state.confirmSourceAttendance()
            state.prepareCalendarWrite()
            assertNotNull(state.managedSyncPreview)
            assertEquals(green, state.currentDesiredEvents().single { it.identity == key }.attendanceState)
            assertEquals(pair, state.ruleLedger.mappings)
        }
        val both = listOf(local, remote.copy(writtenEvent = event))
        val same = state(ledger = RuleLedger(mappings = both, groupRules = listOf(group)))
        assertEquals(gray, same.courses.first().attendance)
    }

    @Test fun importRetainsExistingHistoricalGrayAndRejectsRetrospectiveRules() {
        val old = RuleLedger(rules = listOf(SyncRule("a", instanceOverrides = mapOf("summer" to gray))))
        val state = state(ledger = old)
        for (replacement in listOf(RuleLedger(), RuleLedger(rules = listOf(SyncRule("a", false, gray))),
            old.copy(groupRules = listOf(GroupAttendanceRule(SourceCourseGroupKey.fromTitle("Synthetic VO"), gray))),
            old.copy(rules = listOf(old.rules.single().copy(instanceOverrides = mapOf("summer" to gray, "at" to gray)))))) {
            state.previewRuleImport(replacement.portableRules())
            state.confirmRuleBackupImport()
            assertEquals(old, state.ruleLedger)
            assertNull(state.pendingRuleBackup)
        }
        val safe = old.copy(rules = listOf(old.rules.single().copy(instanceOverrides = mapOf("summer" to gray, "winter" to gray))))
        state.previewRuleImport(safe.portableRules())
        state.confirmRuleBackupImport()
        assertEquals(safe, state.ruleLedger)
        assertEquals(listOf(gray, blue, gray, blue), state.courses.map { it.attendance })
        assertFalse(state.managedSyncRequested)
    }
}
