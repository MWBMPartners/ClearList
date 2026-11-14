package com.mwbm.clearlist.feature.trip

import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

private enum class BookingShot(
    val screen: String,
) {
    IMPORT("booking-import"),
    REVIEW("booking-review"),
}

/**
 * Import Booking in each style, light and dark (M9b design §1.11): the paste screen with its sources and allowance, and Review
 * Booking on the seeded "Spring tour" (the "spring-tour" fixture: a hotel stay, a dinner and an event). Images are in
 * src/test/screenshots/booking-*; `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class BookingScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun importScreen() = compose.captureBooking(BookingShot.IMPORT, style, dark)

    @Test
    fun reviewScreen() = compose.captureBooking(BookingShot.REVIEW, style, dark)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { listOf(arrayOf<Any>(it, false), arrayOf<Any>(it, true)) }
    }
}

/** Review Booking at font scale 2.0: rows wrap and nothing is cut. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS, fontScale = 2.0f)
class BookingLargeTextScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun reviewScreenAtFontScale2() = compose.captureBooking(BookingShot.REVIEW, style, dark, "-font-2")

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = BookingScreenshotTest.cases()
    }
}

/** Review Booking right to left: the leading check and the kind symbol start from the right edge; the times keep their digits. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = TRIP_SCREENSHOT_QUALIFIERS)
class BookingRightToLeftScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun reviewScreenRightToLeft() = compose.captureBooking(BookingShot.REVIEW, style, dark, "-rtl", rtl = true)

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun cases(): List<Array<Any>> = BookingScreenshotTest.cases()
    }
}

private fun ComposeContentTestRule.captureBooking(
    shot: BookingShot,
    style: ClearlistStyle,
    dark: Boolean,
    suffix: String = "",
    rtl: Boolean = false,
) {
    val state =
        when (shot) {
            BookingShot.IMPORT -> BookingGallery.source(BookingGallery.PASTED)
            BookingShot.REVIEW -> BookingGallery.reviewing()
        }
    val harness = BookingHarness(state)
    // The progress ring and the flip clock behind it animate for ever: the capture stops the clock once the screen has drawn.
    mainClock.autoAdvance = false
    setContentForCapture {
        TripFrame(style, dark, rtl) { BookingImportSheet(harness.state, harness.actions, cameraAvailable = true, onDismiss = {}) }
    }
    mainClock.advanceTimeBy(BOOKING_CAPTURE_MILLIS)
    captureRoot("src/test/screenshots/${shot.screen}$suffix/${style.raw}-${if (dark) "dark" else "light"}.png")
}

private const val BOOKING_CAPTURE_MILLIS = 500L
