/*
 * Aufgabe: Vier Modi, unbekannte Zeilen und getrennte Zielzahlen prüfen.
 * Ein-/Ausgabe: Synthetische Eingaben -> geprüfte Ergebnisse.
 * Nebenwirkungen: Nur lokaler Testprozess.
 * Nicht zuständig: Private Quellen, echte Kalender und Geräte.
 */
package com.tequila.tumcalendarcontrol.sync

import org.junit.Assert.*
import org.junit.Test

class ReminderPolicyTest {
    private val google = OutputTarget.GOOGLE_CALENDAR
    private val local = OutputTarget.LOCAL_CALENDAR
    private val popup = ReminderRow(15)
    private val mail = ReminderRow(5, "email")

    @Test fun noClaimFromMatchingTimeOrLegacyMapping() {
        val existing = ReminderInventory(listOf(popup, mail))
        for (target in listOf(local, google)) {
            assertNull(planReminders(target, null, existing))
            for (choice in listOf(NO_REMINDER, 15)) {
                val plan = checkNotNull(planReminders(target, choice, existing))
                assertFalse(plan.changed)
                assertNull(plan.confirm(existing).owned)
            }
        }
    }

    @Test fun googleEvidenceExpiresAfterExternalEditAndNeverClaimsDuplicates() {
        val initial = ReminderInventory(listOf(mail))
        val added = checkNotNull(planReminders(google, 15, initial))
        val proof = added.confirm(added.after)
        assertEquals(popup, proof.owned)
        val off = checkNotNull(planReminders(google, NO_REMINDER, added.after, proof))
        assertEquals(initial, off.after)
        assertTrue(off.risk)
        for (row in listOf(popup, ReminderRow(3))) {
            val changed = ReminderInventory(listOf(mail, popup, row))
            val preserved = checkNotNull(planReminders(google, NO_REMINDER, changed, proof))
            assertFalse(preserved.changed)
            assertNull(preserved.confirm(changed).owned)
        }
    }

    @Test fun defaultsNoneCapacityAndPartialReadback() {
        val defaults = ReminderInventory(useDefault = true)
        assertFalse(checkNotNull(planReminders(google, NO_REMINDER, defaults)).changed)
        assertTrue(checkNotNull(planReminders(google, 10, defaults)).risk)
        val full = ReminderInventory((1..5).map { ReminderRow(it) })
        assertTrue(checkNotNull(planReminders(google, 30, full)).conflict)
        val restore = checkNotNull(planReminders(google, RESTORE_DEFAULT, full))
        assertTrue(restore.risk)
        assertEquals(defaults, restore.after)
        assertTrue(runCatching { restore.confirm(ReminderInventory()) }.isFailure)
        val personal = ReminderRow(4, id = 21)
        val localDefault = checkNotNull(planReminders(local, RESTORE_DEFAULT, ReminderInventory(listOf(personal))))
        assertTrue(personal in localDefault.after.rows)
        assertEquals(ReminderRow(-1, "default"), localDefault.inserted)
    }

    @Test fun oneHundredOccurrencesProduceIndependentSubtotals() {
        fun changes(created: Int, updated: Int, reminders: Int) = List(100) { index ->
            val type = when {
                index < created -> SyncChangeType.CREATE
                index < created + updated -> SyncChangeType.UPDATE
                else -> SyncChangeType.KEEP
            }
            SyncChange(type, ManagedEventIdentity("u", "$index"), reminders =
                if (index < reminders) planReminders(local, 10, ReminderInventory()) else null)
        }
        val rows = mapOf(local to changes(3, 7, 2), google to changes(4, 9, 3))
        val estimate = ManagedSyncPreview(100, rows)
        assertEquals(TargetImpact(0, 0, 100, null, 0), estimate.impact(local))
        val checked = estimate.copy(observedTargets = rows.keys)
        assertEquals(TargetImpact(0, 0, 0, 2, 0), checked.impact(local))
        assertEquals(TargetImpact(0, 0, 0, 3, 0), checked.impact(google))
        val result = ManagedSyncResult(emptyList(), rows.map { TargetSyncResult(it.key, emptyList(), it.value) })
        assertEquals(7, result.createdCount)
        assertEquals(16, result.updatedCount)
        assertEquals(0, result.removedCount)
        assertEquals(listOf(90, 87), rows.values.map { list -> list.count { it.type == SyncChangeType.KEEP } })
    }
}
