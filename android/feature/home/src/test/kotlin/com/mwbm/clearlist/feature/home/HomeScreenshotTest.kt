package com.mwbm.clearlist.feature.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.ListDeleter
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.DetectedTrip
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.model.TripType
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
import java.time.Instant
import java.util.TimeZone

/**
 * The Lists screen in each style, light and dark, drawn from the iOS style gallery's lists, so each image in
 * src/test/screenshots/home/lists-<style>-<mode>.png can be put beside docs/ios-reference/styles/lists-<style>-<mode>.png
 * (an iPhone 17 Pro: 402 × 874 pt, here dp, in British English at 14:00 London time). `check` compares them pixel for
 * pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = HOME_QUALIFIERS)
class HomeScreenshotTest(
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

    @Test
    fun lists() {
        compose.showHome(style, dark, HomeSamples.state())
        compose.captureRoot("src/test/screenshots/home/lists-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    /**
     * iOS `receipt-detected-<style>-<mode>.png` (tools/ios_gallery_receiptphoto.patch, docs/ios-reference/components):
     * the receipt-detected card over the gallery's lists, its thumbnail the patch's till receipt, as captured at 21:10 on
     * 29 October 2026, seconds after the gallery was seeded (Soft's "Good evening").
     */
    @Test
    fun receiptDetected() {
        val at = Instant.parse("2026-10-29T21:10:00Z")
        val state = HomeSamples.state(seed = HomeSamples.seed(at.minusSeconds(10))).copy(now = at)
        setContentForCapture(style, dark) {
            CompositionLocalProvider(LocalReceiptThumbnails provides ReceiptPhotoSamples.thumbnails) {
                HomeFrame(state, detectedReceipt = ReceiptPhotoSamples.photo)
            }
        }
        compose.captureRoot("src/test/screenshots/home/receipt-detected-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    private fun setContentForCapture(
        style: ClearlistStyle,
        dark: Boolean,
        content: @androidx.compose.runtime.Composable () -> Unit,
    ) {
        compose.setContentForCapture { ClearlistTheme(style = style, darkMode = dark) { content() } }
        compose.mainClock.advanceTimeBy(ENTRANCE_MILLIS)
    }

    /**
     * iOS `trip-<style>-<mode>.png` (tools/ios_gallery_travel.patch): the trip card for Lisbon, 12 to 16 November 2026, a
     * city trip, over the gallery's lists, as captured in the morning of 30 October 2026 (Soft's "Good morning").
     */
    @Test
    fun trip() {
        val at = Instant.parse("2026-10-30T10:50:00Z")
        val trip =
            DetectedTrip(
                destination = "Lisbon",
                startDate = Instant.parse("2026-11-12T12:00:00Z"),
                endDate = Instant.parse("2026-11-16T12:00:00Z"),
                tripTypeRaw = TripType.CITY.raw,
                calendarEventId = "gallery-trip",
            )
        val state = HomeSamples.state(seed = HomeSamples.seed(at.minusSeconds(10)), cards = HomeCards(trip = trip)).copy(now = at)
        compose.showHome(style, dark, state)
        compose.captureRoot("src/test/screenshots/home/trip-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    /** iOS `assign-home-<style>-<mode>.png` (tools/ios_gallery_assign.patch): the Example list's "1 yours". */
    @Test
    fun assignHome() {
        compose.showHome(style, dark, HomeSamples.state(seed = HomeSamples.assigned()))
        compose.captureRoot("src/test/screenshots/home/assign-home-${style.raw}-${if (dark) "dark" else "light"}.png")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0} dark={1}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}

/**
 * Home's other states in each style (light), from the same lists: no lists at all, a search, a row swiped open, the
 * Undo bar after a delete, a template, and the cards above the lists (src/test/screenshots/home/<state>-<style>-light.png).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = HOME_QUALIFIERS)
class HomeStatesScreenshotTest(
    private val style: ClearlistStyle,
) {
    @get:Rule
    val compose = createComposeRule()

    private val zone = TimeZone.getDefault()

    @Before
    fun london() = TimeZone.setDefault(TimeZone.getTimeZone(LONDON))

    @After
    fun restore() = TimeZone.setDefault(zone)

    private fun capture(name: String) = compose.captureRoot("src/test/screenshots/home/$name-${style.raw}-light.png")

    @Test
    fun empty() {
        // The emoji bobs for ever: with the clock stopped the capture waits for nothing.
        compose.mainClock.autoAdvance = false
        compose.showHome(style, dark = false, HomeSamples.empty)
        capture("empty")
    }

    @Test
    fun search() {
        // "in": lists by name (Things…, Generic packing), and a list by its items (Example's "Send invites").
        compose.showHome(style, dark = false, HomeSamples.state(query = "in"))
        capture("search")
    }

    @Test
    fun swipeOpen() {
        compose.showHome(style, dark = false, HomeSamples.state())
        compose.onNodeWithTag(listTag("Example")).performTouchInput {
            swipeLeft(startX = right - 10f, endX = right - 10f - 140.dp.toPx())
        }
        compose.mainClock.advanceTimeBy(ENTRANCE_MILLIS)
        capture("swipe")
    }

    @Test
    fun undoBar() {
        val seed = HomeSamples.seed()
        val example = seed.lists.first { it.name == "Example" }
        val pending = ListDeleter.Pending(example, ListDeleter.message(example))
        compose.showHome(style, dark = false, HomeSamples.state(seed = seed, hidden = setOf(example.id), pending = pending))
        capture("undo")
    }

    @Test
    fun templates() {
        val (seed, template) = HomeSamples.withTemplate()
        compose.showHome(style, dark = false, HomeSamples.state(seed = seed, templates = listOf(template)))
        capture("templates")
    }

    @Test
    fun cards() {
        val seed = HomeSamples.seed()
        val receipt = Receipt(storeName = "Tesco", receiptDate = HomeSamples.now.minusSeconds(2 * DAY), total = 23.4)
        val trip =
            DetectedTrip(
                destination = "Lisbon",
                startDate = HomeSamples.now.plusSeconds(10 * DAY),
                endDate = HomeSamples.now.plusSeconds(14 * DAY),
                tripTypeRaw = TripType.CITY.raw,
            )
        compose.showHome(style, dark = false, HomeSamples.state(seed = seed, cards = HomeCards(receipt, trip, listOf(seed.groceries))))
        capture("cards")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun styles(): List<Array<Any>> = ClearlistStyle.entries.map { arrayOf(it) }

        private const val DAY = 86_400L
    }
}

/** Shows Home in [style] with every row's entrance played out (the last starts 0.33 s in and settles well within 2 s). */
private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.showHome(
    style: ClearlistStyle,
    dark: Boolean,
    state: HomeState,
) {
    setContentForCapture { ClearlistTheme(style = style, darkMode = dark) { HomeFrame(state) } }
    mainClock.advanceTimeBy(ENTRANCE_MILLIS)
}

private const val ENTRANCE_MILLIS = 2_000L

private const val LONDON = "Europe/London"

/** An iPhone 17 Pro's screen in dp (402 × 874 pt), at 1.5×, in British English as the iOS references were taken. */
const val HOME_QUALIFIERS: String = "en-rGB-w402dp-h874dp-hdpi"
