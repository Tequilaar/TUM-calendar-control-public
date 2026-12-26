/*
 * Aufgabe: Eigenen lokalen Android-Kalender suchen/erstellen und ausschließlich darin schreiben.
 * Ein-/Ausgabe: Private Ziel-ID, Eigentumsmarker und Solltermine -> Zielreferenz oder Termin-ID.
 * Nebenwirkungen: Nur nach erteilten Kalenderrechten und bestätigter Ausführung eigene Provider-Ziele lesen/schreiben;
 *   Erinnerungen eigener Termine nur, wenn sie verwaltet werden (DesiredCalendarEvent.reminderMinutes).
 * Nicht zuständig: Berechtigungsanfragen, fremde Kalender, Google-Synchronisierung, Quellen-Parsing oder Zuordnungsspeicherung.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Reminders
import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.time.ZoneId

object AppOwnedCalendarContract {
    const val OWNERSHIP_MARKER = "tum-calendar-control"
    const val LOCAL_ACCOUNT_NAME = "TUM Calendar Control"
    const val LOCAL_CALENDAR_NAME = "tum-calendar-control-local"
    const val LOCAL_DISPLAY_NAME = "TUM 日历控制"
    private const val EVENT_DESCRIPTION = "由 TUM 日历控制创建。"

    /** Beschreibung nennt nur App-Zugehörigkeit; Synchronisierungsidentität bleibt in unsichtbaren Feldern und privaten Zuordnungen. */
    fun eventDescription(): String = EVENT_DESCRIPTION
}

sealed interface CalendarTargetResolution {
    data class Success(val calendar: OwnedCalendarRef) : CalendarTargetResolution
    data class Failure(val summary: String, val failureCode: TargetFailureCode? = null, val creationDenied: Boolean = false) : CalendarTargetResolution
}

/** Alle lokalen Kandidaten im App-Konto prüfen. Keine Auswahl nach dem ersten Treffer. */
private fun ContentResolver.localCandidates(): List<Pair<String, Boolean>> {
    val c = AppOwnedCalendarContract
    return query(CalendarContract.Calendars.CONTENT_URI,
        arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.ACCOUNT_NAME, CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.NAME, CalendarContract.Calendars.OWNER_ACCOUNT, CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
            CalendarContract.Calendars.IS_PRIMARY, CalendarContract.Calendars.DELETED),
        "${CalendarContract.Calendars.ACCOUNT_NAME}=? AND ${CalendarContract.Calendars.ACCOUNT_TYPE}=? AND ${CalendarContract.Calendars.NAME}=?",
        arrayOf(c.LOCAL_ACCOUNT_NAME, CalendarContract.ACCOUNT_TYPE_LOCAL, c.LOCAL_CALENDAR_NAME), null,
    )?.use { cursor ->
        buildList {
            while (cursor.moveToNext()) {
                val valid = cursor.getLong(0) > 0 && cursor.getString(1) == c.LOCAL_ACCOUNT_NAME &&
                    cursor.getString(2) == CalendarContract.ACCOUNT_TYPE_LOCAL && cursor.getString(3) == c.LOCAL_CALENDAR_NAME &&
                    cursor.getString(4) == c.LOCAL_ACCOUNT_NAME && cursor.getInt(5) >= CalendarContract.Calendars.CAL_ACCESS_OWNER &&
                    !cursor.isNull(6) && cursor.getInt(6) == 0 && cursor.getInt(7) == 0
                add(cursor.getLong(0).toString() to valid)
            }
        }
    } ?: error(message(38))
}

/** Keine Übernahme oder Ersatzanlage, auch nicht bei einem einzelnen Treffer mit gleichem Namen. */
class AndroidLocalCalendarTarget(private val provider: ContentResolver, private val beforeRequest: () -> Unit = {}) {
    private val resolver: ContentResolver get() = provider.also { beforeRequest() }

