package com.mwbm.clearlist.core.datastore

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.crypto.tink.integration.android.AndroidKeystore
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.SupabaseSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The secrets store on a real Android Keystore, which Robolectric doesn't have. Run with `connectedDebugAndroidTest`. */
@RunWith(AndroidJUnit4::class)
class KeystoreSecretsDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = File(context.noBackupFilesDir, "keystore-device-test.pb")
    private val scopes = mutableListOf<CoroutineScope>()

    private fun open(): EncryptedSecretStore {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scopes += scope
        return EncryptedSecretStore(file, scope)
    }

    private suspend fun relaunch(): EncryptedSecretStore {
        scopes
            .removeAt(scopes.lastIndex)
            .coroutineContext.job
            .cancelAndJoin()
        return open()
    }

    @Before
    fun clean() {
        file.delete()
        AndroidKeystore.deleteKey(KeystoreSecretKey.ALIAS)
    }

    @After
    fun close() {
        scopes.forEach { it.coroutineContext.job.cancel() }
        file.delete()
    }

    @Test
    fun secretsAreSealedWithAKeyMadeInTheKeystore() =
        runBlocking {
            val secrets = open()
            secrets.set("supabaseSession", "refresh-token-7f3a")
            assertTrue(AndroidKeystore.hasKey(KeystoreSecretKey.ALIAS))
            assertEquals("refresh-token-7f3a", secrets.get("supabaseSession"))
            assertFalse("refresh-token-7f3a" in String(file.readBytes(), Charsets.ISO_8859_1))
            assertEquals("refresh-token-7f3a", relaunch().get("supabaseSession"))
        }

    @Test
    fun aSessionSurvivesARelaunch() =
        runBlocking {
            val state = PersistedAuthState(SupabaseSession("access", "refresh", 4_102_444_800, "USER-A"))
            EncryptedSessionStore(open()).saveState(state)
            assertEquals(state, EncryptedSessionStore(relaunch()).loadState())
        }

    @Test
    fun withItsKeyGoneTheFileReadsAsEmptyAndIsReplaced() =
        runBlocking {
            open().set("supabaseSession", "old")
            AndroidKeystore.deleteKey(KeystoreSecretKey.ALIAS)
            val secrets = relaunch()
            assertNull(secrets.get("supabaseSession"))
            secrets.set("supabaseSession", "new")
            assertEquals("new", relaunch().get("supabaseSession"))
        }
}
