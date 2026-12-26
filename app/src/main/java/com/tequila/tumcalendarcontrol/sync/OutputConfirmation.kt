/*
 * Aufgabe: Letzten bestätigten Ausgabestand und Nachweis einer App-Erinnerung kodieren.
 * Ein-/Ausgabe: Geprüfte Angaben <-> Zusatzfeld des v4-Ledgers.
 * Nebenwirkungen: Keine. Keine Speicherung fremder Erinnerungslisten.
 * Nicht zuständig: Plattformzugriff, Uhrzeit und Regelbackup.
 */
package com.tequila.tumcalendarcontrol.sync

data class ReminderReceipt(val digest: String, val owned: ReminderRow?)

/** Reihenfolge der Prüfpunkte im selben Ledger, unabhängig von Gerätezeit und Zeitzone. */
data class OutputConfirmation(
    val sequence: Long,
    val policy: Int? = null,
    val receipt: ReminderReceipt? = null,
    val pending: Boolean = false,
) {
    internal fun encode(): String {
        val row = receipt?.owned
        return listOf(sequence, policy, receipt?.digest, row?.minutes, row?.method, row?.id, pending)
            .joinToString(":") { it?.toString().orEmpty() }
    }

    companion object {
        internal fun decode(raw: String, target: OutputTarget): OutputConfirmation {
            val fields = raw.split(':')
            require(fields.size == 7)
            val policy = ReminderPolicy(fields[1].toIntOrNull())
            val row = fields[3].takeIf(String::isNotEmpty)?.let {
                val value = ReminderRow(it.toInt(), fields[4], fields[5].toLongOrNull())
                require(value.method == "popup" && value.minutes in CalendarReminderOptions ||
                    target == OutputTarget.LOCAL_CALENDAR && value == ReminderRow(-1, "default", value.id))
                require(if (target == OutputTarget.LOCAL_CALENDAR) (value.id ?: 0) > 0 else value.id == null)
                value
            }
            val receipt = fields[2].takeIf(String::isNotEmpty)?.let {
                require(it.matches(Regex("[a-f0-9]{64}")))
                ReminderReceipt(it, row)
            }
            val record = OutputConfirmation(fields[0].toLong(), policy.minutes, receipt, fields[6].toBooleanStrict())
            require(record.sequence in 1 until Long.MAX_VALUE && record.encode() == raw)
            require(record.pending || policy.minutes == null || receipt != null)
            return record
        }
    }
}
