/*
 * Aufgabe: Regelsicherung ohne Verbindungsdaten, Zielzuordnungen oder Synchronisierungsergebnisse kodieren.
 * Ein-/Ausgabe: Regelbestand/Sicherungstext -> Sicherung ohne Verbindungen, Zuordnungen oder Ergebnisse.
 * Nebenwirkungen: Keine externen Aktionen; reine Berechnung/Darstellung oder bestehende Aufrufrückmeldung.
 * Nicht zuständig: Datei-I/O, Ersetzen des aktuellen Bestands, Abonnementadressen, OAuth oder Kalenderänderungen.
 */
package com.tequila.tumcalendarcontrol.sync

import java.util.zip.CRC32

data class RuleLedgerBackup(
    val rules: List<SyncRule>,
    val manualEvents: List<ManualScheduleItem>,
    val groupRules: List<GroupAttendanceRule> = emptyList(),
) {
    val summary: RuleLedgerBackupSummary get() = RuleLedgerBackupSummary(rules.size, groupRules.size, manualEvents.size)
}

data class RuleLedgerBackupSummary(val ruleCount: Int, val groupRuleCount: Int, val manualEventCount: Int)

object RuleLedgerBackupCodec {
    private const val HEADER = "tum-calendar-rule-backup-v3"
    private val LEGACY = mapOf("tum-calendar-rule-backup-v1" to "v1", "tum-calendar-rule-backup-v2" to "v2")
    const val MAX_CHARS = 1_000_000

    /** v3 schützt den vollständigen v2-Inhalt gegen versehentlichen Verlust ganzer Zeilen. */
    fun encode(ledger: RuleLedger): String {
        val body = RuleLedgerCodec.encode(
            RuleLedger(rules = ledger.rules, manualEvents = ledger.manualEvents, groupRules = ledger.groupRules),
        )
        return "$HEADER\n${checksum(body)}\n$body"
    }

    /** Übertragungsprüfung, keine Signatur oder Verschlüsselung. */
    private fun checksum(body: String): String {
        val crc = CRC32().apply { update(body.toByteArray(Charsets.UTF_8)) }
        return "crc32|" + crc.value.toString(16).padStart(8, '0')
    }

    fun decode(text: String): RuleLedgerBackup? {
        if (text.length > MAX_CHARS) return null
        val document = text.removePrefix("\uFEFF").replace("\r\n", "\n")
        val header = document.substringBefore('\n')
        val data = document.substringAfter('\n', "")
        val body = if (header == HEADER) {
            val payload = data.substringAfter('\n', "")
            if (payload.substringBefore('\n') != "v2" || data.substringBefore('\n') != checksum(payload)) return null
            payload
        } else {
            val version = LEGACY[header] ?: return null
            if (data.substringBefore('\n') != version) return null
            data
        }
        val decoded = RuleLedgerCodec.decodeOrNull(body) ?: return null
        if (decoded.mappings.isNotEmpty() || decoded.lastSummary != null) return null
        return RuleLedgerBackup(decoded.rules, decoded.manualEvents, decoded.groupRules)
    }
}
