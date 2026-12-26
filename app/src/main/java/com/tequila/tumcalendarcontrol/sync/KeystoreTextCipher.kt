/*
 * Aufgabe: Private Konfiguration mit nicht exportierbarem Android-Keystore-AES-GCM-Schlüssel verschlüsseln.
 * Ein-/Ausgabe: Klartext/verschlüsselte Konfiguration -> AES-GCM-Chiffrat/Klartext.
 * Nebenwirkungen: Nur Android-Keystore und private Verschlüsselung; keine Netzwerke oder Kalender.
 * Nicht zuständig: Benutzerauthentifizierung, Biometrie, Token-Erneuerung, Sicherung oder geräteübergreifende Schlüsselmigration.
 */
package com.tequila.tumcalendarcontrol.sync

import com.tequila.tumcalendarcontrol.i18n.message

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.nio.ByteBuffer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class KeystoreTextCipher internal constructor(
    private val lookup: () -> SecretKey?,
    private val create: () -> SecretKey,
) {
    constructor() : this(::existingKey, ::createKey)

    /** Nur die nachweislich erste Einrichtung darf den Schlüssel anlegen. */
    fun encrypt(plainText: String, firstSetup: Boolean = false): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val key = lookup() ?: if (firstSetup) create() else throw StorageBlocked(StorageStatus.KEY_MISSING)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        val payload = ByteBuffer.allocate(1 + cipher.iv.size + encrypted.size)
            .put(cipher.iv.size.toByte()).put(cipher.iv).put(encrypted).array()
        return Base64.encodeToString(payload, Base64.NO_WRAP)
    }

    fun decrypt(encodedPayload: String): String {
        val key = lookup() ?: throw StorageBlocked(StorageStatus.KEY_MISSING)
        return try {
            decryptPayload(encodedPayload, key)
        } catch (_: java.security.InvalidKeyException) {
            throw StorageBlocked(StorageStatus.UNAVAILABLE)
        } catch (_: java.security.GeneralSecurityException) {
            throw StorageBlocked(StorageStatus.DECRYPTION_FAILED)
        } catch (_: IllegalArgumentException) {
            throw StorageBlocked(StorageStatus.DAMAGED)
        }
    }

    private fun decryptPayload(encodedPayload: String, key: SecretKey): String {
        val payload = Base64.decode(encodedPayload, Base64.NO_WRAP)
        require(payload.isNotEmpty()) { message(86) }
        val ivLength = payload[0].toInt() and 0xff
        require(ivLength in 12..16 && payload.size > ivLength + 1) { message(87) }
        val buffer = ByteBuffer.wrap(payload, 1, payload.size - 1)
        val iv = ByteArray(ivLength).also(buffer::get)
        val encrypted = ByteArray(buffer.remaining()).also(buffer::get)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LENGTH_BITS, iv))
        return cipher.doFinal(encrypted).toString(Charsets.UTF_8)
    }

    private companion object {
        fun existingKey(): SecretKey? {
            val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val entry = store.getEntry(KEY_ALIAS, null) ?: return null
            return (entry as? KeyStore.SecretKeyEntry)?.secretKey ?: throw StorageBlocked(StorageStatus.UNAVAILABLE)
        }

        fun createKey(): SecretKey =
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).apply {
                init(
                    KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build(),
                )
            }.generateKey()

        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "tum_calendar_private_sync_configuration_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val TAG_LENGTH_BITS = 128
    }
}
