package com.mwbm.clearlist.core.datastore

import com.mwbm.clearlist.core.sync.PushE2E
import com.mwbm.clearlist.core.sync.PushKeyRecord
import com.mwbm.clearlist.core.sync.PushKeyRing
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/** The push keys' file (docs/gdpr/PUSH_E2E.md section 5.2): wrapped, one record per kid, and gone with `deleteAll`. */
class KeystorePushKeyVaultTest {
    @get:Rule val folder = TemporaryFolder()

    /** AES-GCM in memory, sealing as the Keystore wrapper does (IV first, kid as associated data). */
    private class SoftwareWrapper : PushKeyWrapper {
        private val wrapping = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

        override fun wrap(
            kid: String,
            key: ByteArray,
        ): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, wrapping)
            cipher.updateAAD(kid.toByteArray())
            return cipher.iv + cipher.doFinal(key)
        }

        override fun unwrap(
            kid: String,
            wrapped: ByteArray,
        ): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, wrapping, GCMParameterSpec(128, wrapped.copyOfRange(0, 12)))
            cipher.updateAAD(kid.toByteArray())
            return cipher.doFinal(wrapped, 12, wrapped.size - 12)
        }
    }

    private fun record(
        scope: String = "a",
        superseded: Long? = null,
    ): PushKeyRecord {
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        return PushKeyRecord(PushE2E.kid(key), key, 1_800_000_000_000L, superseded, scope)
    }

    private fun file(): File = File(folder.root, "no_backup/clearlist_push_keys.json")

    @Test
    fun `keys come back as they went in, and the file holds no plain key`() {
        val vault = KeystorePushKeyVault(file(), SoftwareWrapper())
        val one = record()
        val two = record(scope = "b", superseded = 5L)
        vault.writeAll(listOf(one, two))
        val back = vault.readAll().associateBy { it.kid }
        assertArrayEquals(one.key, back.getValue(one.kid).key)
        assertEquals("b", back.getValue(two.kid).scope)
        assertEquals(5L, back.getValue(two.kid).supersededAt)
        val text = file().readText()
        assertFalse(
            text.contains(
                java.util.Base64
                    .getEncoder()
                    .encodeToString(one.key),
            ),
        )
    }

    @Test
    fun `a key the wrapper can't open reads as absent`() {
        val vault = KeystorePushKeyVault(file(), SoftwareWrapper())
        vault.writeAll(listOf(record()))
        assertTrue(KeystorePushKeyVault(file(), SoftwareWrapper()).readAll().isEmpty())
        // A changed kid fails the associated data.
        val changed =
            KeystorePushKeyVault(
                file(),
                object : PushKeyWrapper {
                    override fun wrap(
                        kid: String,
                        key: ByteArray,
                    ) = throw GeneralSecurityException("no")

                    override fun unwrap(
                        kid: String,
                        wrapped: ByteArray,
                    ) = throw GeneralSecurityException("no")
                },
            )
        assertTrue(changed.readAll().isEmpty())
    }

    @Test
    fun `an unreadable file reads as empty and the ring then makes a new key`() {
        file().parentFile!!.mkdirs()
        file().writeText("not json")
        val ring = PushKeyRing(KeystorePushKeyVault(file(), SoftwareWrapper()))
        assertTrue(ring.keyForRegistration(force = false, scope = "a") != null)
        assertEquals(1, ring.kids().size)
    }

    @Test
    fun `deleting everything removes the file`() {
        val ring = PushKeyRing(KeystorePushKeyVault(file(), SoftwareWrapper()))
        ring.keyForRegistration(force = false, scope = "a")
        assertTrue(file().exists())
        ring.deleteAll()
        assertFalse(file().exists())
    }
}
