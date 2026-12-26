/*
 * Aufgabe: Regelbestand mit gesperrten Fehlerzuständen und versionssicherem Schreiben verwalten.
 * Ein-/Ausgabe: private Präferenzen und fachliche Änderungen -> geprüfter Bestand oder Fehler.
 * Nebenwirkungen: synchronisierte lokale Commits und Rückfallkopien bei Formatwechseln bis v4.
 * Nicht zuständig: Gerätedaten exportieren, Kalenderzugriff oder automatische Wiederherstellung.
 */
package com.tequila.tumcalendarcontrol.sync

import android.content.Context
import android.content.SharedPreferences

class RuleLedgerPreferences(context: Context) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
    private val receipts = app.getSharedPreferences("course_overrides", Context.MODE_PRIVATE)

    private data class Revision(val business: String, val receipt: String?)
    private var editing: Revision? = null

    // Nur innerhalb derselben Schreibfolge wiederverwenden. Der geprüfte Zustand wird nie
    // herausgegeben, die Aufruferliste separat kopiert (Speicherreihenfolge kann abweichen).
    private data class Checkpoint(val text: String, val checked: RuleLedger, val input: List<StoredEventMapping>)
    private var lastCheckpoint: Checkpoint? = null

    private fun revision(ledger: RuleLedger, receipt: String? = receipts.getString(RECEIPT, null)) =
        Revision(RuleLedgerCodec.encode(ledger.copy(mappings = emptyList(), lastSummary = null)), receipt)

    /** Nur das Öffnen einer Bearbeitungssitzung setzt deren Basis. Ein Export darf sie nicht erneuern. */
    internal fun readForEditing(): StorageRead<RuleLedger> = synchronized(LOCK) {
        storageRead {
            val result = read()
            editing = revision(result.required())
            result
        }
    }

    /** Vor externen Änderungen den bestätigten fachlichen Stand und die Zuordnungen erneut abgleichen. */
    internal fun requireUnchanged(expected: RuleLedger) = synchronized(LOCK) {
        val current = load()
        if (RuleLedgerCodec.encode(current.copy(lastSummary = null)) != RuleLedgerCodec.encode(expected.copy(lastSummary = null))) {
            throw StorageBlocked(StorageStatus.UNAVAILABLE)
        }
    }

    /** Nach Prozessende gilt der vorgemerkte Stand genau dann, wenn die zweite Datei ihn quittiert hat. */
    internal fun read(): StorageRead<RuleLedger> = synchronized(LOCK) { readUnlocked() }

    /** Auch bei identischem Nutztext unbekannte Schlüssel und laufende Transaktionen prüfen. */
    private fun readUnlocked(previous: Checkpoint? = null): StorageRead<RuleLedger> =
        storageRead {
            val keys = preferences.all.keys
            if (keys.any { it !in KNOWN_KEYS && !it.startsWith("recovery_v1_") }) {
                return@storageRead StorageRead.failed(StorageStatus.UNSUPPORTED)
            }
            if (KEY_DATA !in keys && keys.any { it == V1_COPY || it == PRE_SINGLE_COPY || it == PRE_CONFIRMATION_COPY || it.startsWith("recovery_v1_") }) {
                return@storageRead StorageRead.failed(StorageStatus.DAMAGED)
            }
            val raw = preferences.getString(KEY_DATA, null)
            if (previous != null && previous.text == raw && PENDING !in keys && TICKET !in keys) {
                return@storageRead StorageRead.valid(previous.checked, previous.checked == RuleLedger())
            }
            val current = RuleLedgerCodec.read(raw)
            if (current.value == null) return@storageRead current
            val pending = preferences.getString(PENDING, null)
            val ticket = preferences.getString(TICKET, null)
            if (pending == null && ticket == null) return@storageRead current
            if (pending == null || ticket.isNullOrBlank()) return@storageRead StorageRead.failed(StorageStatus.DAMAGED)
            val candidate = RuleLedgerCodec.read(pending)
            if (candidate.value == null || ticket == receipts.getString(RECEIPT, null)) candidate else current
        }

    fun load(): RuleLedger = read().required()

    fun save(ledger: RuleLedger): Boolean = synchronized(LOCK) { saveUnlocked(ledger) }

    /** Nur ein ausdrücklich bestätigter Import darf beschädigten Text ablösen. Keine Ersetzung neuerer Formate. */
    internal fun damagedOriginal(): String? = synchronized(LOCK) {
        if (read().status != StorageStatus.DAMAGED || preferences.contains(PENDING) || preferences.contains(TICKET)) null
        else runCatching { preferences.getString(KEY_DATA, null) }.getOrNull()
    }

    internal fun restoreDamaged(original: String, backup: RuleLedgerBackup): Boolean = synchronized(LOCK) {
        runCatching {
            if (damagedOriginal() != original) return false
            val replacement = RuleLedger(rules = backup.rules, groupRules = backup.groupRules, manualEvents = backup.manualEvents)
            // Ohne lesbare Historie lässt sich eine graue Rückdatierung nicht sicher ausschließen.
            if (!AttendanceHistory(java.time.Instant.now()).permitsReplacement(RuleLedger(), replacement)) return false
            val encoded = RuleLedgerCodec.encode(replacement)
            if (RuleLedgerCodec.decodeOrNull(encoded) == null) return false
            preserveAndReplace(preferences, KEY_DATA, original, encoded)
        }.getOrDefault(false)
    }

    /** Eine veraltete Oberflächenkopie darf neuere Zuordnungen oder Ergebnisse nicht ersetzen. */
    fun saveBusinessState(ledger: RuleLedger, savePresentations: (String) -> Boolean): RuleLedger? = synchronized(LOCK) {
        val before = read().value ?: return@synchronized null
        if (editing != null && editing != revision(before)) return@synchronized null
        if (preferences.contains(PENDING) && !saveUnlocked(before)) return@synchronized null
        val merged = ledger.copy(mappings = before.mappings, lastSummary = before.lastSummary)
        val encoded = RuleLedgerCodec.encode(merged)
        if (RuleLedgerCodec.decodeOrNull(encoded) == null) return@synchronized null
        if (!preserveBeforeUpgrade(preferences.getString(KEY_DATA, null), encoded)) return@synchronized null
        val ticket = java.util.UUID.randomUUID().toString()
        val prepared = preferences.edit().putString(PENDING, encoded).putString(TICKET, ticket)
        if (!prepared.commit()) return@synchronized null
        if (!runCatching { savePresentations(ticket) }.getOrDefault(false)) {
            preferences.edit().remove(PENDING).remove(TICKET).commit()
            return@synchronized null
        }
        // Bei unterbrochenem Abschluss bleibt das quittierte Paar für den Neustart lesbar.
        if (!saveUnlocked(merged) && receipts.getString(RECEIPT, null) != ticket) return@synchronized null
        if (editing != null) editing = revision(merged, ticket)
        merged
    }

    /** Nur Ausgabefelder aus dem Rückruf übernehmen. Neuere fachliche Bearbeitungen bleiben erhalten. */
    internal fun saveOutput(expected: List<StoredEventMapping>, result: RuleLedger): Boolean = synchronized(LOCK) {
        val latest = read().value ?: return@synchronized false
        fun persisted(items: List<StoredEventMapping>) = RuleLedgerCodec.encode(RuleLedger(mappings = items))
        val current = persisted(latest.mappings)
        if (current != persisted(expected) && current != persisted(result.mappings)) return@synchronized false
        saveUnlocked(latest.copy(mappings = result.mappings, lastSummary = result.lastSummary))
    }

    /** Konflikte zwischen Vorgangsstart und dem nächsten Prüfpunkt dürfen keine fremden Zuordnungen überschreiben. */
    internal fun checkpointIfCurrent(expected: List<StoredEventMapping>, next: List<StoredEventMapping>) = synchronized(LOCK) {
        val previous = lastCheckpoint
        val current = readUnlocked(previous).required()
        // Nur der bytegleiche letzte Prüfpunkt mit derselben Eingabe spart den erneuten Vergleich.
        // Bei anderer Reihenfolge oder externer Bearbeitung gilt weiter die kanonische Darstellung.
        val known = previous != null && current === previous.checked && expected == previous.input
        fun encoded(items: List<StoredEventMapping>) = RuleLedgerCodec.encode(RuleLedger(mappings = items))
        if (!known && encoded(current.mappings) != encoded(expected)) throw StorageBlocked(StorageStatus.UNAVAILABLE)
        if (next !== expected && !writeValidated(current.copy(mappings = next.toList()), checkpoint = true)) {
            throw StorageBlocked(StorageStatus.UNAVAILABLE)
        }
    }

    /** Nach erfolgreichem externem Schritt keine Regeln aus älteren Arbeitsspeicherkopien speichern. */
    fun checkpointMappings(mappings: List<StoredEventMapping>) {
        synchronized(LOCK) {
            if (!saveUnlocked(load().copy(mappings = mappings))) throw StorageBlocked(StorageStatus.UNAVAILABLE)
        }
    }

    /** Beim ersten Versionswechsel einmalig die bisherige lesbare Fassung vor dem Austausch sichern. */
    private fun preserveBeforeUpgrade(raw: String?, encoded: String): Boolean {
        if (raw == null || raw.substringBefore('\n') == encoded.substringBefore('\n')) return true
        val key = when (encoded.substringBefore('\n')) {
            "v4" -> PRE_CONFIRMATION_COPY
            "v3" -> if (raw.startsWith("v4\n")) return true else PRE_SINGLE_COPY
            else -> return true
        }
        if (preferences.contains(key)) return RuleLedgerCodec.decodeOrNull(preferences.getString(key, null)) != null
        return preferences.edit().putString(key, raw).commit() && preferences.getString(key, null) == raw
    }

    /** Validierung auch im letzten Schreibpfad. Die erste v1-Kopie bleibt bei Wiederholung erhalten. */
    private fun saveUnlocked(ledger: RuleLedger): Boolean =
        readUnlocked().value != null && writeValidated(ledger, checkpoint = false)

    /** Nur unter LOCK nach erfolgreichem Lesen. Jeden neuen Stand vollständig gegenlesen und synchron sichern. */
    private fun writeValidated(ledger: RuleLedger, checkpoint: Boolean): Boolean = runCatching {
        lastCheckpoint = null
        val raw = preferences.getString(KEY_DATA, null)
        val encoded = RuleLedgerCodec.encode(ledger)
        val checked = RuleLedgerCodec.decodeOrNull(encoded) ?: return false
        if (RuleLedgerCodec.encode(checked) != encoded) return false
        if (raw == encoded && !preferences.contains(PENDING)) return true
        if (!preserveBeforeUpgrade(raw, encoded)) return false
        if (raw?.lineSequence()?.firstOrNull() == "v1" && !preferences.contains(V1_COPY)) {
            if (!preferences.edit().putString(V1_COPY, raw).commit()) return false
        }
        // commit(false) kann den In-Memory-Wert bereits geändert haben.
        val oldPending = preferences.getString(PENDING, null)
        val oldTicket = preferences.getString(TICKET, null)
        val update = preferences.edit().putString(KEY_DATA, encoded).remove(PENDING).remove(TICKET)
        if (runCatching { update.commit() }.getOrDefault(false)) {
            if (checkpoint) lastCheckpoint = Checkpoint(encoded, checked, ledger.mappings)
            return true
        }
        preferences.edit().putString(KEY_DATA, raw).putString(PENDING, oldPending).putString(TICKET, oldTicket).commit()
        false
    }.getOrDefault(false)

    private companion object {
        const val PENDING = "pending_ledger_v1"
        const val TICKET = "pending_ticket_v1"
        const val RECEIPT = "ledger_receipt_v1"
        const val FILE_NAME = "rule_ledger"
        const val KEY_DATA = "serialized_ledger"
        const val V1_COPY = "before_v2"
        const val PRE_SINGLE_COPY = "before_v3"
        const val PRE_CONFIRMATION_COPY = "before_v4"
        val KNOWN_KEYS = setOf(PRE_CONFIRMATION_COPY, KEY_DATA, PENDING, TICKET, V1_COPY, PRE_SINGLE_COPY)
        val LOCK = Any()
    }
}
