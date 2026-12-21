package com.mwbm.clearlist

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.inbox.InboxOutbox
import com.mwbm.clearlist.core.data.inbox.InboxOutboxItem
import com.mwbm.clearlist.core.data.inbox.InboxSmartFiling
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.platform.InboxUploadScheduler
import com.mwbm.clearlist.feature.share.ShareActivity
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.time.Duration
import javax.inject.Inject
import javax.inject.Provider

/**
 * The share target with the Smart Inbox (A-02) on the app's Hilt graph: with smart filing on, opening the share
 * writes nothing until Save; Save writes the signed-in account's outbox once. Cancel, Back and dismiss write
 * nothing. With smart filing off an image gets one notice and nothing is saved. Text, links and a PDF with it
 * off are `ShareFlowTest`'s, unchanged.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(AndroidJUnit4::class)
class ShareInboxFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    /** Closes the Activity once the Compose test has ended. */
    @get:Rule(order = 1)
    val activity =
        object : ExternalResource() {
            override fun after() {
                scenario?.close()
            }
        }

    @get:Rule(order = 2)
    val compose = createEmptyComposeRule()

    @Inject lateinit var sessions: SessionStore

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var outbox: InboxOutbox

    // Read through a provider: made at injection, the auth client would be made before the session is saved.
    @Inject lateinit var auth: Provider<AuthClient>

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var scenario: ActivityScenario<ShareActivity>? = null
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3)

    @Before
    fun setUp() {
        hilt.inject()
        WorkManagerTestInitHelper.initializeTestWorkManager(context)
        sessions.saveState(PersistedAuthState(SupabaseSession("a", "ra", 4_102_444_800, ACCOUNT.uppercase())))
    }

    private fun smartFiling(on: Boolean) {
        runBlocking { InboxSmartFiling.setEnabled(settings, on) }
        assertEquals(on, InboxSmartFiling.isEnabled(settings))
        assertTrue("signed in", auth.get().isAuthenticated)
    }

    /**
     * Waits in real time, for the outbox is written on another thread: the looper only runs what is due (moving its clock on would
     * run the capture's 15-second timeout before the thread had finished).
     */
    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(10_000) {
            MainLooper.idle()
            Thread.sleep(5)
            condition()
        }

    /** Once the capture is done the clock may move on: the sheet's frames run, and its effect finishes the activity. */
    private fun waitClosed() =
        compose.waitUntil(10_000) {
            MainLooper.idleFor(Duration.ofMillis(20))
            Thread.sleep(5)
            closing()
        }

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun closing(): Boolean {
        val current = scenario ?: return false
        if (current.state == Lifecycle.State.DESTROYED) return true
        var finishing = false
        current.onActivity { finishing = it.isFinishing }
        return finishing
    }

    private fun send(
        type: String,
        configure: Intent.() -> Unit,
    ): Intent = Intent(Intent.ACTION_SEND).setType(type).setComponent(ComponentName(context, ShareActivity::class.java)).also(configure)

    private fun screenshot(): Uri =
        Uri.parse("content://media/external/images/media/42").also {
            shadowOf(context.contentResolver).registerInputStream(it, ByteArrayInputStream(png))
        }

    private fun queuedUpload(): Int =
        WorkManager
            .getInstance(context)
            .getWorkInfosForUniqueWork(InboxUploadScheduler.WORK_NAME)
            .get()
            .size

    private fun assertNothingWritten() {
        assertTrue(outbox.items(auth.get().accountScope).isEmpty())
        assertEquals(0, queuedUpload())
    }

    @Test
    fun `smart filing on opening ShareActivity writes nothing until Save`() {
        smartFiling(true)
        val uri = screenshot()
        scenario = ActivityScenario.launch(send("image/png") { putExtra(Intent.EXTRA_STREAM, uri) })
        waitFor { shown("inbox-share-confirm") }
        assertTrue(shows("Save to Smart Inbox"))
        assertTrue(shows("Save"))
        assertTrue(shows("Cancel"))
        assertFalse(shown("share-add"))
        assertFalse(shown("inbox-share-saved"))
        assertNothingWritten()
    }

    @Test
    fun `smart filing on Save writes a screenshot to the outbox once and finishes`() {
        smartFiling(true)
        val uri = screenshot()
        scenario = ActivityScenario.launch(send("image/png") { putExtra(Intent.EXTRA_STREAM, uri) })
        waitFor { shown("inbox-share-confirm") }
        assertNothingWritten()
        compose.onNodeWithTag("inbox-share-confirm").performClick()
        if (shown("inbox-share-confirm")) compose.onNodeWithTag("inbox-share-confirm").performClick()
        waitFor { shown("inbox-share-saved") }
        assertTrue(shows("Saved on Device"))
        assertFalse(shown("share-add"))
        assertFalse(shown("inbox-share-done"))
        waitClosed()
        val items = outbox.items(auth.get().accountScope)
        assertEquals(1, items.size)
        assertEquals(InboxOutboxItem.Kind.FILE, items.single().kind)
        assertEquals("image/png", items.single().mimeType)
        assertEquals(png.size.toLong(), items.single().byteCount)
        assertEquals("android_share", items.single().channel)
        assertEquals(1, queuedUpload())
    }

    @Test
    fun `smart filing on Save writes shared text without the item form`() {
        smartFiling(true)
        scenario = ActivityScenario.launch(send("text/plain") { putExtra(Intent.EXTRA_TEXT, "https://example.com/a") })
        waitFor { shown("inbox-share-confirm") }
        assertNothingWritten()
        compose.onNodeWithTag("inbox-share-confirm").performClick()
        waitFor { shown("inbox-share-saved") }
        assertFalse(shown("share-add"))
        waitClosed()
        val item = outbox.items(auth.get().accountScope).single()
        assertEquals(InboxOutboxItem.Kind.URL, item.kind)
        assertEquals("https://example.com/a", item.url)
    }

    @Test
    fun `Cancel writes nothing and queues no upload`() {
        smartFiling(true)
        val uri = screenshot()
        scenario = ActivityScenario.launch(send("image/png") { putExtra(Intent.EXTRA_STREAM, uri) })
        waitFor { shown("inbox-share-cancel") }
        compose.onNodeWithTag("inbox-share-cancel").performClick()
        waitClosed()
        assertNothingWritten()
    }

    @Test
    fun `Back writes nothing and queues no upload`() {
        smartFiling(true)
        val uri = screenshot()
        scenario = ActivityScenario.launch(send("image/png") { putExtra(Intent.EXTRA_STREAM, uri) })
        waitFor { shown("inbox-share-confirm") }
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitClosed()
        assertNothingWritten()
    }

    @Test
    fun `dismissing ShareActivity writes nothing and queues no upload`() {
        smartFiling(true)
        val uri = screenshot()
        scenario = ActivityScenario.launch(send("image/png") { putExtra(Intent.EXTRA_STREAM, uri) })
        waitFor { shown("inbox-share-confirm") }
        scenario!!.onActivity { it.finish() }
        waitClosed()
        assertNothingWritten()
    }

    @Test
    fun `smart filing on holds an ACTION_SEND_MULTIPLE share until Save`() {
        smartFiling(true)
        val one = screenshot()
        val two =
            Uri.parse("content://media/external/images/media/43").also {
                shadowOf(context.contentResolver).registerInputStream(it, ByteArrayInputStream(png))
            }
        scenario =
            ActivityScenario.launch(
                Intent(Intent.ACTION_SEND_MULTIPLE)
                    .setType("image/*")
                    .setComponent(ComponentName(context, ShareActivity::class.java))
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(one, two)),
            )
        waitFor { shown("inbox-share-confirm") }
        assertTrue(shows("2 items"))
        assertNothingWritten()
        compose.onNodeWithTag("inbox-share-confirm").performClick()
        waitFor { shown("inbox-share-saved") }
        waitClosed()
        assertEquals(2, outbox.items(auth.get().accountScope).size)
        assertEquals(1, queuedUpload())
    }

    @Test
    fun `smart filing off gives an image one notice and saves nothing`() {
        smartFiling(false)
        val uri = screenshot()
        scenario = ActivityScenario.launch(send("image/png") { putExtra(Intent.EXTRA_STREAM, uri) })
        waitFor { shown("inbox-share-done") }
        assertTrue(shows("Smart Filing Is Off"))
        assertTrue(shows("Turn it on in ClearList Settings to save images and screenshots."))
        assertFalse(shown("share-add"))
        assertFalse(shown("inbox-share-confirm"))
        assertTrue(outbox.items(auth.get().accountScope).isEmpty())
        compose.onNodeWithTag("inbox-share-done").performClick()
        waitClosed()
        assertTrue(outbox.items(auth.get().accountScope).isEmpty())
        assertTrue(
            WorkManager
                .getInstance(context)
                .getWorkInfosForUniqueWork(InboxUploadScheduler.WORK_NAME)
                .get()
                .isEmpty(),
        )
    }

    @Test
    fun `smart filing off leaves shared text on today's form`() {
        smartFiling(false)
        scenario = ActivityScenario.launch(send("text/plain") { putExtra(Intent.EXTRA_TEXT, "Milk, Eggs") })
        waitFor { shown("share-add") }
        assertTrue(shows("Add to ClearList"))
        assertFalse(shown("inbox-share-status"))
        assertTrue(outbox.items(auth.get().accountScope).isEmpty())
    }

    private companion object {
        const val ACCOUNT = "0b9b2f3a-1111-4222-8333-444455556666"
    }
}
