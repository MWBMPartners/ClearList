package com.mwbm.clearlist.core.datastore

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.network.AccountDeletionAttempt
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.test.TestScope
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

@RunWith(AndroidJUnit4::class)
class EncryptedSessionStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scopes = mutableListOf<CoroutineScope>()
    private val key = SoftwareKey()
    private val session = SupabaseSession("access", "refresh", 4_102_444_800, "USER-A")

    private fun open(key: SecretKeyProvider = this.key): EncryptedSecretStore {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        scopes += scope
        return EncryptedSecretStore(File(folder.root, EncryptedSecretStore.FILE_NAME), scope, key)
    }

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

    /** Google sign-in for USER-B: the token exchange, then the profile upsert. */
    private fun TestScope.auth(store: EncryptedSessionStore): AuthClient {
        val transport =
            HttpTransport { request, _ ->
                if ("grant_type=id_token" in request.url.toString()) {
                    HttpResponse(200, """{"access_token":"b","refresh_token":"rb","expires_in":3600,"user":{"id":"USER-B"}}""")
                } else {
                    HttpResponse(201, "")
                }
            }
        return AuthClient(SupabaseConfig("https://example.invalid", "anon"), transport, store, backgroundScope)
    }

    @Test
    fun `the session and a pending deletion proof are one record`() =
        runTest {
            val attempt = AccountDeletionAttempt("user-a", "access", "", "id-token", "nonce", IdTokenProvider.GOOGLE)
            EncryptedSessionStore(open()).saveState(PersistedAuthState(session, attempt))
            val loaded = EncryptedSessionStore(relaunch()).loadState()
            assertEquals(PersistedAuthState(session, attempt), loaded)
            assertEquals(IdTokenProvider.GOOGLE, loaded.deletionAttempt?.provider)
        }

    @Test
    fun `nothing stored reads as signed out`() =
        runTest {
            assertEquals(PersistedAuthState.SIGNED_OUT, EncryptedSessionStore(open()).loadState())
        }

    @Test
    fun `a sign-in survives a relaunch, and so does signing out`() =
        runTest {
            auth(EncryptedSessionStore(open())).signInWithIdToken(IdTokenProvider.GOOGLE, "jwt", "nonce")

            val relaunched = auth(EncryptedSessionStore(relaunch()))
            assertTrue(relaunched.isAuthenticated)
            assertEquals("user-b", relaunched.accountScope)
            relaunched.signOut()

            val secrets = relaunch()
            val store = EncryptedSessionStore(secrets)
            assertEquals(PersistedAuthState.SIGNED_OUT, store.loadState())
            // An explicit signed-out record (iOS writes one too), never just a missing one an older session could fill.
            assertEquals(PersistedAuthState.SIGNED_OUT, secrets.get(EncryptedSessionStore.ACCOUNT)?.let(SessionStore::decode))
            assertFalse(auth(store).isAuthenticated)
        }

    @Test
    fun `without secure storage a sign-in fails and nothing is kept`() =
        runTest {
            val auth = auth(EncryptedSessionStore(open(KeystoreSecretKey)))
            val failure = runCatching { auth.signInWithIdToken(IdTokenProvider.GOOGLE, "jwt", "nonce") }.exceptionOrNull()
            assertTrue("$failure", failure is SupabaseError.Http)
            assertFalse(auth.isAuthenticated)
            assertNull(relaunch().get(EncryptedSessionStore.ACCOUNT))
        }

    @Test
    fun `invite tokens are kept by invite, whatever the id's case`() =
        runTest {
            val tokens = EncryptedInviteTokenStore(open())
            tokens.save("raw-token", "INVITE-1")
            assertEquals("raw-token", tokens.token("invite-1"))
            val relaunched = EncryptedInviteTokenStore(relaunch())
            assertEquals("raw-token", relaunched.token("Invite-1"))
            relaunched.remove("invite-1")
            assertNull(relaunched.token("INVITE-1"))
        }

    @Test
    fun `the Anthropic key is kept trimmed, sealed, and removed when cleared`() =
        runTest {
            val keys = EncryptedAnthropicKeyStore(open())
            assertNull(keys.apiKey)
            keys.save("  sk-ant-api03-abc\t")
            assertEquals("sk-ant-api03-abc", keys.apiKey)
            val relaunched = EncryptedAnthropicKeyStore(relaunch())
            assertEquals("sk-ant-api03-abc", relaunched.apiKey)
            // Sealed: the file never holds the key as text.
            assertFalse("sk-ant-api03-abc" in File(folder.root, EncryptedSecretStore.FILE_NAME).readBytes().decodeToString())
            // Clearing the field saves nothing, which removes the key (ViewsSettingsView.swift:614-617, :651-653).
            relaunched.save("   ")
            assertNull(relaunched.apiKey)
            assertNull(EncryptedAnthropicKeyStore(relaunch()).apiKey)
        }

    @Test
    fun `a browser sign-in's PKCE verifier is sealed, survives a relaunch, and goes once used`() =
        runTest {
            val verifier = "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"
            val verifiers = EncryptedPkceVerifierStore(open())
            assertNull(verifiers.load())
            verifiers.save(verifier)
            // Android stops the app while the browser is open; the callback starts it again.
            val relaunched = EncryptedPkceVerifierStore(relaunch())
            assertEquals(verifier, relaunched.load())
            assertFalse(verifier in File(folder.root, EncryptedSecretStore.FILE_NAME).readBytes().decodeToString())
            relaunched.save(null)
            assertNull(EncryptedPkceVerifierStore(relaunch()).load())
        }

    @Test
    fun `without secure storage the Anthropic key isn't saved, and saying so`() =
        runTest {
            val keys = EncryptedAnthropicKeyStore(open(KeystoreSecretKey))
            assertTrue(runCatching { keys.save("sk-ant-api03-abc") }.exceptionOrNull() is IOException)
            assertNull(keys.apiKey)
        }
}
