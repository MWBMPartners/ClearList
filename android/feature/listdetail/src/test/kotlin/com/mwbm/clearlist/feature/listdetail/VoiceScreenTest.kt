package com.mwbm.clearlist.feature.listdetail

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.AnnotatedString
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.testing.screenshot.MainLooper
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The add bar's voice input on the screen, under touch and TalkBack (iOS ViewsListDetailView.swift:572-583,
 * :1164-1172, :1209-1222, :2197-2351): the first tap asks Android for the microphone; refused, iOS's "Microphone
 * Access Required" with Open Settings (the app's page) and Cancel; allowed, the mic records; while it records the bar
 * shows what's heard and the mic reads "Stop voice input" and stops without asking; once the items are added the bar
 * empties; "Added N items"; and the tip, hidden while the bar is focused. On Android 15's Robolectric, whose permission
 * request waits for the test's answer (16 and later answer at once from their own permission check).
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp", sdk = [35])
class VoiceScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var dictations = 0
    private val actions = ListDetailActions(onVoiceInput = { dictations++ })
    private var panel by mutableStateOf(Gallery.panel(Gallery.groceries, Gallery.groceryItems))
    private val voice = MutableSharedFlow<VoiceEvent>(extraBufferCapacity = 4)

    private fun show(state: ListDetailState = Gallery.state(Gallery.groceries, Gallery.groceryItems)) {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }, LocalSheetWindow provides inPlaceSheetWindow()) {
                    ListDetailScreen(state, actions, panel = panel, voice = voice)
                }
            }
        }
    }

    private val mic get() = compose.onNodeWithContentDescription("Add items by voice")

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun hasEditableText(text: String) = SemanticsMatcher.expectValue(SemanticsProperties.EditableText, AnnotatedString(text))

    /** Android's answer to the permission prompt the screen just showed. */
    private fun answer(granted: Boolean) {
        val request = checkNotNull(shadowOf(compose.activity).lastRequestedPermission)
        if (granted) shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        compose.runOnUiThread {
            @Suppress("DEPRECATION")
            compose.activity.onRequestPermissionsResult(
                request.requestCode,
                request.requestedPermissions,
                intArrayOf(if (granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED),
            )
        }
        MainLooper.idle()
        compose.waitForIdle()
    }

    @Test
    fun `the first tap asks for the microphone, and refused it's iOS's alert with Open Settings and Cancel`() {
        show()
        mic.performClick()
        MainLooper.idle()
        val request = shadowOf(compose.activity).lastRequestedPermission
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), request.requestedPermissions.toList())
        assertEquals(0, dictations)

        answer(granted = false)
        compose.onNodeWithText("Microphone Access Required").assertIsDisplayed()
        compose.onNodeWithText("To use voice input, allow microphone access in Settings > Privacy > Microphone.").assertIsDisplayed()
        assertEquals(0, dictations)

        compose.onNodeWithText("Open Settings").performClick()
        val opened = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, opened.action)
        assertEquals(Uri.fromParts("package", app.packageName, null), opened.data)
        assertTrue(!shows("Microphone Access Required"))

        // Asked again, refused again: the alert again, and Cancel just closes it.
        mic.performClick()
        answer(granted = false)
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(!shows("Microphone Access Required"))
        val startedSince = generateSequence { shadowOf(app).nextStartedActivity }.map { it.action }.toList()
        assertTrue("Cancel opens no settings: $startedSince", Settings.ACTION_APPLICATION_DETAILS_SETTINGS !in startedSince)
        assertEquals(0, dictations)
    }

    @Test
    fun `allowed at the prompt the mic records, and allowed already it records without asking`() {
        show()
        mic.performClick()
        answer(granted = true)
        assertEquals(1, dictations)

        shadowOf(compose.activity).lastRequestedPermission.let { asked ->
            mic.performClick()
            compose.waitForIdle()
            assertTrue("not asked again", asked === shadowOf(compose.activity).lastRequestedPermission)
        }
        assertEquals(2, dictations)
    }

    @Test
    fun `while it records the bar shows what's heard, the mic stops it without asking, and added items empty the bar`() {
        show()
        panel = panel.copy(isRecording = true, transcript = "milk and")
        compose.waitForIdle()
        compose.onNodeWithTag("add-item").assert(hasEditableText("milk and"))
        panel = panel.copy(transcript = "milk and eggs")
        compose.waitForIdle()
        compose.onNodeWithTag("add-item").assert(hasEditableText("milk and eggs"))

        // TalkBack: the mic says what a tap does now; a tap stops it, with no microphone prompt.
        compose.onNodeWithContentDescription("Stop voice input").performClick()
        assertEquals(1, dictations)
        assertNull(shadowOf(compose.activity).lastRequestedPermission)

        panel = panel.copy(isRecording = false, transcript = "")
        compose.waitForIdle()
        compose.onNodeWithTag("add-item").assert(hasEditableText("milk and eggs"))
        voice.tryEmit(VoiceEvent.CLEARED)
        compose.waitForIdle()
        compose.onNodeWithTag("add-item").assert(hasEditableText(""))
        mic.assertIsDisplayed()
    }

    @Test
    fun `Added N items shows above the add bar, and a refused microphone mid-session raises the alert`() {
        show()
        panel = panel.copy(voiceAdded = VoiceAdded(3))
        compose.onNodeWithText("Added 3 items").assertIsDisplayed()
        panel = panel.copy(voiceAdded = VoiceAdded(1))
        compose.onNodeWithText("Added 1 item").assertIsDisplayed()
        panel = panel.copy(voiceAdded = null)
        compose.waitForIdle()
        assertTrue(!shows("Added 1 item"))

        voice.tryEmit(VoiceEvent.NOT_ALLOWED)
        compose.waitForIdle()
        compose.onNodeWithText("Microphone Access Required").assertIsDisplayed()
    }

    @Test
    fun `the tip shows under the add bar with the mic read by name, and goes while the bar is focused`() {
        panel = panel.copy(showsMicTip = true)
        show()
        val tip = "Tip: Tap Microphone to add multiple items at once"
        compose.onNode(hasText(tip)).assertIsDisplayed()

        compose.onNodeWithTag("add-item").performClick()
        compose.waitForIdle()
        assertTrue(compose.onAllNodes(hasText(tip)).fetchSemanticsNodes().isEmpty())

        panel = panel.copy(showsMicTip = false)
        compose.waitForIdle()
        assertTrue(compose.onAllNodes(hasText(tip)).fetchSemanticsNodes().isEmpty())
        assertNotNull(compose.onNode(hasContentDescription("Add items by voice")))
    }

    @Test
    fun `a new, empty list shows no tip yet, and its own message points at the add bar`() {
        panel = panel.copy(showsMicTip = true)
        show(Gallery.state(Gallery.groceries, emptyList()))
        compose.onNodeWithText("Tap below to start adding items").assertIsDisplayed()
        assertTrue(!shows("Tip: Tap Microphone to add multiple items at once"))
    }

    @Test
    fun `a view-only member, who can't add, sees no tip`() {
        panel = panel.copy(showsMicTip = true)
        show(Gallery.state(Gallery.viewerCopy, Gallery.viewerItems, members = Gallery.viewerMembers))
        compose.onNodeWithText("View only — ask the owner for edit access").assertIsDisplayed()
        assertTrue(!shows("Tip: Tap Microphone to add multiple items at once"))
    }
}
