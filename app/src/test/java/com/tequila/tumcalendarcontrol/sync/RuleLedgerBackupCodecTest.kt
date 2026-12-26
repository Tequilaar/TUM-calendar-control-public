/*
 * Aufgabe: synthetische Regressionstests für RuleLedgerBackupCodec.
 * Ein-/Ausgabe: künstliche Zustände und Fixtures -> JUnit-Prüfergebnisse.
 * Nebenwirkungen: nur lokaler Testprozess und gegebenenfalls Robolectric-Präferenzen.
 * Nicht zuständig: echte Konten, private Quellen, Geräte oder reale Kalenderausgaben.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class RuleLedgerBackupCodecTest {
    @Test
    fun `备份只往返 UID 与课程组规则和手动事项 不含映射或摘要`() {
        val groupRule = GroupAttendanceRule(
            SourceCourseGroupKey.fromTitle("Synthetic Course VI, Group 1"),
            AttendanceState.MUST_ATTEND,
        )
        val ledger = RuleLedger(
            rules = listOf(SyncRule("synthetic-uid", false, AttendanceState.MUST_ATTEND)),
            manualEvents = listOf(ManualScheduleItem("manual-1", "合成事项", Instant.parse("2026-10-01T08:00:00Z"), Instant.parse("2026-10-01T09:00:00Z"), AttendanceState.CHOOSE_TO_ATTEND)),
            mappings = listOf(StoredEventMapping(OutputTarget.LOCAL_CALENDAR, ManagedEventIdentity("synthetic-uid", "instance"), "event-id", "fingerprint")),
            lastSummary = SyncRunSummary(Instant.parse("2026-10-01T10:00:00Z"), 1, 0, 0, 0),
            groupRules = listOf(groupRule),
        )

        val text = RuleLedgerBackupCodec.encode(ledger)
        val decoded = RuleLedgerBackupCodec.decode(text)

        assertEquals(ledger.rules, decoded!!.rules)
        assertEquals(listOf(groupRule), decoded.groupRules)
        assertEquals(ledger.manualEvents, decoded.manualEvents)
        assertFalse(text.contains("event-id"))
        assertFalse(text.contains("fingerprint"))
        assertFalse(text.contains("2026-10-01T10:00:00Z"))
    }

    @Test
    fun `非备份头或恶意映射内容会被拒绝`() {
        assertNull(RuleLedgerBackupCodec.decode("v1"))
        val unsafe = "tum-calendar-rule-backup-v1\nv1\np|LOCAL_CALENDAR|dWlk|aW5zdGFuY2U|ZXZlbnQ|ZmluZ2VycHJpbnQ"
        assertNull(RuleLedgerBackupCodec.decode(unsafe))
    }

    @Test fun checksumDetectsWholeRowLossAndValidButAlteredFields() {
        val rules = listOf("a", "b").map { SyncRule(it, false, AttendanceState.MUST_ATTEND) }
        val text = RuleLedgerBackupCodec.encode(RuleLedger(rules = rules))
        assertEquals(rules, RuleLedgerBackupCodec.decode(text)!!.rules)
        assertEquals(rules, RuleLedgerBackupCodec.decode("\uFEFF" + text.replace("\n", "\r\n"))!!.rules)
        assertNull(RuleLedgerBackupCodec.decode(text.substringBeforeLast('\n')))
        assertNull(RuleLedgerBackupCodec.decode(text.replace("false", "true")))
        assertNull(RuleLedgerBackupCodec.decode(text.replace("crc32|", "crc32|0")))
        assertNull(RuleLedgerBackupCodec.decode(text.replace("v3\n", "v2\n")))
    }

    @Test fun noSilentReplacementForDuplicateOrEmptyOverrides() {
        val base = "v2\nr|dWlk|true|MUST_ATTEND|\ng|a|"
        listOf("f|dWlk|2026-03-01", "t|dWlk|2026-03-01T10:00:00Z", "i|dWlk|Yg",
            "gf|a|2026-03-01", "gt|a|2026-03-01T10:00:00Z").forEach { child ->
            val single = "$base\n$child|MUST_ATTEND"
            assertEquals(StorageStatus.READY, RuleLedgerCodec.read(single).status)
            val repeated = "$single\n$child|CHOOSE_TO_ATTEND"
            assertEquals(StorageStatus.DAMAGED, RuleLedgerCodec.read(repeated).status)
            assertNull(RuleLedgerBackupCodec.decode("tum-calendar-rule-backup-v2\n$repeated"))
        }
        assertNull(RuleLedgerCodec.decodeOrNull("$base\ni|dWlk||MUST_ATTEND"))
        val summary = "\ns|2026-03-01T10:00:00Z|1|0|0|0||"
        assertNull(RuleLedgerCodec.decodeOrNull(base + summary + summary))
    }

    @Test fun unfamiliarEnumNamesAreIncompatible() {
        listOf("r|dWlk|true|OTHER|", "g|a|OTHER", "p|OTHER|dWlk|Yg|ZQ|Zg").forEach {
            assertEquals(StorageStatus.UNSUPPORTED, RuleLedgerCodec.read("v2\n$it").status)
        }
    }

    @Test fun `旧版备份头仍可安全导入`() {
        val old = "tum-calendar-rule-backup-v1\nv1\nr|dWlk|true|MUST_ATTEND|"
        assertEquals("uid", RuleLedgerBackupCodec.decode(old)!!.rules.single().sourceUid)
    }
}
