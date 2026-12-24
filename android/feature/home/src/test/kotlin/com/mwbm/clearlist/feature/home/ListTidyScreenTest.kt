package com.mwbm.clearlist.feature.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.ListFilter
import com.mwbm.clearlist.core.featureslogic.ListTidy
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.util.TimeZone
import java.util.UUID

/**
 * Lists keeping itself tidy (docs/groups/DESIGN.md D49) in each style: light, dark, right to left and at the largest
 * text (src/test/screenshots/list-tidy/lists-<style>-<mode>.png), and what a tap on each part asks for.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = HOME_QUALIFIERS)
class ListTidyScreenTest(
    private val style: ClearlistStyle,
) {
    @get:Rule
    val compose = createComposeRule()

    private val zone = TimeZone.getDefault()

    @Before
    fun london() = TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))

    @After
    fun restore() = TimeZone.setDefault(zone)

    private fun list(
        n: Int,
        name: String,
        type: ListType,
        daysOld: Long = 1,
    ): ClearList {
        val at = HomeSamples.now - Duration.ofDays(daysOld)
        return ClearList(id = UUID(7, n.toLong()), name = name, listType = type, createdAt = at, updatedAt = at)
    }

    private val lists =
        listOf(
            list(1, "Japan packing", ListType.PACKING),
            list(2, "Japan presents", ListType.GIFT),
            list(3, "Japan things to do", ListType.TODO),
            list(4, "Weekly shop", ListType.GROCERY),
            list(5, "Chores", ListType.TODO),
            list(6, "Films", ListType.GENERAL, daysOld = 40),
            list(7, "Books", ListType.GENERAL, daysOld = 50),
            list(8, "Garden", ListType.GENERAL, daysOld = 60),
        )

    private fun state(filter: ListFilter = ListFilter.ALL): HomeState {
        val seed = HomeSamples.seed()
        return HomeSamples.state(seed = seed.copy(lists = lists, items = emptyMap())).copy(filter = filter)
    }

    private fun show(
        state: HomeState,
        actions: HomeActions = HomeActions(),
        dark: Boolean = false,
        direction: LayoutDirection = LayoutDirection.Ltr,
        fontScale: Float = 1f,
    ) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                CompositionLocalProvider(
                    LocalLayoutDirection provides direction,
                    LocalDensity provides Density(LocalDensity.current.density, fontScale),
                ) { HomeFrame(state, actions) }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
    }

    private fun shoot(
        mode: String,
        dark: Boolean = false,
        direction: LayoutDirection = LayoutDirection.Ltr,
        fontScale: Float = 1f,
    ) {
        show(state(), dark = dark, direction = direction, fontScale = fontScale)
        compose.captureRoot("src/test/screenshots/list-tidy/lists-${style.raw}-$mode.png")
    }

    @Test
    fun light() = shoot("light")

    @Test
    fun dark() = shoot("dark", dark = true)

    @Test
    fun rightToLeft() = shoot("rtl", direction = LayoutDirection.Rtl)

    @Test
    fun largestText() = shoot("large", fontScale = 2f)

    @Test
    fun theChosenFilterIsSaidAndATapChoosesAnother() {
        var chosen: ListFilter? = null
        show(state(), HomeActions(onChooseFilter = { chosen = it }))
        compose.onNodeWithTag("list-filter-all").assertIsSelected().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("list-filter-todo").assertIsNotSelected().performClick()
        assertEquals(ListFilter.TODO, chosen)
    }

    @Test
    fun aFilterShowsOnlyItsKind() {
        show(state(ListFilter.TODO))
        compose.onNodeWithTag(listTag("Chores")).assertExists()
        compose.onNodeWithTag(listTag("Weekly shop")).assertDoesNotExist()
    }

    @Test
    fun listsNotUsedLatelyOpenInPlace() {
        // The old ones are the only ones with no kind, so nothing else is on the page.
        show(state(ListFilter.OTHER))
        compose.onNodeWithTag(listTag("Films")).assertDoesNotExist()
        compose.onNodeWithText("Not Used Lately (3)").assertExists()
        compose.onNodeWithTag("lists-quiet").performClick()
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNodeWithTag(listTag("Films")).assertExists()
    }

    @Test
    fun aSuggestedFolderIsMadeOrTurnedDownWithATap() {
        val asked = mutableListOf<String>()

        fun said(what: String): (ListTidy.Suggestion) -> Unit = { asked += "$what ${it.name} ${it.lists.size}" }
        show(state(), HomeActions(onAcceptSuggestion = said("make"), onDismissSuggestion = said("no")))
        compose.onNodeWithText("Put 3 lists in a “Japan” folder?").assertExists()
        compose.onNodeWithTag("folder-suggestion-accept").assertHeightIsAtLeast(48.dp).performClick()
        compose.onNodeWithTag("folder-suggestion-dismiss").performClick()
        assertEquals(listOf("make Japan 3", "no Japan 3"), asked)
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf(it) }
    }
}