    fun ensure(existingCalendarId: String, allowFirstCreation: Boolean = false, beforeCreate: () -> Unit = {}): CalendarTargetResolution = runCatching {
        if (existingCalendarId.isNotEmpty()) return resolveExisting(existingCalendarId)
        if (!allowFirstCreation || resolver.localCandidates().isNotEmpty()) return CalendarTargetResolution.Failure(message(37))
        val values = ContentValues().apply {
            put(CalendarContract.Calendars.ACCOUNT_NAME, AppOwnedCalendarContract.LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(CalendarContract.Calendars.NAME, AppOwnedCalendarContract.LOCAL_CALENDAR_NAME)
            put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, AppOwnedCalendarContract.LOCAL_DISPLAY_NAME)
            put(CalendarContract.Calendars.CALENDAR_COLOR, 0xFF0065BD.toInt())
            put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
            put(CalendarContract.Calendars.OWNER_ACCOUNT, AppOwnedCalendarContract.LOCAL_ACCOUNT_NAME)
            put(CalendarContract.Calendars.IS_PRIMARY, 0)
            put(CalendarContract.Calendars.SYNC_EVENTS, 1)
        }
        beforeCreate()
        val uri = try {
            resolver.insert(asSyncAdapter(CalendarContract.Calendars.CONTENT_URI), values) ?: error(message(35))
        } catch (_: SecurityException) {
            return CalendarTargetResolution.Failure(message(36), creationDenied = true)
        }
        resolveExisting(ContentUris.parseId(uri).toString())
    }.getOrElse { CalendarTargetResolution.Failure(message(36)) }

    /** Bereinigung erstellt niemals Ersatzkalender; nur weiterhin nachweisbar eigene Ziele verwenden. */
    fun resolveExisting(existingCalendarId: String): CalendarTargetResolution = runCatching {
        if (existingCalendarId.isBlank() || resolver.localCandidates().singleOrNull() != (existingCalendarId to true)) {
            return CalendarTargetResolution.Failure(message(37))
        }
        CalendarTargetResolution.Success(localRef(existingCalendarId))
    }.getOrElse { CalendarTargetResolution.Failure(message(38)) }

    private fun localRef(id: String) = OwnedCalendarRef(OutputTarget.LOCAL_CALENDAR, id, AppOwnedCalendarContract.OWNERSHIP_MARKER)

    private fun asSyncAdapter(uri: Uri): Uri = uri.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, AppOwnedCalendarContract.LOCAL_ACCOUNT_NAME)
        .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
        .build()
}

/** Termin-API prüft erneut Eigentum; keine Löschentscheidung nach Titel, Farbe oder Ort. */
class AndroidLocalCalendarGateway(private val provider: ContentResolver, private val beforeRequest: () -> Unit = {}) : OwnedCalendarGateway {
    private val resolver: ContentResolver get() = provider.also { beforeRequest() }

    override fun verifyOwnership(calendar: OwnedCalendarRef): Boolean {
        if (calendar.target != OutputTarget.LOCAL_CALENDAR || calendar.ownershipMarker != AppOwnedCalendarContract.OWNERSHIP_MARKER) return false
        if (calendar.calendarId.toLongOrNull() == null) return false
        return resolver.localCandidates().singleOrNull() == (calendar.calendarId to true)
    }

    override fun create(calendar: OwnedCalendarRef, event: DesiredCalendarEvent): String {
        check(verifyOwnership(calendar)) { message(39) }
        val uri = resolver.insert(asSyncAdapter(CalendarContract.Events.CONTENT_URI), eventValues(calendar, event)) ?: error(message(40))
        val id = ContentUris.parseId(uri)
        completeReminder(calendar, id.toString(), event.identity, event.reminderDelta ?: event.newReminders(calendar.target))
        return id.toString()
    }

