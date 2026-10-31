package com.mwbm.clearlist.screens

import android.app.Application
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.google.android.apps.common.testing.accessibility.framework.AccessibilityCheckResult.AccessibilityCheckResultType
import com.google.android.apps.common.testing.accessibility.framework.checks.SpeakableTextPresentCheck
import com.google.android.apps.common.testing.accessibility.framework.integrations.espresso.AccessibilityValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * What Google's Accessibility Test Framework checks under Robolectric (M14a). AccessibilityScreensTest runs it over
 * every main screen, but ATF 4.1 doesn't evaluate Composable content in this environment: an unlabelled button it would
 * fail on a device passes here, its checks "not run". So the screens' labels and touch targets are checked by walking
 * their semantics instead (AccessibilityScreensTest), and ATF's own run over Compose is a device check
 * (docs/ACCESSIBILITY.md). This fails once ATF starts evaluating Compose here: then its findings count.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, qualifiers = "w360dp-h780dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AccessibilityChecksTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `the framework leaves Compose content unchecked under Robolectric`() {
        var view: View? = null
        compose.setContent {
            view = LocalView.current
            Box(Modifier.size(24.dp).background(Color.Gray).clickable {})
        }
        compose.waitForIdle()
        val root = checkNotNull(view).rootView
        var results = emptyList<com.google.android.apps.common.testing.accessibility.framework.AccessibilityViewCheckResult>()
        compose.runOnUiThread { results = AccessibilityValidator().setRunChecksFromRootView(true).checkAndReturnResults(root) }
        assertEquals(emptyList<Any>(), results.filter { it.type == AccessibilityCheckResultType.ERROR }.map { it.message.toString() })
        val speakable = results.filter { it.sourceCheckClass == SpeakableTextPresentCheck::class.java }
        assertTrue(speakable.any { it.type == AccessibilityCheckResultType.NOT_RUN && "Composable content" in it.message.toString() })
    }
}
