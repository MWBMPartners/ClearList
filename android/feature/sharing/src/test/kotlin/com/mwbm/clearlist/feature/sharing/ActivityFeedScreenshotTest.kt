package com.mwbm.clearlist.feature.sharing

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The activity feed in each style, light and dark (src/test/screenshots/activity/<state>-<style>-<mode>.png) beside
 * the iOS references docs/ios-reference/components/activity-*-<style>-<mode>.png (tools/ios_gallery_members.patch,
 * same names): the gallery's feed (`activity`) and none yet (`activity-empty`), at the medium detent.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class ActivityFeedScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private fun capture(
        name: String,
        entries: List<ActivityEntry>,
    ) {
        compose.showForCapture(style, dark) {
            CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
                PhoneFrame {}
                ActivityFeedSheet(entries, onDismiss = {}, now = ShareListSamples.now, zone = ShareListSamples.zone)
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onRoot().captureRoboImage("src/test/screenshots/activity/$name-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    @Test
    fun feed() = capture("activity", ActivityFeedSamples.feed)

    @Test
    fun empty() = capture("activity-empty", emptyList())

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}
