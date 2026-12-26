/*
 * Aufgabe: Regelbestand mit gesperrten Fehlerzuständen und versionssicherem Schreiben verwalten.
 * Ein-/Ausgabe: private Präferenzen und fachliche Änderungen -> geprüfter Bestand oder Fehler.
 * Nebenwirkungen: synchronisierte lokale Commits, Sicherung vor v1-Konvertierung.
 * Nicht zuständig: Gerätedaten exportieren, Kalenderzugriff oder automatische Wiederherstellung.
 */
package com.tequila.tumcalendarcontrol.sync

import android.content.Context
import android.content.SharedPreferences

class RuleLedgerPreferences internal constructor(private val preferences: SharedPreferences) {
    constructor(context: Context) : this(context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE))

    internal fun read(): StorageRead<RuleLedger> = synchronized(LOCK) {
        storageRead { RuleLedgerCodec.read(preferences.getString(KEY_DATA, null)) }
    }

    fun load(): RuleLedger = read().required()

    fun save(ledger: RuleLedger): Boolean = synchronized(LOCK) { saveUnlocked(ledger) }

    /** Eine veraltete Oberflächenkopie darf neuere Zuordnungen oder Ergebnisse nicht ersetzen. */
    fun saveBusinessState(ledger: RuleLedger, savePresentations: () -> Boolean): RuleLedger? = synchronized(LOCK) {
        val before = read().value ?: return@synchronized null
        val merged = ledger.copy(mappings = before.mappings, lastSummary = before.lastSummary)
        if (!saveUnlocked(merged)) return@synchronized null
        if (runCatching { savePresentations() }.getOrDefault(false)) return@synchronized merged
        if (!saveUnlocked(before)) throw StorageBlocked(StorageStatus.UNAVAILABLE)
        null
    }

    /** Nach erfolgreichem externem Schritt keine Regeln aus älteren Arbeitsspeicherkopien speichern. */
    fun checkpointMappings(mappings: List<StoredEventMapping>) {
        synchronized(LOCK) {
            if (!saveUnlocked(load().copy(mappings = mappings))) throw StorageBlocked(StorageStatus.UNAVAILABLE)
        }
    }

    /** Validierung auch im letzten Schreibpfad. Die erste v1-Kopie bleibt bei Wiederholung erhalten. */
    private fun saveUnlocked(ledger: RuleLedger): Boolean = runCatching {
        val raw = preferences.getString(KEY_DATA, null)
        if (RuleLedgerCodec.read(raw).value == null) return false
        val encoded = RuleLedgerCodec.encode(ledger)
        val checked = RuleLedgerCodec.decodeOrNull(encoded) ?: return false
        if (RuleLedgerCodec.encode(checked) != encoded) return false
        if (raw == encoded) return true
        if (raw?.lineSequence()?.firstOrNull() == "v1" && !preferences.contains(V1_COPY)) {
            if (!preferences.edit().putString(V1_COPY, raw).commit()) return false
        }
        // commit(false) kann den In-Memory-Wert bereits geändert haben.
        if (runCatching { preferences.edit().putString(KEY_DATA, encoded).commit() }.getOrDefault(false)) return true
        preferences.edit().putString(KEY_DATA, raw).commit()
        false
    }.getOrDefault(false)

    private companion object {
        const val FILE_NAME = "rule_ledger"
        const val KEY_DATA = "serialized_ledger"
        const val V1_COPY = "before_v2"
        val LOCK = Any()
    }
}
