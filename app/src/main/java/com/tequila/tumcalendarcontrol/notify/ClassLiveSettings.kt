/*
 * Aufgabe: Einstellungen der Live-Kursbenachrichtigung halten und privat speichern (Schalter, Vorlauf, auch blaue Kurse).
 * Ein-/Ausgabe: ClassLiveSettings <-> app-private SharedPreferences „class_live“.
 * Nebenwirkungen: Nur diese privaten Präferenzen; keine Kursinhalte, Konten oder Kalenderdaten.
 * Nicht zuständig: Planung (ClassLivePlanner), Benachrichtigung (ClassLiveNotifier) oder Bedienoberfläche.
 */
package com.tequila.tumcalendarcontrol.notify

import android.content.Context
import com.tequila.tumcalendarcontrol.sync.StorageRead
import com.tequila.tumcalendarcontrol.sync.StorageStatus
import com.tequila.tumcalendarcontrol.sync.storageRead

/** Standardmäßig aus; Vorlauf in Minuten aus LeadOptions; grüne Kurse immer, blaue nur mit includeChooseToAttend. */
data class ClassLiveSettings(
    val enabled: Boolean = false,
    val leadMinutes: Int = 15,
    val includeChooseToAttend: Boolean = false,
)

/** Wählbare Vorlaufzeiten in Minuten. */
val ClassLiveLeadOptions = listOf(10, 15, 30)

class ClassLiveSettingsStore(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    /** Unlesbare Einstellungen weder aktivieren noch mit Standardwerten überschreiben. */
    internal fun read(): StorageRead<ClassLiveSettings> = storageRead {
        val fields = preferences.all
        if (fields.isEmpty()) return@storageRead StorageRead.initial(ClassLiveSettings())
        val known = setOf(KEY_ENABLED, KEY_LEAD, KEY_CHOOSE)
        if (fields.keys.any { it !in known }) return@storageRead StorageRead.failed(StorageStatus.UNSUPPORTED)
        if (fields.keys != known) return@storageRead StorageRead.failed(StorageStatus.DAMAGED)
        val lead = fields[KEY_LEAD] as Int
        if (lead !in ClassLiveLeadOptions) return@storageRead StorageRead.failed(StorageStatus.UNSUPPORTED)
        StorageRead.valid(ClassLiveSettings(fields[KEY_ENABLED] as Boolean, lead, fields[KEY_CHOOSE] as Boolean))
    }

    fun load(): ClassLiveSettings = read().required()

    fun save(settings: ClassLiveSettings): Boolean = synchronized(LOCK) {
        val previous = read().value ?: return false
        if (settings.leadMinutes !in ClassLiveLeadOptions) return false
        val empty = preferences.all.isEmpty()
        if (previous == settings) return true
        if (runCatching { write(settings) }.getOrDefault(false)) return true
        if (empty) preferences.edit().remove(KEY_ENABLED).remove(KEY_LEAD).remove(KEY_CHOOSE).commit()
        else write(previous)
        false
    }

    private fun write(settings: ClassLiveSettings) = preferences.edit()
        .putBoolean(KEY_ENABLED, settings.enabled)
        .putInt(KEY_LEAD, settings.leadMinutes)
        .putBoolean(KEY_CHOOSE, settings.includeChooseToAttend)
        .commit()

    private companion object {
        val LOCK = Any()
        const val FILE_NAME = "class_live"
        const val KEY_ENABLED = "enabled"
        const val KEY_LEAD = "lead_minutes"
        const val KEY_CHOOSE = "include_choose"
    }
}
