package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.ZoneId

private enum class ZoneShot(
    val screen: String,
) {
    /** A London phone on the agenda of a stop in Tokyo: "Tokyo time (GMT+9) · 9 h ahead of you". */
    NOTE("stop-agenda-zone"),

    /** A trip with no place and timed plans: "Times follow this phone's time zone." and "Add a Place". */
    ZONELESS("stop-agenda-zone-none"),

    /** Paris's agenda with a forecast fetched 30 hours ago: "Updated Tue 10 Nov" under the day chips' agenda. */
    UPDATED("stop-agenda-weather-updated"),

    /** The trip's More menu open: Export to Calendar after Activity. */
    EXPORT_MENU("trip-more-export"),
}

/**
 * The screens M9b adds to a trip, in each style, light and dark, on the seeded "Spring tour" at the time of iOS's captures (new images
 * only; the existing sets are untouched): src/test/screenshots/<screen>/<style>-<mode>.png. `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class TripZoneScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun zoneNote() = compose.captureZone(ZoneShot.NOTE, style, dark)

    @Test
    fun zonelessNote() = compose.captureZone(ZoneShot.ZONELESS, style, dark)

    @Test
    fun staleWeatherSaysUpdated() = compose.captureZone(ZoneShot.UPDATED, style, dark)

    @Test
    fun moreMenuOffersExport() = compose.captureZone(ZoneShot.EXPORT_MENU, style, dark)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/** The zone note and the "Updated" line at font scale 2.0: both are scaled text, so they wrap and grow with the rest. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS, fontScale = 2.0f)
class TripZoneLargeTextScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun zoneNoteAtFontScale2() = compose.captureZone(ZoneShot.NOTE, style, dark, "-font-2")

    @Test
    fun staleWeatherSaysUpdatedAtFontScale2() = compose.captureZone(ZoneShot.UPDATED, style, dark, "-font-2")

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

private val tokyo = Place("Tokyo", "Japan", 35.6762, 139.6503, null, "Asia/Tokyo")

private fun ComposeContentTestRule.captureZone(
    shot: ZoneShot,
    style: ClearlistStyle,
    dark: Boolean,
    suffix: String = "",
) {
    val base = TripGallery.seed
    val harness =
        when (shot) {
            ZoneShot.NOTE -> {
                val london = base.londonStop
                // The same plans at the same clock times in Tokyo (the seed wrote them in London's zone, nine hours later in Tokyo).
                val inTokyo = base.items.getValue(london.id).map { it.copy(startAt = it.startAt?.minusSeconds(TOKYO_AHEAD_SECONDS)) }
                TripHarness(
                    TripSeed.Seeded(
                        base.lists.map {
                            if (it.id ==
                                london.id
                            ) {
                                it.copy(place = tokyo)
                            } else {
                                it
                            }
                        },
                        base.items + (london.id to inTokyo),
                    ),
                )
            }
            ZoneShot.ZONELESS ->
                TripHarness(
                    TripSeed.Seeded(
                        base.lists.map {
                            if (it.name ==
                                TripSeed.LONDON_NAME
                            ) {
                                it.copy(place = null)
                            } else {
                                it
                            }
                        },
                        base.items,
                    ),
                )
            ZoneShot.UPDATED ->
                TripHarness(weatherUpdated = TripGallery.NOW.minusSeconds(STALE_SECONDS)).apply { deviceZone = ZoneId.of("Europe/Paris") }
            ZoneShot.EXPORT_MENU -> TripHarness()
        }
    val stop =
        when (shot) {
            ZoneShot.UPDATED -> harness.lists.first { it.name == TripSeed.PARIS_NAME }
            else -> harness.lists.first { it.name == TripSeed.LONDON_NAME }
        }
    val routes = if (shot == ZoneShot.EXPORT_MENU) emptyList() else listOf(TripRoute.Node(stop.id))
    // The flip clock counts on for ever, so the capture stops the clock once the screen has drawn.
    mainClock.autoAdvance = false
    setContentForCapture {
        CompositionLocalProvider(LocalTripMoreMenuOpen provides (shot == ZoneShot.EXPORT_MENU)) {
            TripFrame(style, dark) { TripScreen(harness.state, harness.actions, onBack = {}, initialRoutes = routes) }
        }
    }
    mainClock.advanceTimeBy(ZONE_CAPTURE_MILLIS)
    val path = "src/test/screenshots/${shot.screen}$suffix/${style.raw}-${if (dark) "dark" else "light"}.png"
    if (shot == ZoneShot.EXPORT_MENU) captureScreen(path) else captureRoot(path)
}

private const val ZONE_CAPTURE_MILLIS = 500L
private const val STALE_SECONDS = 30L * 3_600
private const val TOKYO_AHEAD_SECONDS = 9L * 3_600
