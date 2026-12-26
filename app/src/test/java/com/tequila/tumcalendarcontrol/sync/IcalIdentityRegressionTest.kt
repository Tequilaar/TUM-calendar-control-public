/*
 * Aufgabe: Unveränderliche Kennungen, Auswahl, Einzelausnahme und wiederholte Ausgabe prüfen.
 * Ein-/Ausgabe: Synthetische Eingaben -> geprüfte Ergebnisse.
 * Nebenwirkungen: Nur lokaler Testprozess.
 * Nicht zuständig: Private Quellen, echte Kalender und Geräte.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import com.tequila.tumcalendarcontrol.sync.IcalFixtures.read
import com.tequila.tumcalendarcontrol.sync.IcalFixtures.single
import org.junit.Assert.*
import org.junit.Test

class IcalIdentityRegressionTest {
    private val later = "DTSTART:20260204T100000Z\nDTEND:20260204T110000Z"

    @Test fun fixedKeysAndPlatformMarkers() {
        assertEquals("ce8e9a1e2295678a2146598044e2591c745868d55962494424787434e2fbcf33",
            ManagedEventIdentity("fixed-course", "2026-09-21T08:00:00Z").opaqueKey())
        assertEquals("425577cb9d475f0fe7ece2bdf7647fe0d5c0626b69fb6aae8a02c359909e4018",
            ManagedEventIdentity("fixed-course", "single:v1").opaqueKey())
        assertEquals("2f4b6cdf614252193bf5ba9cedcf4dbff5224694ced04fda1abf4a94186a9d2b",
            ManagedEventIdentity("manual:seven", "seven").opaqueKey())
    }

    @Test fun oneEventAndDuplicatedSource() {
        val one = read(single, single).occurrences.single()
        assertEquals(SourceOccurrenceIdentity("fixed-course", "single:v1"), one.identity)
        assertEquals(IcalFixtures.KEY, one.startsAt.toString())
        assertEquals("2026-01-28T09:00:00Z", one.endsAt.toString())
        assertTrue(one.isEligible)
    }

    @Test fun movedStandaloneKeepsSelectionAndRuleAndUpdatesOnce() {
        val a = read(single).occurrences.single()
        val b = read(later).occurrences.single()
        assertEquals(a.identity, b.identity)
        assertEquals(setOf(SourceChangeKind.TIME), SourceChangeSummary.between(listOf(a), listOf(b)).changes.single().kinds)
        val rule = SyncRule(a.sourceUid, instanceOverrides = mapOf(a.instanceKey to AttendanceState.MUST_ATTEND))
        fun desired(item: SourceCalendarOccurrence) = SyncCandidateFactory().build(listOf(item), setOf(a.identity), listOf(rule), emptyList()).single()
        val old = desired(a)
        val new = desired(b)
        assertEquals(AttendanceState.MUST_ATTEND, new.attendanceState)
        val planner = SyncDiffPlanner()
        fun plan(existing: DesiredCalendarEvent) = planner.plan(listOf(new),
            listOf(ManagedEventMapping(existing.identity, "row", planner.run { existing.fingerprint() }))).single()
        assertEquals(SyncChange(SyncChangeType.UPDATE, new.identity, "row"), plan(old))
        assertEquals(SyncChangeType.KEEP, plan(new).type)
    }

    @Test fun twoUnmarkedEventsWithOneUidAreRejectedEvenOutsideTheWindow() {
        assertThrows(IllegalArgumentException::class.java) { read(single, later, until = IcalFixtures.FEB) }
        assertThrows(IllegalArgumentException::class.java) { read(single, single + "\nSUMMARY:alternate") }
    }

    @Test fun manualNamespaceCannotBeClaimedByASource() {
        val input = IcalFixtures.calendar(single).replace("fixed-course", "manual:seven")
        assertThrows(IllegalArgumentException::class.java) {
            IcalSourceParser().parse(input, java.time.Instant.parse(IcalFixtures.JAN), java.time.Instant.parse(IcalFixtures.FEB))
        }
    }

    @Test fun oldSourceCannotShadowAnInternalManualIdentity() {
        val manual = com.tequila.tumcalendarcontrol.sync.ManualScheduleItem(
            "seven", "Campus", java.time.Instant.EPOCH, java.time.Instant.EPOCH.plusSeconds(60), AttendanceState.MUST_ATTEND,
        )
        val old = SourceCalendarOccurrence("manual:seven", "seven", "Other", manual.startsAt, manual.endsAt, false)
        val candidate = SyncCandidateFactory().build(listOf(old), setOf(old.identity), emptyList(), listOf(manual)).single()
        assertEquals(ManagedEventIdentity("manual:seven", "seven"), candidate.identity)
        assertEquals(manual.title, candidate.title)
    }
}
