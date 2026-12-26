/*
 * Aufgabe: geschützte Verbindungen lesen und nur über gültigen Bestand schreiben.
 * Ein-/Ausgabe: bekannte verschlüsselte Feldsätze -> Konfiguration oder expliziter Fehler.
 * Nebenwirkungen: private Präferenzen, neuer Keystore-Schlüssel nur bei Ersteinrichtung.
 * Nicht zuständig: Token, Export, erneute Autorisierung oder Zielerstellung.
 */
package com.tequila.tumcalendarcontrol.sync

import android.content.Context

class PrivateSyncConfigurationStore(
    context: Context,
    private val cipher: KeystoreTextCipher = KeystoreTextCipher(),
) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    /** Drei historische Feldsätze sind gültig. Ein einzelnes fehlendes Feld ist keine leere Verbindung. */
    internal fun read(): StorageRead<PrivateSyncConfiguration> = synchronized(LOCK) {
        storageRead {
            val keys = preferences.all.keys
            if (keys.isEmpty()) return@storageRead StorageRead.initial(PrivateSyncConfiguration())
            if (keys.any { it !in ALL }) return@storageRead StorageRead.failed(StorageStatus.UNSUPPORTED)
            if (keys != ORIGINAL && keys != WITH_TARGETS && keys != ALL) {
                return@storageRead StorageRead.failed(StorageStatus.DAMAGED)
            }
            fun field(key: String) = if (key in keys) {
                cipher.decrypt(preferences.getString(key, null) ?: throw StorageBlocked(StorageStatus.DAMAGED))
            } else ""
            val config = PrivateSyncConfiguration(
                tumSubscriptionUrl = field(URL), sourceRangeStartDate = field(START), sourceRangeEndDate = field(END),
                googleOAuthClientId = field(CLIENT), googleCalendarName = field(NAME),
                localCalendarId = field(LOCAL), googleCalendarId = field(GOOGLE),
            )
            if (config.validate().isNotEmpty()) return@storageRead StorageRead.failed(StorageStatus.DAMAGED)
            StorageRead.valid(config, config == PrivateSyncConfiguration())
        }
    }

    fun load(): PrivateSyncConfiguration = read().required()

    /** Bei veralteten Hintergrundantworten die inzwischen gespeicherten Angaben nicht überschreiben. */
    fun save(configuration: PrivateSyncConfiguration, expected: PrivateSyncConfiguration? = null) {
        synchronized(LOCK) {
            require(configuration.validate().isEmpty())
            val before = read()
            val current = before.required()
            if (expected != null && current != expected) throw StorageBlocked(StorageStatus.UNAVAILABLE)
            if (before.status != StorageStatus.ABSENT && current == configuration) return
            val original = preferences.all
            val first = before.status == StorageStatus.ABSENT && !SourceCheckSettingsStore.hasProtectedData(app)
            val fields = linkedMapOf(
                URL to configuration.tumSubscriptionUrl, START to configuration.sourceRangeStartDate,
                END to configuration.sourceRangeEndDate, CLIENT to configuration.googleOAuthClientId,
                NAME to configuration.googleCalendarName, LOCAL to configuration.localCalendarId,
                GOOGLE to configuration.googleCalendarId,
            )
            val update = preferences.edit()
            fields.forEach { (key, value) ->
                val encrypted = cipher.encrypt(value.trim(), firstSetup = first && key == URL)
                update.putString(key, encrypted)
            }
            if (!runCatching { update.commit() }.getOrDefault(false)) {
                val restore = preferences.edit()
                ALL.forEach { restore.putString(it, original[it] as? String) }
                restore.commit()
                throw StorageBlocked(StorageStatus.UNAVAILABLE)
            }
        }
    }

    private companion object {
        const val FILE_NAME = "private_sync_configuration"
        const val URL = "tum_subscription_url"
        const val START = "source_range_start"
        const val END = "source_range_end"
        const val CLIENT = "google_oauth_client_id"
        const val NAME = "google_calendar_name"
        const val LOCAL = "local_calendar_id"
        const val GOOGLE = "google_calendar_id"
        val ORIGINAL = setOf(URL, CLIENT, NAME)
        val WITH_TARGETS = ORIGINAL + setOf(LOCAL, GOOGLE)
        val ALL = WITH_TARGETS + setOf(START, END)
        val LOCK = Any()
    }
}
