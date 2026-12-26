/*
 * Aufgabe: Einen nicht sicher abgeschlossenen Plattformaufruf pro Schreibfolge erkennen.
 * Ein-/Ausgabe: Zieltyp und undurchsichtige Schlüssel -> offener Vorgang oder Sperre.
 * Nebenwirkungen: Synchroner Commit in einer eigenen privaten Präferenzdatei.
 * Nicht zuständig: Inhalte, Token, automatische Wiederholung oder Zuordnung fremder Termine.
 */
package com.tequila.tumcalendarcontrol.sync

import android.content.Context

/** Erste Anlage hat noch keine ID. Ein offener Anlageversuch erlaubt keine weitere Anlage. */
internal data class PendingWrite(val target: OutputTarget, val calendar: String? = null, val event: String? = null) {
    fun encode(): String = listOf("v1", target.name, calendar ?: "-", event ?: "-").joinToString("|")

    companion object {
        fun event(ref: OwnedCalendarRef, identity: ManagedEventIdentity) =
            PendingWrite(ref.target, ManagedEventIdentity(ref.calendarId, ref.target.name).opaqueKey(), identity.opaqueKey())

        fun decode(value: String): PendingWrite {
            val fields = value.split('|')
            if (fields.first() != "v1") throw StorageBlocked(StorageStatus.UNSUPPORTED)
            if (fields.size != 4) throw StorageBlocked(StorageStatus.DAMAGED)
            val target = OutputTarget.entries.singleOrNull { it.name == fields[1] } ?: throw StorageBlocked(StorageStatus.UNSUPPORTED)
            if (fields[2] == "-" && fields[3] == "-") return PendingWrite(target)
            if (!fields[2].isManagedKey() || !fields[3].isManagedKey()) throw StorageBlocked(StorageStatus.DAMAGED)
            return PendingWrite(target, fields[2], fields[3])
        }
    }
}

internal interface WriteJournal {
    fun read(): PendingWrite?
    fun replace(expected: PendingWrite?, value: PendingWrite?)
}

/** Unbekannte Daten bleiben gesperrt. Kein stilles Übernehmen einer abweichenden offenen Operation. */
internal class WriteRecoveryJournal(context: Context) : WriteJournal {
    private val file = context.getSharedPreferences("write_recovery", Context.MODE_PRIVATE)

    override fun read(): PendingWrite? = synchronized(lock) {
        val fields = file.all
        if (fields.isEmpty()) return@synchronized null
        if (fields.keys != setOf(KEY)) throw StorageBlocked(StorageStatus.UNSUPPORTED)
        PendingWrite.decode(fields[KEY] as? String ?: throw StorageBlocked(StorageStatus.DAMAGED))
    }

    override fun replace(expected: PendingWrite?, value: PendingWrite?) = synchronized(lock) {
        if (read() != expected) throw StorageBlocked(StorageStatus.UNAVAILABLE)
        if (!file.edit().putString(KEY, value?.encode()).commit()) {
            // commit(false) kann die Prozesskopie bereits geändert haben. Die Sperre beibehalten.
            file.edit().putString(KEY, expected?.encode()).commit()
            throw StorageBlocked(StorageStatus.UNAVAILABLE)
        }
    }

    private companion object {
        const val KEY = "pending"
        val lock = Any()
    }
}
