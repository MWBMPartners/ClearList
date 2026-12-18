package com.mwbm.clearlist.core.datastore

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.mwbm.clearlist.core.sync.PushKeyRecord
import com.mwbm.clearlist.core.sync.PushKeyVault
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Wraps and unwraps one push key; the app's is the Android Keystore's, tests bring their own. */
public interface PushKeyWrapper {
    /** [key] sealed for [kid]: the IV, then the ciphertext and tag. Throws [GeneralSecurityException] when it can't. */
    public fun wrap(
        kid: String,
        key: ByteArray,
    ): ByteArray

    /** The key [wrapped] holds for [kid]; throws [GeneralSecurityException] when it isn't this device's, or was changed. */
    public fun unwrap(
        kid: String,
        wrapped: ByteArray,
    ): ByteArray
}

/**
 * AES-256-GCM under an Android Keystore key (alias [ALIAS]), made on first use. It needs no user authentication, so it
 * works while the phone is locked after its first unlock, the same as the iOS items
 * (`kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`); it never leaves the Keystore and is in no backup.
 */
public object KeystorePushKeyWrapper : PushKeyWrapper {
    public const val ALIAS: String = "clearlist_push_e2e_wrap"
    private const val PROVIDER = "AndroidKeyStore"
    private const val IV_BYTES = 12

    @Synchronized
    private fun wrappingKey(): SecretKey {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER)
        generator.init(
            KeyGenParameterSpec
                .Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }

    override fun wrap(
        kid: String,
        key: ByteArray,
    ): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey())
        cipher.updateAAD(kid.toByteArray(Charsets.UTF_8))
        return cipher.iv + cipher.doFinal(key)
    }

    override fun unwrap(
        kid: String,
        wrapped: ByteArray,
    ): ByteArray {
        if (wrapped.size <= IV_BYTES) throw GeneralSecurityException("Wrapped key too short")
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, wrappingKey(), GCMParameterSpec(128, wrapped.copyOfRange(0, IV_BYTES)))
        cipher.updateAAD(kid.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(wrapped, IV_BYTES, wrapped.size - IV_BYTES)
    }
}

/**
 * The end-to-end push keys (docs/gdpr/PUSH_E2E.md section 5.2), each wrapped by [wrapper] and listed by kid in one file in
 * the app's no-backup directory, which Auto Backup and device-to-device transfer never include (and the allow-lists in
 * `data_extraction_rules.xml` and `backup_rules.xml` name only the database and the settings). A key that can't be
 * unwrapped (its Keystore key is gone, the file was changed) reads as absent; the registration then makes a new one.
 */
public class KeystorePushKeyVault(
    private val file: File,
    private val wrapper: PushKeyWrapper = KeystorePushKeyWrapper,
) : PushKeyVault {
    @Synchronized
    override fun readAll(): List<PushKeyRecord> {
        if (!file.exists()) return emptyList()
        val rows =
            try {
                Json.parseToJsonElement(file.readText()).jsonArray
            } catch (_: IllegalArgumentException) {
                return emptyList()
            }
        return rows.mapNotNull { element ->
            try {
                val row = element.jsonObject
                val kid = row.getValue("kid").jsonPrimitive.content
                val key = wrapper.unwrap(kid, Base64.getDecoder().decode(row.getValue("wrapped").jsonPrimitive.content))
                PushKeyRecord(
                    kid,
                    key,
                    row.getValue("createdAt").jsonPrimitive.longOrNull ?: return@mapNotNull null,
                    row["supersededAt"]?.jsonPrimitive?.longOrNull,
                    row.getValue("scope").jsonPrimitive.content,
                )
            } catch (_: GeneralSecurityException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: NoSuchElementException) {
                null
            }
        }
    }

    @Synchronized
    override fun writeAll(records: List<PushKeyRecord>) {
        if (records.isEmpty()) {
            if (file.exists() && !file.delete()) throw IOException("The push keys couldn't be removed")
            return
        }
        val rows =
            try {
                records.map {
                    JsonObject(
                        mapOf(
                            "kid" to JsonPrimitive(it.kid),
                            "wrapped" to JsonPrimitive(Base64.getEncoder().encodeToString(wrapper.wrap(it.kid, it.key))),
                            "createdAt" to JsonPrimitive(it.createdAt),
                            "supersededAt" to (it.supersededAt?.let(::JsonPrimitive) ?: JsonNull),
                            "scope" to JsonPrimitive(it.scope),
                        ),
                    )
                }
            } catch (e: GeneralSecurityException) {
                throw IOException("The Keystore is unavailable", e)
            }
        file.parentFile?.mkdirs()
        val staged = File(file.parentFile, file.name + ".tmp")
        staged.writeText(JsonArray(rows).toString())
        if (!staged.renameTo(file)) {
            staged.delete()
            throw IOException("The push keys couldn't be saved")
        }
    }

    public companion object {
        public const val FILE_NAME: String = "clearlist_push_keys.json"

        /** In the directory backups never include. */
        public fun defaultFile(context: Context): File = File(context.applicationContext.noBackupFilesDir, FILE_NAME)
    }
}
