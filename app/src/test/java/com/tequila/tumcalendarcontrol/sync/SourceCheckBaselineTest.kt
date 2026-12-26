/*
 * Aufgabe: Echte Fenster, geschützte Prüfreferenz und lesende Auftragsschritte mit festen Zeiten testen.
 * Ein-/Ausgabe: Synthetische Eingaben -> geprüfte Ergebnisse.
 * Nebenwirkungen: Nur lokaler Testprozess.
 * Nicht zuständig: Private Quellen, echte Kalender und Geräte.
 */
package com.tequila.tumcalendarcontrol.sync

import java.time.Instant
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SourceCheckBaselineTest {
    private val now = Instant.parse("2026-10-10T00:00:00Z")
    private val url = "https://fixture.example.test/synthetic"
    private val config = PrivateSyncConfiguration(tumSubscriptionUrl = url,
        sourceRangeStartDate = "2026-10-10", sourceRangeEndDate = "2026-10-13")
    private val context = org.robolectric.RuntimeEnvironment.getApplication()
    private val raw = context.getSharedPreferences("source_check_settings", 0)
    private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")
    private val cipher = KeystoreTextCipher({ key }) { error("unexpected key creation") }
    private val store = SourceCheckSettingsStore(context, cipher)
    private fun day(i: Int) = now.plusSeconds(86400L * i)
    private fun window(from: Int, until: Int) = SourceReadScope(day(from), day(until), sourceDigest(url))
    private fun event(i: Int) = SourceCalendarOccurrence("uid-$i", "slot", "synthetic-title",
        day(i), day(i).plusSeconds(1200), false, "synthetic-room")
    private fun read(from: Int, until: Int, vararg days: Int) =
        SourceCheckBaseline.from(window(from, until), days.map(::event))

    @Test fun rollingContractedExpandedAndDisjointWindows() {
        val old = read(0, 4, 0, 1, 2, 3)
        val rolling = read(1, 5, 1, 2, 3, 4)
        val subset = read(1, 3, 1, 2)
        assertEquals(SourceCheckResult.INITIAL, old.compare(null, now).status.result)
        assertEquals(SourceCheckResult.UNCHANGED, rolling.compare(old, now).status.result)
        assertEquals(window(1, 4), rolling.compare(old, now).status.compared)
        assertTrue(subset.compare(old, now).changes.isEmpty())
        assertTrue(old.compare(subset, now).changes.isEmpty())
        assertEquals(SourceCheckResult.INITIAL, read(4, 8, 4).compare(old, now).status.result)
        assertEquals(SourceCheckResult.INITIAL, old.copy(scope = old.scope.copy(source = sourceDigest("other"))).compare(old, now).status.result)
    }

    @Test fun emptyBoundaryCancellationAndRescheduleHavePreciseKinds() {
        val empty = read(0, 4)
        val all = read(0, 4, 0, 1, 3)
        assertEquals(3, all.compare(empty, now).status.affected)
        assertEquals(3, empty.compare(all, now).changes.values.count { SourceChangeKind.REMOVED in it })
        assertEquals(2, all.compare(read(0, 4, 1), now).changes.values.count { SourceChangeKind.ADDED in it })
        val moved = event(1).copy(startsAt = day(2), endsAt = day(2).plusSeconds(1200))
        val current = listOf(event(0).copy(isCancelled = true), moved, event(3).copy(location = "elsewhere"))
        val result = SourceCheckBaseline.from(all.scope, current).compare(all, now)
        assertEquals(3, result.status.affected)
        assertEquals(setOf(SourceChangeKind.CANCELLED), result.changes[event(0).checkKey()])
        assertEquals(setOf(SourceChangeKind.TIME), result.changes[moved.checkKey()])
        assertEquals(setOf(SourceChangeKind.LOCATION), result.changes[event(3).checkKey()])
        assertEquals(3, result.currentDetails(current).changes.size)
        assertTrue(window(0, 1).includes(day(0), day(0)))
        assertFalse(window(0, 1).includes(day(1), day(1)))
        assertTrue(window(0, 1).includes(day(-1), now.plusSeconds(1)))
    }

    @Test fun upgradeIsSilentEncryptedAndFailuresKeepLastSuccess() {
        val previous = cipher.encrypt(sourceDigest("legacy"))
        raw.edit().putString("fingerprint", previous).putString("checked_at", cipher.encrypt(now.toString()))
            .putString("result", "INITIAL").commit()
        val baseline = read(0, 3, 1)
        assertEquals(SourceCheckResult.INITIAL, store.recordCheck(baseline, now).status.result)
        assertEquals(previous, raw.getString("fingerprint", null))
        assertFalse(raw.all.toString().contains("synthetic"))
        val decoded = cipher.decrypt(raw.getString("check_record_v2", null)!!)
        assertFalse(decoded.contains("synthetic"))
        assertFalse(decoded.contains("uid-"))
        assertEquals(baseline, SourceCheckRecord.decode(decoded).baseline)
        store.recordFailure(now.plusSeconds(1), SourceCheckResult.FAILED)
        assertEquals(SourceCheckResult.FAILED, store.loadStatus().result)
        assertEquals(SourceCheckResult.UNCHANGED, store.recordCheck(baseline, day(1)).status.result)
        assertEquals(SourceCheckResult.CHANGED, store.recordCheck(read(0, 3), day(2)).status.result)
        assertEquals(SourceCheckResult.UNCHANGED, store.recordCheck(read(0, 3), day(3)).status.result)
        for (invalid in listOf("v9|future", decoded + "|truncated", decoded + "\n" + decoded.substringAfter('\n'))) {
            val protected = cipher.encrypt(invalid)
            raw.edit().putString("check_record_v2", protected).commit()
            assertTrue(runCatching { store.recordCheck(baseline, now) }.isFailure)
            assertEquals(protected, raw.getString("check_record_v2", null))
        }
    }

    @Test fun disabledDailyWeeklyRunOnceAndSourceChangesUseOneReadPath() {
        var requests = 0
        var notifications = 0
        var result: IcalReadOnlyImportResult = IcalReadOnlyImportResult.Failure("fixture")
        var saved = config
        var switch = false
        fun execute() = SourceCheckRun(store, { StorageRead.valid(saved) }, { emptyMap() }, { address, selection ->
            requests++
            assertEquals(url, address)
            assertEquals(config.sourceOutputWindow, selection)
            if (switch) saved = config.copy(sourceRangeEndDate = "2026-10-15")
            result
        }, { change, _ ->
            assertEquals(1, change.status.affected)
            notifications++
        }, now = { now }).run()
        assertFalse(store.loadSettings().enabled)
        execute()
        assertEquals(0, requests)
        store.saveSettings(SourceCheckSettings(enabled = true))
        assertEquals(CheckOutcome.RETRY, execute())
        fun success(events: List<SourceCalendarOccurrence>) = IcalReadOnlyImportResult.Success(
            IcalReadOnlyPreview(events.size, events.size, emptyMap(), null, null, emptyList(), events, window(0, 4)))
        result = success(listOf(event(1)))
        execute()
        assertEquals(SourceCheckResult.INITIAL, store.loadStatus().result)
        assertEquals(0, notifications)
        store.saveSettings(SourceCheckSettings(true, SourceCheckCadence.WEEKLY))
        result = success(emptyList())
        execute()
        execute()
        assertEquals(1, notifications)
        val previous = raw.all.toMap()
        switch = true
        result = success(listOf(event(2)))
        execute()
        assertEquals(previous, raw.all)
        assertEquals(1, notifications)
    }
}
