/*
 * Aufgabe: begrenzte Sicherungseingabe, Vorschau, Abbruch und lokale Wiederherstellung testen.
 * Ein-/Ausgabe: synthetische Dateien, Snapshots und Zustände -> JUnit-Ergebnisse.
 * Nebenwirkungen: nur lokale Robolectric-Präferenzen.
 * Nicht zuständig: Gerät, echte Sicherungen, Signatur oder Kalenderzugriffe.
 */
package com.tequila.tumcalendarcontrol.ui

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.tequila.tumcalendarcontrol.domain.AttendanceState
import com.tequila.tumcalendarcontrol.sync.*
import java.io.Reader
import java.io.StringReader
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RuleBackupSafetyTest {
    private lateinit var context: Context
    private val rule = SyncRule("a", false, AttendanceState.MUST_ATTEND)
    private val mapping = StoredEventMapping(OutputTarget.LOCAL_CALENDAR, ManagedEventIdentity("a", "s"), "e", "f", "c")
    private val ledger = RuleLedger(rules = listOf(rule), mappings = listOf(mapping))
    private val backup = RuleLedgerBackupCodec.encode(ledger)
    private val empty = RuleLedgerBackupCodec.encode(RuleLedger())
    private val raw get() = context.getSharedPreferences("rule_ledger", Context.MODE_PRIVATE)

    @Before fun init() {
        context = ApplicationProvider.getApplicationContext()
        listOf("rule_ledger", "course_overrides", "source_snapshots").forEach { context.deleteSharedPreferences(it) }
    }

    @Test fun neverReadsBeyondOneExtraCharacter() {
        var consumed = 0
        val endless = object : Reader() {
            override fun close() = Unit
            override fun read(buffer: CharArray, off: Int, len: Int): Int {
                consumed += len
                check(consumed <= 1_000_001)
                return len
            }
        }
        assertNull(readBoundedRuleText(endless))
        assertEquals(1_000_001, consumed)
        assertEquals(1_000_000, readBoundedRuleText(StringReader("x".repeat(1_000_000)))!!.length)
        assertEquals(backup, readBoundedRuleText(StringReader(backup)))
    }

    @Test fun malformedAndFutureDocumentsNeverBecomeDrafts() {
        val state = CalendarControlState(initialRuleLedger = ledger)
        listOf(null, "", "tum-calendar-rule-backup-v1\nv2", "tum-calendar-rule-backup-v3\nv3",
            "tum-calendar-rule-backup-v2\nv2\nr|dWlk", "$backup\nunknown|field",
            "$empty\nm|YQ|QQ|2026-01-01T10:00:00Z|2026-01-01T11:00:00Z|MUST_ATTEND|NEXT",
            empty + "\n".repeat(1_000_001)).forEach {
            state.resolveRuleBackupImport(it)
            assertNull(state.pendingRuleBackup)
            state.confirmRuleBackupImport()
            assertEquals(ledger, state.ruleLedger)
        }
    }

    @Test fun compareChangesByIdentityWithinEachCategory() {
        val previous = ledger.copy(groupRules = listOf(GroupAttendanceRule("b"))).portableRules()
        val next = RuleLedgerBackup(listOf(rule.copy(defaultState = AttendanceState.CHOOSE_TO_ATTEND),
            rule.copy(sourceUid = "b")), emptyList())
        assertEquals(RuleImportChanges(1, 1, 1), next.changesFrom(previous))
    }

    @Test fun cancellingAndFailedStorageKeepOldRules() {
        val state = CalendarControlState(initialRuleLedger = ledger, userDataPersistence = UserDataPersistence { _, _ -> null })
        state.resolveRuleBackupImport(empty)
        state.cancelRuleBackupImport()
        state.confirmRuleBackupImport()
        assertEquals(ledger, state.ruleLedger)
        state.resolveRuleBackupImport(empty)
        state.confirmRuleBackupImport()
        assertEquals(ledger, state.ruleLedger)
        assertNotNull(state.pendingRuleBackup)
    }

    @Test fun changedBaseNeedsAnotherPreview() {
        val state = CalendarControlState(initialRuleLedger = ledger)
        state.resolveRuleBackupImport(empty)
        val newer = ledger.copy(rules = listOf(rule.copy(sourceUid = "b")))
        assertTrue(state.commitUserData(newer))
        state.confirmRuleBackupImport()
        assertEquals(newer, state.ruleLedger)
        assertNull(state.pendingRuleBackup)
    }

    @Test fun validEmptyAndOldRestoresPreserveMappings() {
        val state = CalendarControlState(initialRuleLedger = ledger)
        state.resolveRuleBackupImport(empty)
        assertEquals(ledger, state.ruleLedger)
        state.confirmRuleBackupImport()
        assertTrue(state.ruleLedger.rules.isEmpty())
        assertEquals(listOf(mapping), state.ruleLedger.mappings)
        state.resolveRuleBackupImport("tum-calendar-rule-backup-v1\nv1\nr|dWlk|true|MUST_ATTEND|")
        state.confirmRuleBackupImport()
        assertEquals("uid", state.ruleLedger.rules.single().sourceUid)
        assertEquals(listOf(mapping), state.ruleLedger.mappings)
        assertFalse(state.managedSyncInProgress)
    }

    @Test fun repairRequiresExactDamagedRevisionAndRetainsIt() {
        val store = RuleLedgerPreferences(context)
        val draft = RuleLedgerBackupCodec.decode(backup)!!
        raw.edit().putString("serialized_ledger", "v99").commit()
        assertFalse(store.restoreDamaged("v99", draft))
        raw.edit().putString("serialized_ledger", "bad").commit()
        assertFalse(store.restoreDamaged("stale", draft))
        val unbounded = draft.copy(rules = listOf(rule.copy(defaultState = AttendanceState.STOP_ATTENDING)))
        assertFalse(store.restoreDamaged("bad", unbounded))
        assertEquals("bad", store.damagedOriginal())
        assertTrue(store.restoreDamaged("bad", draft))
        assertFalse(store.restoreDamaged("bad", draft))
        assertEquals(listOf(rule), store.load().rules)
        assertEquals(listOf("bad"), raw.all.filterKeys { it.startsWith("recovery_v1_") }.values.toList())
    }

    @Test fun salvagePreviousWithoutRewritingOriginalBeforeConfirmation() {
        val data = context.getSharedPreferences("source_snapshots", Context.MODE_PRIVATE)
        val text = "v1|active|LATEST\nv1|latest|meta|oops|1\nv1|previous|meta|0|0"
        data.edit().putString("saved_source_snapshots_v1", text).commit()
        val store = SourceSnapshotPreferences(context)
        assertNull(store.read().value)
        val candidate = store.recoverable()
        assertEquals(0, candidate?.active?.sourceEventCount)
        assertEquals(text, data.getString("saved_source_snapshots_v1", null))
        assertTrue(store.restoreReadable())
        assertEquals(candidate, store.read().value)
        assertTrue(data.all.filterKeys { it.startsWith("recovery_v1_") }.containsValue(text))
        assertFalse(store.restoreReadable())
    }
}
