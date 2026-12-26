/*
 * Aufgabe: Zeitfenster, Sommerzeit und Ausnahmen an festen UTC-Grenzen prüfen.
 * Ein-/Ausgabe: Synthetische Eingaben -> geprüfte Ergebnisse.
 * Nebenwirkungen: Nur lokaler Testprozess.
 * Nicht zuständig: Private Quellen, echte Kalender und Geräte.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.sync.IcalFixtures.FEB
import com.tequila.tumcalendarcontrol.sync.IcalFixtures.KEY
import com.tequila.tumcalendarcontrol.sync.IcalFixtures.cancel
import com.tequila.tumcalendarcontrol.sync.IcalFixtures.move
import com.tequila.tumcalendarcontrol.sync.IcalFixtures.read
import com.tequila.tumcalendarcontrol.sync.IcalFixtures.series
import com.tequila.tumcalendarcontrol.sync.IcalFixtures.single
import org.junit.Assert.*
import org.junit.Test

class IcalRecurrenceRegressionTest {
    private val first = "2026-01-21T08:00:00Z"

    @Test fun recurrenceUnionAndExclusion() {
        val events = read(series + "\nRDATE:20260129T080000Z\nEXDATE:20260128T080000Z").occurrences
        assertEquals(listOf(first, "2026-01-29T08:00:00Z"), events.map { it.instanceKey })
        assertTrue(events.all { it.startsAt.toString() == it.instanceKey && !it.isCancelled })
    }

    @Test fun extraDateAloneMakesASeries() {
        val items = read(single + "\nRDATE:20260129T080000Z").occurrences
        assertEquals(listOf(KEY, "2026-01-29T08:00:00Z"), items.map { it.instanceKey })
    }

    @Test fun movedOutMustNotLeaveOriginal() {
        val january = read(series, move, until = FEB)
        assertEquals(listOf(first), january.occurrences.map { it.instanceKey })
        assertTrue(january.skipped.isEmpty())
    }

    @Test fun movedInAndFullRangeUseTheSameOriginalKey() {
        val feb = read(move, series, from = FEB)
        val all = read(series, move).occurrences
        assertEquals(listOf(first, KEY), all.map { it.instanceKey })
        assertEquals(all.last(), feb.occurrences.single())
        assertEquals("2026-02-04T10:00:00Z", all.last().startsAt.toString())
        assertEquals("2026-02-04T11:00:00Z", all.last().endsAt.toString())
        assertTrue(feb.skipped.isEmpty())
    }

    @Test fun reverseDirectionAlsoSuppressesOriginal() {
        val master = series.replace("20260121", "20260128")
        val earlier = "RECURRENCE-ID:20260204T080000Z\nDTSTART:20260129T100000Z\nDTEND:20260129T110000Z"
        val jan = read(master, earlier, until = FEB).occurrences
        assertEquals(listOf(KEY, "2026-02-04T08:00:00Z"), jan.map { it.instanceKey })
        assertEquals("2026-01-29T10:00:00Z", jan.last().startsAt.toString())
        assertTrue(read(master, earlier, from = FEB).occurrences.isEmpty())
    }

    @Test fun cancellationWithoutStartSuppressesMaster() {
        val rows = read(cancel, series).occurrences
        assertEquals(listOf(first), rows.filter { it.isEligible }.map { it.instanceKey })
        assertEquals(KEY, rows.single { it.isCancelled }.instanceKey)
        assertEquals("2026-01-28T09:00:00Z", rows.last().endsAt.toString())
    }

    @Test fun cancelledOutsideTheWindowAndWholeSeriesCannotBeRevived() {
        val one = read(series, move + "\nSTATUS:CANCELLED", until = FEB).occurrences
        assertEquals(listOf(first), one.filter { it.isEligible }.map { it.instanceKey })
        val all = read(series + "\nSTATUS:CANCELLED", move).occurrences
        assertEquals(listOf(first, KEY), all.map { it.instanceKey })
        assertTrue(all.all { it.isCancelled })
        assertTrue(read("STATUS:CANCELLED", move).occurrences.none { it.isEligible })
    }

    @Test fun brokenOverrideCannotSilentlyRestoreOriginal() {
        assertThrows(IllegalArgumentException::class.java) {
            read(series, "RECURRENCE-ID:20260128T080000Z\nSUMMARY:missing")
        }
    }

    @Test fun midnightOverlapAndExclusiveUpperBound() {
        val item = "DTSTART:20260131T233000Z\nDTEND:20260201T003000Z"
        assertEquals(read(item, until = FEB).occurrences.single(), read(item, from = FEB).occurrences.single())
        assertTrue(read("DTSTART:20260201T000000Z\nDTEND:20260201T010000Z", until = FEB).occurrences.isEmpty())
        assertTrue(read("DTSTART:20260131T230000Z\nDTEND:20260201T000000Z", from = FEB).occurrences.isEmpty())
    }

    @Test fun utcAndBerlinExceptionShareAKey() {
        val local = move.replace("RECURRENCE-ID:20260128T080000Z", "RECURRENCE-ID;TZID=Europe/Berlin:20260128T090000")
        assertEquals(read(series, move).occurrences, read(series, local).occurrences)
    }

    @Test fun weeklyClockSurvivesBothBerlinTransitions() {
        fun keys(day: String) = read(
            "DTSTART;TZID=Europe/Berlin:" + day + "T100000\nDURATION:PT1H\nRRULE:FREQ=WEEKLY;COUNT=2",
            until = "2027-01-01T00:00:00Z",
        ).occurrences.map { it.instanceKey }
        assertEquals(listOf("2026-03-22T09:00:00Z", "2026-03-29T08:00:00Z"), keys("20260322"))
        assertEquals(listOf("2026-10-18T08:00:00Z", "2026-10-25T09:00:00Z"), keys("20261018"))
    }

    @Test fun allDayUsesExclusiveBerlinMidnight() {
        val spring = read("DTSTART;VALUE=DATE:20260329\nDTEND;VALUE=DATE:20260330", until = "2026-04-01T00:00:00Z").occurrences.single()
        assertEquals("2026-03-28T23:00:00Z", spring.startsAt.toString())
        assertEquals("2026-03-29T22:00:00Z", spring.endsAt.toString())
        val autumn = read("DTSTART;VALUE=DATE:20261025", until = "2026-11-01T00:00:00Z").occurrences.single()
        assertEquals("2026-10-24T22:00:00Z", autumn.startsAt.toString())
        assertEquals("2026-10-25T23:00:00Z", autumn.endsAt.toString())
    }

    @Test fun missingUidAndStartAreNotWindowMisses() {
        val rows = read("X-NO-UID:1\n" + single, "SUMMARY:no start", "DTSTART:20261231T080000Z\nDTEND:20261231T090000Z")
        assertTrue(rows.occurrences.isEmpty())
        assertEquals(listOf(IcalSkipReason.MISSING_UID, IcalSkipReason.MISSING_TIME), rows.skipped.map { it.reason })
    }

    @Test fun duplicatesCollapseButConflictingExceptionsAreRejectedInEitherOrder() {
        assertEquals(read(series, move), read(series, move, move, series))
        val competing = move + "\nLOCATION:second"
        assertThrows(IllegalArgumentException::class.java) { read(series, move, competing) }
        assertThrows(IllegalArgumentException::class.java) { read(competing, move, series) }
    }

    @Test fun allDayExceptionUsesDateIdentityAcrossSummerTime() {
        val all = read("DTSTART;VALUE=DATE:20260322\nDTEND;VALUE=DATE:20260323\nRRULE:FREQ=WEEKLY;COUNT=2",
            "RECURRENCE-ID;VALUE=DATE:20260329\nDTSTART;VALUE=DATE:20260330\nDTEND;VALUE=DATE:20260331",
            until = "2026-04-01T00:00:00Z").occurrences
        assertEquals(listOf("2026-03-22T00:00:00Z", "2026-03-29T00:00:00Z"), all.map { it.instanceKey })
        assertEquals("2026-03-29T22:00:00Z", all.last().startsAt.toString())
    }

    @Test fun excludedAdditionalDateAndBoundedOpenSeries() {
        val rows = read(single + "\nRRULE:FREQ=DAILY\nRDATE:20260129T100000Z\nEXDATE:20260129T100000Z", until = FEB)
        assertEquals(4, rows.occurrences.size)
        assertEquals("2026-01-31T08:00:00Z", rows.occurrences.last().instanceKey)
    }

    @Test fun unimplementedRangeOrDuplicateUidValuesFailClosed() {
        assertThrows(IllegalArgumentException::class.java) {
            read(series, move.replace("RECURRENCE-ID:", "RECURRENCE-ID;RANGE=THISANDFUTURE:"))
        }
        assertThrows(IllegalArgumentException::class.java) { read("UID:second\n" + single) }
    }
}
