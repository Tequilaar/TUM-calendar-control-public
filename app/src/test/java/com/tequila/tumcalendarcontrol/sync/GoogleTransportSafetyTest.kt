/*
 * Aufgabe: Anfragen der produktiven Google-Adapter mit synthetischen Antworten prüfen.
 * Ein-/Ausgabe: vorbereitete Seiten, Fehler und Marker -> Aufrufreihenfolge und Ergebnisse.
 * Nebenwirkungen: nur Aufzeichnung im Testprozess.
 * Nicht zuständig: Netzwerk, echte Kalender, Berechtigungen oder Konten.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.net.SocketTimeoutException
import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class GoogleTransportSafetyTest {
    private data class Call(val method: String, val path: String, val body: String?, val tag: String?)
    private class Wire(vararg replies: Pair<Int, String>) : CalendarTransport {
        val calls = mutableListOf<Call>()
        private val responses = replies.iterator()
        val api = GoogleCalendarRestApi("fixture", this)
        override fun execute(stage: GoogleCalendarRequestStage, method: String, path: String, body: String?, accessToken: String, ifMatch: String?): GoogleHttpResponse {
            calls += Call(method, path, body, ifMatch)
            val (status, data) = responses.next()
            if (status == 0) throw SocketTimeoutException()
            return GoogleHttpResponse(stage, status, data)
        }
    }

    private val id = ManagedEventIdentity("fixture", "slot")
    private val key = id.opaqueKey()
    private val event = DesiredCalendarEvent(id, "X", Instant.EPOCH, Instant.EPOCH.plusSeconds(60), AttendanceState.MUST_ATTEND)
    private val calendar = 200 to """{"id":"c","description":"$GOOGLE_OWNERSHIP_DESCRIPTION"}"""
    private val role = 200 to """{"id":"c","accessRole":"owner"}"""
    private val item = """{"id":"e","etag":"rev","extendedProperties":{"private":{"tumEventKey":"$key","other":"keep"}}}"""
    private val target = OwnedCalendarRef(OutputTarget.GOOGLE_CALENDAR, "c", AppOwnedCalendarContract.OWNERSHIP_MARKER)

    @Test fun noReplacementAfterTimeoutOrServiceFailure() {
        for (code in listOf(401, 403, 404, 410, 0)) {
            val wire = Wire(code to "")
            val failed = GoogleCalendarTarget(wire.api).ensure("c", "Fixture", true) as CalendarTargetResolution.Failure
            assertEquals(code == 401, failed.failureCode == TargetFailureCode.GOOGLE_AUTHORIZATION_EXPIRED)
            assertEquals(listOf("GET"), wire.calls.map { it.method })
        }
    }

    @Test fun wrongIdentityPrimaryAndReadOnlyAreNeverAdopted() {
        listOf(Wire(200 to """{"id":"c"}"""), Wire(200 to calendar.second.replace("\"c\"", "\"b\"")),
            Wire(calendar, 200 to """{"id":"c","primary":true,"accessRole":"owner"}"""),
            Wire(calendar, 200 to """{"id":"c","accessRole":"reader"}"""), Wire(calendar, 403 to ""),
            Wire(calendar, 200 to """{"id":"b","accessRole":"writer"}""")).forEach { wire ->
            assertTrue(GoogleCalendarTarget(wire.api).ensure("c", "Fixture", true) is CalendarTargetResolution.Failure)
            assertTrue(wire.calls.all { it.method == "GET" })
        }
        val empty = Wire()
        assertTrue(GoogleCalendarTarget(empty.api).ensure("", "Fixture") is CalendarTargetResolution.Failure)
        assertFalse(GoogleCalendarGateway(empty.api).verifyOwnership(target.copy(calendarId = "primary")))
        assertTrue(empty.calls.isEmpty())
    }

    @Test fun confirmedFirstCreationIsReadBackBeforeUse() {
        val wire = Wire(calendar, calendar, role)
        assertTrue(GoogleCalendarTarget(wire.api).ensure("", "Fixture", true) is CalendarTargetResolution.Success)
        assertEquals(listOf("POST", "GET", "GET"), wire.calls.map { it.method })
        assertEquals(GOOGLE_OWNERSHIP_DESCRIPTION, JSONObject(wire.calls.first().body!!).getString("description"))
        assertEquals(listOf("", "users", "me", "calendarList", "c"), wire.calls.last().path.substringBefore('?').split('/'))
    }

    @Test fun everyReadModeFollowsEmptyPageAndDetectsCycles() {
        val empty = 200 to """{"items":[],"nextPageToken":"a/b"}"""
        val end = 200 to """{"items":[$item]}"""
        val modes = listOf<(GoogleCalendarApi) -> List<String>>(
            { it.findEventIdsByIdentity("c", key) }, { it.findAllManagedEventIds("c") },
            { it.snapshotManagedEvents("c")!!.getValue(key).map { row -> row.eventId } },
        )
        modes.forEachIndexed { index, read ->
            val wire = Wire(empty, end)
            assertEquals(listOf("e"), read(wire.api))
            assertTrue(wire.calls.last().path.contains("pageToken=a%2Fb"))
            if (index == 0) assertTrue(wire.calls.all { "privateExtendedProperty=tumEventKey%3D$key" in it.path })
            val loop = Wire(empty, empty)
            assertTrue(runCatching { read(loop.api) }.isFailure)
            assertEquals(2, loop.calls.size)
        }
    }

    @Test fun eventCreationSendsOnlyConfirmedContentAndNoNotifications() {
        val wire = Wire(200 to """{"id":"e"}""")
        assertEquals("e", wire.api.createEvent("c", event.copy(reminderMinutes = 15)))
        val request = wire.calls.single()
        assertEquals("POST", request.method)
        assertEquals("/calendars/c/events?sendUpdates=none", request.path)
        val body = JSONObject(request.body!!)
        assertEquals("X", body.getString("summary"))
        assertEquals("10", body.getString("colorId"))
        assertEquals(event.startsAt.toString(), body.getJSONObject("start").getString("dateTime"))
        assertEquals("Europe/Berlin", body.getJSONObject("end").getString("timeZone"))
        assertEquals(key, body.getJSONObject("extendedProperties").getJSONObject("private").getString("tumEventKey"))
        assertFalse(body.has("attendees"))
        val reminders = body.getJSONObject("reminders")
        assertFalse(reminders.getBoolean("useDefault"))
        assertEquals(15, reminders.getJSONArray("overrides").getJSONObject(0).getInt("minutes"))
        assertFalse(body.toString().contains(id.sourceUid))
    }

    @Test fun retryableAndRejectedCreationAreDistinguishedAtThePostBoundary() {
        for (status in listOf(401, 403, 0, 503)) {
            val wire = Wire(status to "")
            val failed = GoogleCalendarTarget(wire.api).ensure("", "Fixture", true) as CalendarTargetResolution.Failure
            assertEquals(status == 401 || status == 403, failed.creationDenied)
            assertEquals(listOf("POST"), wire.calls.map { it.method })
        }
        val uncertain = Wire(calendar, 403 to "")
        val failed = GoogleCalendarTarget(uncertain.api).ensure("", "Fixture", true) as CalendarTargetResolution.Failure
        assertFalse(failed.creationDenied)
        assertEquals(listOf("POST", "GET"), uncertain.calls.map { it.method })
    }

    @Test fun lateReadErrorNeverAuthorizesMutationFromPartialInventory() {
        val page = 200 to """{"items":[$item],"nextPageToken":"next"}"""
        for (code in listOf(401, 403, 404, 410, 0)) {
            val wire = Wire(calendar, role, page, code to "")
            val failed = OwnedCalendarSyncExecutor().execute(target, listOf(event), emptyList(), GoogleCalendarGateway(wire.api))
            assertTrue(failed.changes.isEmpty())
            assertEquals(1, failed.failedCount)
            assertEquals(listOf("GET", "GET", "GET", "GET"), wire.calls.map { it.method })
            assertTrue(wire.calls.last().path.endsWith("pageToken=next"))
        }
    }

    @Test fun ownershipMustStillHoldAfterSuccessfulDeleteBeforeDroppingTheMapping() {
        val mapping = StoredEventMapping(target.target, id, "e", "old", target.calendarId)
        val listed = 200 to """{"items":[$item]}"""
        val downgraded = 200 to """{"id":"c","accessRole":"reader"}"""
        for (finalRole in listOf(downgraded, 401 to "", role)) {
            val wire = Wire(calendar, role, listed, calendar, role, 200 to item, 204 to "",
                calendar, finalRole, 200 to """{"items":[]}""")
            val result = OwnedCalendarSyncExecutor().rollback(target, listOf(mapping), GoogleCalendarGateway(wire.api),
                ManagedEventCleanupScope.AllManagedEvents)
            val confirmed = finalRole == role
            assertEquals(if (confirmed) 1 else 0, result.cleanupSummary!!.removedNowCount)
            assertEquals(if (confirmed) 0 else 1, result.unverifiedCount)
            assertEquals(if (confirmed) emptyList() else listOf(mapping), result.mappings)
            assertEquals(finalRole.first == 401, result.failureCode == TargetFailureCode.GOOGLE_AUTHORIZATION_EXPIRED)
            assertEquals(1, wire.calls.count { it.method == "DELETE" })
            assertEquals(if (confirmed) 10 else 9, wire.calls.size)
            assertTrue(wire.calls[8].path.contains("calendarList/c"))
        }
    }

    @Test fun mergeKeepsPersonalRemindersAndUnmanagedFieldsAndRejectsLateChanges() {
        val remote = JSONObject(item).put("visibility", "private").put("reminders",
            JSONObject("""{"useDefault":false,"overrides":[{"method":"email","minutes":2},{"method":"popup","minutes":5}]}"""))
        val before = googleInventory(remote)
        val delta = checkNotNull(planReminders(target.target, 15, before))
        val write = event.copy(reminderMinutes = 15, reminderDelta = delta)
        val wire = Wire(200 to remote.toString(), 200 to "{}", 200 to remote.toString(), 200 to "{}")
        for (request in listOf(write, event)) wire.api.updateEvent("c", "e", request)
        val bodies = wire.calls.filter { it.method == "PUT" }.map {
            assertEquals("rev", it.tag)
            val body = JSONObject(it.body!!)
            assertEquals("keep", body.getJSONObject("extendedProperties").getJSONObject("private").getString("other"))
            assertEquals("private", body.getString("visibility"))
            googleInventory(body)
        }
        assertEquals(listOf(delta.after, before), bodies)
        val changed = Wire(200 to item)
        assertTrue(runCatching { changed.api.updateEvent("c", "e", write) }.isFailure)
        assertEquals(listOf("GET"), changed.calls.map { it.method })
        val collision = Wire(200 to remote.toString(), 412 to "")
        assertTrue(runCatching { collision.api.updateEvent("c", "e", write) }.isFailure)
        assertEquals(listOf("GET", "PUT"), collision.calls.map { it.method })
    }

    @Test fun googleOffIsDifferentFromDefaultsAndAnOmittedField() {
        val json = JSONObject(item).put("reminders", JSONObject("""{"useDefault":false,"overrides":[{"method":"popup","minutes":10}]}"""))
        val before = googleInventory(json)
        val proof = ReminderReceipt(before.digest(), before.rows.single())
        for (choice in listOf(NO_REMINDER, RESTORE_DEFAULT)) {
            val plan = checkNotNull(planReminders(target.target, choice, before, proof))
            assertTrue(plan.risk)
            val wire = Wire(200 to json.toString(), 200 to "{}")
            wire.api.updateEvent("c", "e", event.copy(reminderMinutes = choice, reminderDelta = plan))
            val result = JSONObject(wire.calls.last().body!!).getJSONObject("reminders")
            assertEquals(choice == RESTORE_DEFAULT, result.getBoolean("useDefault"))
            if (choice == NO_REMINDER) assertEquals(0, result.getJSONArray("overrides").length())
        }
    }

    @Test fun changedMarkerNeverReachesMutation() {
        val bad = 200 to item.replace(key, "a".repeat(64))
        val wire = Wire(bad, bad)
        assertTrue(runCatching { wire.api.updateEvent("c", "e", event) }.isFailure)
        assertTrue(runCatching { wire.api.deleteChecked("c", "e", key) }.isFailure)
        assertEquals(listOf("GET", "GET"), wire.calls.map { it.method })
    }

    @Test fun taggedMutationAndAbsentResults() {
        val wire = Wire(200 to item, 200 to "{}", 200 to item, 204 to "", 404 to "", 410 to "")
        wire.api.updateEvent("c", "e", event)
        assertEquals(ManagedEventRemovalOutcome.REMOVED_NOW, wire.api.deleteChecked("c", "e", key))
        repeat(2) { assertEquals(ManagedEventRemovalOutcome.ALREADY_ABSENT, wire.api.deleteChecked("c", "e", key)) }
        assertEquals(listOf("GET", "PUT", "GET", "DELETE", "GET", "GET"), wire.calls.map { it.method })
        assertEquals(listOf("rev", "rev"), wire.calls.mapNotNull { it.tag })
        val payload = JSONObject(wire.calls[1].body!!)
        assertEquals("keep", payload.getJSONObject("extendedProperties").getJSONObject("private").getString("other"))
    }
}
