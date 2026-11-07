package com.mwbm.clearlist.core.datastore

import android.content.Context
import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.Serializer
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import com.google.crypto.tink.Aead
import com.google.crypto.tink.integration.android.AndroidKeystore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.GeneralSecurityException
import java.security.UnrecoverableKeyException
import javax.crypto.BadPaddingException

/** The key secrets are sealed with. Throws [GeneralSecurityException] when it can't be used. */
public fun interface SecretKeyProvider {
    public fun aead(): Aead
}

/**
 * The app's secret key: AES-256-GCM made in the Android Keystore on first use
 * (Tink `AndroidKeystore`). It never leaves the Keystore and is in no backup,
 * so, like the iOS Keychain items (`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`),
 * what it seals can only be read on this device. Without a working Keystore
 * nothing is stored: there is no fallback to an unencrypted key.
 */
public object KeystoreSecretKey : SecretKeyProvider {
    public const val ALIAS: String = "clearlist_secrets"

    // Tink's AndroidKeystore isn't thread-safe. Looked up on each use (only reads that miss DataStore's cache, and
    // writes), so a key that has gone is noticed rather than used from memory.
    @Synchronized
    override fun aead(): Aead {
        if (!AndroidKeystore.hasKey(ALIAS)) AndroidKeystore.generateNewAes256GcmKey(ALIAS)
        return try {
            AndroidKeystore.getAead(ALIAS)
        } catch (_: UnrecoverableKeyException) {
            // The key is permanently unusable, so is everything it sealed: start again with a new one.
            AndroidKeystore.deleteKey(ALIAS)
            AndroidKeystore.generateNewAes256GcmKey(ALIAS)
            AndroidKeystore.getAead(ALIAS)
        }
    }
}

/**
 * Small secrets by account name (iOS `KeychainService`): the session, invite
 * tokens and, later, a personal Anthropic key. They're kept as one DataStore
 * file, sealed as a whole with [key] (AES-GCM, so a changed file is refused,
 * not misread), in the app's no-backup directory, which Auto Backup and
 * device-to-device transfer always leave out: a session is never restored
 * onto another device.
 *
 * Reads and writes are synchronous, as `SessionStore` and `InviteTokenStore`
 * are: a write returns once the file is on disk. Give [scope] threads of its
 * own (`Dispatchers.IO`), since callers wait for it. A file this device's key
 * can't open (its key is gone) reads as empty and is replaced; while the
 * Keystore can't be reached, reads find nothing and writes fail, and the file
 * is left alone.
 */
public class EncryptedSecretStore(
    file: File,
    scope: CoroutineScope,
    key: SecretKeyProvider = KeystoreSecretKey,
) {
    private val dataStore: DataStore<Map<String, String>> =
        DataStoreFactory.create(
            serializer = SealedSecretsSerializer(key),
            corruptionHandler = ReplaceFileCorruptionHandler { emptyMap() },
            scope = scope,
            produceFile = { file },
        )

    /** The secret stored for [account], or null when there is none or it can't be read now. */
    public fun get(account: String): String? =
        try {
            runBlocking { dataStore.data.first() }[account]
        } catch (_: IOException) {
            null
        }

    /**
     * Reads the file, and opens it with the Keystore key, now (M14c: the start-up does it beside the other stores), so
     * the first [get] finds it in memory. A file that can't be read now is left for [get] to meet.
     */
    public suspend fun warmUp() {
        try {
            dataStore.data.first()
        } catch (_: IOException) {
            // get() reads it again and answers null meanwhile.
        }
    }

    /** Stores the secret for [account] (null or empty removes it). Throws [IOException] when it couldn't be written. */
    public fun set(
        account: String,
        value: String?,
    ) {
        runBlocking {
            dataStore.updateData { secrets -> if (value.isNullOrEmpty()) secrets - account else secrets + (account to value) }
        }
    }

    public companion object {
        public const val FILE_NAME: String = "clearlist_secrets.pb"

        /** The app's secrets file, in the directory backups never include. */
        public fun defaultFile(context: Context): File = File(context.applicationContext.noBackupFilesDir, FILE_NAME)
    }
}

/** The secrets map as sealed bytes. Empty bytes are an empty map. */
private class SealedSecretsSerializer(
    private val key: SecretKeyProvider,
) : Serializer<Map<String, String>> {
    private val mapSerializer = MapSerializer(String.serializer(), String.serializer())

    override val defaultValue: Map<String, String> = emptyMap()

    override suspend fun readFrom(input: InputStream): Map<String, String> {
        val sealed = input.readBytes()
        if (sealed.isEmpty()) return emptyMap()
        val plain =
            try {
                key.aead().decrypt(sealed, ASSOCIATED_DATA)
            } catch (e: BadPaddingException) {
                // Tink: this ciphertext can never be decrypted (another key, or changed bytes); retrying won't help.
                throw CorruptionException("The secrets can't be opened with this device's key", e)
            } catch (e: GeneralSecurityException) {
                throw IOException("The Keystore is unavailable", e)
            }
        return try {
            Json.decodeFromString(mapSerializer, plain.decodeToString())
        } catch (e: SerializationException) {
            throw CorruptionException("The secrets file is unreadable", e)
        } catch (e: IllegalArgumentException) {
            throw CorruptionException("The secrets file is unreadable", e)
        }
    }

    override suspend fun writeTo(
        t: Map<String, String>,
        output: OutputStream,
    ) {
        val sealed =
            try {
                key.aead().encrypt(Json.encodeToString(mapSerializer, t).encodeToByteArray(), ASSOCIATED_DATA)
            } catch (e: GeneralSecurityException) {
                throw IOException("The Keystore is unavailable", e)
            }
        output.write(sealed)
    }

    private companion object {
        /** Binds the ciphertext to its purpose: bytes sealed for anything else won't open as secrets. */
        val ASSOCIATED_DATA = "clearlist.secrets.v1".encodeToByteArray()
    }
}
