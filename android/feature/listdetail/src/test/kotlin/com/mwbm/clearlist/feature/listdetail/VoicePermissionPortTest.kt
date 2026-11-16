package com.mwbm.clearlist.feature.listdetail

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.testing.screenshot.MainLooper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * Port of iOS `VoiceInputPermissionTests.aScreenClosedDuringThePromptNeverOpensTheMicrophone`
 * (PermissionDeniedTests.swift:90-103, TB9) on the add bar. iOS's `VoiceInputService.start()` checks for cancellation
 * after its prompts; Android's screen asks Android ([com.mwbm.clearlist.core.platform.rememberMicrophoneAccess]), whose
 * answer reaches only a screen still showing. [dictations] counts the mic reaching the view model (iOS `start()`
 * getting past its prompts to `startRecording`). The refusals are VoiceScreenTest's; Android has no speech-recognition
 * permission. On Android 15's Robolectric, whose permission request waits for the test's answer.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "w402dp-h874dp", sdk = [35])
class VoicePermissionPortTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var dictations = 0
    private val actions = ListDetailActions(onVoiceInput = { dictations++ })
    private var showing by mutableStateOf(true)

    private fun show() {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalNow provides { Gallery.NOW }, LocalSheetWindow provides inPlaceSheetWindow()) {
                    if (showing) {
                        ListDetailScreen(
                            Gallery.state(Gallery.groceries, Gallery.groceryItems),
                            actions,
                            panel = Gallery.panel(Gallery.groceries, Gallery.groceryItems),
                        )
                    }
                }
            }
        }
    }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** The screen goes while Android's prompt is up, and the person then allows the microphone. */
    @Test
    fun `a screen closed during the prompt never opens the microphone`() {
        show()
        compose.onNodeWithContentDescription("Add items by voice").performClick()
        MainLooper.idle()
        val request = checkNotNull(shadowOf(compose.activity).lastRequestedPermission) { "the prompt is up" }
        assertEquals(listOf(Manifest.permission.RECORD_AUDIO), request.requestedPermissions.toList())

        showing = false
        compose.waitForIdle()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        compose.runOnUiThread {
            @Suppress("DEPRECATION")
            compose.activity.onRequestPermissionsResult(
                request.requestCode,
                request.requestedPermissions,
                intArrayOf(PackageManager.PERMISSION_GRANTED),
            )
        }
        MainLooper.idle()
        compose.waitForIdle()

        assertEquals(0, dictations)
        assertTrue(!shows("Microphone Access Required"))
    }
}
