/*
 * Aufgabe: Eigenen Google-Zweitkalender über REST suchen/erstellen und zugeordnete Termine verwalten.
 * Ein-/Ausgabe: Kurzlebiger Token, Ziel-ID und Solltermine -> Zielreferenz, Termin-ID oder bereinigter Fehler.
 * Nebenwirkungen: HTTPS-Zugriffe nur im ausdrücklich bestätigten eigenen Ziel; Erinnerung nur, wenn verwaltet.
 * Nicht zuständig: OAuth-Start, Tokenspeicherung, Hauptkalender, Auflistung fremder Kalender oder Quellen-Parsing.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.ZoneId
import javax.net.ssl.HttpsURLConnection

private const val GOOGLE_API_BASE = "https://www.googleapis.com/calendar/v3"
internal const val GOOGLE_OWNERSHIP_DESCRIPTION = "Created and owned by TUM Calendar Control. marker=tum-calendar-control"
private const val GOOGLE_EVENT_IDENTITY_KEY = "tumEventKey"

data class GoogleRemoteCalendar(
    val id: String,
    val description: String?,
    val primary: Boolean? = null,
    val accessRole: String? = null,
) {
    fun accepts(expected: String): Boolean =
        expected.isNotBlank() && !expected.equals("primary", true) && id == expected &&
            primary == false && accessRole in setOf("owner", "writer") && description == GOOGLE_OWNERSHIP_DESCRIPTION
}

internal fun String.isManagedKey() = length == 64 && all { it in '0'..'9' || it in 'a'..'f' }

/** Aufgabe: stabile Google-Anfragephasen ohne URL, Kalender-ID oder Token. Ein-/Ausgabe: Adapterphase -> Anzeigehinweis. Keine Nebenwirkungen; keine Anfrageentscheidung, Diagnoseablage oder Antworttexte. */
enum class GoogleCalendarRequestStage(val label: String) {
    CHECK_OWNED_CALENDAR(message(48)),
    CREATE_OWNED_CALENDAR(message(49)),
    FIND_MANAGED_EVENTS(message(50)),
    FIND_ALL_MANAGED_EVENTS(message(51)),
    CREATE_MANAGED_EVENT(message(52)),
    UPDATE_MANAGED_EVENT(message(53)),
    DELETE_MANAGED_EVENT(message(54)),
}

/** Nur feste Fehlerbegriffe aus WWW-Authenticate lesen; Antworttext weder lesen noch speichern. */
enum class GoogleAuthorizationSignal(val label: String) {
    INVALID_TOKEN(message(55)),
    INSUFFICIENT_SCOPE(message(56)),
    INVALID_REQUEST(message(57)),
    UNSPECIFIED(message(58)),
}

interface GoogleCalendarApi {
    fun getCalendar(calendarId: String): GoogleRemoteCalendar?
    fun createCalendar(summary: String, description: String): GoogleRemoteCalendar
    fun findEventIdsByIdentity(calendarId: String, identityKey: String): List<String>
    fun findAllManagedEventIds(calendarId: String): List<String>
    fun createEvent(calendarId: String, event: DesiredCalendarEvent): String
    fun updateEvent(calendarId: String, eventId: String, event: DesiredCalendarEvent)
    fun deleteEvent(calendarId: String, eventId: String): ManagedEventRemovalOutcome
    fun deleteChecked(calendarId: String, eventId: String, expectedKey: String?): ManagedEventRemovalOutcome =
        if (expectedKey == null) deleteEvent(calendarId, eventId) else error(message(67))
    fun readEventFingerprint(calendarId: String, eventId: String, identity: ManagedEventIdentity): String? = null
    fun reminderInventory(calendarId: String, eventId: String, identity: ManagedEventIdentity): ReminderInventory =
        ReminderInventory.single(checkNotNull(readManagedEvent(calendarId, eventId, identity)).reminderMinutes)
    fun readManagedEvent(calendarId: String, eventId: String, identity: ManagedEventIdentity): DesiredCalendarEvent? = null
    /** Alle App-markierten Termine mit vergleichbaren Feldern, seitenweise; null = nicht unterstützt. */
    fun snapshotManagedEvents(calendarId: String): Map<String, List<ManagedEventSnapshot>>? = null
}

