package com.mwbm.clearlist.wear

import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.wear.WatchMessage
import com.mwbm.clearlist.wear.tile.ClearlistTileService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * The list Tile in every style (docs/widgets/DESIGN.md §3.3 "Wear tiles", W40) on a large round and a square watch, over
 * `WatchGalleryV2`: its "Tick" chip for the next item, "All Done!" and the empty state, each drawn by the Tiles renderer to
 * `src/test/screenshots/tile/<progress|done|empty>-<style>-<round|square>.png`. The original goldens (`ClearlistTileTest`, Native
 * and a v1 snapshot, no chip) are unchanged.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ClearlistTileStylesTest(
    shape: String,
    look: String,
) {
    private val harness = TileHarness(shape == "round")
    private val style = AppStyle.fromRaw(look)!!

    @After
    fun stop() = harness.close()

    @Test
    fun progress() {
        harness.start(WatchGalleryV2.context(style))
        val layout = harness.request(ClearlistTileService())
        val texts = harness.texts(layout.root)
        assertTrue(texts.toString(), texts.containsAll(listOf("🛒 Groceries", "2 of 6", "Tick")))
        assertTrue(harness.clickableIds(layout.root).contains("tick:${WatchGalleryV2.GROCERIES}:m"))
        harness.capture("src/test/screenshots/tile/progress-${style.raw}-${harness.shape}.png", layout)
    }

    @Test
    fun done() {
        val done =
            WatchGalleryV2.groceries().let { list ->
                list.copy(items = list.items.map { it.copy(isChecked = true, isPending = false) })
            }
        harness.start(WatchGalleryV2.context(style, listOf(done)))
        val layout = harness.request(ClearlistTileService())
        assertTrue(harness.texts(layout.root).toString(), harness.texts(layout.root).contains("All Done!"))
        assertTrue(harness.clickableIds(layout.root).none { it.startsWith("tick:") })
        harness.capture("src/test/screenshots/tile/done-${style.raw}-${harness.shape}.png", layout)
    }

    @Test
    fun empty() {
        harness.start(null)
        val layout = harness.request(ClearlistTileService())
        harness.capture("src/test/screenshots/tile/empty-${style.raw}-${harness.shape}.png", layout)
    }

    @Test
    fun `the Tick chip ticks the next item, which the tile then skips`() {
        harness.start(WatchGalleryV2.context(style))
        harness.request(ClearlistTileService(), "tick:${WatchGalleryV2.GROCERIES}:m")
        val toggle =
            harness.phone.sent
                .filterIsInstance<WatchMessage.Toggle>()
                .single()
        assertEquals("m", toggle.toggle.itemId)
        val after = harness.request(ClearlistTileService())
        assertTrue(harness.clickableIds(after.root).contains("tick:${WatchGalleryV2.GROCERIES}:c"))
    }

    @Test
    fun `no chip for a snapshot from before v2, a view-only list or an item that waits`() {
        harness.start(WatchGalleryV2.context(style, listOf(WatchGalleryV2.groceries().copy(isReadOnly = true))))
        assertTrue(harness.clickableIds(harness.request(ClearlistTileService()).root).none { it.startsWith("tick:") })
        harness.start(WatchGallery.context())
        assertTrue(harness.clickableIds(harness.request(ClearlistTileService()).root).none { it.startsWith("tick:") })
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun looks(): List<Array<Any>> = TileHarness.looks()
    }
}
