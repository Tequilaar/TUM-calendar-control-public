/*
 * Aufgabe: Wachsende Ausgaben mit echten Prüfpunkt- und Journalpfaden messen und wieder einlesen.
 * Ein-/Ausgabe: Synthetische Termine -> Zähler, Millisekunden und überprüfter Ledger nach erneutem Öffnen.
 * Nebenwirkungen: Nur Robolectric-Präferenzen und aggregierte Messwerte im lokalen Testbericht.
 * Nicht zuständig: Gerätezeiten, echte Kalender, Netzwerk oder verbindliche Laufzeitgrenzen.
 */
package com.tequila.tumcalendarcontrol.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.time.Instant
import kotlin.system.measureNanoTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CheckpointScaleTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val target = OutputTarget.LOCAL_CALENDAR
    private val config = PrivateSyncConfiguration(localCalendarId = "synthetic")
    private val initial = RuleLedger(rules = List(20) {
        SyncRule("course-" + it.toString().padStart(2, '0'), false, AttendanceState.CHOOSE_TO_ATTEND)
    })

    /** Nur die externe Seite ersetzen. CAS, Journal und Koordination bleiben auf dem Produktionspfad. */
    private inner class Fixture(private val interruptAt: Int?) : SyncPlatform {
        private val store = RuleLedgerPreferences(context)
        private val file = context.getSharedPreferences("rule_ledger", Context.MODE_PRIVATE)
        val gateway = FakeOwnedCalendarGateway(setOf(config.localCalendarId))
        override val journal = WriteRecoveryJournal(context)
        var saves = 0
        var checkpointNs = 0L

        init {
            check(store.save(initial))
        }

        override fun checkStorage(configuration: PrivateSyncConfiguration, mappings: List<StoredEventMapping>) {
            check(configuration == config)
            store.checkpointIfCurrent(mappings, mappings)
        }

        override fun save(expected: PrivateSyncConfiguration, next: PrivateSyncConfiguration) =
            error("No new calendar expected")

        override fun prepare(
            target: OutputTarget, configuration: PrivateSyncConfiguration, token: String?,
            control: WriteControl, beforeCreate: (() -> Unit)?,
        ) = PreparedTarget(CalendarTargetResolution.Success(
            OwnedCalendarRef(target, config.localCalendarId, AppOwnedCalendarContract.OWNERSHIP_MARKER),
        ), gateway)

        override fun checkpoint(expected: List<StoredEventMapping>, next: List<StoredEventMapping>) {
            check(journal.read() == PendingWrite.event(
                OwnedCalendarRef(target, config.localCalendarId, AppOwnedCalendarContract.OWNERSHIP_MARKER),
                next.last().identity,
            ))
            if (next.size == interruptAt) throw StorageBlocked(StorageStatus.UNAVAILABLE)
            val previous = file.getString("serialized_ledger", null)
            checkpointNs += measureNanoTime { store.checkpointIfCurrent(expected, next) }
            check(previous != file.getString("serialized_ledger", null))
            saves++
        }
    }

    private fun exercise(size: Int, interruptAt: Int? = null) {
        context.deleteSharedPreferences("rule_ledger")
        context.deleteSharedPreferences("write_recovery")
        val platform = Fixture(interruptAt)
        val desired = List(size) { i ->
            val start = Instant.parse("2026-01-01T08:00:00Z").plusSeconds(i * 3600L)
            DesiredCalendarEvent(ManagedEventIdentity(initial.rules[i % 20].sourceUid, start.toString()),
                "Synthetic $i", start, start.plusSeconds(1800), AttendanceState.CHOOSE_TO_ATTEND, "Fixture")
        }
        val targets = setOf(target)
        val preview = ManagedSyncEngine().preview(desired, emptyList(), targets, config)
        val runner = PlatformManagedSyncRunner(platform)
        val result: ManagedSyncResult
        val totalNs = measureNanoTime {
            result = runner.execute(desired, emptyList(), targets, config, null, preview = preview).result
        }

        // Das Journal bleibt bei einem Abbruch nach der letzten extern erfolgreichen Operation offen.
        val expected = interruptAt?.minus(1) ?: size
        assertEquals(interruptAt ?: size, platform.gateway.operations.size)
        assertEquals(interruptAt ?: size, result.createdCount)
        assertEquals(expected, platform.saves)
        val restored = RuleLedgerPreferences(context).load()
        assertEquals(initial.rules, restored.rules)
        assertEquals(expected, restored.mappings.size)
        assertEquals(result.mappings.associateBy { it.identity }, restored.mappings.associateBy { it.identity })
        assertEquals(desired.take(expected).toSet(), restored.mappings.map { it.writtenEvent }.toSet())
        assertTrue(restored.mappings.all { it.confirmation?.sequence == 1L })
        val journal = WriteRecoveryJournal(context)
        if (interruptAt == null) {
            assertNull(journal.read())
            assertNull(result.failureSummary)
            println("checkpoint-scale n=$size totalMs=${totalNs / 1_000_000} checkpointMs=${platform.checkpointNs / 1_000_000} saves=${platform.saves} restored=${restored.mappings.size}")
        } else {
            assertEquals(1, result.targetResults.single().unverifiedCount)
            assertEquals(desired[expected].identity.opaqueKey(), journal.read()?.event)
        }
    }

    @Test fun scalesWithoutDroppingCheckpoints() {
        exercise(25) // Aufwärmphase, keine Zeitgrenze für langsame Rechner
        listOf(100, 500, 1000).forEach { exercise(it) }
    }

    @Test fun interruptionRetainsEveryPrecedingCommitAndStopsFurtherMutations() {
        exercise(100, interruptAt = 51)
    }
}
