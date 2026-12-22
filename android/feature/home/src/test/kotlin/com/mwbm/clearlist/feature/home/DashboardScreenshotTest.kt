package com.mwbm.clearlist.feature.home

import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.HomeFeedFacts
import com.mwbm.clearlist.core.featureslogic.HomeStockFact
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.After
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

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}
