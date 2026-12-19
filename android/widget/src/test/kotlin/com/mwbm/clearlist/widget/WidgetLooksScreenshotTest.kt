package com.mwbm.clearlist.widget

import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import com.mwbm.clearlist.core.featureslogic.WidgetData
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.widget.theme.WidgetStyleChoice
import com.mwbm.clearlist.widget.theme.WidgetStyleResolver
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import java.time.Instant

/**
 * The List widget in the looks besides Native (Ledger, Tint, Soft, Compact, Material You), light and dark
 * (src/test/screenshots/widget/<state>-<style>-<mode>.png), drawn as [WidgetScreenshotTest] draws Native: small, medium
 * and large at 170 × 170, 364 × 170 and 364 × 382. The states are the ones that show what a look changes; the rest of
 * DESIGN §11.4's states belong to Phase 2 with their content. `check` compares them pixel for pixel.
 */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class WidgetLooksScreenshotTest(
    choiceRaw: String,
    private val dark: Boolean,
) {
    private val choice = WidgetStyleChoice.fromRaw(choiceRaw)
    private val look = WidgetStyleResolver.look(choice, appStyleRaw = null)
    private val now = Instant.parse("2026-10-30T09:41:00Z")
    private val sample = WidgetFixtures.groceries

    private fun path(state: String) = "src/test/screenshots/widget/$state-${choice.raw.lowercase()}-${if (dark) "dark" else "light"}.png"

    private fun capture(
        state: String,
        data: WidgetData,
    ) = captureWidgets(path(state), data, look, dark, now)

    private fun one(snapshot: WidgetListSnapshot?) = WidgetData(listOfNotNull(snapshot), groceryId = "")

    @Test
    fun widget() = capture("widget", one(sample))

    @Test
    fun budget() = capture("widget-budget", one(sample.copy(budget = 40.0, estimatedSpend = 34.0)))

    @Test
    fun countdown() = capture("widget-countdown", one(sample.copy(eventDate = now.plus(Duration.ofDays(2).plusHours(14).plusMinutes(30)))))

    @Test
    fun pending() =
        capture(
            "widget-pending",
            one(
                sample.copy(
                    items =
                        sample.items.map {
                            if (it.id == "1" ||
                                it.id == "4"
                            ) {
                                it.copy(isPending = true, tick = "pending")
                            } else {
                                it
                            }
                        },
                ),
            ),
        )

    @Test
    fun empty() = capture("widget-empty", one(null))

    companion object {
        /** Every look but Native, which [WidgetScreenshotTest] records under the original names. */
        private val LOOKS =
            listOf(
                WidgetStyleChoice.LEDGER,
                WidgetStyleChoice.TINT,
                WidgetStyleChoice.SOFT,
                WidgetStyleChoice.COMPACT,
                WidgetStyleChoice.MATERIAL_YOU,
            )

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}, dark={1}")
        fun modes(): List<Array<Any>> = LOOKS.flatMap { look -> listOf(arrayOf<Any>(look.raw, false), arrayOf<Any>(look.raw, true)) }
    }
}
