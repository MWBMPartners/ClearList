package com.mwbm.clearlist

import android.Manifest
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.speech.SpeechRecognizer
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSpeechRecognizer
import java.time.Duration
import javax.inject.Inject

/**
 * Voice input on the app's Hilt graph (M12l), with Android's own `SpeechRecognizer` (Robolectric's): with the
 * microphone allowed, Groceries' mic records on the on-device recogniser, what it hears so far fills the add bar, and
 * when it finishes each item it split off is on the list, with "Added 3 items"; the mic tip is gone for good.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class VoiceInputFlowTest {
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

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var lists: ClearListDao

    @Inject lateinit var store: ListStore

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun inject() {
        hilt.inject()
        shadowOf(context).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ShadowSpeechRecognizer.setIsOnDeviceRecognitionAvailable(true)
    }

    @After
    fun reset() {
        ShadowSpeechRecognizer.reset()
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(10_000) {
            MainLooper.idleFor(Duration.ofMillis(50))
            condition()
        }

    private fun tagShows(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun described(label: String) = compose.onAllNodesWithContentDescription(label).fetchSemanticsNodes().isNotEmpty()

    private fun results(text: String) = Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }

    @Test
    fun `the mic records, fills the bar with what it hears, and adds each item it splits off`() {
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
        val groceries = runBlocking { lists.allLists() }.single().toDomain()
        // The tip shows from a list's first item on (an empty list's own message points at the add bar).
        runBlocking { store.edit(groceries.key) { saveItem(ListItem(name = "Bread")) } }
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=${groceries.id}"))) }
        waitFor { tagShows("add-item") }
        // The list's first opening counts towards the tip.
        waitFor { shows("Tip: Tap Microphone to add multiple items at once") }

        compose.onNodeWithContentDescription("Add items by voice").performClick()
        waitFor { ShadowSpeechRecognizer.getLatestSpeechRecognizer() != null && described("Stop voice input") }
        val recognizer = shadowOf(ShadowSpeechRecognizer.getLatestSpeechRecognizer())
        MainLooper.idle()
        recognizer.triggerOnReadyForSpeech(Bundle())
        // The view model writes it from a coroutine when the session starts, so it lands a moment after the mic reports ready.
        waitFor { settings[AppSetting.TIP_SHOWN_COUNT] == 6 }
        assertEquals(6, settings[AppSetting.TIP_SHOWN_COUNT])

        recognizer.triggerOnPartialResults(results("pasta and"))
        waitFor { shows("pasta and") }
        recognizer.triggerOnResults(results("pasta and pesto, parmesan"))
        // Added one after another, so each has its own wait (a loaded machine's Room writes are slow).
        for (name in listOf("pasta", "pesto", "parmesan")) waitFor { runBlocking { store.items(groceries.key) }.any { it.name == name } }
        waitFor { shows("Added 3 items") }
        // Robolectric's window is short: parmesan's aisle and the seasonal chips can push the others below it, where the
        // list hasn't drawn them, so it scrolls to each row first.
        for (name in listOf("pasta", "pesto", "parmesan")) {
            compose
                .onNode(hasScrollToNodeAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))
                .performScrollToNode(hasTestTag("item-toggle-$name"))
            waitFor { tagShows("item-toggle-$name") }
        }
        assertTrue("the bar is empty again", !shows("pasta and pesto, parmesan"))
        assertTrue(described("Add items by voice"))
        assertTrue(!shows("Tip: Tap Microphone to add multiple items at once"))
        val names = runBlocking { store.items(groceries.key) }.map { it.name }
        assertTrue(names.containsAll(listOf("pasta", "pesto", "parmesan")))
    }
}
