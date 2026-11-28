package com.mwbm.clearlist.core.designsystem.component

import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.testing.screenshot.MainLooper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * A crossed-out row's fade follows Settings ▸ Accessibility ▸ High contrast text live (M2 review item 8b): before, the
 * setting was read once per row, so toggling it left the rows already on screen at the old fade.
 */
@RunWith(AndroidJUnit4::class)
class CrossOutFadeTest {
    @get:Rule
    val compose = createComposeRule()

    private val resolver = ApplicationProvider.getApplicationContext<Context>().contentResolver
    private val uri = Settings.Secure.getUriFor("high_text_contrast_enabled")

    private fun observers() = shadowOf(resolver).getContentObservers(uri).size

    /** The setting as the system writes it: SettingsProvider notifies its observers; Robolectric's store doesn't, so this does. */
    private fun setHighContrastText(on: Boolean) {
        Settings.Secure.putInt(resolver, "high_text_contrast_enabled", if (on) 1 else 0)
        resolver.notifyChange(uri, null)
        MainLooper.idle()
        compose.waitForIdle()
    }

    @Test
    fun `a crossed-out row on screen fades again when high contrast text is toggled`() {
        setHighContrastText(false)
        var alpha = 0f
        compose.setContent { alpha = CrossOutFade.alpha(isCrossedOut = true, highContrast = rememberHighContrastText()) }
        compose.waitForIdle()
        assertEquals(CrossOutFade.CROSSED_OUT, alpha, 0f)

        setHighContrastText(true)
        assertEquals(CrossOutFade.CROSSED_OUT_HIGH_CONTRAST, alpha, 0f)
        setHighContrastText(false)
        assertEquals(CrossOutFade.CROSSED_OUT, alpha, 0f)
    }

    @Test
    fun `rows share one observer, released when the last row leaves`() {
        setHighContrastText(true)
        var rows by mutableIntStateOf(3)
        val seen = mutableMapOf<Int, Boolean>()
        compose.setContent { repeat(rows) { row -> key(row) { seen[row] = rememberHighContrastText() } } }
        compose.waitForIdle()
        assertEquals(1, observers())
        assertEquals(mapOf(0 to true, 1 to true, 2 to true), seen)

        rows = 1
        compose.waitForIdle()
        assertEquals(1, observers())
        rows = 0
        compose.waitForIdle()
        assertEquals(0, observers())

        // Changed while no row read it: the next row reads the new value.
        setHighContrastText(false)
        rows = 1
        compose.waitForIdle()
        assertEquals(1, observers())
        assertFalse(seen.getValue(0))
    }

    @Test
    fun `an override wins and observes nothing`() {
        setHighContrastText(false)
        var seen = false
        compose.setContent { CompositionLocalProvider(LocalHighContrastText provides true) { seen = rememberHighContrastText() } }
        compose.waitForIdle()
        assertTrue(seen)
        assertEquals(0, observers())
    }
}
