/*
 * Aufgabe: Zuordnungen anhand des Ausgabetyps und der konkreten Kalenderbindung abgrenzen.
 * Ein-/Ausgabe: private Konfiguration, Zielreferenz und gespeicherte Zuordnungen -> Teilmenge bzw. Klärungsbedarf.
 * Nebenwirkungen: keine.
 * Nicht zuständig: Eigentumsprüfung, automatische Reparatur, Zielerstellung oder Anzeige.
 */
package com.tequila.tumcalendarcontrol.sync

internal fun PrivateSyncConfiguration.calendarIdFor(target: OutputTarget): String = when (target) {
    OutputTarget.LOCAL_CALENDAR -> localCalendarId
    OutputTarget.GOOGLE_CALENDAR -> googleCalendarId
}

internal fun StoredEventMapping.belongsTo(calendar: OwnedCalendarRef): Boolean =
    target == calendar.target && calendar.calendarId.isNotBlank() && calendarId == calendar.calendarId

internal fun List<StoredEventMapping>.boundTo(configuration: PrivateSyncConfiguration) =
    filter { !it.calendarId.isNullOrBlank() && it.calendarId == configuration.calendarIdFor(it.target) }

/** Ungebundene Altbestände bleiben unangetastet. Weitere eindeutig gebundene Kalender bleiben isoliert. */
internal fun List<StoredEventMapping>.needsRecovery(target: OutputTarget, calendarId: String): Boolean {
    val history = filter { it.target == target }
    return history.isNotEmpty() && (calendarId.isBlank() || history.any { it.calendarId.isNullOrBlank() } ||
        history.none { it.calendarId == calendarId })
}

internal fun List<StoredEventMapping>.ambiguousFor(calendar: OwnedCalendarRef): Boolean {
    val bound = filter { it.belongsTo(calendar) }
    return needsRecovery(calendar.target, calendar.calendarId) ||
        bound.distinctBy { it.identity }.size != bound.size || bound.distinctBy { it.targetEventId }.size != bound.size
}

internal fun List<StoredEventMapping>.hasConflict(target: OutputTarget, config: PrivateSyncConfiguration) =
    ambiguousFor(OwnedCalendarRef(target, config.calendarIdFor(target), AppOwnedCalendarContract.OWNERSHIP_MARKER))
