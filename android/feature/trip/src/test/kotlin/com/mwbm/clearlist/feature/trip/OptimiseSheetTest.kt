package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * Ports of iOS `OptimiseUITests` (ClearlistUITests/OptimiseUITests.swift, same names) on the travel seed's third day, then the sheet's own
 * states: loading, "already in the quickest order", "The Day Changed", the estimates footnote, and, which iOS leaves untested, the largest
 * font and right to left. No network: the harness's `places` is a local stub (or nothing at all, as when signed out), and the Day map is
 * drawn as [RouteSchematic] by TripFrame.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class OptimiseSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private val original = listOf("Hotel breakfast", "Tate Modern", "Natural History Museum", "St Paul's Cathedral")

    private fun harness(
        estimatesOnly: Boolean = true,
        loads: Boolean = false,
    ) = TripHarness(TripGallery.travelSeed, withTravel = true, optimiseEstimatesOnly = estimatesOnly, optimiseLoads = loads)

    private fun show(
        harness: TripHarness,
        offset: Int = 2,
        rtl: Boolean = false,
    ) {
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        val routes = listOf(TripRoute.Day(london.id, TripGallery.day(offset)))
        compose.setContent {
            TripFrame(rtl = rtl) { TripScreen(harness.state, harness.actions, onBack = {}, initialRoutes = routes) }
        }
        compose.onNodeWithTag("trip-day").assertExists()
    }

    private fun dayOrder(harness: TripHarness): List<String> {
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        return TripPlanEdits.plans(harness.items[london.id].orEmpty(), TripGallery.day(2)).map { it.name }
    }

    private fun tag(node: SemanticsNode): String? = node.config.getOrNull(SemanticsProperties.TestTag)

    private fun description(node: SemanticsNode): String? = node.config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()

    private fun text(tag: String): String =
        compose
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config[SemanticsProperties.Text]
            .joinToString("") { it.text }

    private fun nodes(prefix: String): List<SemanticsNode> =
        compose
            .onAllNodes(SemanticsMatcher("tagged $prefix…") { tag(it)?.startsWith(prefix) == true })
            .fetchSemanticsNodes()
            .sortedBy { it.boundsInRoot.top }

    private fun has(tag: String) = compose.onAllNodes(SemanticsMatcher("tagged $tag") { tag(it) == tag }).fetchSemanticsNodes().isNotEmpty()

    private fun bounds(tag: String) = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInRoot

    /** Optimise Day sits in the Day screen's More menu (`day-more`), as on iOS. */
    private fun openDayMenu() {
        compose.onNodeWithTag("day-more").performClick()
        compose.waitForIdle()
    }

    private fun openOptimise() {
        openDayMenu()
        compose.onNodeWithTag("day-optimise").performClick()
        compose.waitForIdle()
    }

    private fun openResult() {
        openOptimise()
        compose.onNodeWithTag("optimise-saving").assertExists()
    }

    /** iOS testOptimiseDayShowsSavingAndUndo: the button opens a sheet with the quickest order and its saving; Use This Order applies it, the toast says so, and Undo puts the old order back. */
    @Test
    fun testOptimiseDayShowsSavingAndUndo() {
        val harness = harness()
        show(harness)
        compose.onNodeWithTag("day-map").assertExists() // next to the More menu
        openDayMenu()
        compose.onNodeWithTag("day-optimise").assertIsDisplayed()
        assertEquals("Three plans can move, so the menu offers it", "Optimise Day…", text("day-optimise"))
        assertEquals("The day starts in the seeded, deliberately bad order", original, dayOrder(harness))

        compose.onNodeWithTag("day-optimise").performClick()
        compose.waitForIdle()
        val saved = checkNotNull(harness.optimise?.run).result.saved
        assertEquals("The minutes are floored", "Saves about ${TripText.duration((saved / 60).toInt())} of travel", text("optimise-saving"))
        val saving = text("optimise-saving")
        assertTrue(saving, saving.startsWith("Saves about ") && saving.endsWith(" of travel"))
        assertFalse(has("optimise-loading"))
        compose.onNodeWithTag("optimise-sheet").assertExists()

        // The day in the new order: the timed hotel stays first, the three plans moved.
        val rows = nodes("optimise-row-")
        assertEquals(rows.map(::description).toString(), 4, rows.size)
        assertTrue(description(rows[0]), description(rows[0])!!.startsWith("1, Hotel breakfast, "))
        assertFalse("A timed plan never moves", description(rows[0])!!.endsWith(", moved"))
        val proposed = rows.map { row -> original.first { description(row)!!.contains(it) } }
        assertNotEquals("The saving comes from a different order", original, proposed)
        assertEquals(original.toSet(), proposed.toSet())
        assertTrue(rows.drop(1).any { description(it)!!.endsWith(", moved") })
        assertTrue("Untimed plans read no time", rows.drop(1).all { description(it)!!.contains(", no time") })

        // The footnotes: the rule, and the estimates (some or all of the times are straight-line guesses).
        assertEquals(
            "Only plans without a time move. Plans with a time, done plans and plans without a place stay where they are.",
            text("optimise-rules"),
        )
        assertTrue(
            text("optimise-estimates"),
            text("optimise-estimates") in
                listOf(
                    "Some travel times are estimates.",
                    "Travel times aren't available right now, so this order uses straight-line estimates.",
                ),
        )
        compose.onNodeWithTag("optimise-apply").assertExists()
        compose.onNodeWithTag("optimise-cancel").assertExists()

        compose.onNodeWithTag("optimise-apply").performClick()
        compose.waitForIdle()
        assertTrue("The toast shows after Apply", text("trip-undo-message").startsWith("New order saves about "))
        assertFalse("The sheet closes", has("optimise-sheet"))
        assertEquals("The day is in the proposed order", proposed, dayOrder(harness))

        compose.onNodeWithTag("trip-undo").performClick()
        compose.waitForIdle()
        assertEquals("Undo restores the order", original, dayOrder(harness))
        assertFalse("The toast goes", has("trip-undo-message"))
    }

    /**
     * iOS testKeepCurrentOrderAndCancelChangeNothing: Keep Current Order changes nothing, and with the new order shown it is the way out:
     * Cancel shows only while travel times load (the loading test below closes the sheet with it).
     */
    @Test
    fun testKeepCurrentOrderAndCancelChangeNothing() {
        val harness = harness()
        show(harness)
        openResult()
        compose.onNodeWithTag("optimise-cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("trip-day").assertExists()
        assertFalse(has("optimise-sheet"))
        assertFalse("Nothing was applied", has("trip-undo-message"))
        assertEquals(original, dayOrder(harness))

        openOptimise()
        compose.onNodeWithTag("optimise-sheet").assertExists()
        compose.onNodeWithTag("optimise-saving").assertExists()
        assertFalse("Keep Current Order is the way out: no Cancel beside it", has("optimise-close"))
        compose.onNodeWithTag("optimise-cancel").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("day-more").assertExists()
        assertFalse(has("trip-undo-message"))
        assertFalse(has("optimise-sheet"))
        assertEquals(original, dayOrder(harness))
        assertFalse("Keeping applies nothing", harness.calls.any { it.startsWith("optimise applied") })
    }

    /**
     * iOS testOptimiseButtonIsHiddenWithoutTwoMovablePlans: a day with fewer than two plans that can move has no Optimise Day, and
     * no one-item More menu either: Export Day to Calendar is a button in the bar, one tap.
     */
    @Test
    fun testOptimiseButtonIsHiddenWithoutTwoMovablePlans() {
        show(harness(), offset = 0)
        compose.onNodeWithTag("day-map").assertExists()
        compose.onNodeWithTag("day-export-calendar").assertIsDisplayed()
        assertFalse("No one-item More menu", has("day-more"))
        assertFalse("The first day's plans are all timed, so there is nothing to optimise", has("day-optimise"))
    }

    @Test
    fun `the third day has the Optimise Day button`() {
        show(harness(), offset = 2)
        openDayMenu()
        compose.onNodeWithTag("day-optimise").assertExists()
        // With two entries the menu stays; Optimise Day… asks (the sheet's choice), Export Day to Calendar opens the share sheet at once.
        assertEquals("Export Day to Calendar", text("day-export-calendar"))
    }

    @Test
    fun `the More menu with Optimise Day sits between Map and Previous Day`() {
        show(harness())
        val map = bounds("day-map")
        val more = bounds("day-more")
        val previous = bounds("day-previous")
        assertTrue(map.right <= more.left && more.right <= previous.left)
        compose.onNodeWithTag("day-more").assertHeightIsAtLeast(40.dp)
        openDayMenu()
        compose.onNodeWithTag("day-optimise").assertHeightIsAtLeast(40.dp)
    }

    @Test
    fun `the button is hidden when the person cannot edit or the day is past`() {
        val harness = harness()
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        val day = TripGallery.day(2)
        assertTrue(showsOptimiseButton(harness.state, london, day, TripGallery.NOW))
        assertTrue("Today still counts", showsOptimiseButton(harness.state, london, day, java.time.Instant.parse("${day}T12:00:00Z")))
        assertFalse(
            "A day in the past isn't optimised",
            showsOptimiseButton(
                harness.state,
                london,
                day,
                java.time.Instant
                    .parse("${day}T12:00:00Z")
                    .plus(Duration.ofDays(1)),
            ),
        )
        harness.readOnly = true
        assertFalse("An archived trip reads as read-only", showsOptimiseButton(harness.state, london, day, TripGallery.NOW))
    }

    @Test
    fun `the sheet shows Checking travel times until the run is back and Cancel closes it`() {
        val harness = harness(loads = true)
        show(harness)
        openOptimise()
        compose.onNodeWithTag("optimise-sheet").assertExists()
        assertEquals("Checking travel times…", text("optimise-loading"))
        assertFalse(has("optimise-saving") || has("optimise-apply"))
        compose.onNodeWithTag("optimise-close").performClick()
        compose.waitForIdle()
        assertFalse(has("optimise-sheet"))
        assertFalse(has("trip-undo-message"))
        assertEquals(original, dayOrder(harness))
        assertFalse("Cancelling applies nothing", harness.calls.any { it.startsWith("optimise applied") })
    }

    @Test
    fun `fetched times show no estimates footnote`() {
        show(harness(estimatesOnly = false))
        openResult()
        assertTrue(has("optimise-rules"))
        assertFalse("Every time came from the stub service", has("optimise-estimates"))
    }

    @Test
    fun `a signed out run says every time is an estimate`() {
        show(harness(estimatesOnly = true))
        openResult()
        assertEquals("Travel times aren't available right now, so this order uses straight-line estimates.", text("optimise-estimates"))
    }

    @Test
    fun `a day already in the quickest order says so and Done closes it`() {
        val harness = harness(estimatesOnly = false)
        show(harness)
        openResult()
        compose.onNodeWithTag("optimise-apply").performClick()
        compose.waitForIdle()
        val applied = dayOrder(harness)

        openOptimise()
        compose.onNodeWithTag("optimise-already").assertExists()
        assertEquals("Your plans are already in the quickest order.", text("optimise-already"))
        assertFalse(has("optimise-saving") || has("optimise-apply") || has("optimise-cancel") || nodes("optimise-row-").isNotEmpty())
        assertFalse("Done is the one way out: no Cancel beside it", has("optimise-close"))
        compose.onNodeWithTag("optimise-rules").assertExists()
        compose.onNodeWithTag("optimise-done").performClick()
        compose.waitForIdle()
        assertFalse(has("optimise-sheet"))
        assertEquals("Done changes nothing", applied, dayOrder(harness))
    }

    @Test
    fun `the Day Changed alert appears when a plan was done meanwhile`() {
        val harness = harness()
        show(harness)
        openResult()
        // A plan that could move is done while the sheet is open.
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        val tate = harness.items.getValue(london.id).first { it.name == "Tate Modern" }
        harness.actions.toggleCheck(london.id, tate.id)
        compose.waitForIdle()
        compose.onNodeWithTag("optimise-apply").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("optimise-changed").assertExists()
        assertFalse("Nothing was written", harness.calls.any { it.startsWith("optimise applied") })
        assertFalse(has("trip-undo-message"))
        compose.onNodeWithTag("optimise-changed").performClick()
        compose.waitForIdle()
        assertFalse("OK closes the sheet", has("optimise-sheet"))
    }

    @Test
    fun `moved plans carry the arrows and the row says moved`() {
        val harness = harness()
        show(harness)
        openResult()
        val rows = nodes("optimise-row-")
        val movedRows = rows.filter { description(it)!!.endsWith(", moved") }
        val icons = nodes("optimise-moved-")
        assertTrue(movedRows.isNotEmpty())
        assertEquals(
            movedRows
                .map {
                    tag(it)!!.removePrefix("optimise-row-")
                }.toSet(),
            icons.map { tag(it)!!.removePrefix("optimise-moved-") }.toSet(),
        )
        // Every row is numbered: all four plans have places.
        assertEquals(listOf("1", "2", "3", "4"), rows.map { description(it)!!.substringBefore(", ") })
    }

    @Test
    fun `the saving is a heading and the rows are touch targets`() {
        show(harness())
        openResult()
        assertTrue(
            compose
                .onNodeWithTag("optimise-saving")
                .fetchSemanticsNode()
                .config
                .contains(SemanticsProperties.Heading),
        )
        nodes("optimise-row-").forEach { assertTrue(it.size.height >= 56) }
        compose.onNodeWithTag("optimise-apply").assertHeightIsAtLeast(48.dp)
        compose.onNodeWithTag("optimise-cancel").assertHeightIsAtLeast(48.dp)
    }

    @Test
    fun `the buttons sit side by side at the normal font size`() {
        show(harness())
        openResult()
        val apply = bounds("optimise-apply")
        val keep = bounds("optimise-cancel")
        assertEquals(apply.top, keep.top, 0.5f)
        assertTrue("Use This Order first", apply.left < keep.left)
    }

    /** At the largest font the buttons stack full width (iOS: "at accessibility sizes the buttons stack full width"). */
    @Test
    @Config(qualifiers = "en-rGB-w402dp-h874dp", fontScale = 2.0f)
    fun `the buttons stack full width at the largest font`() {
        show(harness())
        openResult()
        val apply = bounds("optimise-apply")
        val keep = bounds("optimise-cancel")
        assertEquals(apply.left, keep.left, 0.5f)
        assertEquals(apply.width, keep.width, 0.5f)
        assertTrue("Full width", apply.width > bounds("optimise-sheet").width * 0.8f)
        assertTrue("One under the other", apply.bottom <= keep.top)
        compose.onNodeWithTag("optimise-apply").assertHeightIsAtLeast(48.dp)
        // Cancel shows only while travel times load: Keep Current Order is the way out here.
        compose.onNodeWithTag("optimise-close").assertDoesNotExist()
        // The rows grow with the text and still read as one element each.
        assertEquals(4, nodes("optimise-row-").size)
    }

    /**
     * iOS 015eced6: at accessibility sizes the sheet offers only the large detent, so even where the screen would ask for a medium one it
     * opens fully expanded and all four rows are reachable (the medium sheet showed none).
     */
    @Test
    @Config(qualifiers = "en-rGB-w402dp-h874dp", fontScale = 2.0f)
    fun `the sheet opens expanded at the largest font with all four rows`() {
        assertEquals(listOf(SheetDetent.Large), optimiseDetents(accessible = true))
        assertEquals(listOf(SheetDetent.Medium, SheetDetent.Large), optimiseDetents(accessible = false))
        val harness = harness()
        val london = harness.lists.first { it.name == TripSeed.LONDON_NAME }
        val routes = listOf(TripRoute.Day(london.id, TripGallery.day(2)))
        compose.setContent {
            TripFrame {
                CompositionLocalProvider(LocalStopSheetDetent provides SheetDetent.Medium) {
                    TripScreen(harness.state, harness.actions, onBack = {}, initialRoutes = routes)
                }
            }
        }
        openResult()
        assertEquals(4, nodes("optimise-row-").size)
        nodes("optimise-row-").forEach { compose.onNodeWithTag(tag(it)!!).assertIsDisplayed() }
        compose.onNodeWithTag("optimise-saving").assertIsDisplayed()
        compose.onNodeWithTag("optimise-apply").assertIsDisplayed()
    }

    /** Right to left: Use This Order first (rightmost), and the arrows at the row's start edge. */
    @Test
    fun `the sheet mirrors right to left`() {
        val harness = harness()
        show(harness, rtl = true)
        openResult()
        val sheet = bounds("optimise-sheet")
        val centre = (sheet.left + sheet.right) / 2
        assertTrue("Use This Order is the first, so the right-most", bounds("optimise-apply").left > bounds("optimise-cancel").left)
        val moved = nodes("optimise-moved-").first()
        assertTrue("The arrows are at the trailing (left) edge", moved.boundsInRoot.right < centre)
        // The words and the order are unchanged.
        assertTrue(description(nodes("optimise-row-").first())!!.startsWith("1, Hotel breakfast, "))
    }

    @Test
    fun `the sheet is left to right by default`() {
        show(harness())
        openResult()
        val sheet = bounds("optimise-sheet")
        val centre = (sheet.left + sheet.right) / 2
        assertTrue(nodes("optimise-moved-").first().boundsInRoot.left > centre)
    }

    /** Cancel shows only while travel times load; right to left it is at the leading (right) edge. */
    @Test
    fun `Cancel is at the right edge right to left while travel times load`() {
        show(harness(loads = true), rtl = true)
        openOptimise()
        compose.onNodeWithTag("optimise-loading").assertExists()
        val sheet = bounds("optimise-sheet")
        val centre = (sheet.left + sheet.right) / 2
        assertTrue("Cancel at the leading (right) edge", bounds("optimise-close").left > centre)
    }

    @Test
    fun `Cancel is at the left edge by default while travel times load`() {
        show(harness(loads = true))
        openOptimise()
        compose.onNodeWithTag("optimise-loading").assertExists()
        val sheet = bounds("optimise-sheet")
        val centre = (sheet.left + sheet.right) / 2
        assertTrue(bounds("optimise-close").right < centre)
    }
}
