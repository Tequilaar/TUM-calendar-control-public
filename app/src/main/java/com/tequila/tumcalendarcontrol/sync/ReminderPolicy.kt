/*
 * Aufgabe: Zielerinnerungen vollständig und unabhängig von der Reihenfolge vergleichen.
 * Ein-/Ausgabe: Strategie, tatsächliche Zeilen und letzter Nachweis -> gewünschte Differenz.
 * Nebenwirkungen: Keine. Nur flüchtige Vergleiche.
 * Nicht zuständig: Bestätigung, Kalenderzugriffe und Persistenz.
 */
package com.tequila.tumcalendarcontrol.sync

import java.security.MessageDigest

/** Keine Google-Zeilenkennung. Lokale IDs nur zusammen mit Ereignis, Methode und Vorlauf verwenden. */
data class ReminderRow(val minutes: Int, val method: String = "popup", val id: Long? = null)

data class ReminderInventory(val rows: List<ReminderRow> = emptyList(), val useDefault: Boolean = false) {
    fun canonical() = copy(rows = rows.sortedWith(compareBy({ it.id }, { it.method }, { it.minutes })))

    internal fun digest(): String {
        val value = canonical().rows.joinToString("|", prefix = "$useDefault:") { "${it.id},${it.method},${it.minutes}" }
        return MessageDigest.getInstance("SHA-256").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** Nur für einfache Einzeladapter ohne Plattform-Inventur. Nie eine Zeile als App-Eigentum annehmen. */
        fun single(minutes: Int?) = ReminderInventory(listOfNotNull(minutes?.takeIf { it > 0 }?.let { ReminderRow(it) }))
    }
}

data class ReminderDelta(
    val before: ReminderInventory,
    val after: ReminderInventory,
    val removed: ReminderRow? = null,
    val inserted: ReminderRow? = null,
    val retained: ReminderRow? = null,
    val risk: Boolean = false,
    val conflict: Boolean = false,
) {
    val changed get() = before != after

    /** Die Rücklesung muss auch alle fremden Zeilen und deren IDs erhalten haben. */
    fun confirm(actual: ReminderInventory): ReminderReceipt {
        val found = inserted?.let { expected ->
            actual.rows.single { it.copy(id = null) == expected && (it.id == null || before.rows.none { old -> old.id == it.id }) }
        }
        val expected = after.copy(rows = after.rows.map { if (it == inserted) checkNotNull(found) else it })
        check(actual.canonical() == expected.canonical())
        return ReminderReceipt(actual.digest(), found ?: retained)
    }
}

/** Google hat keine stabilen Zeilen-IDs. Bei fremder Änderung verfällt dort jeder alte Zeilennachweis. */
internal fun planReminders(
    target: OutputTarget, minutes: Int?, inventory: ReminderInventory, receipt: ReminderReceipt? = null,
): ReminderDelta? {
    if (minutes == null) return null
    val policy = ReminderPolicy(minutes)
    val google = target == OutputTarget.GOOGLE_CALENDAR
    val old = inventory.canonical()
    val owned = receipt?.owned?.takeIf { row ->
        old.rows.count { it == row } == 1 && if (google) receipt.digest == old.digest() else row.id != null
    }
    if (google && policy.mode == ReminderMode.DEFAULT) {
        return ReminderDelta(old, ReminderInventory(useDefault = true), risk = old.rows.isNotEmpty())
    }
    val wanted = when (policy.mode) {
        ReminderMode.MANAGE -> ReminderRow(minutes)
        ReminderMode.DEFAULT -> ReminderRow(-1, "default")
        else -> null
    }
    val keep = owned?.takeIf { it.copy(id = null) == wanted }
    val remove = owned?.takeIf { keep == null }
    // Eine identische private Erinnerung erfüllt den Wunsch, wird aber nie übernommen.
    val remaining = if (remove == null) old.rows else old.rows - remove
    val add = wanted?.takeUnless { row -> remaining.any { it.copy(id = null) == row } }
    val rows = remaining + listOfNotNull(add)
    if (google && rows.size > 5) return ReminderDelta(old, old, conflict = true)
    val after = ReminderInventory(rows, old.useDefault && add == null).canonical()
    return ReminderDelta(old, after, remove, add, keep, risk = google && (remove != null || old.useDefault && add != null))
}

internal fun DesiredCalendarEvent.newReminders(target: OutputTarget) =
    planReminders(target, reminderMinutes, ReminderInventory(useDefault = target == OutputTarget.GOOGLE_CALENDAR && reminderMinutes == NO_REMINDER))

/** Ereignis bestätigt, Erinnerungsänderung oder deren Nachprüfung dagegen offen. */
internal class ReminderIncomplete(val eventId: String) : IllegalStateException()
