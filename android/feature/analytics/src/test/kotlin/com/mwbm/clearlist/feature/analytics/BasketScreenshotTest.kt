package com.mwbm.clearlist.feature.analytics

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.featureslogic.BasketGallery
import com.mwbm.clearlist.core.featureslogic.CreateBasketForm
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The Basket Tracker's screens in each style, light and dark (src/test/screenshots/analytics/basket-<state>-<style>-
 * <mode>.png), beside the iOS references docs/ios-reference/analytics/basket-<state>-<style>-<mode>.png that
 * tools/ios_gallery_basket.patch opens over [BasketGallery]'s receipts and baskets: the tracker (`basket`), without
 * baskets (`basket-empty`), deleting Weekly Essentials (`basket-delete`, iOS's popover as Android's alert), Create
 * Basket as it opens, with the template and searching "mi" (`basket-create*`; iOS draws the tracker under the sheet,
 * the tracker too), Weekly Essentials' detail at its top and foot and Party's (`basket-detail*`), and the
 * Overview's Basket Tracker card (`basket-overview`). `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = ANALYTICS_QUALIFIERS)
internal class BasketScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) : LondonTest() {
    @get:Rule
    val compose = createComposeRule()

    private fun path(name: String) = "src/test/screenshots/analytics/$name-${style.raw}-${if (dark) "dark" else "light"}.png"

    private fun pushed(content: @Composable (Modifier) -> Unit) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                AnalyticsTabFrame { _, modifier -> content(modifier) }
            }
        }
    }

    @Test
    fun tracker() {
        pushed { BasketTrackerFrame(BasketSamples.tracker(), BasketTrackerActions(), onCreate = {}, modifier = it) }
        compose.captureRoot(path("basket"))
    }

    @Test
    fun empty() {
        pushed { BasketTrackerFrame(BasketSamples.tracker(emptyList()), BasketTrackerActions(), onCreate = {}, modifier = it) }
        compose.captureRoot(path("basket-empty"))
    }

    @Test
    fun delete() {
        pushed {
            BasketTrackerFrame(
                BasketSamples.tracker(),
                BasketTrackerActions(),
                onCreate = {},
                modifier = it,
                initialDelete = BasketGallery.weeklyEssentials.id,
            )
        }
        compose.captureScreen(path("basket-delete"))
    }

    private fun create(form: CreateBasketForm) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                // Over the tracker, as iOS's sheet is.
                Box(Modifier.fillMaxSize()) {
                    AnalyticsTabFrame {
                        _,
                        modifier,
                        ->
                        BasketTrackerFrame(BasketSamples.tracker(), BasketTrackerActions(), onCreate = {}, modifier = modifier)
                    }
                    CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
                        CreateBasketSheet(BasketSamples.create(form), CreateBasketActions(), onDismiss = {})
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
    }

    @Test
    fun createOpened() {
        create(CreateBasketForm())
        compose.captureRoot(path("basket-create"))
    }

    @Test
    fun createTemplate() {
        create(CreateBasketForm().withWeeklyEssentials())
        compose.captureRoot(path("basket-create-template"))
    }

    @Test
    fun createSearch() {
        create(CreateBasketForm(searchText = "mi"))
        compose.captureRoot(path("basket-create-search"))
    }

    @Test
    fun detail() {
        pushed { BasketDetailFrame(BasketSamples.detail(), BasketDetailActions(), it) }
        compose.captureRoot(path("basket-detail"))
    }

    @Test
    fun detailBottom() {
        // At its foot from the first frame (a position past the end is held at the end).
        val scroll = ScrollState(Int.MAX_VALUE)
        pushed { BasketDetailFrame(BasketSamples.detail(), BasketDetailActions(), it, scroll) }
        compose.captureRoot(path("basket-detail-bottom"))
    }

    @Test
    fun detailTrend() {
        pushed { BasketDetailFrame(BasketSamples.detail(BasketGallery.party), BasketDetailActions(), it) }
        compose.captureRoot(path("basket-detail-trend"))
    }

    @Test
    fun overview() {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                AnalyticsTabFrame { tabBar, modifier ->
                    AnalyticsFrame(BasketSamples.overview(), AnalyticsActions(onExport = {}, onOpenBasketTracker = {}), tabBar, modifier)
                }
            }
        }
        compose.captureRoot(path("basket-overview"))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}