/** Vorhandene Bindungen nie ersetzen. Erstmaliges Anlegen erfordert einen separat bestätigten Auftrag. */
class GoogleCalendarTarget(private val api: GoogleCalendarApi) {
    fun ensure(existingCalendarId: String, calendarName: String, allowFirstCreation: Boolean = false, beforeCreate: () -> Unit = {}): CalendarTargetResolution {
        if (existingCalendarId.isNotEmpty()) return resolveExisting(existingCalendarId)
        if (!allowFirstCreation || calendarName.isBlank()) return CalendarTargetResolution.Failure(message(60))
        return runCatching {
            beforeCreate()
            val created = api.createCalendar(calendarName, GOOGLE_OWNERSHIP_DESCRIPTION)
            require(created.id.isNotBlank() && created.description == GOOGLE_OWNERSHIP_DESCRIPTION)
            resolveExisting(created.id)
        }.getOrElse {
            val rejected = it is GoogleCalendarRequestException && it.stage == GoogleCalendarRequestStage.CREATE_OWNED_CALENDAR &&
                it.statusCode in setOf(400, 401, 403, 404)
            CalendarTargetResolution.Failure(it.googleSafeSummary(message(59)), it.targetFailureCode(), creationDenied = rejected)
        }
    }

    fun resolveExisting(existingCalendarId: String): CalendarTargetResolution = runCatching {
        if (existingCalendarId.isBlank() || existingCalendarId.equals("primary", true)) {
            return CalendarTargetResolution.Failure(message(60))
        }
        val calendar = api.getCalendar(existingCalendarId)
        if (calendar == null || !calendar.accepts(existingCalendarId)) return CalendarTargetResolution.Failure(message(60))
        CalendarTargetResolution.Success(OwnedCalendarRef(OutputTarget.GOOGLE_CALENDAR, calendar.id, AppOwnedCalendarContract.OWNERSHIP_MARKER))
    }.getOrElse { CalendarTargetResolution.Failure(it.googleSafeSummary(message(61)), it.targetFailureCode()) }
}

/** Vor jeder Aktion festen Eigentumsmarker prüfen; Hauptkalender und unmarkierte Kalender ablehnen. */
class GoogleCalendarGateway(private val api: GoogleCalendarApi) : OwnedCalendarGateway {
    override fun reminderInventory(calendar: OwnedCalendarRef, eventId: String, identity: ManagedEventIdentity): ReminderInventory {
        check(verifyInventoryOwnership(calendar))
        return api.reminderInventory(calendar.calendarId, eventId, identity)
    }

    override fun readEvent(calendar: OwnedCalendarRef, eventId: String, identity: ManagedEventIdentity): DesiredCalendarEvent? {
        check(verifyOwnership(calendar))
        return api.readManagedEvent(calendar.calendarId, eventId, identity)
    }
    override fun readFingerprint(calendar: OwnedCalendarRef, eventId: String, identity: ManagedEventIdentity): String? {
        check(verifyOwnership(calendar))
        return api.readEventFingerprint(calendar.calendarId, eventId, identity)
    }
    /** Gateway lebt nur für eine Ausgabe; ein bestätigtes Eigentum muss darin nicht vor jedem Aufruf erneut abgefragt werden. */
    private val verifiedCalendars = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    override fun verifyOwnership(calendar: OwnedCalendarRef): Boolean {
        if (calendar.target != OutputTarget.GOOGLE_CALENDAR || calendar.ownershipMarker != AppOwnedCalendarContract.OWNERSHIP_MARKER) return false
        if (calendar.calendarId in verifiedCalendars) return true
        if (calendar.calendarId.isBlank() || calendar.calendarId.equals("primary", true)) return false
        return (api.getCalendar(calendar.calendarId)?.accepts(calendar.calendarId) == true).also { if (it) verifiedCalendars += calendar.calendarId }
    }

    override fun verifyInventoryOwnership(calendar: OwnedCalendarRef): Boolean {
        verifiedCalendars.remove(calendar.calendarId)
        return verifyOwnership(calendar)
    }

    override fun snapshotManagedEvents(calendar: OwnedCalendarRef): Map<String, List<ManagedEventSnapshot>>? {
        check(verifyOwnership(calendar)) { message(62) }
        return api.snapshotManagedEvents(calendar.calendarId)
    }

