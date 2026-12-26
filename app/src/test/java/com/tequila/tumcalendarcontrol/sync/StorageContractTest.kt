/*
 * Aufgabe: öffentliche Markierungen, Geräteidentität und alte Datensätze als feste Verträge prüfen.
 * Ein-/Ausgabe: unabhängige synthetische Literale -> JUnit-Ergebnis.
 * Nebenwirkungen: Robolectric und lesender Zugriff auf das Modulskript.
 * Nicht zuständig: Gerät, echte Kalender, Schlüssel, Netz oder Migration von Nutzerdaten.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.BuildConfig
import com.tequila.tumcalendarcontrol.domain.AttendanceState
import com.tequila.tumcalendarcontrol.ui.SourceSnapshotCodec
import java.io.File
import java.time.Instant
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StorageContractTest {
    @Test fun stableNamesAndGrouping() {
        assertEquals(listOf("MUST_ATTEND", "CHOOSE_TO_ATTEND", "STOP_ATTENDING"), AttendanceState.entries.map { it.name })
        assertEquals(listOf("LOCAL_CALENDAR", "GOOGLE_CALENDAR"), OutputTarget.entries.map { it.name })
        assertEquals(listOf("NORMAL", "EXAM", "DEADLINE"), ManualEventKind.entries.map { it.name })
        assertEquals("45f8593f9f68cefbaf3194dcdbacf62ae0869d4e6ca813efd516c4e8502d6e47",
            SourceCourseGroupKey.fromTitle(" Synthetic   Course (VO) "))
        assertEquals("TUM Calendar Control", AppOwnedCalendarContract.LOCAL_ACCOUNT_NAME)
        assertEquals("tum-calendar-control-local", AppOwnedCalendarContract.LOCAL_CALENDAR_NAME)
        assertEquals("tum-calendar-control", AppOwnedCalendarContract.OWNERSHIP_MARKER)
        assertEquals("TUM 日历控制", AppOwnedCalendarContract.LOCAL_DISPLAY_NAME)
        assertEquals("由 TUM 日历控制创建。", AppOwnedCalendarContract.eventDescription())
        assertEquals("Created and owned by TUM Calendar Control. marker=tum-calendar-control", GOOGLE_OWNERSHIP_DESCRIPTION)
    }

    @Test fun externalIdentityAndColors() {
        val key = "ce8e9a1e2295678a2146598044e2591c745868d55962494424787434e2fbcf33"
        val id = ManagedEventIdentity("fixed-course", "2026-09-21T08:00:00Z")
        assertEquals(key, id.opaqueKey())
        val api = GoogleCalendarRestApi("fixture")
        val local = AndroidLocalCalendarGateway(org.robolectric.RuntimeEnvironment.getApplication().contentResolver)
        val ref = OwnedCalendarRef(OutputTarget.LOCAL_CALENDAR, "1", "tum-calendar-control")
        val values = AndroidLocalCalendarGateway::class.java.getDeclaredMethod(
            "eventValues", OwnedCalendarRef::class.java, DesiredCalendarEvent::class.java,
        ).apply { isAccessible = true }
        val colors = listOf(0xFF34A853.toInt(), 0xFF4285F4.toInt(), 0xFF9AA0A6.toInt())
        AttendanceState.entries.forEachIndexed { index, state ->
            val event = DesiredCalendarEvent(id, "A", Instant.EPOCH, Instant.EPOCH.plusSeconds(60), state)
            val json = JSONObject(with(api) { event.jsonBody() })
            assertEquals(listOf("10", "9", "8")[index], json.getString("colorId"))
            assertEquals(key, json.getJSONObject("extendedProperties").getJSONObject("private").getString("tumEventKey"))
            val row = values.invoke(local, ref, event) as android.content.ContentValues
            assertEquals(colors[index], row.getAsInteger(android.provider.CalendarContract.Events.EVENT_COLOR).toInt())
            assertEquals(key, row.getAsString(android.provider.CalendarContract.Events.SYNC_DATA1))
        }
    }

    @Test fun googleColorsRoundTripThroughListingAndOwnedEventReadback() {
        val api = GoogleCalendarRestApi("fixture")
        val key = ManagedEventIdentity("synthetic", "instance")
        val colors = mapOf(
            AttendanceState.MUST_ATTEND to "10",
            AttendanceState.CHOOSE_TO_ATTEND to "9",
            AttendanceState.STOP_ATTENDING to "8",
        )
        assertEquals(AttendanceState.entries.toSet(), colors.keys)
        for ((state, color) in colors) {
            val item = DesiredCalendarEvent(key, "Fixture", Instant.EPOCH, Instant.EPOCH.plusSeconds(60), state, "Room")
            val json = JSONObject(with(api) { item.jsonBody() })
            assertEquals(color, json.getString("colorId"))
            assertEquals(item, googleEventContent(json)?.toEvent(key))
            assertEquals(SyncDiffPlanner().run { item.fingerprint() }, googleEventFingerprint(json.toString(), key))
            for (unknown in listOf("3", "", null)) {
                if (unknown == null) json.remove("colorId") else json.put("colorId", unknown)
                assertNull(googleEventContent(json))
                assertNull(googleEventFingerprint(json.toString(), key))
            }
        }
    }

    @Test fun legacyLedgerAndPortableBackup() {
        val rule = "r|dWlk|true|MUST_ATTEND|"
        val item = "m|YQ|QQ|2026-01-01T10:00:00Z|2026-01-01T11:00:00Z|CHOOSE_TO_ATTEND"
        val rows = "v1\n$rule\n$item"
        val ledger = RuleLedgerCodec.decode(rows)
        assertEquals("uid", ledger.rules.single().sourceUid)
        assertEquals("A", ledger.manualEvents.single().title)
        assertEquals("v2\n$rule\n$item", RuleLedgerCodec.encode(ledger))
        val backup = RuleLedgerBackupCodec.decode("tum-calendar-rule-backup-v1\n$rows")!!
        assertEquals(ledger.rules, backup.rules)
        assertEquals(ledger.manualEvents, backup.manualEvents)
        assertEquals(backup, RuleLedgerBackupCodec.decode("tum-calendar-rule-backup-v2\nv2\n$rule\n$item"))
        assertEquals("tum-calendar-rule-backup-v3\ncrc32|1cb829b7\nv2\n$rule\n$item", RuleLedgerBackupCodec.encode(ledger))
        val old = RuleLedgerCodec.decode("v1\np|LOCAL_CALENDAR|dWlk|YQ|ZQ|Zg").mappings.single()
        assertEquals(null, old.calendarId)
        assertEquals(ManagedEventIdentity("uid", "a"), old.identity)
    }

    @Test fun legacySnapshot() {
        val serialized = "v1|active|LATEST\nv1|latest|meta|0|1\nv1|latest|occurrence|dWlk|YQ|QQ|0|60000|0|"
        val decoded = SourceSnapshotCodec.decode(serialized)
        assertEquals("uid", decoded.active!!.occurrences.single().sourceUid)
        assertEquals(serialized, SourceSnapshotCodec.encode(decoded))
    }

    @Test fun installationIdentity() {
        assertEquals("com.tequila.tumcalendarcontrol", BuildConfig.APPLICATION_ID)
        val build = File("build.gradle.kts").readText()
        val staging = build.substringAfter("create(\"staging\") {").substringBefore("\n        }")
        assertTrue(staging.contains("signingConfig = signingConfigs.getByName(\"debug\")"))
    }
}
