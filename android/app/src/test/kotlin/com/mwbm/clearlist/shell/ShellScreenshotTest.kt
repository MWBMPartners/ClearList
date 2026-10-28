package com.mwbm.clearlist.shell

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onRoot
import androidx.navigation.compose.rememberNavController
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The shell on the Lists tab in each style, light and dark (10 images in src/test/screenshots/shell), for review
 * beside the iOS Lists screens in docs/ios-reference/styles: an empty Home over the style's tab bar placeholder.
 * `check` compares them pixel for pixel.
 *
 * All ten come from one Activity, the style and mode changing between captures (as the app restyles in place):
 * in this module, a Compose window opened after another in the same run sometimes never draws under Robolectric.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(application = Application::class, qualifiers = "w360dp-h780dp-hdpi")
class ShellScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var style by mutableStateOf(ClearlistStyle.NATIVE)
    private var dark by mutableStateOf(false)

    @Test
    fun shell() {
        compose.setContent {
            ClearlistTheme(style = style, darkMode = dark) {
                MainShell(rememberNavController(), openListId = "", onNewList = {}, home = {
                    _,
                    tabBar,
                    ->
                    HomePlaceholder { tabBar(true) }
                })
            }
        }
        for (each in ClearlistStyle.entries) {
            for (isDark in listOf(false, true)) {
                style = each
                dark = isDark
                compose.waitForIdle()
                compose.onRoot().captureRoboImage("src/test/screenshots/shell/lists-${each.raw}-${if (isDark) "dark" else "light"}.png")
            }
        }
    }
}
