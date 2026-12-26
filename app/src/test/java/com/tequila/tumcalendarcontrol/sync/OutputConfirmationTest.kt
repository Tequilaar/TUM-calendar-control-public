/*
 * Aufgabe: Alte Zuordnungen verlustfrei und wiederholbar um Prüfpunkte ergänzen.
 * Ein-/Ausgabe: Synthetische Eingaben -> geprüfte Ergebnisse.
 * Nebenwirkungen: Nur lokaler Testprozess.
 * Nicht zuständig: Private Quellen, echte Kalender und Geräte.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OutputConfirmationTest {
    private val context = org.robolectric.RuntimeEnvironment.getApplication()
    private val raw = context.getSharedPreferences("rule_ledger", 0)
    private val store = RuleLedgerPreferences(context)
    private val old = "v2\np|LOCAL_CALENDAR|dQ|cw|ZQ|Zg|Yw"

    @Test fun oldRowHasNoProofAndBackupExcludesNewMetadata() {
        raw.edit().putString("serialized_ledger", old).commit()
        val previous = store.load()
        val mapping = previous.mappings.single()
        assertNull(mapping.confirmation)
        val row = ReminderRow(15, id = 5)
        val proof = ReminderReceipt(ReminderInventory(listOf(row)).digest(), row)
        val event = DesiredCalendarEvent(mapping.identity, "Y", Instant.EPOCH, Instant.EPOCH.plusSeconds(60),
            AttendanceState.MUST_ATTEND, reminderMinutes = 15)
        val next = previous.copy(mappings = listOf(mapping.copy(writtenEvent = event, confirmation = OutputConfirmation(1, 15, proof))))
        repeat(2) {
            assertTrue(store.save(next))
            assertEquals(next, store.load())
            assertEquals(old, raw.getString("before_v4", null))
            assertEquals(previous, RuleLedgerCodec.decode(raw.getString("before_v4", null)))
            assertEquals(RuleLedgerBackupCodec.encode(previous), RuleLedgerBackupCodec.encode(next))
        }
        val encoded = RuleLedgerCodec.encode(next)
        assertTrue(encoded.startsWith("v4\n"))
        for (bad in listOf(encoded.replace("v4", "v3"), encoded + "|future", encoded.replace(proof.digest, "bad"))) {
            raw.edit().putString("serialized_ledger", bad).commit()
            assertFalse(store.save(previous))
            assertEquals(bad, raw.getString("serialized_ledger", null))
        }
    }
}
