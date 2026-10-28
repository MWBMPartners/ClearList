package com.mwbm.clearlist.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.featureslogic.StyleGallery
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListType
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.TimeZone
import java.util.UUID

/**
 * The Archive sheet over the gallery's Lists screen in each style, light and dark, at its medium detent: the
 * gallery's one archived list, Weekend away, as iOS's `-ClearlistGallery archive` opens it, so
 * src/test/screenshots/archive/archive-<style>-<mode>.png can be put beside
 * docs/ios-reference/components/archive-<style>-<mode>.png. Then the read-only view of an archived list (detail-…;
 * iOS's gallery can't open that one, so it has no reference) in each style and mode.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = HOME_QUALIFIERS)
class ArchiveScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val zone = TimeZone.getDefault()

    @Before
    fun london() = TimeZone.setDefault(TimeZone.getTimeZone(LONDON))

    @After
    fun restore() = TimeZone.setDefault(zone)

    private val mode get() = if (dark) "dark" else "light"

    @Test
    fun archive() {
        compose.showArchive(style, dark, HomeSamples.state())
        compose.onRoot().captureRoboImage("src/test/screenshots/archive/archive-${style.raw}-$mode.png")
    }

    @Test
    fun detail() {
        val state = HomeSamples.state(seed = ArchiveSamples.camping())
        val weekend =
            state.archive.entries
                .single()
                .list
        compose.showArchive(style, dark, state, opened = weekend.key, large = true)
        compose.onRoot().captureRoboImage("src/test/screenshots/archive/detail-${style.raw}-$mode.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

/**
 * The archive's other states, and templates' prompts and menus, in each style (light): the archive with reasons and
 * a delete waiting out its Undo, the empty archive, an archived list with nothing on it, "Start from Template" over
 * Home, and a list's menu with its Template submenu open (src/test/screenshots/archive/<state>-<style>-light.png).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = HOME_QUALIFIERS)
class ArchiveStatesScreenshotTest(
    private val style: ClearlistStyle,
) {
    @get:Rule
    val compose = createComposeRule()

    private val zone = TimeZone.getDefault()

    @Before
    fun london() = TimeZone.setDefault(TimeZone.getTimeZone(LONDON))

    @After
    fun restore() = TimeZone.setDefault(zone)

    private fun capture(name: String) = compose.onRoot().captureRoboImage("src/test/screenshots/archive/$name-${style.raw}-light.png")

    @Test
    fun reasons() {
        compose.showArchive(style, dark = false, HomeSamples.state(seed = ArchiveSamples.several()), large = true)
        capture("reasons")
    }

    @Test
    fun empty() {
        val seed = HomeSamples.seed()
        compose.showArchive(style, dark = false, HomeSamples.state(seed = seed.copy(lists = seed.lists.filter { !it.isArchived })))
        capture("empty")
    }

    @Test
    fun nothingOnIt() {
        val state = HomeSamples.state(seed = ArchiveSamples.camping(items = emptyList()))
        compose.showArchive(
            style,
            dark = false,
            state,
            opened =
                state.archive.entries
                    .single()
                    .list.key,
        )
        capture("detail-empty")
    }

    @Test
    fun startFromTemplate() {
        val (seed, template) = HomeSamples.withTemplate()
        val state = HomeSamples.state(seed = seed, templates = listOf(template))
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = false) {
                CompositionLocalProvider(LocalPromptWindow provides CenteredPrompts) {
                    HomeFrame(state, HomeActions(onStartFromTemplate = { _, _ -> null }))
                }
            }
        }
        compose.mainClock.advanceTimeBy(ENTRANCE_MILLIS)
        compose.onNodeWithContentDescription("Start a list from Weekly basics").performClick()
        compose.waitForIdle()
        capture("template-prompt")
    }

    @Test
    fun templateMenu() {
        val state = HomeSamples.state()
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = false) {
                HomeFrame(state, HomeActions(onSaveCopyAsTemplate = {}, onMoveToTemplates = {}))
            }
        }
        compose.mainClock.advanceTimeBy(ENTRANCE_MILLIS)
        compose.onNodeWithTag(listTag("Groceries")).performTouchInput { longClick() }
        compose.waitForIdle()
        compose.onNodeWithText("Template").performClick()
        compose.waitForIdle()
        capture("template-menu")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf(it) }
    }
}

/** Archived lists beside the gallery's. */
internal object ArchiveSamples {
    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(800 + n))

    /** Weekend away archived as Seasonal, with a tent (collected), a stove and gas (priced), and milk from the dairy aisle. */
    fun camping(items: List<ListItem>? = null): StyleGallery.Seed {
        val seed = HomeSamples.seed()
        val weekend = seed.lists.first { it.isArchived }
        val rows =
            items ?: listOf(
                ListItem(id = id(1), name = "Tent", emoji = "⛺️", sortOrder = 0, isChecked = true, createdAt = HomeSamples.seededAt),
                ListItem(id = id(2), name = "Camping stove", sortOrder = 1, estimatedPrice = 24.99, createdAt = HomeSamples.seededAt),
                ListItem(
                    id = id(3),
                    name = "Gas canister",
                    quantity = 2.0,
                    unit = "each",
                    sortOrder = 2,
                    estimatedPrice = 4.5,
                    createdAt = HomeSamples.seededAt,
                ),
                ListItem(
                    id = id(4),
                    name = "Milk",
                    quantity = 2.0,
                    unit = "L",
                    category = AisleCategory.DAIRY,
                    sortOrder = 3,
                    createdAt = HomeSamples.seededAt,
                ),
                ListItem(
                    id = id(5),
                    name = "Marshmallows",
                    category = AisleCategory.SNACKS,
                    sortOrder = 4,
                    isChecked = true,
                    createdAt = HomeSamples.seededAt,
                ),
            )
        return seed.copy(
            lists = seed.lists.map { if (it.id == weekend.id) it.copy(archiveReason = "Seasonal") else it },
            items = seed.items + (weekend.id to rows),
        )
    }

    /** Weekend away (Seasonal), plus Christmas shopping (Completed) and an old office party with no reason. */
    fun several(): StyleGallery.Seed {
        val seed = camping()
        val weekend = seed.lists.first { it.isArchived }
        val christmas =
            weekend.copy(
                id = id(10),
                name = "Christmas shopping",
                emoji = "🎄",
                listType = ListType.GIFT,
                accentColorHex = "#FF2D55",
                archiveReason = "Completed",
                updatedAt = HomeSamples.now.minusSeconds(3 * 86_400),
            )
        val office =
            weekend.copy(
                id = id(11),
                name = "Office party",
                emoji = "🎉",
                listType = ListType.GENERAL,
                accentColorHex = "#FF9500",
                archiveReason = null,
                updatedAt = HomeSamples.now.minusSeconds(200 * 86_400),
            )
        return seed.copy(
            lists = seed.lists + christmas + office,
            items =
                seed.items + (christmas.id to emptyList()) + (office.id to emptyList()),
        )
    }
}

/** Shows the Archive sheet over Home in [style], drawn in place over the whole frame as iOS's sheet covers the tab bar. */
private fun ComposeContentTestRule.showArchive(
    style: ClearlistStyle,
    dark: Boolean,
    state: HomeState,
    opened: ListKey? = null,
    large: Boolean = false,
) {
    setContentForCapture {
        ClearlistTheme(style = style, darkMode = dark) {
            CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
                Box(Modifier.fillMaxSize()) {
                    HomeFrame(state)
                    val sheet = rememberClearlistSheetState(ArchiveDetents, if (large) SheetDetent.Large else SheetDetent.Medium)
                    ArchiveSheet(state, HomeActions(), onDismiss = {}, sheetState = sheet, initialOpened = opened)
                }
            }
        }
    }
    // Every row's entrance and the sheet's slide played out.
    mainClock.advanceTimeBy(ENTRANCE_MILLIS)
}

/** Prompts in place, centred over a dimmed screen as an alert window shows them. */
private val CenteredPrompts: PromptWindow =
    PromptWindow { _, content ->
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)), contentAlignment = Alignment.Center) { content() }
    }

private const val ENTRANCE_MILLIS = 2_000L
private const val LONDON = "Europe/London"