    override fun findEventIdsByIdentity(calendar: OwnedCalendarRef, identity: ManagedEventIdentity): List<String> {
        check(verifyOwnership(calendar)) { message(62) }
        return api.findEventIdsByIdentity(calendar.calendarId, identity.opaqueKey())
    }

    override fun findAllManagedEventIds(calendar: OwnedCalendarRef): List<String> {
        check(verifyOwnership(calendar)) { message(62) }
        return api.findAllManagedEventIds(calendar.calendarId)
    }

    override fun create(calendar: OwnedCalendarRef, event: DesiredCalendarEvent): String {
        check(verifyOwnership(calendar)) { message(63) }
        return api.createEvent(calendar.calendarId, event)
    }

    override fun update(calendar: OwnedCalendarRef, eventId: String, event: DesiredCalendarEvent) {
        check(verifyOwnership(calendar)) { message(64) }
        api.updateEvent(calendar.calendarId, eventId, event)
    }

    override fun remove(calendar: OwnedCalendarRef, eventId: String) = removeChecked(calendar, eventId, null)

    override fun removeChecked(calendar: OwnedCalendarRef, eventId: String, expectedKey: String?): ManagedEventRemovalOutcome {
        check(verifyInventoryOwnership(calendar)) { message(65) }
        return api.deleteChecked(calendar.calendarId, eventId, expectedKey)
    }
}