    /** Ein Abfragedurchlauf über alle App-markierten Termine des eigenen Kalenders (Identitätsschlüssel -> Einträge). */
    override fun snapshotManagedEvents(calendar: OwnedCalendarRef): Map<String, List<ManagedEventSnapshot>> {
        check(verifyOwnership(calendar)) { message(41) }
        val rows = mutableListOf<Triple<String, String, ManagedEventContent?>>()
        resolver.query(
            CalendarContract.Events.CONTENT_URI,
            arrayOf(CalendarContract.Events._ID, CalendarContract.Events.SYNC_DATA1, CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART,
                CalendarContract.Events.DTEND, CalendarContract.Events.EVENT_LOCATION, CalendarContract.Events.EVENT_COLOR),
            "${CalendarContract.Events.CALENDAR_ID}=? AND ${CalendarContract.Events.DELETED}=0 AND ${CalendarContract.Events.SYNC_DATA1} IS NOT NULL",
            arrayOf(calendar.calendarId), null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val state = AttendanceState.entries.firstOrNull { it.androidColor() == cursor.getInt(6) }
                val content = state?.let {
                    ManagedEventContent(cursor.getString(2).orEmpty(), java.time.Instant.ofEpochMilli(cursor.getLong(3)), java.time.Instant.ofEpochMilli(cursor.getLong(4)), it, cursor.getString(5).orEmpty())
                }
                rows += Triple(cursor.getString(1), cursor.getLong(0).toString(), content)
            }
        } ?: error(message(42))
        // Erinnerungen in einem zweiten Durchlauf (gebündelt) zuordnen.
        val reminders = readReminders(rows.map { it.second })
        val result = mutableMapOf<String, MutableList<ManagedEventSnapshot>>()
        rows.forEach { (key, id, content) ->
            val inventory = reminders[id] ?: ReminderInventory()
            result.getOrPut(key) { mutableListOf() } += ManagedEventSnapshot(id, content?.copy(reminderMinutes = inventory.firstAlert()), inventory)
        }
        return result
    }

    override fun findEventIdsByIdentity(calendar: OwnedCalendarRef, identity: ManagedEventIdentity): List<String> {
        check(verifyOwnership(calendar)) { message(41) }
        return resolver.query(
            CalendarContract.Events.CONTENT_URI,
            arrayOf(CalendarContract.Events._ID),
            "${CalendarContract.Events.CALENDAR_ID}=? AND ${CalendarContract.Events.DELETED}=0 AND ${CalendarContract.Events.SYNC_DATA1}=?",
            arrayOf(calendar.calendarId, identity.opaqueKey()),
            null,
        )?.use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getLong(0).toString()) } } ?: error(message(42))
    }

    /** Nur nach ausdrücklichem „Alle löschen“; liest ausschließlich Synchronisierungsfelder, keine Titel, Orte oder Zeiten. */
    override fun findAllManagedEventIds(calendar: OwnedCalendarRef): List<String> {
        check(verifyOwnership(calendar)) { message(41) }
        return resolver.query(
            CalendarContract.Events.CONTENT_URI,
            arrayOf(CalendarContract.Events._ID, CalendarContract.Events.SYNC_DATA1),
            "${CalendarContract.Events.CALENDAR_ID}=? AND ${CalendarContract.Events.DELETED}=0 AND ${CalendarContract.Events.SYNC_DATA1} IS NOT NULL AND ${CalendarContract.Events.DESCRIPTION}=?",
            arrayOf(calendar.calendarId, AppOwnedCalendarContract.eventDescription()),
            null,
        )?.use { cursor -> buildList { while (cursor.moveToNext()) if (cursor.getString(1).orEmpty().isManagedKey()) add(cursor.getLong(0).toString()) } } ?: error(message(43))
    }

    override fun update(calendar: OwnedCalendarRef, eventId: String, event: DesiredCalendarEvent) {
        check(verifyOwnership(calendar)) { message(44) }
        val delta = event.reminderDelta
        if (event.reminderMinutes != null) {
            checkNotNull(delta)
            check(reminderInventory(calendar, eventId, event.identity) == delta.before)
        }
        val updated = resolver.update(asSyncAdapter(CalendarContract.Events.CONTENT_URI), eventValues(calendar, event),
            "${CalendarContract.Events._ID}=? AND ${CalendarContract.Events.CALENDAR_ID}=? AND ${CalendarContract.Events.DELETED}=0 AND ${CalendarContract.Events.SYNC_DATA1}=?",
            arrayOf(eventId, calendar.calendarId, event.identity.opaqueKey()))
        if (updated == 0) throw ManagedEventMissingException()
        check(updated == 1) { message(45) }
        completeReminder(calendar, eventId, event.identity, delta)
    }

    override fun reminderInventory(calendar: OwnedCalendarRef, eventId: String, identity: ManagedEventIdentity): ReminderInventory {
        check(findEventIdsByIdentity(calendar, identity) == listOf(eventId))
        return readReminders(listOf(eventId))[eventId] ?: ReminderInventory()
    }

    /** Nach erfolgreichem Ereignisaufruf sind alle Fehler Teilfehler. Keine ungebundene Zeile löschen. */
    private fun completeReminder(calendar: OwnedCalendarRef, id: String, identity: ManagedEventIdentity, delta: ReminderDelta?) {
        if (delta == null || !delta.changed) return
        try {
            check(reminderInventory(calendar, id, identity) == delta.before)
            val uri = asSyncAdapter(Reminders.CONTENT_URI)
            // Zuerst hinzufügen. Bei Fehlschlag bleibt die bisherige Erinnerung verfügbar.
            val insertedId = delta.inserted?.let { row ->
                val inserted = checkNotNull(resolver.insert(uri, ContentValues().apply {
                    put(Reminders.EVENT_ID, id.toLong())
                    put(Reminders.MINUTES, if (row.method == "default") Reminders.MINUTES_DEFAULT else row.minutes)
                    put(Reminders.METHOD, if (row.method == "default") Reminders.METHOD_DEFAULT else Reminders.METHOD_ALERT)
                }))
                ContentUris.parseId(inserted).also { check(it > 0) }
            }
            delta.removed?.let { row ->
                check(findEventIdsByIdentity(calendar, identity) == listOf(id))
                val method = if (row.method == "default") Reminders.METHOD_DEFAULT else Reminders.METHOD_ALERT
                val filter = "${Reminders._ID}=? AND ${Reminders.EVENT_ID}=? AND ${Reminders.METHOD}=? AND ${Reminders.MINUTES}=?"
                check(resolver.delete(uri, filter, arrayOf(checkNotNull(row.id).toString(), id, method.toString(), row.minutes.toString())) == 1)
            }
            val receipt = delta.confirm(reminderInventory(calendar, id, identity))
            if (insertedId != null) check(receipt.owned?.id == insertedId)
        } catch (_: Exception) {
            throw ReminderIncomplete(id)
        }
    }

    private fun ReminderInventory.firstAlert() =
        rows.filter { it.method == "popup" || it.method == "default" }.minOfOrNull { it.minutes }

    /** Alle Methoden, auch E-Mail und unbekannte Methoden, bei der Nachprüfung erhalten. */
    private fun readReminders(eventIds: Collection<String>): Map<String, ReminderInventory> {
        val result = mutableMapOf<String, MutableList<ReminderRow>>()
        eventIds.chunked(400).forEach { chunk ->
            resolver.query(
                Reminders.CONTENT_URI,
                arrayOf(Reminders.EVENT_ID, Reminders.MINUTES, Reminders.METHOD, Reminders._ID),
                "${Reminders.EVENT_ID} IN (${chunk.joinToString(",") { "?" }})", chunk.toTypedArray(), null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    check((0..3).none { cursor.isNull(it) })
                    val method = when (val code = cursor.getInt(2)) {
                        Reminders.METHOD_ALERT -> "popup"
                        Reminders.METHOD_DEFAULT -> "default"
                        else -> "local-$code"
                    }
                    val id = cursor.getLong(0).toString()
                    check(id in chunk && cursor.getLong(3) > 0)
                    result.getOrPut(id) { mutableListOf() } += ReminderRow(cursor.getInt(1), method, cursor.getLong(3))
                }
            } ?: error(message(42))
        }
        return result.mapValues { (_, rows) ->
            check(rows.distinctBy { it.id }.size == rows.size)
            ReminderInventory(rows).canonical()
        }
    }

    override fun readEvent(calendar: OwnedCalendarRef, eventId: String, identity: ManagedEventIdentity): DesiredCalendarEvent? {
        check(verifyOwnership(calendar))
        return resolver.query(CalendarContract.Events.CONTENT_URI,
            arrayOf(CalendarContract.Events.TITLE, CalendarContract.Events.DTSTART, CalendarContract.Events.DTEND, CalendarContract.Events.EVENT_LOCATION, CalendarContract.Events.EVENT_COLOR),
            "${CalendarContract.Events._ID}=? AND ${CalendarContract.Events.CALENDAR_ID}=? AND ${CalendarContract.Events.DELETED}=0 AND ${CalendarContract.Events.SYNC_DATA1}=?",
            arrayOf(eventId, calendar.calendarId, identity.opaqueKey()), null)?.use { cursor ->
            if (!cursor.moveToFirst()) throw ManagedEventMissingException()
            val state = AttendanceState.entries.firstOrNull { it.androidColor() == cursor.getInt(4) } ?: return@use null
            DesiredCalendarEvent(identity, cursor.getString(0).orEmpty(), java.time.Instant.ofEpochMilli(cursor.getLong(1)), java.time.Instant.ofEpochMilli(cursor.getLong(2)), state, cursor.getString(3).orEmpty(),
                readReminders(listOf(eventId))[eventId]?.firstAlert())
        }
    }

    override fun remove(calendar: OwnedCalendarRef, eventId: String) = removeChecked(calendar, eventId, null)

    override fun removeChecked(calendar: OwnedCalendarRef, eventId: String, expectedKey: String?): ManagedEventRemovalOutcome {
        check(verifyOwnership(calendar)) { message(46) }
        val selection = "${CalendarContract.Events._ID}=? AND ${CalendarContract.Events.CALENDAR_ID}=? AND ${CalendarContract.Events.DELETED}=0 AND ${CalendarContract.Events.DESCRIPTION}=?"
        val args = arrayOf(eventId, calendar.calendarId, AppOwnedCalendarContract.eventDescription())
        val key = resolver.query(CalendarContract.Events.CONTENT_URI, arrayOf(CalendarContract.Events.SYNC_DATA1),
            selection, args, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return ManagedEventRemovalOutcome.ALREADY_ABSENT
            cursor.getString(0).orEmpty().also { check(!cursor.moveToNext()) }
        } ?: error(message(43))
        check(key.isManagedKey() && (expectedKey == null || expectedKey == key))
        val removed = resolver.delete(asSyncAdapter(CalendarContract.Events.CONTENT_URI),
            "$selection AND ${CalendarContract.Events.SYNC_DATA1}=?", args + key)
        check(removed == 1) { message(47) }
        return ManagedEventRemovalOutcome.REMOVED_NOW
    }

    private fun eventValues(calendar: OwnedCalendarRef, event: DesiredCalendarEvent) = ContentValues().apply {
        put(CalendarContract.Events.CALENDAR_ID, calendar.calendarId.toLong())
        put(CalendarContract.Events.TITLE, event.title)
        put(CalendarContract.Events.DTSTART, event.startsAt.toEpochMilli())
        put(CalendarContract.Events.DTEND, event.endsAt.toEpochMilli())
        put(CalendarContract.Events.EVENT_TIMEZONE, ZoneId.of("Europe/Berlin").id)
        put(CalendarContract.Events.EVENT_LOCATION, event.location)
        put(CalendarContract.Events.DESCRIPTION, AppOwnedCalendarContract.eventDescription())
        put(CalendarContract.Events.SYNC_DATA1, event.identity.opaqueKey())
        put(CalendarContract.Events.EVENT_COLOR, event.attendanceState.androidColor())
    }

    private fun AttendanceState.androidColor(): Int = when (this) {
        AttendanceState.MUST_ATTEND -> 0xFF34A853.toInt()
        AttendanceState.CHOOSE_TO_ATTEND -> 0xFF4285F4.toInt()
        AttendanceState.STOP_ATTENDING -> 0xFF9AA0A6.toInt()
    }

    private fun asSyncAdapter(uri: Uri): Uri = uri.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, AppOwnedCalendarContract.LOCAL_ACCOUNT_NAME)
        .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
        .build()
}
