/*
 * Aufgabe: wiederaufgenommene und konkurrierende Speichervorgänge prüfen.
 * Ein-/Ausgabe: private Testpräferenzen und synthetische Revisionen -> JUnit-Ergebnisse.
 * Nebenwirkungen: nur Robolectric-Testdaten, keine Geräte- oder Netzwerkzugriffe.
 * Nicht zuständig: tatsächliche Kalenderoperationen oder echte Nutzerdaten.
 */
package com.tequila.tumcalendarcontrol.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tequila.tumcalendarcontrol.domain.AttendanceState
import com.tequila.tumcalendarcontrol.sync.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StorageCoordinationTest {
    private lateinit var context: Context
    private fun prefs(name: String) = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val raw get() = prefs("source_snapshots")
    private val key = "saved_source_snapshots_v1"
    private val latest = SavedSourceSnapshots(SavedSourceSnapshot(Instant.EPOCH, 0, emptyMap(), emptyList()))
    private val rule = SyncRule("fixture", true, AttendanceState.MUST_ATTEND)
    private val business = RuleLedger(rules = listOf(rule))

    @Before fun init() {
        context = ApplicationProvider.getApplicationContext()
        listOf("rule_ledger", "course_overrides", "source_snapshots").forEach { context.deleteSharedPreferences(it) }
    }

    @Test fun brokenOrNewerSnapshotIsNeverReplaced() {
        val samples = listOf("v2|active|LATEST", "", "v1|active|PREVIOUS",
            "v1|active|LATEST\nv1|latest|future|data", "v1|active|LATEST\nv1|latest|meta|INVALID|0")
        for (invalid in samples) {
            raw.edit().putString(key, invalid).putString("recovery_original", "older").commit()
            val store = SourceSnapshotPreferences(context)
            assertNull(store.read().value)
            assertFalse(store.save(latest))
            assertTrue(runCatching { store.peek() }.isFailure)
            assertEquals(invalid, raw.getString(key, null))
            assertEquals("older", raw.getString("recovery_original", null))
        }
    }

    @Test fun addingAWindowPreservesTheExactOriginalOnce() {
        val original = SourceSnapshotCodec.encode(latest)
        raw.edit().putString(key, original).commit()
        val store = SourceSnapshotPreferences(context)
        val scope = com.tequila.tumcalendarcontrol.sync.SourceReadScope(Instant.EPOCH, Instant.EPOCH.plusSeconds(60), "f".repeat(64))
        val fresh = latest.copy(latest = latest.latest!!.copy(scope = scope))
        assertEquals(latest, store.read().required())
        repeat(2) {
            assertTrue(store.save(fresh))
            assertEquals(fresh, SourceSnapshotPreferences(context).read().required())
            val before = raw.all.filterKeys { it.startsWith("recovery_v1_") }.values.single() as String
            assertEquals(original, before)
            assertEquals(latest, SourceSnapshotCodec.read(before).required())
        }
    }

    @Test fun staleSnapshotCannotUndoAnotherSession() {
        val first = SourceSnapshotPreferences(context)
        val second = SourceSnapshotPreferences(context)
        assertEquals(StorageStatus.ABSENT, first.read().status)
        second.read()
        assertTrue(first.save(latest))
        assertFalse(second.save(SavedSourceSnapshots()))
        assertTrue(runCatching { second.requireUnchanged(latest) }.isFailure)
        assertEquals(latest, second.peek())
        assertEquals(latest, second.read().required())
        second.requireUnchanged(latest)
    }

    @Test fun partiallyBrokenSlotsKeepOriginalAndOlderCopy() {
        val pair = latest.copy(previous = latest.latest)
        val source = SourceSnapshotCodec.encode(pair).replace("latest|meta|0", "latest|meta|oops")
        raw.edit().putString(key, source).commit()
        assertEquals(pair.previous, SourceSnapshotCodec.decode(source).active)
        val store = SourceSnapshotPreferences(context)
        assertNull(store.read().value)
        assertFalse(store.save(latest))
        assertEquals(source, raw.getString(key, null))
    }

    @Test fun invalidPresentationCannotReplaceRulesOrPreferences() {
        val presentation = CourseOverridePreferences(context)
        val ledger = RuleLedgerPreferences(context)
        assertTrue(ledger.save(business))
        val data = prefs("course_overrides")
        data.edit().putString("course_override_fixture_weekday", "OTHER").commit()
        val before = data.all.toMap()
        assertEquals(StorageStatus.DAMAGED, presentation.read().status)
        assertNull(ledger.saveBusinessState(RuleLedger()) { presentation.save(emptyList(), it) })
        assertEquals(before, data.all)
        assertEquals(business, ledger.load())
    }

    @Test fun simulatedRestartBeforeAndAfterPresentationCommit() {
        val ledger = prefs("rule_ledger")
        ledger.edit().putString("serialized_ledger", "v2")
            .putString("pending_ticket_v1", "fixture")
            .putString("pending_ledger_v1", RuleLedgerCodec.encode(business)).commit()
        assertEquals(RuleLedger(), RuleLedgerPreferences(context).load())
        prefs("course_overrides").edit().putString("ledger_receipt_v1", "fixture").commit()
        val restarted = RuleLedgerPreferences(context)
        assertEquals(business, restarted.load())
        restarted.checkpointMappings(emptyList())
        assertEquals(business, RuleLedgerPreferences(context).load())
        assertFalse(ledger.contains("pending_ledger_v1"))
    }

    @Test fun outputKeepsConcurrentBusinessChangesAndRejectsLateMapping() {
        val ledger = RuleLedgerPreferences(context)
        assertTrue(ledger.save(business))
        val mapping = StoredEventMapping(OutputTarget.LOCAL_CALENDAR, ManagedEventIdentity("u", "k"), "a", "f", "target")
        val summary = SyncRunSummary(Instant.EPOCH, 1, 0, 0, 0)
        assertTrue(ledger.saveOutput(emptyList(), RuleLedger(mappings = listOf(mapping), lastSummary = summary)))
        assertEquals(business.rules, ledger.load().rules)
        val newer = mapping.copy(targetEventId = "b")
        ledger.checkpointMappings(listOf(newer))
        assertFalse(ledger.saveOutput(listOf(mapping), RuleLedger()))
        assertEquals(listOf(newer), ledger.load().mappings)
        assertEquals(summary, ledger.load().lastSummary)
    }

    @Test fun anOlderEditorCannotUndoANewerRuleOrAnImport() {
        val a = RuleLedgerPreferences(context)
        val b = RuleLedgerPreferences(context)
        val display = CourseOverridePreferences(context)
        val initial = a.readForEditing().required()
        b.readForEditing().required()
        assertEquals(business, b.saveBusinessState(business) { display.save(emptyList(), it) })
        assertEquals(business, a.load()) // Export ist keine neue Bearbeitungsbasis.
        var attempted = false
        assertNull(a.saveBusinessState(initial) { attempted = true; true })
        assertFalse(attempted)
        assertTrue(runCatching { a.requireUnchanged(initial) }.exceptionOrNull() is StorageBlocked)
        assertEquals(business, a.load())
        a.requireUnchanged(business)
    }

    @Test fun presentationReceiptRejectsLateSaveButMappingAloneDoesNot() {
        val a = RuleLedgerPreferences(context)
        val b = RuleLedgerPreferences(context)
        val display = CourseOverridePreferences(context)
        a.readForEditing().required()
        b.readForEditing().required()
        assertNotNull(b.saveBusinessState(RuleLedger()) { display.save(emptyList(), it) })
        assertNull(a.saveBusinessState(business) { true })
        val mapping = StoredEventMapping(OutputTarget.LOCAL_CALENDAR, ManagedEventIdentity("u", "k"), "a", "f", "target")
        b.checkpointMappings(listOf(mapping))
        val next = b.saveBusinessState(business) { display.save(emptyList(), it) }!!
        assertEquals(listOf(mapping), next.mappings)
        assertEquals(business.rules, next.rules)
        assertNotNull(b.saveBusinessState(next) { display.save(emptyList(), it) })
        assertTrue(runCatching { b.requireUnchanged(business) }.isFailure)
    }

    @Test fun futureKeysAndOrphanedCopiesDoNotCountAsFirstUse() {
        val ledger = RuleLedgerPreferences(context)
        val prefs = prefs("rule_ledger")
        prefs.edit().putString("serialized_ledger_v9", "future").commit()
        assertEquals(StorageStatus.UNSUPPORTED, ledger.readForEditing().status)
        assertFalse(ledger.save(business))
        prefs.edit().clear().putString("before_v2", "v1").commit()
        assertEquals(StorageStatus.DAMAGED, ledger.read().status)
        val store = SourceSnapshotPreferences(context)
        assertEquals(StorageStatus.ABSENT, store.read().status)
        raw.edit().putString("saved_source_snapshots_v2", "future").commit()
        assertFalse(store.save(latest))
        assertEquals(StorageStatus.UNSUPPORTED, store.read().status)
        assertTrue(runCatching { store.peek() }.isFailure)
        raw.edit().clear().putString("recovery_original", "older").commit()
        assertEquals(StorageStatus.DAMAGED, store.read().status)
        assertFalse(store.save(latest))
        assertFalse(raw.contains(key))
    }

    @Test fun normalEditCommitsRulesAndPresentationInTheSameGeneration() {
        val ledger = RuleLedgerPreferences(context)
        val presentation = CourseOverridePreferences(context)
        assertEquals(business, ledger.saveBusinessState(business) { presentation.save(emptyList(), it) })
        assertEquals(business, RuleLedgerPreferences(context).load())
        assertNotNull(presentation.read().value)
        assertFalse(prefs("rule_ledger").contains("pending_ticket_v1"))
    }
}
