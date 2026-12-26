/*
 * Aufgabe: RFC-Beispiele für die getrennte Prüfung von Regeln, Ausnahmen und Schlüsseln erstellen.
 * Ein-/Ausgabe: Synthetische Eingaben -> geprüfte Ergebnisse.
 * Nebenwirkungen: Nur lokaler Testprozess.
 * Nicht zuständig: Private Quellen, echte Kalender und Geräte.
 */
package com.tequila.tumcalendarcontrol.sync

import java.time.Instant

internal object IcalFixtures {
    const val JAN = "2026-01-01T00:00:00Z"
    const val FEB = "2026-02-01T00:00:00Z"
    const val MAR = "2026-03-01T00:00:00Z"
    const val KEY = "2026-01-28T08:00:00Z"
    const val series = "DTSTART:20260121T080000Z\nDTEND:20260121T090000Z\nRRULE:FREQ=WEEKLY;COUNT=2"
    const val move = "RECURRENCE-ID:20260128T080000Z\nDTSTART:20260204T100000Z\nDTEND:20260204T110000Z"
    const val cancel = "RECURRENCE-ID:20260128T080000Z\nSTATUS:CANCELLED"
    const val single = "DTSTART:20260128T080000Z\nDTEND:20260128T090000Z"

    fun calendar(vararg events: String): String = buildString {
        append("BEGIN:VCALENDAR\r\nVERSION:2.0\r\nPRODID:-//Synthetic//Identity//EN\r\n")
        events.forEach { properties ->
            append("BEGIN:VEVENT\r\n")
            if (!properties.startsWith("X-NO-UID")) append("UID:fixed-course\r\n")
            append(properties.replace("\n", "\r\n"))
            append("\r\nEND:VEVENT\r\n")
        }
        append("END:VCALENDAR\r\n")
    }

    fun read(vararg events: String, from: String = JAN, until: String = MAR) =
        IcalSourceParser().parse(calendar(*events), Instant.parse(from), Instant.parse(until))
}
