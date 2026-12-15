package com.mwbm.clearlist

import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.BookingInboxStore
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import javax.inject.Inject

/**
 * The shared booking's route into the app (M9b design §1.12, Android; iOS `ContentView.presentBookingImports`): the share target
 * leaves a booking in the inbox and starts the app with its id, and the app also looks in the inbox when it starts. Its Import
 * Booking screen comes up over the tabs; Discard removes it, Keep for Later leaves it, and another account's isn't shown.
 * Nothing here reads a booking: no test reaches parse-receipt.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(AndroidJUnit4::class)
class BookingImportFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val activity =
        object : ExternalResource() {
            override fun after() {
                scenario?.close()
            }
        }

    @get:Rule(order = 2)
    val compose = createEmptyComposeRule()

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var inbox: BookingInboxStore

    @Inject lateinit var auth: AuthClient

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var scenario: ActivityScenario<MainActivity>? = null
    private val text = "Booking confirmation for The Zetter Townhouse, London. Check-in 15:00, check-out 11:00. Ref ZT4821."

    @Before
    fun setUp() {
        hilt.inject()
        runBlocking {
            settings.set(AppSetting.SKIPPED_AUTH, true)
            settings.set(AppSetting.COLOR_SCHEME, AppColorScheme.LIGHT)
        }
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            MainLooper.idle()
            condition()
        }

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun launch(extra: String? = null) {
        val intent = Intent(context, MainActivity::class.java)
        extra?.let { intent.putExtra(BookingInboxStore.EXTRA_ID, it) }
        scenario = ActivityScenario.launch(intent)
    }

    @Test
    fun `the share target's launch opens the shared booking's import screen with its text`() {
        val entry = checkNotNull(inbox.enqueue(text, null, null, auth.accountScope))
        launch(entry.id)
        waitFor { shown("booking-import") }
        compose.onNodeWithTag("booking-text").assertExists()
        compose.onNodeWithText("Import Booking").assertExists()
        // Signed out here (local use): nothing can be read.
        waitFor { shown("booking-signed-out") }
    }

    @Test
    fun `a booking waiting in the inbox when the app starts is shown, and a stranger's is not`() {
        inbox.enqueue(text, null, null, "someone-else")
        launch()
        repeat(10) { MainLooper.idle() }
        assertTrue(compose.onAllNodesWithTag("booking-import").fetchSemanticsNodes().isEmpty())
        scenario?.close()
        val mine = checkNotNull(inbox.enqueue(text, null, null, auth.accountScope))
        launch()
        waitFor { shown("booking-import") }
        assertNotNull(inbox.entry(mine.id, auth.accountScope))
    }

    @Test
    fun `discarding a shared booking removes it from the inbox`() {
        val entry = checkNotNull(inbox.enqueue(text, null, null, auth.accountScope))
        launch(entry.id)
        waitFor { shown("booking-import") }
        compose.onNodeWithTag("booking-cancel").performClick()
        compose.onNodeWithText("Discard the Shared Booking?").assertExists()
        compose.onNodeWithText("Discard").performClick()
        waitFor { !shown("booking-import") }
        assertNull(inbox.entry(entry.id, auth.accountScope))
    }

    @Test
    fun `keeping a shared booking for later closes the screen and leaves it in the inbox`() {
        val entry = checkNotNull(inbox.enqueue(text, null, null, auth.accountScope))
        launch(entry.id)
        waitFor { shown("booking-import") }
        compose.onNodeWithTag("booking-cancel").performClick()
        compose.onNodeWithText("Keep for Later").performClick()
        waitFor { !shown("booking-import") }
        assertEquals(entry.id, inbox.entry(entry.id, auth.accountScope)?.id)
        assertTrue(compose.onAllNodesWithText("Discard the Shared Booking?").fetchSemanticsNodes().isEmpty())
    }
}