/** Kurzlebiger Token nur aus Konstruktor, nur im Prozess; Fehlermeldung ohne URL, Antworttext, Konto oder Token. */
class GoogleCalendarRestApi(
    private val accessToken: String,
    private val transport: CalendarTransport = GoogleCalendarHttpTransport(),
) : GoogleCalendarApi {
    override fun readEventFingerprint(calendarId: String, eventId: String, identity: ManagedEventIdentity): String? {
        // Ohne Erinnerung (nicht verwaltete Erinnerungen zählen nicht als Abweichung).
        return readManagedEvent(calendarId, eventId, identity)?.let { SyncDiffPlanner().run { it.copy(reminderMinutes = null).fingerprint() } }
    }

    override fun readManagedEvent(calendarId: String, eventId: String, identity: ManagedEventIdentity): DesiredCalendarEvent? {
        val response = transport.execute(GoogleCalendarRequestStage.FIND_MANAGED_EVENTS, "GET",
            "/calendars/${calendarId.encodePath()}/events/${eventId.encodePath()}?fields=status,summary,location,start,end,colorId,extendedProperties,reminders", null, accessToken)
        if (response.statusCode == 404 || response.statusCode == 410) throw ManagedEventMissingException()
        response.requireSuccess()
        return googleManagedEvent(response.body, identity)
    }
    override fun getCalendar(calendarId: String): GoogleRemoteCalendar? {
        val response = transport.execute(GoogleCalendarRequestStage.CHECK_OWNED_CALENDAR, "GET", "/calendars/${calendarId.encodePath()}", null, accessToken)
        if (response.statusCode == 404 || response.statusCode == 410) return null
        response.requireSuccess()
        val json = JSONObject(response.body)
        val remote = GoogleRemoteCalendar(json.getString("id"), json.optString("description"))
        if (remote.id != calendarId || remote.description != GOOGLE_OWNERSHIP_DESCRIPTION) return remote
        // Nur den gebundenen Eintrag prüfen, keine fremden Kalender auflisten.
        val entryPath = listOf("users", "me", "calendarList", calendarId)
            .joinToString(separator = "/", prefix = "/") { it.encodePath() }
        val detail = transport.execute(GoogleCalendarRequestStage.CHECK_OWNED_CALENDAR, "GET",
            "$entryPath?fields=id,primary,accessRole,deleted", null, accessToken)
        if (detail.statusCode == 404 || detail.statusCode == 410) return null
        val entry = JSONObject(detail.requireSuccess().body)
        check(entry.getString("id") == calendarId && !entry.optBoolean("deleted", false))
        return remote.copy(primary = if (entry.has("primary")) entry.getBoolean("primary") else false,
            accessRole = entry.getString("accessRole"))
    }

    override fun createCalendar(summary: String, description: String): GoogleRemoteCalendar {
        val response = transport.execute(GoogleCalendarRequestStage.CREATE_OWNED_CALENDAR, "POST", "/calendars", JSONObject().put("summary", summary).put("description", description).toString(), accessToken)
        response.requireSuccess()
        val json = JSONObject(response.body)
        return GoogleRemoteCalendar(json.getString("id"), json.optString("description").takeIf(String::isNotBlank))
    }

    /** Dieselbe vollständige Seitennavigation für Einzelidentität, Inventar und Schnellweg. */
    private fun pages(calendarId: String, key: String? = null, content: Boolean = false, accept: (JSONObject, String) -> Unit) {
        val visited = mutableSetOf<String>()
        val stage = if (key == null) GoogleCalendarRequestStage.FIND_ALL_MANAGED_EVENTS else GoogleCalendarRequestStage.FIND_MANAGED_EVENTS
        var token: String? = null
        do {
            token?.let { check(visited.add(it)) { message(66) } }
            var path = googleManagedEventsPath(calendarId, token)
            if (content) path = path.replace("items(id,extendedProperties)", "items(id,status,summary,location,start,end,colorId,extendedProperties,reminders)")
            if (key != null) path += "&privateExtendedProperty=" + "$GOOGLE_EVENT_IDENTITY_KEY=$key".encodePath()
            val json = JSONObject(transport.execute(stage, "GET", path, null, accessToken).requireSuccess().body)
            val items = if (json.has("items")) json.getJSONArray("items") else JSONArray()
            for (index in 0 until items.length()) {
                val item = items.getJSONObject(index)
                if (item.optString("status") == "cancelled") continue
                val marker = item.optJSONObject("extendedProperties")?.optJSONObject("private")?.optString(GOOGLE_EVENT_IDENTITY_KEY)
                if (key != null) check(marker == key) { message(67) }
                if (marker == null || !marker.isManagedKey()) continue
                check(item.getString("id").isNotBlank())
                accept(item, marker)
            }
            token = if (json.has("nextPageToken")) json.getString("nextPageToken").also { check(it.isNotBlank()) } else null
        } while (token != null)
    }

    override fun findEventIdsByIdentity(calendarId: String, identityKey: String): List<String> = buildList {
        require(identityKey.isManagedKey())
        pages(calendarId, identityKey) { item, _ -> add(item.getString("id")) }
    }

    override fun snapshotManagedEvents(calendarId: String): Map<String, List<ManagedEventSnapshot>> {
        val result = mutableMapOf<String, MutableList<ManagedEventSnapshot>>()
        pages(calendarId, content = true) { item, key ->
            result.getOrPut(key) { mutableListOf() } += ManagedEventSnapshot(item.getString("id"), googleEventContent(item), googleInventory(item))
        }
        return result
    }

    override fun findAllManagedEventIds(calendarId: String): List<String> = buildList {
        pages(calendarId) { item, _ -> add(item.getString("id")) }
    }

    override fun createEvent(calendarId: String, event: DesiredCalendarEvent): String {
        val response = transport.execute(GoogleCalendarRequestStage.CREATE_MANAGED_EVENT, "POST", "/calendars/${calendarId.encodePath()}/events?sendUpdates=none", event.jsonBody(), accessToken)
        response.requireSuccess()
        return JSONObject(response.body).getString("id")
    }

    /** Direkt vor der Mutation exakte private Kennung, Ziel-ID und Änderungsstand prüfen. */
    private fun currentEvent(path: String, expectedKey: String?): JSONObject {
        val response = transport.execute(GoogleCalendarRequestStage.FIND_MANAGED_EVENTS, "GET", path, null, accessToken)
        if (response.statusCode == 404 || response.statusCode == 410) throw ManagedEventMissingException()
        val remote = JSONObject(response.requireSuccess().body)
        if (remote.optString("status") == "cancelled") throw ManagedEventMissingException()
        val key = remote.getJSONObject("extendedProperties").getJSONObject("private").getString(GOOGLE_EVENT_IDENTITY_KEY)
        check(key.isManagedKey() && (expectedKey == null || expectedKey == key)) { message(67) }
        check(remote.getString("etag").isNotBlank() && remote.getString("id").encodePath() == path.substringAfterLast('/'))
        return remote
    }

    override fun reminderInventory(calendarId: String, eventId: String, identity: ManagedEventIdentity): ReminderInventory {
        val path = "/calendars/${calendarId.encodePath()}/events/${eventId.encodePath()}"
        return googleInventory(currentEvent(path, identity.opaqueKey()))
    }

    override fun updateEvent(calendarId: String, eventId: String, event: DesiredCalendarEvent) {
        val path = "/calendars/${calendarId.encodePath()}/events/${eventId.encodePath()}"
        val current = currentEvent(path, event.identity.opaqueKey())
        val tag = current.getString("etag")
        val changes = JSONObject(event.jsonBody())
        // Unverwaltete Felder aus dem geprüften Stand erhalten, einschließlich anderer privater Eigenschaften.
        for (field in changes.keys()) if (field != "extendedProperties" && field != "reminders") current.put(field, changes.get(field))
        if (event.reminderMinutes != null) current.mergeReminders(checkNotNull(event.reminderDelta))
        val response = transport.execute(GoogleCalendarRequestStage.UPDATE_MANAGED_EVENT, "PUT", "$path?sendUpdates=none", current.toString(), accessToken, tag)
        if (response.statusCode == 404 || response.statusCode == 410) throw ManagedEventMissingException()
        response.requireSuccess()
    }

    override fun deleteEvent(calendarId: String, eventId: String) = deleteChecked(calendarId, eventId, null)

    override fun deleteChecked(calendarId: String, eventId: String, expectedKey: String?): ManagedEventRemovalOutcome {
        val path = "/calendars/${calendarId.encodePath()}/events/${eventId.encodePath()}"
        val current = try { currentEvent(path, expectedKey) } catch (_: ManagedEventMissingException) {
            return ManagedEventRemovalOutcome.ALREADY_ABSENT
        }
        return transport.execute(GoogleCalendarRequestStage.DELETE_MANAGED_EVENT, "DELETE", "$path?sendUpdates=none",
            null, accessToken, current.getString("etag")).toManagedEventRemovalOutcome()
    }

    internal fun DesiredCalendarEvent.jsonBody(): String = JSONObject().apply {
        put("summary", title)
        put("location", location)
        put("description", AppOwnedCalendarContract.eventDescription())
        put("extendedProperties", JSONObject().put("private", JSONObject().put(GOOGLE_EVENT_IDENTITY_KEY, identity.opaqueKey())))
        put("colorId", attendanceState.googleColorId())
        put("start", JSONObject().put("dateTime", startsAt.toString()).put("timeZone", ZoneId.of("Europe/Berlin").id))
        put("end", JSONObject().put("dateTime", endsAt.toString()).put("timeZone", ZoneId.of("Europe/Berlin").id))
        // Nur für Neuerstellung. Abschalten ohne alte App-Zeile verändert keine Kalendervorgabe.
        if (reminderMinutes == RESTORE_DEFAULT) put("reminders", JSONObject().put("useDefault", true))
        reminderMinutes?.takeIf { it > 0 }?.let { minutes ->
            put("reminders", JSONObject().put("useDefault", false).put("overrides", JSONArray().put(JSONObject().put("method", "popup").put("minutes", minutes))))
        }
    }.toString()

    private fun AttendanceState.googleColorId(): String = when (this) {
        AttendanceState.MUST_ATTEND -> "10"
        AttendanceState.CHOOSE_TO_ATTEND -> "9"
        AttendanceState.STOP_ATTENDING -> "8"
    }

    private fun String.encodePath(): String = java.net.URLEncoder.encode(this, Charsets.UTF_8.name())
}

