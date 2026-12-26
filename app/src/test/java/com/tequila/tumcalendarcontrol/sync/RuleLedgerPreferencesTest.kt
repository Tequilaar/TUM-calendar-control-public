/*
 * Aufgabe: synthetische Regressionstests für RuleLedgerPreferences.
 * Ein-/Ausgabe: künstliche Zustände und Fixtures -> JUnit-Prüfergebnisse.
 * Nebenwirkungen: nur lokaler Testprozess und gegebenenfalls Robolectric-Präferenzen.
 * Nicht zuständig: echte Konten, private Quellen, Geräte oder reale Kalenderausgaben.
 */
package com.tequila.tumcalendarcontrol.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RuleLedgerPreferencesTest {
    private lateinit var context: Context
    private lateinit var preferences: RuleLedgerPreferences

    @Before fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteSharedPreferences("rule_ledger")
        preferences = RuleLedgerPreferences(context)
    }

    @Test fun `业务保存保留最新映射且展示资料失败时恢复原资料库`() {
        val mapping = StoredEventMapping(OutputTarget.LOCAL_CALENDAR, ManagedEventIdentity("uid", "instance"), "event", "fingerprint")
        assertTrue(preferences.save(RuleLedger(mappings = listOf(mapping))))
        val business = RuleLedger(
            rules = listOf(SyncRule("uid", true, AttendanceState.MUST_ATTEND)),
            manualEvents = listOf(ManualScheduleItem("manual", "Synthetic", Instant.parse("2026-10-01T08:00:00Z"), Instant.parse("2026-10-01T09:00:00Z"), AttendanceState.CHOOSE_TO_ATTEND)),
        )

        val committed = preferences.saveBusinessState(business) { true }
        assertEquals(listOf(mapping), committed!!.mappings)
        assertEquals(listOf(mapping), preferences.load().mappings)
        assertEquals(business.rules, preferences.load().rules)
        val beforeFailure = preferences.load()
        assertEquals(null, preferences.saveBusinessState(RuleLedger(rules = emptyList())) { false })
        assertEquals(beforeFailure, preferences.load())
    }

    private val raw get() = context.getSharedPreferences("rule_ledger", Context.MODE_PRIVATE)
    private val key = "serialized_ledger"

    @Test fun absentAndEmptyAreDifferent() {
        assertEquals(StorageStatus.ABSENT, preferences.read().status)
        raw.edit().putString(key, "v2").commit()
        assertEquals(StorageStatus.EMPTY, preferences.read().status)
        assertEquals(RuleLedger(), preferences.load())
    }

    @Test fun everyEntryPointRefusesUnknownOrBrokenData() {
        for (text in listOf("", "not-a-ledger", "v123", "v2\nother|row", "v2\nr|%%",
            "v2\nm|YQ|QQ|2026-01-01T10:00:00Z|2026-01-01T11:00:00Z|MUST_ATTEND|NEXT",
            "v2\nr|dWlk|true|MUST_ATTEND||future", "v2\nr|dWlk|true|MUST_ATTEND|\nr|dWlk|true|MUST_ATTEND|")) {
            raw.edit().putString(key, text).commit()
            assertTrue(runCatching { preferences.load() }.exceptionOrNull() is StorageBlocked)
            assertFalse(preferences.save(RuleLedger()))
            var called = false
            assertEquals(null, preferences.saveBusinessState(RuleLedger()) { called = true; true })
            assertFalse(called)
            assertTrue(runCatching { preferences.checkpointMappings(emptyList()) }.isFailure)
            assertEquals(text, raw.getString(key, null))
        }
    }

    @Test fun unreadableLedgerStopsBeforePlatformAccess() {
        raw.edit().putString(key, "v9").commit()
        val runner = PlatformManagedSyncRunner(context)
        val targets = OutputTarget.entries.toSet()
        val config = PrivateSyncConfiguration()
        val actions = listOf<() -> Any>(
            { runner.execute(emptyList(), emptyList(), targets, config, null) },
            { runner.rollback(emptyList(), targets, config, null) },
            { runner.readCleanupCatalog(emptyList(), targets, config, null) },
        )
        actions.forEach { assertTrue(runCatching(it).exceptionOrNull() is StorageBlocked) }
        assertTrue(context.getSharedPreferences("private_sync_configuration", Context.MODE_PRIVATE).all.isEmpty())
    }

    @Test fun oldDataIsCopiedBeforeFirstConversionAndNotReplacedByRetries() {
        val original = "v1\nr|dWlk|true|MUST_ATTEND|"
        raw.edit().putString(key, original).commit()
        val before = preferences.load()
        assertEquals(original, raw.getString(key, null))
        repeat(2) { assertTrue(preferences.save(before)) }
        assertEquals(original, raw.getString("before_v2", null))
        assertEquals(before, preferences.load())
        assertEquals("v2\nr|dWlk|true|MUST_ATTEND|", raw.getString(key, null))
    }

    @Test fun invalidPreferenceTypeAndCallbackFailurePreserveData() {
        raw.edit().putInt(key, 5).commit()
        assertEquals(StorageStatus.DAMAGED, preferences.read().status)
        assertFalse(preferences.save(RuleLedger()))
        assertEquals(5, raw.getInt(key, -1))
        raw.edit().putString(key, "v2\nr|dWlk|true|MUST_ATTEND|").commit()
        val before = preferences.load()
        assertEquals(null, preferences.saveBusinessState(RuleLedger()) { error("synthetic") })
        assertEquals(before, preferences.load())
    }

    @Test fun `映射检查点只替换映射不覆盖业务规则`() {
        val rule = SyncRule("uid", true, AttendanceState.MUST_ATTEND)
        assertTrue(preferences.save(RuleLedger(rules = listOf(rule))))
        val mapping = StoredEventMapping(OutputTarget.GOOGLE_CALENDAR, ManagedEventIdentity("uid", "instance"), "event", "fingerprint")
        preferences.checkpointMappings(listOf(mapping))

        assertEquals(listOf(rule), preferences.load().rules)
        assertEquals(listOf(mapping), preferences.load().mappings)
    }

    private fun mapping(id: String) = StoredEventMapping(
        OutputTarget.LOCAL_CALENDAR, ManagedEventIdentity("course", id), "event-$id", "fixture", "calendar",
    )

    @Test fun previousCheckpointCannotHideForeignChangesOrMutationsOfTheInputList() {
        val first = listOf(mapping("a"))
        val input = first.toMutableList()
        preferences.checkpointIfCurrent(emptyList(), input)
        input.add(mapping("b"))
        org.junit.Assert.assertThrows(StorageBlocked::class.java) {
            preferences.checkpointIfCurrent(input, emptyList())
        }
        val other = RuleLedgerPreferences(context)
        val changed = RuleLedger(rules = listOf(SyncRule("new", false, AttendanceState.MUST_ATTEND)), mappings = first)
        assertTrue(other.save(changed))
        preferences.checkpointIfCurrent(first, input)
        assertEquals(changed.rules, other.load().rules)
        assertTrue(other.save(changed))
        org.junit.Assert.assertThrows(StorageBlocked::class.java) {
            preferences.checkpointIfCurrent(input, emptyList())
        }
        assertEquals(changed, other.load())
    }

    @Test fun previousCheckpointNeverHidesDamagedDataOrPendingEdits() {
        val first = listOf(mapping("a"))
        preferences.checkpointIfCurrent(emptyList(), first)
        val original = raw.getString(key, null)
        fun blocked() {
            org.junit.Assert.assertThrows(StorageBlocked::class.java) {
                preferences.checkpointIfCurrent(first, listOf(mapping("b")))
            }
        }
        raw.edit().putString("future", "extra").commit()
        blocked()
        raw.edit().remove("future").putString(key, "v99").commit()
        blocked()
        assertEquals("v99", raw.getString(key, null))
        raw.edit().putString(key, original).putString("pending_ticket_v1", "fixture").commit()
        blocked()
        val pending = RuleLedger(rules = listOf(SyncRule("edited", false, AttendanceState.MUST_ATTEND)), mappings = first)
        raw.edit().putString("pending_ledger_v1", RuleLedgerCodec.encode(pending)).commit()
        val receipts = context.getSharedPreferences("course_overrides", Context.MODE_PRIVATE)
        receipts.edit().putString("ledger_receipt_v1", "fixture").commit()
        preferences.checkpointIfCurrent(first, listOf(mapping("b")))
        assertEquals(pending.rules, RuleLedgerPreferences(context).load().rules)
    }

    @Test fun changedOrderStillComparesThePersistedRepresentationAndRejectsDuplicateKeys() {
        val original = listOf(mapping("b"), mapping("a"))
        preferences.checkpointIfCurrent(emptyList(), original)
        val reordered = original.reversed()
        val duplicate = reordered + mapping("a")
        org.junit.Assert.assertThrows(StorageBlocked::class.java) {
            preferences.checkpointIfCurrent(reordered, duplicate)
        }
        assertEquals(reordered, preferences.load().mappings)
        preferences.checkpointIfCurrent(reordered, reordered + mapping("c"))
        assertEquals(3, RuleLedgerPreferences(context).load().mappings.size)
    }
}
