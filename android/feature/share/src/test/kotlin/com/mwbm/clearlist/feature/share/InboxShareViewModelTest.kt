package com.mwbm.clearlist.feature.share

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
import com.mwbm.clearlist.core.data.inbox.InboxShareInput
import com.mwbm.clearlist.core.data.inbox.InboxSidecar
import com.mwbm.clearlist.core.data.inbox.InboxSidecarReader
import com.mwbm.clearlist.core.data.inbox.InboxSmartFiling
import com.mwbm.clearlist.core.data.inbox.InboxUploadTrigger
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.IdTokenProvider
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.milliseconds

/**
 * The share target with smart filing on or off: on, the sheet holds the share until Save, then writes the signed-in
 * account's outbox, asks for the upload, and finishes; off, or signed out, it takes none of it, and an image only gets
 * the notice.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class InboxShareViewModelTest {
    private val roots = ArrayList<File>()
    private val background = CoroutineScope(Dispatchers.Unconfined)

    @Before
    fun setMain() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun cleanUp() {
        Dispatchers.resetMain()
        roots.forEach { it.deleteRecursively() }
    }

    private class ScriptedTransport : HttpTransport {
        val replies = ArrayDeque<HttpResponse>()

        override suspend fun send(
            request: Request,
            timeout: kotlin.time.Duration,
        ): HttpResponse = replies.removeFirstOrNull() ?: HttpResponse(500, "")
    }

    private fun auth(
        signedIn: Boolean,
        transport: HttpTransport = HttpTransport { _, _ -> HttpResponse(500, "") },
    ) = AuthClient(
        SupabaseConfig("https://example.invalid", "anon"),
        transport,
        InMemorySessionStore(if (signedIn) SupabaseSession("jwt", "r", 4_102_444_800, "ALICE-ID") else null),
        background,
    )

    private class Rig(
        val outbox: InboxOutbox,
        val settings: InMemoryAppSettings,
        val kicks: IntArray,
        val model: InboxShareViewModel,
        val scope: String,
        val auth: AuthClient,
        val transport: ScriptedTransport,
    )

    private fun rig(
        smartFiling: Boolean,
        signedIn: Boolean = true,
    ): Rig {
        val outbox = InboxOutbox(Files.createTempDirectory("inbox-share-vm").toFile().also { roots.add(it) })
        val settings = InMemoryAppSettings()
        runBlocking { InboxSmartFiling.setEnabled(settings, smartFiling) }
        val kicks = IntArray(1)
        val transport = ScriptedTransport()
        val auth = auth(signedIn, transport)
        val model =
            InboxShareViewModel(
                outbox,
                settings,
                auth,
                InboxUploadTrigger { kicks[0]++ },
                InboxSidecarReader {
                    _,
                    _,
                    _,
                    ->
                    InboxSidecar()
                },
                V2Switch(settings, isOffered = true),
            )
        model.confirmationTime = 20.milliseconds
        return Rig(outbox, settings, kicks, model, auth.accountScope, auth, transport)
    }

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2)

    private fun screenshot() = InboxShareInput.Stream("Screenshot", "image/png") { ByteArrayInputStream(png) }

    private fun settle(model: InboxShareViewModel) =
        runBlocking {
            withTimeout(10_000) {
                model.state.first {
                    it.phase != InboxSharePhase.SAVING && it.phase != InboxSharePhase.CONFIRM
                }
            }
        }

    private fun confirm(rig: Rig) {
        rig.model.confirm(rig.model.state.value.offerId)
    }

    @Test
    fun `smart filing on holds the share until Save, then writes the outbox and asks for the upload once`() {
        val rig = rig(smartFiling = true)
        assertTrue(rig.model.takesShare())
        rig.model.offer(listOf(screenshot(), InboxShareInput.Text("https://example.com/a", "A page")))
        assertEquals(InboxSharePhase.CONFIRM, rig.model.state.value.phase)
        assertEquals(2, rig.model.state.value.itemCount)
        assertTrue(rig.outbox.items(rig.scope).isEmpty())
        assertEquals(0, rig.kicks[0])
        confirm(rig)
        val done = runBlocking { withTimeout(10_000) { rig.model.state.first { it.finished } } }
        assertEquals(InboxSharePhase.SAVED, done.phase)
        assertEquals(2, done.savedCount)
        assertEquals(2, rig.outbox.items(rig.scope).size)
        assertEquals(1, rig.kicks[0])
    }

    @Test
    fun `opening the share writes nothing until the person taps Save`() {
        val rig = rig(smartFiling = true)
        rig.model.offer(listOf(screenshot()))
        assertEquals(InboxSharePhase.CONFIRM, rig.model.state.value.phase)
        assertTrue(rig.outbox.items(rig.scope).isEmpty())
        assertEquals(0, rig.kicks[0])
        assertTrue(rig.model.state.value.offerId > 0)
    }

    @Test
    fun `sign-out while the confirm sheet is open writes nothing and closes`() {
        val rig = rig(smartFiling = true)
        rig.model.offer(listOf(screenshot()))
        rig.auth.signOut()
        confirm(rig)
        assertTrue(rig.model.state.value.finished)
        assertTrue(rig.outbox.items(rig.scope).isEmpty())
        assertEquals(0, rig.kicks[0])
    }

    @Test
    fun `an account switch while the confirm sheet is open writes nothing and closes`() {
        val rig = rig(smartFiling = true)
        rig.model.offer(listOf(screenshot()))
        rig.transport.replies +=
            HttpResponse(
                200,
                """{"access_token":"b","refresh_token":"rb","expires_in":3600,"token_type":"bearer","user":{"id":"BOB-ID","email":null}}""",
            )
        rig.transport.replies += HttpResponse(200, "[]")
        runBlocking { rig.auth.signInWithIdToken(IdTokenProvider.GOOGLE, "id", "nonce") }
        confirm(rig)
        assertTrue(rig.model.state.value.finished)
        assertTrue(rig.outbox.items(rig.scope).isEmpty())
        assertTrue(rig.outbox.items(rig.auth.accountScope).isEmpty())
        assertEquals(0, rig.kicks[0])
    }

    @Test
    fun `a second Save tap does not write or upload again`() {
        val rig = rig(smartFiling = true)
        rig.model.offer(listOf(screenshot()))
        confirm(rig)
        confirm(rig)
        runBlocking { withTimeout(10_000) { rig.model.state.first { it.finished } } }
        assertEquals(1, rig.outbox.items(rig.scope).size)
        assertEquals(1, rig.kicks[0])
    }

    @Test
    fun `confirm with a stale offer id writes nothing`() {
        val rig = rig(smartFiling = true)
        rig.model.offer(listOf(screenshot()))
        rig.model.confirm(rig.model.state.value.offerId + 1)
        assertEquals(InboxSharePhase.CONFIRM, rig.model.state.value.phase)
        assertTrue(rig.outbox.items(rig.scope).isEmpty())
        assertEquals(0, rig.kicks[0])
    }

    @Test
    fun `cancel writes nothing and queues no upload`() {
        val rig = rig(smartFiling = true)
        rig.model.offer(listOf(screenshot(), InboxShareInput.Text("Milk", null)))
        rig.model.cancel()
        assertTrue(rig.model.state.value.finished)
        confirm(rig)
        assertTrue(rig.outbox.items(rig.scope).isEmpty())
        assertEquals(0, rig.kicks[0])
    }

    @Test
    fun `a share with a problem stays until Done and still asks for the upload`() {
        val rig = rig(smartFiling = true)
        rig.model.offer(listOf(screenshot(), InboxShareInput.Stream("clip.mp4", "video/mp4") { ByteArrayInputStream(byteArrayOf(1)) }))
        confirm(rig)
        val state = settle(rig.model)
        assertEquals(InboxSharePhase.SAVED_WITH_PROBLEMS, state.phase)
        assertEquals(1, state.report?.unsupported)
        assertFalse(state.finished)
        assertEquals(1, rig.kicks[0])
    }

    @Test
    fun `nothing saved says why, in order too large then unsupported then generic`() {
        val unsupported = rig(smartFiling = true)
        unsupported.model.offer(listOf(InboxShareInput.Stream("a.gif", "image/gif") { ByteArrayInputStream(byteArrayOf(1)) }))
        confirm(unsupported)
        assertEquals(InboxShareFailure.UNSUPPORTED, settle(unsupported.model).failure)
        assertEquals(0, unsupported.kicks[0])

        val failed = rig(smartFiling = true)
        failed.model.offer(listOf(InboxShareInput.Stream("a.png", "image/png") { null }))
        confirm(failed)
        val state = settle(failed.model)
        assertEquals(InboxSharePhase.FAILED, state.phase)
        assertEquals(InboxShareFailure.GENERIC, state.failure)
        assertFalse(state.finished)
    }

    @Test
    fun `smart filing off takes none of it`() {
        val rig = rig(smartFiling = false)
        assertFalse(rig.model.takesShare())
        assertTrue(rig.outbox.items(rig.scope).isEmpty())
        assertEquals(0, rig.kicks[0])
    }

    @Test
    fun `signed out takes none of it either`() {
        val rig = rig(smartFiling = true, signedIn = false)
        assertFalse(rig.model.takesShare())
    }

    @Test
    fun `the notice for an image with smart filing off saves nothing and is only a notice`() {
        val rig = rig(smartFiling = false)
        rig.model.showOff()
        val state = rig.model.state.value
        assertEquals(InboxSharePhase.OFF, state.phase)
        assertFalse(state.finished)
        assertNull(state.failure)
        // Offering afterwards does nothing: the notice stands.
        rig.model.offer(listOf(screenshot()))
        confirm(rig)
        assertEquals(InboxSharePhase.OFF, rig.model.state.value.phase)
        assertTrue(rig.outbox.items(rig.scope).isEmpty())
    }

    @Test
    fun `a share is offered once however often the activity restarts, and saved once after Save`() {
        val rig = rig(smartFiling = true)
        val inputs = listOf(screenshot())
        rig.model.offer(inputs)
        rig.model.offer(inputs)
        assertTrue(rig.outbox.items(rig.scope).isEmpty())
        confirm(rig)
        confirm(rig)
        runBlocking { withTimeout(10_000) { rig.model.state.first { it.finished } } }
        assertEquals(1, rig.outbox.items(rig.scope).size)
        assertEquals(1, rig.kicks[0])
    }
}
