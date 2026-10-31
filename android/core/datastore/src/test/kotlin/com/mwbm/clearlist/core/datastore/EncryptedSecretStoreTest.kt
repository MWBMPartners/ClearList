package com.mwbm.clearlist.core.datastore

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.crypto.tink.Aead
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * AES-GCM with a key in memory, sealing exactly as Tink's Android Keystore AEAD
 * does (12-byte IV first, 128-bit tag), which Robolectric can't provide.
 */
internal class SoftwareKey : SecretKeyProvider {
    private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    override fun aead(): Aead =
        object : Aead {
            override fun encrypt(
                plaintext: ByteArray,
                associatedData: ByteArray,
            ): ByteArray {
                val iv = ByteArray(12).also(SecureRandom()::nextBytes)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
                cipher.updateAAD(associatedData)
                return iv + cipher.doFinal(plaintext)
            }

            override fun decrypt(
                ciphertext: ByteArray,
                associatedData: ByteArray,
            ): ByteArray {
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, ciphertext, 0, 12))
                cipher.updateAAD(associatedData)
                return cipher.doFinal(ciphertext, 12, ciphertext.size - 12)
            }
        }
}

@RunWith(AndroidJUnit4::class)
class EncryptedSecretStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()
    private val file: File get() = File(folder.root, EncryptedSecretStore.FILE_NAME)
    private val key = SoftwareKey()

    private fun open(key: SecretKeyProvider = this.key): EncryptedSecretStore {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scopes += scope
        return EncryptedSecretStore(file, scope, key)
    }

    /** As a new process finds it: the previous instance is gone. */
    private suspend fun relaunch(key: SecretKeyProvider = this.key): EncryptedSecretStore {
        scopes
            .removeAt(scopes.lastIndex)
            .coroutineContext.job
            .cancelAndJoin()
        return open(key)
    }

    @After
    fun close() {
        scopes.forEach { it.coroutineContext.job.cancel() }
    }

    @Test
    fun `secrets are kept, removed, and still there after a relaunch`() =
        runTest {
            val secrets = open()
            assertNull(secrets.get("supabaseSession"))
            secrets.set("supabaseSession", "session")
            secrets.set("inviteToken.a", "token-a")
            secrets.set("inviteToken.b", "token-b")
            secrets.set("inviteToken.b", null)
            assertEquals("session", secrets.get("supabaseSession"))

            val again = relaunch()
            assertEquals("session", again.get("supabaseSession"))
            assertEquals("token-a", again.get("inviteToken.a"))
            assertNull(again.get("inviteToken.b"))
        }

    @Test
    fun `nothing in the file is readable without the key`() =
        runTest {
            open().set("supabaseSession", "refresh-token-7f3a")
            val bytes = file.readBytes()
            val text = String(bytes, Charsets.ISO_8859_1)
            assertFalse("refresh-token-7f3a" in text)
            assertFalse("supabaseSession" in text)
            // Sealed: a 12-byte IV, the ciphertext, a 16-byte tag.
            assertTrue(bytes.size >= 12 + 16)
        }

    @Test
    fun `a file this device's key can't open reads as empty and is replaced`() =
        runTest {
            open().set("supabaseSession", "old")
            // As after the Keystore key was lost: a new key can't open the old file.
            val other = relaunch(SoftwareKey())
            assertNull(other.get("supabaseSession"))
            other.set("supabaseSession", "new")
            assertEquals("new", other.get("supabaseSession"))
        }

    @Test
    fun `a changed byte is refused rather than misread`() =
        runTest {
            open().set("supabaseSession", "session")
            scopes
                .removeAt(scopes.lastIndex)
                .coroutineContext.job
                .cancelAndJoin()
            val bytes = file.readBytes()
            bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
            file.writeBytes(bytes)
            assertNull(open().get("supabaseSession"))
        }

    @Test
    fun `without the Keystore nothing is stored, in the clear or otherwise`() =
        runTest {
            // Robolectric has no Android Keystore: the real key provider can't make or load its key.
            val secrets = open(KeystoreSecretKey)
            val failure = runCatching { secrets.set("supabaseSession", "session") }.exceptionOrNull()
            assertTrue("$failure", failure is IOException)
            assertNull(secrets.get("supabaseSession"))
            assertFalse(file.exists() && file.length() > 0)
        }

    @Test
    fun `while the Keystore can't be reached an existing file is left alone`() =
        runTest {
            open().set("supabaseSession", "session")
            val before = file.readBytes()
            val unreachable = SecretKeyProvider { throw java.security.KeyStoreException("Keystore busy") }
            val busy = relaunch(unreachable)
            assertNull(busy.get("supabaseSession"))
            assertTrue(runCatching { busy.set("inviteToken.a", "t") }.exceptionOrNull() is IOException)
            assertTrue(before.contentEquals(file.readBytes()))
            assertEquals("session", relaunch().get("supabaseSession"))
        }

    /** M14c: the start-up reads the secrets beside the other stores; the session's first read then finds them in memory. */
    @Test
    fun `a warmed-up store answers from memory, without opening the file again`() =
        runTest {
            open().set("supabaseSession", "session")
            val opened = AtomicInteger()
            val counting =
                SecretKeyProvider {
                    opened.incrementAndGet()
                    key.aead()
                }
            val again = relaunch(counting)

            again.warmUp()
            assertEquals(1, opened.get())
            assertEquals("session", again.get("supabaseSession"))
            assertEquals(1, opened.get())
        }

    @Test
    fun `a warm-up while the Keystore can't be reached leaves the file for the first read`() =
        runTest {
            open().set("supabaseSession", "session")
            val busy = relaunch { throw java.security.KeyStoreException("Keystore busy") }

            busy.warmUp()
            assertNull(busy.get("supabaseSession"))
            assertEquals("session", relaunch().get("supabaseSession"))
        }

    @Test
    fun `the app's secrets live in the directory backups leave out`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(context.noBackupFilesDir, EncryptedSecretStore.defaultFile(context).parentFile)
    }
}