/** Nur echte markierte Zielfelder vergleichen; unbekannte Farbe/Ganztagsformate gelten nicht als unverändert. */
/** Fingerabdruck ohne Erinnerung (wie OwnedCalendarGateway.readFingerprint). */
internal fun googleEventFingerprint(body: String, identity: ManagedEventIdentity): String? {
    return googleManagedEvent(body, identity)?.let { SyncDiffPlanner().run { it.copy(reminderMinutes = null).fingerprint() } }
}

/** Nur zur Anzeige, kein Eigentumsnachweis: nur ohne Kalendervorgabe die kleinste Hinweis-Erinnerung (popup); sonst null. */
internal fun googleReminder(event: JSONObject): Int? {
    val reminders = event.optJSONObject("reminders") ?: return null
    if (reminders.optBoolean("useDefault", true)) return null
    val overrides = reminders.optJSONArray("overrides") ?: return null
    return (0 until overrides.length()).mapNotNull { overrides.optJSONObject(it) }.filter { it.optString("method") == "popup" }.minOfOrNull { it.optInt("minutes") }
}

/** Vergleichsfelder eines gelisteten Termins; unbekannte Farbe oder Ganztagsformat -> null (gilt als geändert). */
internal fun googleEventContent(event: JSONObject): ManagedEventContent? {
    val state = when (event.optString("colorId")) {
        "10" -> AttendanceState.MUST_ATTEND
        "9" -> AttendanceState.CHOOSE_TO_ATTEND
        "8" -> AttendanceState.STOP_ATTENDING
        else -> return null
    }
    val start = event.optJSONObject("start")?.optString("dateTime")?.takeIf(String::isNotBlank) ?: return null
    val end = event.optJSONObject("end")?.optString("dateTime")?.takeIf(String::isNotBlank) ?: return null
    return ManagedEventContent(event.optString("summary"), java.time.OffsetDateTime.parse(start).toInstant(), java.time.OffsetDateTime.parse(end).toInstant(), state, event.optString("location"), googleReminder(event))
}

