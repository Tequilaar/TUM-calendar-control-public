/*
 * Aufgabe: Bindung, Prüfreihenfolge und Sperren für dieselbe Instanz auf beiden Zielen testen.
 * Ein-/Ausgabe: Synthetische Eingaben -> geprüfte Ergebnisse.
 * Nebenwirkungen: Nur lokaler Testprozess.
 * Nicht zuständig: Private Quellen, echte Kalender und Geräte.
 */
package com.tequila.tumcalendarcontrol.widget

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import com.tequila.tumcalendarcontrol.notify.ClassLivePlanner
import com.tequila.tumcalendarcontrol.notify.ClassLiveSettings
import com.tequila.tumcalendarcontrol.sync.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ConfirmedScheduleTest {
    private val config = PrivateSyncConfiguration(localCalendarId = "l", googleCalendarId = "g")
    private val start = Instant.parse("2026-10-12T08:00:00Z")
    private val key = ManagedEventIdentity("syn", "slot")
    private val local = OutputTarget.LOCAL_CALENDAR
    private val google = OutputTarget.GOOGLE_CALENDAR
    private fun row(target: OutputTarget, sequence: Long?, shift: Long) = StoredEventMapping(
        target, key, "event", "f", config.calendarIdFor(target),
        DesiredCalendarEvent(key, "Synthetic", start.plusSeconds(shift), start.plusSeconds(shift + 3600),
            AttendanceState.MUST_ATTEND, "room-$shift"), sequence?.let { OutputConfirmation(it) },
    )

    @Test fun eitherPlatformCanBeNewerAndOrderNeverChangesTheNextNotification() {
        for (latest in listOf(google, local)) {
            val rows = listOf(row(if (latest == google) local else google, 1, 0), row(latest, 2, 7200))
            for (list in listOf(rows, rows.reversed())) {
                val stored = RuleLedgerCodec.decode(RuleLedgerCodec.encode(RuleLedger(mappings = list))).mappings
                val schedule = ConfirmedSchedule.select(stored, config, null)
                assertFalse(schedule.needsReview)
                assertEquals(start.plusSeconds(7200), schedule.events.single().startsAt)
                assertEquals(schedule.events, ScheduleWidgetModel.eventsFrom(list))
                val settings = ClassLiveSettings(enabled = true)
                assertNull(ClassLivePlanner.plan(schedule.events, settings, start).current)
                assertEquals("room-7200", ClassLivePlanner.plan(schedule.events, settings, start.plusSeconds(7200)).current?.event?.location)
            }
        }
    }

    @Test fun oldDisagreementTiedCheckpointsAndPartialWritesAreVisibleButNeverAlert() {
        for (sequence in listOf(null, 3L)) {
            val rows = listOf(row(google, sequence, 60), row(local, sequence, 0))
            for (order in listOf(rows, rows.reversed())) {
                val schedule = ConfirmedSchedule.select(order, config, null)
                assertTrue(schedule.needsReview)
                assertTrue(schedule.events.isEmpty())
            }
        }
        val fresh = row(google, 4, 60)
        val rows = listOf(row(local, 3, 0), fresh)
        val pending = PendingWrite.event(OwnedCalendarRef(google, "g", "synthetic"), key)
        assertTrue(ConfirmedSchedule.select(rows, config, pending).events.isEmpty())
        val partial = fresh.copy(confirmation = OutputConfirmation(4, pending = true))
        assertTrue(ConfirmedSchedule.select(listOf(rows.first(), partial), config, null).events.isEmpty())
        val unbound = fresh.copy(calendarId = "other")
        assertEquals(start, ConfirmedSchedule.select(listOf(rows.first(), unbound), config, null).events.single().startsAt)
    }

    @Test fun equalLegacyContentIsSafeAndOtherInstancesRemainAvailable() {
        val old = row(local, null, 0)
        val copy = row(google, null, 0)
        assertEquals(1, ConfirmedSchedule.select(listOf(old, copy), config, null).events.size)
        val other = ManagedEventIdentity("syn", "other")
        val unrelated = old.copy(identity = other, targetEventId = "other", writtenEvent = old.writtenEvent!!.copy(identity = other))
        val schedule = ConfirmedSchedule.select(listOf(old, row(google, null, 60), unrelated), config, null)
        assertTrue(schedule.needsReview)
        assertEquals("syn|other", schedule.events.single().key)
    }
}
