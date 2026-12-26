/*
 * Aufgabe: Regelsicherung ohne Verbindungsdaten, Zielzuordnungen oder Synchronisierungsergebnisse kodieren.
 * Ein-/Ausgabe: Regelbestand/Sicherungstext -> Sicherung ohne Verbindungen, Zuordnungen oder Ergebnisse.
 * Nebenwirkungen: Keine externen Aktionen; reine Berechnung/Darstellung oder bestehende Aufrufrückmeldung.
 * Nicht zuständig: Datei-I/O, Ersetzen des aktuellen Bestands, Abonnementadressen, OAuth oder Kalenderänderungen.
 */
package com.tequila.tumcalendarcontrol.sync

data class RuleLedgerBackup(
    val rules: List<SyncRule>,
    val manualEvents: List<ManualScheduleItem>,
    val groupRules: List<GroupAttendanceRule> = emptyList(),
) {
    val summary: RuleLedgerBackupSummary get() = RuleLedgerBackupSummary(rules.size, groupRules.size, manualEvents.size)
}

data class RuleLedgerBackupSummary(val ruleCount: Int, val groupRuleCount: Int, val manualEventCount: Int)

object RuleLedgerBackupCodec {
    private const val HEADER = "tum-calendar-rule-backup-v2"
    private val SUPPORTED_HEADERS = mapOf("tum-calendar-rule-backup-v1" to "v1", HEADER to "v2")
    const val MAX_CHARS = 1_000_000

    fun encode(ledger: RuleLedger): String = "$HEADER\n" + RuleLedgerCodec.encode(
        RuleLedger(rules = ledger.rules, manualEvents = ledger.manualEvents, groupRules = ledger.groupRules),
    )

    fun decode(text: String): RuleLedgerBackup? {
        if (text.length > MAX_CHARS) return null
        val rows = text.removePrefix("\uFEFF").lineSequence().iterator()
        if (!rows.hasNext()) return null
        val version = SUPPORTED_HEADERS[rows.next()] ?: return null
        if (!rows.hasNext() || rows.next() != version) return null
        val body = text.substringAfter('\n', "")
        val decoded = RuleLedgerCodec.decodeOrNull(body) ?: return null
        if (decoded.mappings.isNotEmpty() || decoded.lastSummary != null) return null
        return RuleLedgerBackup(decoded.rules, decoded.manualEvents, decoded.groupRules)
    }
}
