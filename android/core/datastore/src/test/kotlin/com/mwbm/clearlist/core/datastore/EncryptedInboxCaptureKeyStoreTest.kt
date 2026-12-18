package com.mwbm.clearlist.core.datastore

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.network.inbox.InboxCaptureKey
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

/** The Keystore-backed capture key (the Android counterpart of iOS `InboxKeychain`'s round trip, InboxOutboxTests). */
@RunWith(AndroidJUnit4::class)
class EncryptedInboxCaptureKeyStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()
    private val file: File get() = File(folder.root, EncryptedSecretStore.FILE_NAME)
    private val key = SoftwareKey()

    private fun open(): EncryptedInboxCaptureKeyStore {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scopes += scope
        return EncryptedInboxCaptureKeyStore(EncryptedSecretStore(file, scope, key))
    }

    /** As a new process finds it: the previous instance is gone. */
    private suspend fun relaunch(): EncryptedInboxCaptureKeyStore {
        scopes
            .removeAt(scopes.lastIndex)
            .coroutineContext.job
            .cancelAndJoin()
        return open()
    }

    @After
    fun close() {
        scopes.forEach { it.coroutineContext.job.cancel() }
    }

    @Test
    fun `capture key round trips in the Keystore`() =
        runTest {
            val store = open()
            assertNull(store.load("alice"))
            store.save(InboxCaptureKey("k1", "s3cret.with.dots"), "alice")
            store.save(InboxCaptureKey("k2", "newer"), "alice")
            assertEquals("k2.newer", store.load("alice")?.headerValue)
            assertNull(store.load("bob"))
            // Still there for the next process.
            val again = relaunch()
            assertEquals("k2.newer", again.load("alice")?.headerValue)
            assertTrue(again.delete("alice"))
            assertNull(again.load("alice"))
            assertTrue(again.delete("alice"))
        }

    @Test
    fun `the key is sealed on disk and kept per account`() {
        val store = open()
        store.save(InboxCaptureKey("kid-77", "secret-9f2b"), "alice")
        store.save(InboxCaptureKey("kid-88", "other-secret"), "bob")
        val text = String(file.readBytes(), Charsets.ISO_8859_1)
        assertFalse("secret-9f2b" in text)
        assertFalse("kid-77" in text)
        assertEquals("kid-77.secret-9f2b", store.load("alice")?.headerValue)
        assertEquals("kid-88.other-secret", store.load("bob")?.headerValue)
        store.delete("alice")
        assertEquals("kid-88.other-secret", store.load("bob")?.headerValue)
    }
}