private fun googleManagedEvent(body: String, identity: ManagedEventIdentity): DesiredCalendarEvent? {
    val event = JSONObject(body)
    if (event.optString("status") == "cancelled") throw ManagedEventMissingException()
    check(event.optJSONObject("extendedProperties")?.optJSONObject("private")?.optString(GOOGLE_EVENT_IDENTITY_KEY) == identity.opaqueKey()) { message(67) }
    val state = when (event.optString("colorId")) {
        "10" -> AttendanceState.MUST_ATTEND
        "9" -> AttendanceState.CHOOSE_TO_ATTEND
        "8" -> AttendanceState.STOP_ATTENDING
        else -> return null
    }
    val start = event.optJSONObject("start")?.optString("dateTime")?.takeIf(String::isNotBlank) ?: return null
    val end = event.optJSONObject("end")?.optString("dateTime")?.takeIf(String::isNotBlank) ?: return null
    return DesiredCalendarEvent(identity, event.optString("summary"), java.time.OffsetDateTime.parse(start).toInstant(), java.time.OffsetDateTime.parse(end).toInstant(), state, event.optString("location"), googleReminder(event))
}

/** Vollständige Seitennavigation nur im eigenen Ziel; Titel, Ort, Beschreibung und Zeiten nicht auswerten. */
internal fun googleManagedEventsPath(calendarId: String, pageToken: String?): String = buildString {
    append("/calendars/${java.net.URLEncoder.encode(calendarId, Charsets.UTF_8.name())}/events?singleEvents=true&showDeleted=false&maxResults=250&fields=nextPageToken,items(id,extendedProperties)")
    pageToken?.let { append("&pageToken=${java.net.URLEncoder.encode(it, Charsets.UTF_8.name())}") }
}

internal data class GoogleManagedEventPage(val eventIds: List<String>, val nextPageToken: String?)

internal fun String.parseGoogleManagedEventPage(): GoogleManagedEventPage {
    val json = JSONObject(this)
    val ids = json.optJSONArray("items")?.let { items ->
        buildList {
            for (index in 0 until items.length()) {
                val item = items.getJSONObject(index)
                if (item.optJSONObject("extendedProperties")?.optJSONObject("private")?.has(GOOGLE_EVENT_IDENTITY_KEY) == true) {
                    add(item.getString("id"))
                }
            }
        }
    }.orEmpty()
    return GoogleManagedEventPage(ids, json.optString("nextPageToken").takeIf(String::isNotBlank))
}

data class GoogleHttpResponse(
    val stage: GoogleCalendarRequestStage,
    val statusCode: Int,
    val body: String,
    val authorizationSignal: GoogleAuthorizationSignal = GoogleAuthorizationSignal.UNSPECIFIED,
) {
    fun requireSuccess(): GoogleHttpResponse {
        if (statusCode !in 200..299) throw GoogleCalendarRequestException(stage, statusCode, authorizationSignal)
        return this
    }
}

