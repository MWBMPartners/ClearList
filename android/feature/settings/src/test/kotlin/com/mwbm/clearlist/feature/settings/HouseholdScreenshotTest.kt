package com.mwbm.clearlist.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.featureslogic.HouseholdMemberForm
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings ▸ Household in each style, light and dark, beside docs/ios-reference/household/
 * (tools/ios_gallery_household.patch, tools/capture_ios_components.sh): You, Sam and Jo (household), only You
 * (household-you), Add Member as it opens (household-add) and with "Grandma", 👵 and Violet chosen
 * (household-add-chosen), and Delete's question about Sam (household-delete). Written to
 * src/test/screenshots/household/; `check` compares them pixel for pixel. A sheet over Settings rests where Settings
 * does (iOS 26 sets the second sheet 11 points lower and Settings back behind it).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = IPHONE_QUALIFIERS)
class HouseholdScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val mode get() = if (dark) "dark" else "light"

    private fun path(name: String) = "src/test/screenshots/household/$name-${style.raw}-$mode.png"

    private fun capture(
        name: String,
        content: @Composable () -> Unit,
    ) {
        compose.showSettings(style, dark, content)
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.captureRoot(path(name))
    }

    @Composable
    private fun members(
        state: HouseholdState = HouseholdSamples.STATE,
        deleting: HouseholdMember? = null,
    ) = HouseholdFrame(style, dark) { onBack -> HouseholdPage(state, HouseholdActions(), onBack, initialDeleting = deleting) }

    @Test
    fun household() = capture("household") { members() }

    @Test
    fun onlyYou() = capture("household-you") { members(HouseholdSamples.ONLY_YOU) }

    @Test
    fun add() = capture("household-add") { OverSettings({ members() }) { AddHouseholdMemberSheet({ true }, {}) } }

    @Test
    fun addChosen() = capture("household-add-chosen") { OverSettings({ members() }) { AddHouseholdMemberSheet({ true }, {}, CHOSEN) } }

    /** "Delete "Sam"?" over the members: Material's alert, a window of its own. */
    @Test
    fun delete() {
        compose.showSettings(style, dark) { members(deleting = HouseholdSamples.SAM) }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.captureScreen(path("household-delete"))
    }

    companion object {
        /** tools/ios_gallery_household.patch's `household-add-chosen`. */
        val CHOSEN: HouseholdMemberForm = HouseholdMemberForm(name = "Grandma", emoji = "👵", colorHex = "#AF52DE")

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}
