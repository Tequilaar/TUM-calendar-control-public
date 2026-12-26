/*
 * Aufgabe: Alte und neue Instanzanker samt Rückfallkopien und Versionssperren prüfen.
 * Ein-/Ausgabe: Fest kodierte Altdaten und neue Testanker -> geprüfte Wiederholbarkeit.
 * Nebenwirkungen: Nur private Robolectric-Testpräferenzen.
 * Nicht zuständig: Gerät, externe Sicherung, Netzwerk und Kalender.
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
class IdentityStorageTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val snapshots get() = context.getSharedPreferences("source_snapshots", Context.MODE_PRIVATE)
    private val rules get() = context.getSharedPreferences("rule_ledger", Context.MODE_PRIVATE)
    private val sourceKey = "saved_source_snapshots_v1"
    private val ledgerKey = "serialized_ledger"
    private val original = "v1|active|LATEST\nv1|latest|meta|0|1\nv1|latest|occurrence|dWlk|MTk3MC0wMS0wMVQwMDowMDowMFo|QQ|0|60000|0|"
    private val previous = "v2\nr|dWlk|true|MUST_ATTEND|"
    private val rule = SyncRule("uid", true, AttendanceState.MUST_ATTEND,
        instanceOverrides = mapOf(SINGLE_KEY to AttendanceState.CHOOSE_TO_ATTEND))
    private val item = SourceCalendarOccurrence("uid", Instant.EPOCH.toString(), "A", Instant.EPOCH,
        Instant.EPOCH.plusSeconds(60), false, kind = SourceInstanceKind.SINGLE)
    private val typed = SavedSourceSnapshots(SavedSourceSnapshot(Instant.EPOCH, 1, emptyMap(), listOf(item)),
        singleAliases = mapOf("uid" to item.instanceKey))

    @Before fun init() {
        context.deleteSharedPreferences("source_snapshots")
        context.deleteSharedPreferences("rule_ledger")
        snapshots.edit().putString(sourceKey, original).commit()
        rules.edit().putString(ledgerKey, previous).commit()
    }

    @Test fun v1AndV2RoundTripAndKeepOriginalOnFirstUpgrade() {
        val store = SourceSnapshotPreferences(context)
        val before = store.read().required()
        assertEquals(original, SourceSnapshotCodec.encode(before))
        assertEquals(item.copy(kind = SourceInstanceKind.LEGACY), before.latest!!.occurrences.single())
        assertTrue(store.save(typed))
        assertEquals(typed, SourceSnapshotPreferences(context).read().required())
        val encoded = snapshots.getString(sourceKey, null)!!
        assertTrue(encoded.startsWith("v2|active|LATEST\nv2|alias|"))
        assertTrue(encoded.endsWith("|SINGLE"))
        assertTrue(store.save(typed))
        assertEquals(1, snapshots.all.values.count { it == original })
        assertEquals(encoded, SourceSnapshotCodec.encode(SourceSnapshotCodec.read(encoded).required()))
        assertTrue(SourceSnapshotDifferenceModel.compare(before.latest, typed.latest!!).isEmpty)
    }

    @Test fun unknownKindConflictingOrMissingAliasAndMixedVersionsBlockWriteback() {
        val valid = SourceSnapshotCodec.encode(typed)
        val unknown = valid.replace("|SINGLE", "|FUTURE")
        assertEquals(StorageStatus.UNSUPPORTED, SourceSnapshotCodec.read(unknown).status)
        for (invalid in listOf(unknown, valid.replace("|SINGLE", "|SERIES"), valid.replace("|SINGLE", "|LEGACY"),
            valid.lines().filterNot { "|alias|" in it }.joinToString("\n"),
            valid.replace("v2|latest", "v1|latest"), valid + "\n" + valid.lines()[1])) {
            snapshots.edit().putString(sourceKey, invalid).commit()
            val store = SourceSnapshotPreferences(context)
            assertNull(store.read().value)
            assertFalse(store.save(typed))
            assertEquals(invalid, snapshots.getString(sourceKey, null))
        }
    }

    @Test fun damagedSlotCanRecoverOtherSlotWithoutLosingAliases() {
        val pair = typed.copy(previous = typed.latest)
        val damaged = SourceSnapshotCodec.encode(pair).replace("latest|meta|0", "latest|meta|invalid")
        snapshots.edit().putString(sourceKey, damaged).commit()
        val store = SourceSnapshotPreferences(context)
        assertEquals(StorageStatus.DAMAGED, store.read().status)
        assertEquals(typed, store.recoverable())
        assertTrue(store.restoreReadable())
        assertEquals(typed, store.read().required())
        assertTrue(snapshots.all.values.contains(damaged))
    }

    @Test fun staleSnapshotCannotOverwriteAnInterveningChange() {
        val store = SourceSnapshotPreferences(context)
        store.read().required()
        snapshots.edit().putString(sourceKey, "v9|active|LATEST").commit()
        assertFalse(store.save(typed))
        assertEquals("v9|active|LATEST", snapshots.getString(sourceKey, null))
        assertEquals(1, snapshots.all.size)
    }

    @Test fun newKeysNeedVersionedLedgerAndChecksumProtectedExport() {
        val ledger = RuleLedger(rules = listOf(rule))
        val encoded = RuleLedgerCodec.encode(ledger)
        assertTrue(encoded.startsWith("v3\n"))
        assertEquals(ledger, RuleLedgerCodec.decode(encoded))
        assertNull(RuleLedgerCodec.decodeOrNull(encoded.replaceFirst("v3", "v2")))
        val backup = RuleLedgerBackupCodec.encode(ledger)
        assertTrue(backup.startsWith("tum-calendar-rule-backup-v4\ncrc32|"))
        assertEquals(listOf(rule), RuleLedgerBackupCodec.decode(backup)!!.rules)
        assertNull(RuleLedgerBackupCodec.decode(backup.replace("v4", "v3")))
        assertNull(RuleLedgerBackupCodec.decode(backup.dropLast(1)))
        val store = RuleLedgerPreferences(context)
        assertTrue(store.save(ledger))
        assertTrue(store.save(ledger))
        assertEquals(previous, rules.getString("before_v3", null))
        assertEquals(ledger, RuleLedgerPreferences(context).load())
        assertEquals(previous, RuleLedgerCodec.encode(RuleLedgerCodec.decode(previous)))
    }

    @Test fun mappingUpgradePreservesOriginalButIsExcludedFromRuleBackup() {
        val mapping = StoredEventMapping(OutputTarget.LOCAL_CALENDAR, ManagedEventIdentity("uid", SINGLE_KEY), "row", "fp", "a")
        val store = RuleLedgerPreferences(context)
        store.checkpointIfCurrent(emptyList(), listOf(mapping))
        val ledger = store.load()
        assertEquals(mapping, ledger.mappings.single())
        assertTrue(rules.getString(ledgerKey, null)!!.startsWith("v3\n"))
        assertEquals(previous, rules.getString("before_v3", null))
        assertEquals(RuleLedgerBackupCodec.encode(RuleLedgerCodec.decode(previous)), RuleLedgerBackupCodec.encode(ledger))
    }
}
