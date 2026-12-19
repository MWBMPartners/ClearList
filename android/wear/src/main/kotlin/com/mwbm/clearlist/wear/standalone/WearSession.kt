package com.mwbm.clearlist.wear.standalone

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.security.KeyStore
import java.time.Instant
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** A signed-in watch's session (API_CONTRACT §1.1): the tokens, when the access token ends, and whose it is. */
data class WearSession(
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Instant,
    val userId: String,
) {
    internal fun encode(): ByteArray =
        JsonObject(
            mapOf(
                "version" to JsonPrimitive(1),
                "accessToken" to JsonPrimitive(accessToken),
                "refreshToken" to JsonPrimitive(refreshToken),
                "expiresAt" to JsonPrimitive(expiresAt.epochSecond),
                "userId" to JsonPrimitive(userId),
            ),
        ).toString().toByteArray(Charsets.UTF_8)

    companion object {
        internal fun decode(bytes: ByteArray): WearSession? =
            runCatching {
                val o = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as JsonObject

                fun text(key: String) = (o[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
                if ((o["version"] as? JsonPrimitive)?.longOrNull != 1L) return null
                WearSession(
                    text("accessToken") ?: return null,
                    text("refreshToken") ?: return null,
                    Instant.ofEpochSecond((o["expiresAt"] as? JsonPrimitive)?.longOrNull ?: return null),
                    text("userId") ?: return null,
                )
            }.getOrNull()
    }
}

/** Where the session is kept between launches. */
interface SessionVault {
    fun read(): WearSession?

    fun write(session: WearSession)

    fun clear()
}

/** Wraps bytes so they're unreadable off the watch: the Android Keystore's AES key in the app, a fake in tests. */
interface SecretBox {
    fun seal(plain: ByteArray): ByteArray

    /** The bytes [seal] made, or null when they can't be opened (a lost key, damage). */
    fun open(sealed: ByteArray): ByteArray?
}

/**
 * The session in a file wrapped by an Android Keystore key, the way the phone's `KeystorePushKeyVault` keeps push keys (W42), in the
 * no-backup directory so it is left out of Auto Backup (the app also says `allowBackup="false"`). An unreadable file is no session.
 */
class KeystoreSessionVault(
    private val file: File,
    private val box: SecretBox,
) : SessionVault {
    @Synchronized
    override fun read(): WearSession? =
        file
            .takeIf {
                it.isFile
            }?.let { runCatching { box.open(it.readBytes()) }.getOrNull() }
            ?.let(WearSession::decode)

    @Synchronized
    override fun write(session: WearSession) {
        file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeBytes(box.seal(session.encode()))
        if (!temp.renameTo(file)) {
            file.delete()
            check(temp.renameTo(file)) { "The session couldn't be saved" }
        }
    }

    @Synchronized
    override fun clear() {
        file.delete()
    }
}

/** AES-GCM under a hardware-backed key that never leaves the Keystore; the IV leads the sealed bytes. */
class AndroidKeystoreBox(
    private val alias: String = "clearlist.watch.session",
) : SecretBox {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec
                        .Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build(),
                )
            }.generateKey()
    }

    override fun seal(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return cipher.iv + cipher.doFinal(plain)
    }

    override fun open(sealed: ByteArray): ByteArray? =
        runCatching {
            val cipher =
                Cipher.getInstance("AES/GCM/NoPadding").apply {
                    init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed.copyOfRange(0, IV_BYTES)))
                }
            cipher.doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
        }.getOrNull()

    private companion object {
        const val IV_BYTES = 12
    }
}
