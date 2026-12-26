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

    @Test fun backgroundCannotReplaceMissingKeyOrBaseline() {
        store.save(config)
        val status = SourceCheckSettingsStore(context, cipher)
        status.recordSuccess("synthetic", Instant.EPOCH)
        val protected = context.getSharedPreferences("source_check_settings", Context.MODE_PRIVATE)
        val previous = protected.all.toMap()
        raw.edit().clear().commit()
        key = null
        assertEquals(StorageStatus.KEY_MISSING, status.readStatus().status)
        assertTrue(runCatching { status.recordSuccess("other", Instant.EPOCH) }.isFailure)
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
