package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.ClearlistTokens
import com.mwbm.clearlist.core.featureslogic.FlipClockFace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant

/** The flip clock's contrast rule and its one spoken node (iOS review points 5 and 7). */
@RunWith(AndroidJUnit4::class)
class FlipClockTest {
    @get:Rule
    val compose = createComposeRule()

    private val now = Instant.parse("2026-11-07T10:00:00Z")

    @Test
    fun `amber digits are darkened to 3 to 1 on a white card, and a dark accent is left alone`() {
        val amber = Color(0xFFFFCC00)
        assertTrue(FlipClockInk.contrast(amber, Color.White) < 3.0)
        assertTrue(FlipClockInk.contrast(FlipClockInk.legible(amber, Color.White), Color.White) >= 3.0)
        val navy = Color(0xFF0A2A66)
        assertEquals(navy, FlipClockInk.legible(navy, Color.White))
    }

    @Test
    fun `digits reach 3 to 1 on the card in every style, light and dark, for a spread of list colours`() {
        for (style in ClearlistStyle.entries) {
            for (dark in listOf(false, true)) {
                val tokens = ClearlistTokens.of(style, dark)
                for (hex in listOf("#FFCC00", "#FF9500", "#34C759", "#007AFF", "#5856D6", "#FF2D55", "#FFFFFF", "#000000", "#C7C7CC")) {
                    val ink = FlipClockInk.legible(tokens.listBaseColor(hex), tokens.colors.surface)
                    val ratio = FlipClockInk.contrast(ink, tokens.colors.surface)
                    assertTrue("$style dark=$dark $hex: $ratio", ratio >= 3.0)
                    val bottom = FlipClockInk.contrast(ink, FlipClockInk.bottomHalf(tokens.colors.surface))
                    assertTrue("$style dark=$dark $hex on the bottom half: $bottom", bottom >= 3.0)
                }
            }
        }
    }

    @Test
    fun `amber on white also reaches 3 to 1 on the 7 percent darker bottom half, where the surface-only check left it at about 2_6`() {
        val amber = Color(0xFFFFCC00)
        // The old rule: darkened until 3:1 against the card alone.
        var old = amber
        var step = 1
        while (FlipClockInk.contrast(old, Color.White) < 3.0) {
            old =
                androidx.compose.ui.graphics
                    .lerp(amber, Color.Black, 0.02f * step++)
        }
        assertTrue(FlipClockInk.contrast(old, FlipClockInk.bottomHalf(Color.White)) < 3.0)
        val ink = FlipClockInk.legible(amber, Color.White)
        assertTrue(FlipClockInk.contrast(ink, FlipClockInk.bottomHalf(Color.White)) >= 3.0)
        assertTrue(FlipClockInk.contrast(ink, Color.White) >= 3.0)
    }

    @Test
    fun `a pale accent on a dark card is lightened, not darkened`() {
        val ink = FlipClockInk.legible(Color(0xFF1A1A66), Color.Black)
        assertTrue(FlipClockInk.contrast(ink, Color.Black) >= 3.0)
    }

    @Test
    fun `the clock is one node reading the units spelled out, tagged event-countdown`() {
        compose.setContent {
            ClearlistTheme(ClearlistStyle.NATIVE, darkMode = false) {
                FlipClock(FlipClockFace.of(now.plusSeconds(5 * 3_600L + 12 * 60 + 3), now)!!, Color.Red, 0.0, reduceMotion = false)
            }
        }
        compose.onNodeWithTag("event-countdown").assertContentDescriptionEquals("Countdown: 5 hours, 12 minutes, 3 seconds")
    }

    @Test
    fun `one hour reads in the singular, days appear a day out`() {
        compose.setContent {
            ClearlistTheme(ClearlistStyle.NATIVE, darkMode = false) {
                FlipClock(FlipClockFace.of(now.plusSeconds(86_400L + 3_600 + 60), now)!!, Color.Red, 0.0, reduceMotion = false)
            }
        }
        compose.onNodeWithTag("event-countdown").assertContentDescriptionEquals("Countdown: 1 day, 1 hour, 1 minute")
    }

    @Test
    fun `the pill carries the same tag`() {
        compose.setContent { ClearlistTheme(ClearlistStyle.NATIVE, darkMode = false) { CountdownPill("05:12:03", Color.Red) } }
        compose.onNodeWithTag("event-countdown").assertContentDescriptionEquals("Countdown: 05:12:03")
    }

    @Test
    fun `the rain chance reaches 4_5 to 1 against a chip's fill on every background, light and dark`() {
        // System blue on a 10% list-colour fill was about 4:1: that is why it is darkened (or lifted).
        val blue =
            com.mwbm.clearlist.core.designsystem.SystemColors
                .of(false)
                .blue
        val old = Color.Black.copy(alpha = 0.10f).compositeOver(Color.White)
        assertTrue(FlipClockInk.contrast(blue, old) < RainInk.MINIMUM_CONTRAST)
        for (dark in listOf(false, true)) {
            val ink = RainInk.color(dark)
            for (background in RainInk.backgrounds(dark)) {
                for (hex in listOf("#FFCC00", "#FF9500", "#34C759", "#5856D6", "#007AFF", "#FF2D55", "#FFFFFF", "#000000")) {
                    val accent = Color(android.graphics.Color.parseColor(hex))
                    val fill = accent.copy(alpha = 0.10f).compositeOver(background)
                    val ratio = FlipClockInk.contrast(ink, fill)
                    assertTrue("$hex on $background dark=$dark: $ratio", ratio >= RainInk.MINIMUM_CONTRAST)
                }
            }
        }
    }
}
