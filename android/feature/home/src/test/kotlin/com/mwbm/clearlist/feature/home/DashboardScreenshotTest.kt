package com.mwbm.clearlist.feature.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.HomeFeedFacts
import com.mwbm.clearlist.core.featureslogic.HomeFeedPrefs
import com.mwbm.clearlist.core.featureslogic.HomeMealFact
import com.mwbm.clearlist.core.featureslogic.HomeRecipeFact
import com.mwbm.clearlist.core.featureslogic.HomeSection
import com.mwbm.clearlist.core.featureslogic.HomeStockFact
import com.mwbm.clearlist.core.featureslogic.HomeTripFact
import com.mwbm.clearlist.core.featureslogic.WidgetItemSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.After
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone
import java.util.UUID

/**
 * V2's Home in each style, light and dark (src/test/screenshots/dashboard/home-<style>-<mode>.png): something needing
 * attention, the lists used most and a suggestion, over the gallery's lists.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = HOME_QUALIFIERS)
class DashboardScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val zone = TimeZone.getDefault()

    @Before
    fun london() = TimeZone.setDefault(TimeZone.getTimeZone("Europe/London"))

    @After
    fun restore() = TimeZone.setDefault(zone)

    @Test
    fun home() {
        val lists = HomeSamples.state()
        val now = HomeSamples.now
        val facts =
            HomeFeedFacts(
                lists =
                    lists.content.lists.map {
                        WidgetListSnapshot(
                            id = it.id.toString(),
                            name = it.name,
                            emoji = it.emoji,
                            accentColorHex = it.accentColorHex,
                            isPinned = false,
                            items = emptyList(),
                            canAdd = true,
                        )
                    },
                groceryID =
                    lists.content.lists
                        .first()
                        .id
                        .toString(),
                inboxToReview = 2,
                stock = listOf(HomeStockFact("milk", "🥛", listOf(31L, 24L, 17L, 10L).map { now.minus(Duration.ofDays(it)) })),
            )
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                DashboardFrame(
                    DashboardState(facts, now = now, loaded = true),
                    lists,
                    DashboardActions(),
                    quickAdd = { QuickAddState(lists.quickAddLists, lists.quickAddTarget, {}) { _, _ -> true } },
                    tabBar = {},
                    zone = ZoneId.of("Europe/London"),
                )
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/dashboard/home-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    /** The cancel-by, unassigned, meal and plan cards (home-new-<mode>.png), in one style: they use the card every kind does. */
    @Test
    fun newCards() {
        assumeTrue(style == ClearlistStyle.entries.first())
        val now = Instant.parse("2026-12-23T10:00:00Z")
        val due =
            WidgetItemSnapshot(
                id = "i",
                name = "Book the van",
                emoji = "",
                quantity = 1.0,
                unit = "each",
                isChecked = false,
                dueAt = now.plus(Duration.ofDays(1)),
            )
        val project =
            WidgetListSnapshot(
                id = "p",
                name = "Garden",
                emoji = "🌱",
                accentColorHex = "#2F855A",
                isPinned = false,
                items = listOf(due),
                canAdd = true,
                isShared = true,
                isProject = true,
            )
        val facts =
            HomeFeedFacts(
                lists =
                    listOf(
                        project,
                        project.copy(id = "w", name = "This week", emoji = "🍲", items = emptyList(), isShared = false),
                    ),
                trips =
                    listOf(
                        HomeTripFact(
                            id = "t",
                            name = "Rome",
                            emoji = "✈️",
                            accentColorHex = "#2B6CB0",
                            startDay = "2027-01-04",
                            endDay = "2027-01-08",
                            zoneID = "Europe/Rome",
                            deadlines =
                                listOf(HomeTripFact.Deadline("h", "Hotel", "t", "2026-12-24 09:00 Europe/Rome assumed")),
                            done = 2,
                            total = 5,
                            step = HomeTripFact.Step("decideCancellation", "Hotel"),
                        ),
                    ),
                meals =
                    listOf(
                        HomeMealFact("w", "m1", "Curry", "2026-12-23", 2),
                        HomeMealFact("w", "m2", "Soup", "2026-12-24", 1),
                    ),
                mealShopping = mapOf("w" to 3),
            )
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                DashboardFrame(
                    // The sample lists aren't the facts' lists, so the recent rows are left out.
                    DashboardState(facts, HomeFeedPrefs().show(HomeSection.PINNED, false), now = now, loaded = true),
                    HomeSamples.state(),
                    DashboardActions(),
                    quickAdd = null,
                    tabBar = {},
                    zone = ZoneId.of("Europe/London"),
                )
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/dashboard/home-new-${if (dark) "dark" else "light"}.png")
    }

    /** "Cook it again" (home-cook-again-<style>-<mode>.png). */
    @Test
    fun cookAgain() {
        val now = Instant.parse("2026-12-23T10:00:00Z")
        val facts = HomeFeedFacts(recipes = listOf(HomeRecipeFact("r", "Lemon lentil soup", now.minus(Duration.ofDays(42)))))
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                DashboardFrame(
                    DashboardState(facts, HomeFeedPrefs().show(HomeSection.PINNED, false), now = now, loaded = true),
                    HomeSamples.state(),
                    DashboardActions(),
                    quickAdd = null,
                    tabBar = {},
                    zone = ZoneId.of("Europe/London"),
                )
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/dashboard/home-cook-again-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    /** "Kept for later" (home-kept-<style>-<mode>.png), over a Home with nothing needing attention. */
    @Test
    fun keptForLater() = kept(if (dark) "dark" else "light", 1f)

    /** The same at the largest text, once each style. */
    @Test
    fun keptForLaterLarge() {
        assumeFalse(dark)
        kept("large", 2f)
    }

    private fun kept(
        variant: String,
        fontScale: Float,
    ) {
        val now = Instant.parse("2026-12-23T10:00:00Z")
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                    DashboardFrame(
                        DashboardState(HomeFeedFacts(), now = now, loaded = true),
                        HomeSamples.state(),
                        DashboardActions(),
                        quickAdd = null,
                        tabBar = {},
                        zone = ZoneId.of("Europe/London"),
                        kept = KeptRow(UUID(0, 9), "Kept for later", 3),
                    )
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/dashboard/home-kept-${style.raw}-$variant.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}
