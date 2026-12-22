package com.mwbm.clearlist.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.ask.AskCommandCard
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.AskWord
import com.mwbm.clearlist.core.featureslogic.HomeCardKind
import com.mwbm.clearlist.core.featureslogic.HomeFeedFacts
import com.mwbm.clearlist.core.featureslogic.HomeFeedPrefs
import com.mwbm.clearlist.core.featureslogic.HomeSection
import com.mwbm.clearlist.core.featureslogic.HomeStockFact
import com.mwbm.clearlist.core.featureslogic.HomeTripFact
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.testing.screenshot.TextFit
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.leadsBefore
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.time.ZoneId
import java.util.TimeZone

/**
 * V2's Home, a section's own screen and Customise Home at font scale 2.0 on the narrowest screen (320 dp), left to right
 * and right to left, in every style: nothing cut off, splitting a word, running into its neighbour or ending in "…" but a
 * list's name, every card's menu and buttons 48 dp to touch, and the back button at the leading edge. Images
 * (src/test/screenshots/dashboard/fit-*.png) are recorded left to right and right to left.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w320dp-h1400dp-hdpi", fontScale = 2.0f)
class DashboardFitTest(
    private val style: ClearlistStyle,
    private val direction: LayoutDirection,
) {
    @get:Rule
    val compose = createComposeRule()

    private val zone = TimeZone.getDefault()

    @Before
    fun london() = TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))

    @After
    fun restore() = TimeZone.setDefault(zone)

    private val now = HomeSamples.now

    private val suffix = "${style.raw}-${if (direction == LayoutDirection.Rtl) "rtl" else "ltr"}"

    private fun item(
        name: String,
        due: Duration,
    ) = WidgetItemSnapshot(id = name, name = name, emoji = "", quantity = 1.0, unit = "", isChecked = false, dueAt = now.plus(due))

    private fun state(prefs: HomeFeedPrefs = HomeFeedPrefs()): Pair<DashboardState, HomeState> {
        val lists = HomeSamples.state()
        val snapshots =
            lists.content.lists.mapIndexed { index, list ->
                WidgetListSnapshot(
                    id = list.id.toString(),
                    name = list.name,
                    emoji = list.emoji,
                    accentColorHex = list.accentColorHex,
                    isPinned = false,
                    budget = 40.0.takeIf { index == 0 },
                    estimatedSpend = 55.0.takeIf { index == 0 },
                    items =
                        if (index == 0) {
                            listOf(
                                item("Renew the household insurance", Duration.ofDays(-2)),
                                item("Call the electrician", Duration.ofDays(-1)),
                                item("Post the birthday present", Duration.ofHours(2)),
                            )
                        } else {
                            emptyList()
                        },
                    canAdd = true,
                )
            }
        val facts =
            HomeFeedFacts(
                lists = snapshots,
                trips =
                    listOf(
                        HomeTripFact(
                            id = "00000000-0000-4000-8000-0000000000f1",
                            name = "Anniversary weekend in Edinburgh",
                            emoji = "✈️",
                            accentColorHex = "#5856D6",
                            startDay = "2026-10-30",
                            endDay = "2026-11-02",
                            zoneID = "Europe/London",
                            unpacked = 7,
                            clashes =
                                listOf(
                                    HomeTripFact.Clash("stop", "2026-10-31", "plan", "Castle tour", "Afternoon tea"),
                                ),
                        ),
                    ),
                groceryID =
                    lists.content.lists
                        .first()
                        .id
                        .toString(),
                inboxToReview = 2,
                stock = listOf(HomeStockFact("semi-skimmed milk", "🥛", listOf(31L, 24L, 17L, 10L).map { now.minus(Duration.ofDays(it)) })),
            )
        return DashboardState(facts, prefs, now = now, loaded = true) to lists
    }

    private fun show(content: @Composable () -> Unit) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = false) {
                // The library's test application doesn't declare supportsRtl, so the direction is given here.
                CompositionLocalProvider(LocalLayoutDirection provides direction) { content() }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(2.0f, compose.density.fontScale)
    }

    private fun frame(
        section: HomeSection? = null,
        prefs: HomeFeedPrefs = HomeFeedPrefs(),
    ) {
        val (state, lists) = state(prefs)
        show {
            DashboardFrame(
                state,
                lists,
                DashboardActions(),
                quickAdd = { QuickAddState(lists.quickAddLists, lists.quickAddTarget, {}) { _, _ -> true } },
                tabBar = {},
                onAsk = {},
                command =
                    AskCommandCard(
                        AskText.of(AskWord.ADDED, "Semi-skimmed milk", "Groceries"),
                        undo = null,
                    ),
                initialSection = section,
                zone = ZoneId.of("Europe/London"),
            )
        }
    }

    private fun assertFits() {
        assertEquals(emptyList<String>(), TextFit.problems(compose, compose.density))
        // A list's name may end in "…" (iOS keeps it to a line); nothing Home writes itself may.
        val names =
            HomeSamples
                .state()
                .content.lists
                .map { it.name }
        val cut =
            compose
                .onAllNodes(isRoot(), useUnmergedTree = true)
                .fetchSemanticsNodes()
                .flatMap { it.descendants() }
                .mapNotNull { node -> TextFit.layout(node) }
                .filter { layout -> (0 until layout.lineCount).any(layout::isLineEllipsized) }
                .map { it.layoutInput.text.text }
                .filter { it !in names }
        assertEquals("ends in …", emptyList<String>(), cut)
    }

    private fun SemanticsNode.descendants(): List<SemanticsNode> = children.flatMap { listOf(it) + it.descendants() }

    private fun assertTouchTargets() {
        val minimum = with(compose.density) { 48.dp.toPx() } - 0.5f
        val small =
            compose
                .onAllNodes(hasClickAction())
                .fetchSemanticsNodes()
                .filter { SemanticsActions.SetText !in it.config }
                // What the scroll has cut off is its doing, not its size.
                .filter { it.boundsInRoot.height >= it.size.height - 1f }
                .filter { it.touchBoundsInRoot.width < minimum || it.touchBoundsInRoot.height < minimum }
                .map { "${it.config} ${it.touchBoundsInRoot}" }
        assertEquals("under 48 dp", emptyList<String>(), small)
    }

    @Test
    fun home() {
        frame()
        assertFits()
        assertTouchTargets()
        compose.captureRoot("src/test/screenshots/dashboard/fit-home-$suffix.png")
    }

    @Test
    fun section() {
        frame(HomeSection.ATTENTION)
        assertFits()
        assertTouchTargets()
        // Back leads the title, on the left, or on the right in right to left.
        assertTrue(
            leadsBefore(
                direction,
                compose.onNodeWithTag("home-back"),
                compose.onNodeWithTag("home-section-title"),
            ),
        )
        compose.captureRoot("src/test/screenshots/dashboard/fit-section-$suffix.png")
    }

    @Test
    fun customise() {
        val prefs = HomeFeedPrefs().mute(HomeCardKind.LOW_STOCK).mute(HomeCardKind.NEXT_PLAN)
        show { CustomiseHome(prefs, {}, {}, {}) }
        assertFits()
        compose.captureRoot("src/test/screenshots/dashboard/fit-customise-$suffix.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} {1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> LayoutDirection.entries.map { arrayOf(style, it) } }
    }
}
