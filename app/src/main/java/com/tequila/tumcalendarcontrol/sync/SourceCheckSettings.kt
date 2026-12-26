/*
 * Aufgabe: Prüfschalter/-häufigkeit und verschlüsselte Ergebnisse privat speichern.
 * Ein-/Ausgabe: Prüfschalter, Häufigkeit und Ergebnis -> private Einstellungen und verschlüsselter Status.
 * Nebenwirkungen: Nur private Präferenzen und Keystore-verschlüsselte Ergebnisse.
 * Nicht zuständig: WorkManager-Planung, iCal-Parsing, Benachrichtigungsanzeige oder private URLs.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message

import android.content.Context
import java.time.Instant

enum class SourceCheckCadence(val label: String, val intervalHours: Long) {
    DAILY(message(125), 24),
    WEEKLY(message(126), 24 * 7L),
}

data class SourceCheckSettings(
    val enabled: Boolean = false,
    val cadence: SourceCheckCadence = SourceCheckCadence.DAILY,
)

enum class SourceCheckResult { NEVER, INITIAL, UNCHANGED, CHANGED, FAILED, NEEDS_CONFIGURATION }

data class SourceCheckStatus(
    val checkedAt: Instant? = null,
    val result: SourceCheckResult = SourceCheckResult.NEVER,
)

/** Prüfhash und Zeit Keystore-verschlüsseln; keine lesbare Quellenkopie über Diagnosewerte. */
class SourceCheckSettingsStore(context: Context, private val cipher: KeystoreTextCipher = KeystoreTextCipher()) {
    private val preferences = context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    /** Standardwerte nur für eine vollständig fehlende Einstellung. Keine stillschweigende Aktivierung. */
    internal fun readSettings(): StorageRead<SourceCheckSettings> = storageRead {
        val keys = preferences.all.keys
        if (keys.any { it !in KNOWN_KEYS }) return@storageRead StorageRead.failed(StorageStatus.UNSUPPORTED)
        if (KEY_ENABLED !in keys && KEY_CADENCE !in keys) return@storageRead StorageRead.initial(SourceCheckSettings())
        if (KEY_ENABLED !in keys || KEY_CADENCE !in keys) return@storageRead StorageRead.failed(StorageStatus.DAMAGED)
        val name = preferences.getString(KEY_CADENCE, null)
        val cadence = SourceCheckCadence.entries.firstOrNull { it.name == name }
            ?: return@storageRead StorageRead.failed(StorageStatus.UNSUPPORTED)
        StorageRead.valid(SourceCheckSettings(preferences.getBoolean(KEY_ENABLED, false), cadence))
    }

    fun loadSettings(): SourceCheckSettings = readSettings().required()

    /** Erst nach erfolgreichem Commit darf die Oberfläche die neue Planung anfordern. */
    fun saveSettings(settings: SourceCheckSettings, expected: SourceCheckSettings? = null) = synchronized(LOCK) {
        val before = readSettings()
        val previous = before.required()
        if (expected != null && previous != expected) throw StorageBlocked(StorageStatus.UNAVAILABLE)
        if (settings == previous) return@synchronized
        val editor = preferences.edit().putBoolean(KEY_ENABLED, settings.enabled).putString(KEY_CADENCE, settings.cadence.name)
        if (!runCatching { editor.commit() }.getOrDefault(false)) {
            val revoke = preferences.edit()
            if (before.status == StorageStatus.ABSENT) revoke.remove(KEY_ENABLED).remove(KEY_CADENCE)
            else revoke.putBoolean(KEY_ENABLED, previous.enabled).putString(KEY_CADENCE, previous.cadence.name)
            revoke.commit()
            throw StorageBlocked(StorageStatus.UNAVAILABLE)
        }
    }

    /** Fehler werden in der Anzeige als fehlgeschlagene Prüfung sichtbar, nie als neue Referenz gespeichert. */
    internal fun readStatus(): StorageRead<SourceCheckStatus> = storageRead {
        val time = preferences.getString(KEY_CHECKED_AT, null)
        val result = preferences.getString(KEY_RESULT, null)
        val previous = previousFingerprint()
        if (time == null && result == null && previous == null) return@storageRead StorageRead.initial(SourceCheckStatus())
        if (time == null || result == null) return@storageRead StorageRead.failed(StorageStatus.DAMAGED)
        val kind = SourceCheckResult.entries.find { it.name == result }
            ?: return@storageRead StorageRead.failed(StorageStatus.UNSUPPORTED)
        StorageRead.valid(SourceCheckStatus(Instant.parse(cipher.decrypt(time)), kind))
    }

    fun loadStatus(): SourceCheckStatus = readStatus().value ?: SourceCheckStatus(result = SourceCheckResult.FAILED)

    fun previousFingerprint(): String? = preferences.getString(KEY_FINGERPRINT, null)?.let(cipher::decrypt)

    fun recordSuccess(fingerprint: String, checkedAt: Instant): SourceCheckStatus {
        readStatus().required()
        val previous = previousFingerprint()
        val result = when {
            previous == null -> SourceCheckResult.INITIAL
            previous == fingerprint -> SourceCheckResult.UNCHANGED
            else -> SourceCheckResult.CHANGED
        }
        saveProtectedStatus(fingerprint, checkedAt, result)
        return SourceCheckStatus(checkedAt, result)
    }

    fun recordFailure(checkedAt: Instant, result: SourceCheckResult): SourceCheckStatus {
        readStatus().required()
        require(result == SourceCheckResult.FAILED || result == SourceCheckResult.NEEDS_CONFIGURATION)
        preferences.edit()
            .putString(KEY_CHECKED_AT, cipher.encrypt(checkedAt.toString()))
            .putString(KEY_RESULT, result.name)
            .apply()
        return SourceCheckStatus(checkedAt, result)
    }

    private fun saveProtectedStatus(fingerprint: String, checkedAt: Instant, result: SourceCheckResult) {
        preferences.edit()
            .putString(KEY_FINGERPRINT, cipher.encrypt(fingerprint))
            .putString(KEY_CHECKED_AT, cipher.encrypt(checkedAt.toString()))
            .putString(KEY_RESULT, result.name)
            .apply()
    }

    internal companion object {
        fun hasProtectedData(app: Context): Boolean {
            val stored = app.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)
            return stored.contains(KEY_FINGERPRINT) || stored.contains(KEY_CHECKED_AT)
        }

        private const val FILE_NAME = "source_check_settings"
        const val KEY_ENABLED = "enabled"
        const val KEY_CADENCE = "cadence"
        const val KEY_FINGERPRINT = "fingerprint"
        const val KEY_CHECKED_AT = "checked_at"
        const val KEY_RESULT = "result"
        private val LOCK = Any()
        private val KNOWN_KEYS = setOf(KEY_ENABLED, KEY_CADENCE, KEY_FINGERPRINT, KEY_CHECKED_AT, KEY_RESULT)
    }
}
