/*
 * Aufgabe: Historiengrenzen direkt an UID- und Gruppenbefehlen nachweisen.
 * Ein-/Ausgabe: Synthetische Zeitpunkte und Regeln -> zugelassene bzw. abgewiesene Befehle.
 * Nebenwirkungen: Nur JUnit im lokalen Prozess.
 * Nicht zuständig: Oberfläche, echte Kalender oder Geräte.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class AttendanceHistoryTest {
    private val now = Instant.parse("2026-03-29T01:00:00Z")
    private val early = SourceCalendarOccurrence("a", "1", "Synthetic", now.minusSeconds(1), now.plusSeconds(600), false)
    private val late = early.copy(instanceKey = "2", startsAt = now.plusSeconds(1))
    private val gray = AttendanceState.STOP_ATTENDING
    private val green = AttendanceState.MUST_ATTEND
    private val history = AttendanceHistory(now, listOf(early, late))
    private val uid = setOf("a")
    private val group = SourceCourseGroupKey.fromTitle(early.title)

    @Test fun directCallsCannotBypassHistoryOrBackdateTheGroup() {
        val commands = listOf(
            RuleEditCommand.WholeCourse(uid, gray),
            RuleEditCommand.FromDate(uid, LocalDate.parse("2026-03-29"), gray),
            RuleEditCommand.FromOccurrence(mapOf("a" to now), gray),
        )
        for (command in commands) {
            assertThrows(IllegalArgumentException::class.java) {
                RuleLedgerEditor.apply(listOf(SyncRule("a")), command, history)
            }
            assertThrows(IllegalArgumentException::class.java) {
                GroupAttendanceRuleEditor.apply(emptyList(), setOf(early.title), command, mapOf(early.title to now), history)
            }
        }
        val safeUid = RuleEditCommand.FromOccurrence(mapOf("a" to late.startsAt), gray)
        assertThrows(IllegalArgumentException::class.java) {
            GroupAttendanceRuleEditor.apply(emptyList(), setOf(early.title), safeUid, mapOf(early.title to early.startsAt), history)
        }
    }

    @Test fun singleConfirmationIsBoundToOneKnownEligibleIdentity() {
        val command = RuleEditCommand.Instances(uid, setOf("1"), gray)
        assertFalse(history.allows(command))
        assertFalse(AttendanceHistory(now, listOf(early), late.identity).allows(command))
        assertFalse(AttendanceHistory(now, listOf(early.copy(isCancelled = true)), early.identity).allows(command))
        assertFalse(AttendanceHistory(now, listOf(early, late), early.identity).allows(command.copy(instanceKeys = setOf("1", "2"))))
        assertTrue(AttendanceHistory(now, listOf(early), early.identity).allows(command))
        assertTrue(history.allows(command.copy(instanceKeys = setOf("2"))))
        assertFalse(history.allows(command.copy(instanceKeys = setOf("absent"))))
    }

    @Test fun oldGrayRemainsGrayWhenCourseStandardChanges() {
        val old = SyncRule("a", defaultState = gray)
        val edited = RuleLedgerEditor.apply(listOf(old), RuleEditCommand.WholeCourse(uid, green), history).single()
        assertEquals(gray, SyncRuleResolver.resolve(edited, early, AttendanceHistory.zone))
        assertEquals(green, SyncRuleResolver.resolve(edited, late, AttendanceHistory.zone))
        assertEquals(gray, old.defaultState)
    }

    @Test fun groupCannotTurnAnEarlierGreenOccurrenceGrayAcrossSpringClockChange() {
        val timeline = GroupAttendanceRule(group, green, futureInstantOverrides = mapOf(now.minusSeconds(120) to gray))
        val rules = RuleLedger(groupRules = listOf(timeline))
        val effective = GroupAttendanceRuleResolver.materialize(rules, listOf(early, late), now).single()
        assertEquals(green, SyncRuleResolver.resolve(effective, early, AttendanceHistory.zone))
        assertEquals(gray, SyncRuleResolver.resolve(effective, late, AttendanceHistory.zone))
        assertEquals(timeline, rules.groupRules.single())
    }
}
