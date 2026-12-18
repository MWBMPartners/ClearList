package com.mwbm.clearlist.feature.share

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
import com.mwbm.clearlist.core.data.inbox.InboxShareInput
import com.mwbm.clearlist.core.data.inbox.InboxSidecar
import com.mwbm.clearlist.core.data.inbox.InboxSidecarReader
import com.mwbm.clearlist.core.data.inbox.InboxSmartFiling
import com.mwbm.clearlist.core.data.inbox.InboxUploadTrigger
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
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
 * The share target with smart filing on or off (iOS `ShareViewController.viewDidLoad` and `SmartInboxShareModel`): on, everything shared
 * is saved to the signed-in account's outbox, the upload is asked for, and the sheet finishes with no prompt; off, or signed out, it
 * takes none of it, and an image only gets the notice.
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

    private fun auth(signedIn: Boolean) =
        AuthClient(
            SupabaseConfig("https://example.invalid", "anon"),
            HttpTransport { _, _ -> HttpResponse(500, "") },
            InMemorySessionStore(if (signedIn) SupabaseSession("jwt", "r", 4_102_444_800, "ALICE-ID") else null),
            background,
        )

    private class Rig(
        val outbox: InboxOutbox,
        val settings: InMemoryAppSettings,
        val kicks: IntArray,
        val model: InboxShareViewModel,
        val scope: String,
    )

    private fun rig(
        smartFiling: Boolean,
        signedIn: Boolean = true,
    ): Rig {
        val outbox = InboxOutbox(Files.createTempDirectory("inbox-share-vm").toFile().also { roots.add(it) })
        val settings = InMemoryAppSettings()
        runBlocking { InboxSmartFiling.setEnabled(settings, smartFiling) }
        val kicks = IntArray(1)
        val auth = auth(signedIn)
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
            )
        model.confirmationTime = 20.milliseconds
        return Rig(outbox, settings, kicks, model, auth.accountScope)
    }

    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2)

    private fun screenshot() = InboxShareInput.Stream("Screenshot", "image/png") { ByteArrayInputStream(png) }

    private fun settle(model: InboxShareViewModel) =
        runBlocking {
            withTimeout(10_000) {
                model.state.first {
                    it.phase !=
                        InboxSharePhase.SAVING
                }
            }
        }

    @Test
    fun `smart filing on saves everything to the outbox, asks for the upload and finishes with no prompt`() {
        val rig = rig(smartFiling = true)
        assertTrue(rig.model.takesShare())
        rig.model.start(listOf(screenshot(), InboxShareInput.Text("https://example.com/a", "A page")))
        val done = runBlocking { withTimeout(10_000) { rig.model.state.first { it.finished } } }
        assertEquals(InboxSharePhase.SAVED, done.phase)
        assertEquals(2, done.savedCount)
        assertEquals(2, rig.outbox.items(rig.scope).size)
        assertEquals(1, rig.kicks[0])
    }

    @Test
    fun `a share with a problem stays until Done and still asks for the upload`() {
        val rig = rig(smartFiling = true)
        rig.model.start(listOf(screenshot(), InboxShareInput.Stream("clip.mp4", "video/mp4") { ByteArrayInputStream(byteArrayOf(1)) }))
        val state = settle(rig.model)
        assertEquals(InboxSharePhase.SAVED_WITH_PROBLEMS, state.phase)
        assertEquals(1, state.report?.unsupported)
        assertFalse(state.finished)
        assertEquals(1, rig.kicks[0])
    }

    @Test
    fun `nothing saved says why, in order too large then unsupported then generic`() {
        val unsupported = rig(smartFiling = true)
        unsupported.model.start(listOf(InboxShareInput.Stream("a.gif", "image/gif") { ByteArrayInputStream(byteArrayOf(1)) }))
        assertEquals(InboxShareFailure.UNSUPPORTED, settle(unsupported.model).failure)
        assertEquals(0, unsupported.kicks[0])

        val failed = rig(smartFiling = true)
        failed.model.start(listOf(InboxShareInput.Stream("a.png", "image/png") { null }))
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
        // Starting afterwards does nothing: the notice stands.
        rig.model.start(listOf(screenshot()))
        assertEquals(InboxSharePhase.OFF, rig.model.state.value.phase)
        assertTrue(rig.outbox.items(rig.scope).isEmpty())
    }

    @Test
    fun `a share is saved once however often the activity restarts`() {
        val rig = rig(smartFiling = true)
        val inputs = listOf(screenshot())
        rig.model.start(inputs)
        rig.model.start(inputs)
        runBlocking { withTimeout(10_000) { rig.model.state.first { it.finished } } }
        assertEquals(1, rig.outbox.items(rig.scope).size)
        assertEquals(1, rig.kicks[0])
    }
}
