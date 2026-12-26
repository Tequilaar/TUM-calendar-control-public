/*
 * Aufgabe: Verbindungs- und Statusspeicherung mit synthetischen Schlüsselzuständen absichern.
 * Ein-/Ausgabe: temporäre Präferenzen, flüchtige Testdaten -> JUnit-Ergebnisse.
 * Nebenwirkungen: nur Robolectric-Speicher und pro Test ein künstlicher In-Memory-Schlüssel.
 * Nicht zuständig: Android-Keystore auf Geräten, Signaturmaterial, Konten oder Netzwerk.
 */
package com.tequila.tumcalendarcontrol.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ConnectionStorageTest {
    private lateinit var context: Context
    private var key: SecretKey? = null
    private var created = 0
    private val cipher = KeystoreTextCipher({ key }) {
        created++
        SecretKeySpec(ByteArray(32) { it.toByte() }, "AES").also { key = it }
    }
    private val config = PrivateSyncConfiguration(localCalendarId = "fixture-a", googleCalendarId = "fixture-b")
    private val raw get() = context.getSharedPreferences("private_sync_configuration", Context.MODE_PRIVATE)
    private val store get() = PrivateSyncConfigurationStore(context, cipher)

    @Before fun init() {
        context = ApplicationProvider.getApplicationContext()
        context.deleteSharedPreferences("private_sync_configuration")
        context.deleteSharedPreferences("source_check_settings")
    }

    @Test fun firstSetupAndReadOnlyReuse() {
        assertEquals(StorageStatus.ABSENT, store.read().status)
        assertEquals(0, created)
        store.save(config)
        assertEquals(config, store.load())
        assertEquals(1, created)
        val before = raw.all.toMap()
        store.save(config)
        assertEquals(before, raw.all)
    }

    @Test fun missingKeyDoesNotCreateAnotherOrOverwriteData() {
        store.save(config)
        key = null
        assertRejected(StorageStatus.KEY_MISSING)
        assertEquals(1, created)
    }

    @Test fun temporaryFailureIsNotAnEmptyConnection() {
        store.save(config)
        val other = PrivateSyncConfigurationStore(context, KeystoreTextCipher({ error("unavailable") }, { error("unexpected") }))
        val before = raw.all.toMap()
        assertEquals(StorageStatus.UNAVAILABLE, other.read().status)
        assertTrue(runCatching { other.save(PrivateSyncConfiguration()) }.isFailure)
        assertEquals(before, raw.all)
        assertEquals(config, store.load())
    }

    @Test fun wrongKeyAndMalformedPayloadFailClosed() {
        store.save(config)
        val original = key
        key = SecretKeySpec(ByteArray(32) { 3 }, "AES")
        assertRejected(StorageStatus.DECRYPTION_FAILED)
        key = original
        raw.edit().putString("google_calendar_id", "AA==").commit()
        assertRejected(StorageStatus.DAMAGED)
    }

    @Test fun incompleteAndFutureFieldsAreBlockedBeforePlatformAccess() {
        store.save(config)
        raw.edit().putString("future", "fixture").commit()
        assertRejected(StorageStatus.UNSUPPORTED)
        val runner = PlatformManagedSyncRunner(context)
        val failure = runCatching { runner.rollback(emptyList(), setOf(OutputTarget.LOCAL_CALENDAR), config, null) }.exceptionOrNull()
        assertTrue(failure is StorageBlocked)
        raw.edit().remove("future").remove("local_calendar_id").commit()
        assertRejected(StorageStatus.DAMAGED)
    }

    @Test fun historicalFieldSetsRemainReadable() {
        store.save(config)
        raw.edit().remove("source_range_start").remove("source_range_end").commit()
        assertEquals(config, store.load())
        raw.edit().remove("local_calendar_id").remove("google_calendar_id").commit()
        assertEquals(PrivateSyncConfiguration(), store.load())
        assertEquals(StorageStatus.EMPTY, store.read().status)
    }

    @Test fun staleWriterCannotUndoNewerConnection() {
        store.save(config)
        val newer = config.copy(googleCalendarName = "Fixture")
        store.save(newer, expected = config)
        assertTrue(runCatching { store.save(config.copy(localCalendarId = "other"), expected = config) }.isFailure)
        assertEquals(newer, store.load())
    }

    @Test fun invalidSettingsCannotFallBackToDailyOrBeRewritten() {
        val storage = SourceCheckSettingsStore(context, cipher)
        val settings = context.getSharedPreferences("source_check_settings", Context.MODE_PRIVATE)
        assertEquals(StorageStatus.ABSENT, storage.readSettings().status)
        settings.edit().putBoolean("enabled", true).commit()
        assertEquals(StorageStatus.DAMAGED, storage.readSettings().status)
        settings.edit().putString("cadence", "OTHER").commit()
        assertEquals(StorageStatus.UNSUPPORTED, storage.readSettings().status)
        assertTrue(runCatching { storage.loadSettings() }.exceptionOrNull() is StorageBlocked)
        assertTrue(runCatching { storage.saveSettings(SourceCheckSettings()) }.isFailure)
        assertEquals("OTHER", settings.getString("cadence", null))
        assertTrue(settings.getBoolean("enabled", false))
        settings.edit().putInt("cadence", 3).commit()
        assertEquals(StorageStatus.DAMAGED, storage.readSettings().status)
        assertEquals(0, created)
    }

    @Test fun onlySavedBackgroundSettingsCanReplaceAnEarlierRevision() {
        val storage = SourceCheckSettingsStore(context, cipher)
        val first = storage.loadSettings()
        val weekly = SourceCheckSettings(true, SourceCheckCadence.WEEKLY)
        storage.saveSettings(weekly, first)
        assertEquals(weekly, storage.loadSettings())
        assertTrue(runCatching { storage.saveSettings(first, first) }.isFailure)
        assertEquals(weekly, storage.loadSettings())
        storage.saveSettings(first, weekly)
        assertEquals(first, storage.loadSettings())
    }

    @Test fun interruptedEncryptionLeavesAllOriginalFieldsInPlace() {
        store.save(config)
        val original = raw.all.toMap()
        var lookups = 0
        val failing = KeystoreTextCipher({ if (++lookups == 10) error("interrupted") else key }, { error("unexpected") })
        val attempt = PrivateSyncConfigurationStore(context, failing)
        assertTrue(runCatching { attempt.save(config.copy(googleCalendarName = "Changed")) }.isFailure)
        assertEquals(10, lookups)
        assertEquals(original, raw.all)
        assertEquals(config, store.load())
    }

    @Test fun backgroundCannotReplaceMissingKeyOrBaseline() {
        store.save(config)
        val status = SourceCheckSettingsStore(context, cipher)
        val baseline = SourceCheckBaseline(SourceReadScope(Instant.EPOCH, Instant.EPOCH.plusSeconds(60), sourceDigest("fixture")), emptyMap())
        status.recordCheck(baseline, Instant.EPOCH)
        val protected = context.getSharedPreferences("source_check_settings", Context.MODE_PRIVATE)
        val previous = protected.all.toMap()
        raw.edit().clear().commit()
        key = null
        assertEquals(StorageStatus.KEY_MISSING, status.readStatus().status)
        assertTrue(runCatching { status.recordCheck(baseline, Instant.EPOCH.plusSeconds(20)) }.isFailure)
        assertTrue(runCatching { store.save(config) }.isFailure)
        assertEquals(previous, protected.all)
        assertTrue(raw.all.isEmpty())
        assertEquals(1, created)
    }

    private fun assertRejected(status: StorageStatus) {
        val before = raw.all.toMap()
        assertEquals(status, store.read().status)
        assertTrue(runCatching { store.save(PrivateSyncConfiguration()) }.isFailure)
        assertTrue(runCatching { store.save(config.copy(sourceRangeStartDate = "2026-01-01")) }.isFailure)
        assertEquals(before, raw.all)
    }
}
