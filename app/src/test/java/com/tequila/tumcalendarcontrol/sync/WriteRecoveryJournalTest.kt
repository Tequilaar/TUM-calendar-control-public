/*
 * Aufgabe: Formatgrenzen, Neustart und konkurrierende Prüfpunkte prüfen.
 * Ein-/Ausgabe: Synthetische private Testpräferenzen -> Sperre oder wiederlesbare Quittung.
 * Nebenwirkungen: Ausschließlich Robolectric-Speicher.
 * Nicht zuständig: Android-Gerät, Nutzerbestände oder Kalenderzugriff.
 */
package com.tequila.tumcalendarcontrol.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WriteRecoveryJournalTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun restartRetainsPendingWithoutContentAndRejectsMismatchedReceipt() {
        val journal = WriteRecoveryJournal(context)
        val ref = OwnedCalendarRef(OutputTarget.LOCAL_CALENDAR, "fixture-calendar", AppOwnedCalendarContract.OWNERSHIP_MARKER)
        val event = PendingWrite.event(ref, ManagedEventIdentity("fixture-event", "one"))
        journal.replace(null, event)
        assertFalse(event.encode().contains("fixture"))
        val restarted = WriteRecoveryJournal(context)
        assertEquals(event, restarted.read())
        assertThrows(StorageBlocked::class.java) { restarted.replace(null, PendingWrite(ref.target)) }
        restarted.replace(event, null)
        assertNull(journal.read())
    }

    @Test fun invalidVersionsTypesAndExtraKeysSurviveRejectedWrites() {
        val file = context.getSharedPreferences("write_recovery", Context.MODE_PRIVATE)
        val journal = WriteRecoveryJournal(context)
        for (bad in listOf("v3|LOCAL_CALENDAR|-|-", "v1|GOOGLE_CALENDAR|x|y", "", "v1|OTHER|-|-")) {
            file.edit().putString("pending", bad).commit()
            assertThrows(StorageBlocked::class.java) { journal.replace(null, null) }
            assertEquals(bad, file.getString("pending", null))
        }
        file.edit().putInt("pending", 1).commit()
        assertThrows(StorageBlocked::class.java) { journal.read() }
        file.edit().putBoolean("unknown", true).commit()
        assertThrows(StorageBlocked::class.java) { journal.read() }
        assertEquals(2, file.all.size)
    }

    @Test fun staleCheckpointCannotOverwriteNewerMappings() {
        val ledger = RuleLedgerPreferences(context)
        val latest = listOf(StoredEventMapping(OutputTarget.LOCAL_CALENDAR, ManagedEventIdentity("u", "one"), "e", "f", "a"))
        ledger.checkpointIfCurrent(emptyList(), latest)
        assertThrows(StorageBlocked::class.java) { ledger.checkpointIfCurrent(emptyList(), emptyList()) }
        assertEquals(latest, ledger.load().mappings)
    }
}
