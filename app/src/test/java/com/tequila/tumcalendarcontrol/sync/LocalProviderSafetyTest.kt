/*
 * Aufgabe: Android-Ziel und Gateway direkt gegen einen isolierten Kalenderanbieter prüfen.
 * Ein-/Ausgabe: Testzeilen und synthetische Termine -> Provider-Aufrufe und Rücklesewerte.
 * Nebenwirkungen: ausschließlich Robolectric, kein Android-Gerät.
 * Nicht zuständig: Nutzerkonten, Geräteeinstellungen und Netz.
 */
package com.tequila.tumcalendarcontrol.sync

import android.content.ContentProvider
import android.content.ContentValues
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Reminders
import com.tequila.tumcalendarcontrol.domain.AttendanceState
import java.time.Instant
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LocalProviderSafetyTest {
    class Provider : ContentProvider() {
        val calendars = mutableListOf<ContentValues>()
        val writes = mutableListOf<String>()
        var row: ContentValues? = null
        var reminder: ContentValues? = null
        var other: ContentValues? = null
        var deleteFilter: String? = null
        var denied = false
        var denyReminders = false
        var missingCursor = false
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): MatrixCursor? {
            if (missingCursor && uri.path == "/reminders") return null
            if (denied) throw SecurityException()
            val cols = projection!!.toList().toTypedArray()
            val rows = when (uri.path) {
                "/calendars" -> calendars
                "/reminders" -> listOfNotNull(reminder, other)
                else -> listOfNotNull(row).filter { data ->
                    selectionArgs.orEmpty().none { it.length == 64 && it != data.getAsString(Events.SYNC_DATA1) }
                }
            }
            return MatrixCursor(cols).apply { rows.forEach { data -> addRow(cols.map { data.get(it) }.toTypedArray()) } }
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            if (denyReminders && uri.path == "/reminders") throw SecurityException()
            writes += "insert" + uri.path
            val data = ContentValues(values!!)
            data.put("_id", 1)
            data.put("deleted", 0)
            when (uri.path) {
                "/calendars" -> calendars.add(data)
                "/events" -> row = data
                "/reminders" -> reminder = data
            }
            return Uri.withAppendedPath(uri, "1")
        }
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
            if (denyReminders && uri.path == "/reminders") throw SecurityException()
            writes += "delete" + uri.path
            if (uri.path == "/reminders") {
                deleteFilter = selection
                if (selectionArgs?.size != 4 || selectionArgs.first() != reminder?.getAsString("_id")) return 0
                reminder = null
            } else {
                check(selectionArgs!!.last() == row!!.getAsString(Events.SYNC_DATA1))
                row = null
            }
            return 1
        }
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int {
            if (selectionArgs!!.last() != row!!.getAsString(Events.SYNC_DATA1)) return 0
            writes += "update" + uri.path
            row!!.putAll(values!!)
            return 1
        }
    }

    private lateinit var provider: Provider
    private val resolver get() = RuntimeEnvironment.getApplication().contentResolver
    private val target get() = AndroidLocalCalendarTarget(resolver)
    private val gateway get() = AndroidLocalCalendarGateway(resolver)
    private fun create() = (target.ensure("", true) as CalendarTargetResolution.Success).calendar
    private val event = DesiredCalendarEvent(ManagedEventIdentity("u", "slot"), "X", Instant.EPOCH,
        Instant.EPOCH.plusSeconds(60), AttendanceState.MUST_ATTEND, reminderMinutes = 15)

    @Before fun init() {
        provider = Robolectric.setupContentProvider(Provider::class.java, CalendarContract.AUTHORITY)
    }

    @Test fun noSilentReplacementOrAdoptionOfExistingCandidate() {
        assertTrue(target.ensure("") is CalendarTargetResolution.Failure)
        assertTrue(target.ensure("9", true) is CalendarTargetResolution.Failure)
        assertTrue(provider.writes.isEmpty())
        val confirmed = create()
        assertTrue(target.ensure("1") is CalendarTargetResolution.Success)
        assertTrue(target.ensure("", true) is CalendarTargetResolution.Failure)
        assertTrue(target.resolveExisting("9") is CalendarTargetResolution.Failure)
        provider.calendars.add(ContentValues(provider.calendars.single()).apply { put("_id", 2) })
        assertFalse(gateway.verifyOwnership(confirmed))
        assertTrue(target.ensure("1", true) is CalendarTargetResolution.Failure)
        assertEquals(listOf("insert/calendars"), provider.writes)
    }

    @Test fun ownerAccountPrimaryRoleAndProviderAccessAreRequired() {
        val confirmed = create()
        val good = ContentValues(provider.calendars.single())
        val bad = listOf<ContentValues.() -> Unit>(
            { put(Calendars.OWNER_ACCOUNT, "other") }, { put(Calendars.ACCOUNT_TYPE, "other") },
            { put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_READ) }, { put(Calendars.IS_PRIMARY, 1) },
        )
        bad.forEach { change ->
            provider.calendars[0] = ContentValues(good).apply(change)
            assertTrue(target.ensure("1", true) is CalendarTargetResolution.Failure)
            assertTrue(runCatching { gateway.create(confirmed, event) }.isFailure)
            assertTrue(runCatching { gateway.remove(confirmed, "1") }.isFailure)
        }
        provider.denied = true
        assertTrue(target.ensure("1") is CalendarTargetResolution.Failure)
        assertEquals(1, provider.writes.size)
    }

    @Test fun permissionFailureAfterInsertIsUncertainAndStopsTheOtherPlatform() {
        val calendar = create()
        provider.denyReminders = true
        val google = OwnedCalendarRef(OutputTarget.GOOGLE_CALENDAR, "b", AppOwnedCalendarContract.OWNERSHIP_MARKER)
        val other = FakeOwnedCalendarGateway(setOf("b"))
        val result = ManagedSyncEngine().execute(listOf(event), emptyList(),
            listOf(TargetBinding(calendar, gateway), TargetBinding(google, other)))
        assertEquals(1, result.targetResults.first().unverifiedCount)
        assertEquals(1, result.createdCount)
        assertEquals(true, result.mappings.single().confirmation?.pending)
        assertEquals("1", result.mappings.single().targetEventId)
        assertEquals(0, result.targetResults.first().failedCount)
        assertEquals(1, result.targetResults.last().skippedCount)
        assertTrue(other.operations.isEmpty())
        provider.denyReminders = false
        val checked = OwnedCalendarSyncExecutor().execute(calendar, listOf(event), result.mappings, gateway)
        assertEquals(SyncChangeType.UPDATE, checked.changes.single().type)
        assertEquals(1, provider.writes.count { it == "insert/events" })
        assertEquals(event, gateway.readEvent(calendar, "1", event.identity))
    }

    @Test fun onlyConfirmedAlertRowIsRemovedWhenGreenTurnsBlue() {
        val calendar = create()
        val executor = OwnedCalendarSyncExecutor()
        val saved = executor.execute(calendar, listOf(event), emptyList(), gateway)
        assertEquals(1L, saved.mappings.single().confirmation?.receipt?.owned?.id)
        provider.other = ContentValues(provider.reminder!!).apply {
            put("_id", 22)
            put(Reminders.MINUTES, 5)
            put(Reminders.METHOD, Reminders.METHOD_EMAIL)
        }
        val blue = event.copy(attendanceState = AttendanceState.CHOOSE_TO_ATTEND, reminderMinutes = NO_REMINDER)
        val result = executor.execute(calendar, listOf(blue), saved.mappings, gateway)
        assertEquals(null, result.failureSummary)
        assertEquals(null, provider.reminder)
        assertEquals(22, provider.other!!.getAsInteger("_id").toInt())
        assertTrue(provider.deleteFilter!!.contains("_id=? AND event_id=?"))
        assertEquals(1, provider.writes.count { it == "delete/reminders" })
        val gray = blue.copy(attendanceState = AttendanceState.STOP_ATTENDING)
        assertEquals(null, executor.execute(calendar, listOf(gray), result.mappings, gateway).failureSummary)
        assertEquals(1, provider.writes.count { it == "delete/reminders" })
    }

    @Test fun personalAlertAndReplacedRowAreNotAdopted() {
        val calendar = create()
        val executor = OwnedCalendarSyncExecutor()
        val saved = executor.execute(calendar, listOf(event), emptyList(), gateway)
        provider.reminder!!.put("_id", 23)
        val keep = executor.execute(calendar, listOf(event), saved.mappings, gateway)
        assertEquals(null, keep.mappings.single().confirmation?.receipt?.owned)
        val off = executor.execute(calendar, listOf(event.copy(reminderMinutes = NO_REMINDER)), keep.mappings, gateway)
        assertEquals(null, off.failureSummary)
        assertEquals(23, provider.reminder!!.getAsInteger("_id").toInt())
        assertFalse(provider.writes.contains("delete/reminders"))
    }

    @Test fun missingReminderCursorCannotAuthorizeUpdateOrDelete() {
        val calendar = create()
        gateway.create(calendar, event)
        val before = provider.writes.toList()
        provider.missingCursor = true
        val executor = OwnedCalendarSyncExecutor()
        assertNotNull(executor.execute(calendar, listOf(event), emptyList(), gateway).failureSummary)
        assertNotNull(executor.rollback(calendar, emptyList(), gateway, ManagedEventCleanupScope.AllManagedEvents).failureSummary)
        assertEquals(before, provider.writes)
    }

    @Test fun exactMarkerIsRequiredForUpdateAndRemoval() {
        val calendar = create()
        val id = gateway.create(calendar, event)
        assertEquals(event.identity.opaqueKey(), provider.row!!.getAsString(Events.SYNC_DATA1))
        assertEquals(15, provider.reminder!!.getAsInteger(Reminders.MINUTES).toInt())
        assertEquals(event, gateway.readEvent(calendar, id, event.identity))
        assertEquals(listOf(id), gateway.findEventIdsByIdentity(calendar, event.identity))
        assertEquals(listOf(id), gateway.findAllManagedEventIds(calendar))
        assertEquals(id, gateway.snapshotManagedEvents(calendar).getValue(event.identity.opaqueKey()).single().eventId)
        gateway.update(calendar, id, event.copy(title = "Y", reminderMinutes = null))
        assertEquals("Y", provider.row!!.getAsString(Events.TITLE))
        assertNotNull(provider.reminder)
        val before = provider.writes.toList()
        assertTrue(runCatching { gateway.update(calendar, id, event.copy(identity = ManagedEventIdentity("b", "s"))) }.isFailure)
        assertTrue(runCatching { gateway.removeChecked(calendar, id, "other") }.isFailure)
        assertEquals(before, provider.writes)
        assertEquals(ManagedEventRemovalOutcome.REMOVED_NOW, gateway.removeChecked(calendar, id, event.identity.opaqueKey()))
        assertEquals(ManagedEventRemovalOutcome.ALREADY_ABSENT, gateway.remove(calendar, id))
    }
}