/** Bei zugeordneten App-Terminen bedeutet 404/410: bereits abwesend; Bereinigungsziel erreicht. */
internal fun GoogleHttpResponse.toManagedEventRemovalOutcome(): ManagedEventRemovalOutcome {
    require(stage == GoogleCalendarRequestStage.DELETE_MANAGED_EVENT) { message(68) }
    return when {
        statusCode in 200..299 -> ManagedEventRemovalOutcome.REMOVED_NOW
        statusCode == HttpURLConnection.HTTP_NOT_FOUND || statusCode == HttpURLConnection.HTTP_GONE -> ManagedEventRemovalOutcome.ALREADY_ABSENT
        else -> {
            requireSuccess()
            error(message(69))
        }
    }
}

/** Nur Statuscode weitergeben; Google-Antworttext, Konto und Token nicht in Anzeige oder Protokoll. */
class GoogleCalendarRequestException(
    val stage: GoogleCalendarRequestStage = GoogleCalendarRequestStage.CHECK_OWNED_CALENDAR,
    val statusCode: Int,
    val authorizationSignal: GoogleAuthorizationSignal = GoogleAuthorizationSignal.UNSPECIFIED,
) : IllegalStateException("Google Calendar HTTP $statusCode")

/** Neuauthorisierung nur bei ausdrücklich abgelehntem Token; 403 und andere Fehler leeren keinen Cache. */
internal fun Throwable.targetFailureCode(): TargetFailureCode? =
    if (this is GoogleCalendarRequestException && statusCode == HttpURLConnection.HTTP_UNAUTHORIZED) TargetFailureCode.GOOGLE_AUTHORIZATION_EXPIRED else null

internal fun Throwable.googleSafeSummary(prefix: String): String =
    if (this is GoogleCalendarRequestException) message(70, (prefix), (stage.label), (statusCode), (authorizationSignal.label)) else message(71, (prefix))

/** Minimale HTTPS-Übertragung mit Größenlimit; keine Anfrage-, Token- oder Antwortprotokollierung. */
interface CalendarTransport {
    fun execute(stage: GoogleCalendarRequestStage, method: String, path: String, body: String?, accessToken: String, ifMatch: String? = null): GoogleHttpResponse
}

class GoogleCalendarHttpTransport(
    private val maxResponseBytes: Int = 512 * 1024,
    private val beforeRequest: () -> Unit = {},
) : CalendarTransport {
    override fun execute(stage: GoogleCalendarRequestStage, method: String, path: String, body: String?, accessToken: String, ifMatch: String?): GoogleHttpResponse {
        beforeRequest()
        require(path.startsWith('/')) { message(72) }
        val connection = (URL(GOOGLE_API_BASE + path).openConnection() as HttpsURLConnection).apply {
            requestMethod = method
            if (ifMatch != null) setRequestProperty("If-Match", ifMatch)
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("Authorization", "Bearer $accessToken")
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
        }
        return try {
            val statusCode = connection.responseCode
            val bytes = if (statusCode in 200..299) connection.inputStream.use {
                val buffer = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(8192)
                while (true) {
                    val count = it.read(chunk)
                    if (count < 0) break
                    require(buffer.size() + count <= maxResponseBytes) { message(73) }
                    buffer.write(chunk, 0, count)
                }
                buffer.toByteArray()
            } else {
                ByteArray(0)
            }
            GoogleHttpResponse(stage, statusCode, bytes.toString(Charsets.UTF_8), connection.getHeaderField("WWW-Authenticate").toGoogleAuthorizationSignal())
        } finally {
            connection.disconnect()
        }
    }

    /** Nur übliche RFC-Fehlercodes aus Header erkennen; andere Felder verwerfen. */
    private fun String?.toGoogleAuthorizationSignal(): GoogleAuthorizationSignal = when {
        this?.contains("invalid_token", ignoreCase = true) == true -> GoogleAuthorizationSignal.INVALID_TOKEN
        this?.contains("insufficient_scope", ignoreCase = true) == true -> GoogleAuthorizationSignal.INSUFFICIENT_SCOPE
        this?.contains("invalid_request", ignoreCase = true) == true -> GoogleAuthorizationSignal.INVALID_REQUEST
        else -> GoogleAuthorizationSignal.UNSPECIFIED
    }
}
