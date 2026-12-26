/*
 * Aufgabe: Bei bestätigter lokaler Wiederherstellung das beschädigte Original erhalten.
 * Ein-/Ausgabe: private Präferenzen, bestätigter Originaltext und geprüfter Ersatz -> Ergebnis.
 * Nebenwirkungen: lokale Sicherung und Austausch unter der Sperre des aufrufenden Speichers.
 * Nicht zuständig: Auswahl der Daten, Reparatur fremder Formate, Export oder Kalenderschreiben.
 */
package com.tequila.tumcalendarcontrol.sync

import android.content.SharedPreferences

/** Nur nach erneuter Prüfung auf den unveränderten Stand. Vorhandene Kopien nie ersetzen. */
internal fun preserveAndReplace(store: SharedPreferences, key: String, original: String, replacement: String): Boolean {
    if (store.getString(key, null) != original) return false
    val copy = "recovery_v1_" + java.util.UUID.randomUUID()
    if (!store.edit().putString(copy, original).commit() || store.getString(copy, null) != original) return false
    if (store.getString(key, null) != original) return false
    if (runCatching { store.edit().putString(key, replacement).commit() }.getOrDefault(false)) return true
    store.edit().putString(key, original).commit()
    return false
}
