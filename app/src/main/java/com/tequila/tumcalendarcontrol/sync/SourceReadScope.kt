/*
 * Aufgabe: Die tatsächlichen Grenzen und die Quelle einer erfolgreichen Lesung zuordnen.
 * Ein-/Ausgabe: Quellenkennung und halboffenes Intervall -> gemeinsames Vergleichsfenster.
 * Nebenwirkungen: Keine. Keine Speicherung der URL.
 * Nicht zuständig: Auswahl der Datumsgrenzen, Abruf und Benachrichtigung.
 */
package com.tequila.tumcalendarcontrol.sync

import java.time.Instant
import java.security.MessageDigest

internal fun sourceDigest(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

data class SourceReadScope(val from: Instant, val until: Instant, val source: String) {
    init { require(from < until && source.matches(Regex("[0-9a-f]{64}"))) }

    fun common(other: SourceReadScope?): SourceReadScope? {
        if (other == null || source != other.source) return null
        val start = maxOf(from, other.from)
        val end = minOf(until, other.until)
        return if (start < end) SourceReadScope(start, end, source) else null
    }

    /** Wie beim Import zählen überlappende und punktförmige Termine, aber kein Beginn an der Endgrenze. */
    fun includes(start: Instant, end: Instant) = start < until && (end > from || start == end && start >= from)

    internal fun encode() = "$from,$until,$source"

    companion object {
        internal fun decode(raw: String): SourceReadScope {
            val fields = raw.split(',')
            require(fields.size == 3)
            return SourceReadScope(Instant.parse(fields[0]), Instant.parse(fields[1]), fields[2])
        }
    }
}
