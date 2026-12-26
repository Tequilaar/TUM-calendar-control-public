/*
 * Aufgabe: Versionierte Erinnerungswahl lesen und nur bei einer Änderung sichern.
 * Ein-/Ausgabe: Private Auswahl oder Altwert -> geprüfte Strategie.
 * Nebenwirkungen: App-private Präferenzen, kein Kalenderzugriff.
 * Nicht zuständig: Zielprüfung und Vergabe von Erinnerungsrechten.
 */
package com.tequila.tumcalendarcontrol.sync

import android.content.Context

val CalendarReminderOptions = listOf(10, 15, 30)
const val RESTORE_DEFAULT = -2

enum class ReminderMode { UNMANAGED, MANAGE, DISABLE, DEFAULT }

data class ReminderPolicy(val minutes: Int?) {
    val mode = when (minutes) {
        null -> ReminderMode.UNMANAGED
        NO_REMINDER -> ReminderMode.DISABLE
        RESTORE_DEFAULT -> ReminderMode.DEFAULT
        in CalendarReminderOptions -> ReminderMode.MANAGE
        else -> throw StorageBlocked(StorageStatus.UNSUPPORTED)
    }

    fun encode() = "v2|${mode.name}|${minutes ?: ""}"

    companion object {
        fun decode(raw: String): ReminderPolicy {
            if (!raw.startsWith("v2|")) throw StorageBlocked(StorageStatus.UNSUPPORTED)
            val policy = ReminderPolicy(raw.substringAfterLast('|').toIntOrNull())
            if (policy.encode() != raw) throw StorageBlocked(StorageStatus.DAMAGED)
            return policy
        }
    }
}

class CalendarReminderPreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences("calendar_reminders", Context.MODE_PRIVATE)

    internal fun read(): StorageRead<ReminderPolicy> = storageRead {
        val all = preferences.all
        if (all.keys.any { it !in setOf(OLD, CURRENT) }) return@storageRead StorageRead.failed(StorageStatus.UNSUPPORTED)
        when {
            CURRENT in all -> StorageRead.valid(ReminderPolicy.decode(all[CURRENT] as String))
            OLD in all -> {
                val value = all[OLD] as Int
                if (value == RESTORE_DEFAULT) return@storageRead StorageRead.failed(StorageStatus.UNSUPPORTED)
                StorageRead.valid(ReminderPolicy(value))
            }
            else -> StorageRead.initial(ReminderPolicy(null))
        }
    }

    fun load(): Int? = read().required().minutes

    /** Alte Werte bleiben bis zur aktiven Wahl unverändert. Kein Schreibversuch auf einen unbekannten Bestand. */
    fun save(minutes: Int?): Boolean {
        val previous = read().value ?: return false
        if (previous.minutes == minutes) return true
        val old = preferences.getString(CURRENT, null)
        if (preferences.edit().putString(CURRENT, ReminderPolicy(minutes).encode()).commit()) return true
        preferences.edit().putString(CURRENT, old).commit()
        return false
    }

    private companion object {
        const val OLD = "must_attend_minutes"
        const val CURRENT = "policy_v2"
    }
}
