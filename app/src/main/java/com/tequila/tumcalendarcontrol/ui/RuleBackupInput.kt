/*
 * Aufgabe: Regeldateien beim Lesen begrenzen und vor der Übernahme fachlich vergleichen.
 * Ein-/Ausgabe: ausgewählter SAF-Datenstrom oder Regelbestand -> Entwurf bzw. Änderungszahlen.
 * Nebenwirkungen: ausschließlich lesender Zugriff auf die ausgewählte Datei.
 * Nicht zuständig: Ablage, automatische Übernahme, externe Kalender und Verbindungen.
 */
package com.tequila.tumcalendarcontrol.ui

import android.content.ContentResolver
import android.net.Uri
import com.tequila.tumcalendarcontrol.sync.RuleLedger
import com.tequila.tumcalendarcontrol.sync.RuleLedgerBackup
import com.tequila.tumcalendarcontrol.sync.RuleLedgerBackupCodec
import java.io.InputStreamReader
import java.io.Reader

/** Auch bei unbekannter Dateigröße nur bis zur ersten Überschreitung lesen. */
internal fun readBoundedRuleText(reader: Reader): String? {
    val result = StringBuilder()
    val buffer = CharArray(4096)
    while (true) {
        val remaining = RuleLedgerBackupCodec.MAX_CHARS - result.length
        val n = reader.read(buffer, 0, minOf(buffer.size, remaining + 1))
        if (n < 0) return result.toString()
        if (n == 0 || n > remaining) return null
        result.append(buffer, 0, n)
    }
}

/** Strikte UTF-8-Dekodierung. Bei Lese- und Formatfehlern keine Dateiinhalte weitergeben. */
internal fun ContentResolver.readRuleBackup(uri: Uri): RuleLedgerBackup? = runCatching {
    openInputStream(uri)?.use { stream ->
        InputStreamReader(stream, Charsets.UTF_8.newDecoder()).use { reader ->
            readBoundedRuleText(reader)?.let(RuleLedgerBackupCodec::decode)
        }
    }
}.getOrNull()

internal fun RuleLedger.portableRules() = RuleLedgerBackup(rules, manualEvents, groupRules)

internal data class RuleImportChanges(val added: Int, val changed: Int, val removed: Int)

/** Quellen, Gruppen und manuelle IDs getrennt vergleichen, nie anhand von Titeln. */
internal fun RuleLedgerBackup.changesFrom(before: RuleLedgerBackup): RuleImportChanges {
    var added = 0
    var changed = 0
    var removed = 0
    fun <T> count(old: List<T>, next: List<T>, key: (T) -> String) {
        val a = old.associateBy(key)
        val b = next.associateBy(key)
        added += (b.keys - a.keys).size
        removed += (a.keys - b.keys).size
        changed += (a.keys intersect b.keys).count { a[it] != b[it] }
    }
    count(before.rules, rules) { it.sourceUid }
    count(before.groupRules, groupRules) { it.groupKey }
    count(before.manualEvents, manualEvents) { it.id }
    return RuleImportChanges(added, changed, removed)
}
