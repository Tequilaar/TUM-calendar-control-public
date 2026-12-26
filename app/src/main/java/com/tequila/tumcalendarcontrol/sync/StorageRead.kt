/*
 * Aufgabe: Erststart, leere Bestände und nicht lesbare Benutzerdaten unterscheiden.
 * Ein-/Ausgabe: private Leseergebnisse -> nutzbarer Wert oder datensparsame Fehlerklasse.
 * Nebenwirkungen: keine, insbesondere kein automatisches Initialisieren oder Protokollieren.
 * Nicht zuständig: Wiederherstellungsentscheidung und Darstellung.
 */
package com.tequila.tumcalendarcontrol.sync

internal enum class StorageStatus {
    ABSENT, EMPTY, READY, DAMAGED, UNSUPPORTED, KEY_MISSING, DECRYPTION_FAILED, UNAVAILABLE,
}

/** Keine Quelldaten, Meldungen der Plattform oder Schlüssel in der Ausnahme tragen. */
internal class StorageBlocked(val status: StorageStatus) : IllegalStateException(status.name)

internal class StorageRead<T : Any> private constructor(val status: StorageStatus, val value: T?) {
    fun required(): T = value ?: throw StorageBlocked(status)

    companion object {
        fun <T : Any> initial(value: T) = StorageRead(StorageStatus.ABSENT, value)
        fun <T : Any> valid(value: T, empty: Boolean = false) =
            StorageRead(if (empty) StorageStatus.EMPTY else StorageStatus.READY, value)
        fun <T : Any> failed(status: StorageStatus) = StorageRead<T>(status, null)
    }
}

/** Plattformfehler sperren die Speicherung, bis erneut erfolgreich gelesen wurde. */
internal inline fun <T : Any> storageRead(block: () -> StorageRead<T>): StorageRead<T> = try {
    block()
} catch (failure: StorageBlocked) {
    StorageRead.failed(failure.status)
} catch (_: ClassCastException) {
    StorageRead.failed(StorageStatus.DAMAGED)
} catch (_: Exception) {
    StorageRead.failed(StorageStatus.UNAVAILABLE)
}
