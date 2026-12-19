package com.mwbm.clearlist.wear

import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.wear.WatchMessage
import com.mwbm.clearlist.core.wear.WatchReviewAction
import com.mwbm.clearlist.wear.tile.ChoresTileService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/**
 * The Chores Tile (docs/widgets/DESIGN.md W40, §9.2) as Wear OS asks for it, in every style on a large round and a square watch:
 * "N to approve" with Approve for an admin, the child's count left and top chore with Tick, and "No chores". Each is drawn by the
 * Tiles renderer to `src/test/screenshots/tile/chores-<approve|mine|none>-<style>-<round|square>.png`. A chip's tap comes back as
 * `lastClickableId` and goes to the outbox as the screen's own tap would.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChoresTileTest(
    shape: String,
    look: String,
) {
    private val harness = TileHarness(shape == "round")
    private val style = AppStyle.fromRaw(look)!!

    @After
    fun stop() = harness.close()

    private fun parent() = WatchGalleryV2.context(style, listOf(WatchGalleryV2.groceries(), WatchGalleryV2.house()))

    private fun child() =
        WatchGalleryV2.context(style, listOf(WatchGalleryV2.groceries().copy(isAdmin = false, canAdd = false), WatchGalleryV2.chores()))

    private fun quiet() = WatchGalleryV2.context(style, listOf(WatchGalleryV2.groceries().copy(isAdmin = false, canAdd = false)))

    @Test
    fun approve() {
        harness.start(parent())
        val layout = harness.request(ChoresTileService())
        val texts = harness.texts(layout.root)
        assertTrue(texts.toString(), texts.containsAll(listOf("2 to approve", "Approve")))
        assertTrue(texts.toString(), texts.any { it.contains("Take the bins out") && it.contains("by Sam") })
        assertTrue(harness.clickableIds(layout.root).contains("approve:${WatchGalleryV2.HOUSE}:t1"))
        harness.capture("src/test/screenshots/tile/chores-approve-${style.raw}-${harness.shape}.png", layout)
    }

    @Test
    fun mine() {
        harness.start(child())
        val layout = harness.request(ChoresTileService())
        val texts = harness.texts(layout.root)
        assertTrue(texts.toString(), texts.containsAll(listOf("2 left", "Tick")))
        assertTrue(texts.toString(), texts.any { it.contains("Make your bed") && it.contains("1 waiting for approval") })
        assertTrue(harness.clickableIds(layout.root).contains("tick:${WatchGalleryV2.CHORES}:c1"))
        harness.capture("src/test/screenshots/tile/chores-mine-${style.raw}-${harness.shape}.png", layout)
    }

    @Test
    fun none() {
        harness.start(quiet())
        val layout = harness.request(ChoresTileService())
        assertTrue(harness.texts(layout.root).toString(), harness.texts(layout.root).contains("No chores"))
        assertTrue(harness.clickableIds(layout.root).none { it.startsWith("tick:") || it.startsWith("approve:") })
        harness.capture("src/test/screenshots/tile/chores-none-${style.raw}-${harness.shape}.png", layout)
    }

    @Test
    fun `an Approve tap queues the review and the tile answers without the row`() {
        harness.start(parent())
        val layout = harness.request(ChoresTileService(), "approve:${WatchGalleryV2.HOUSE}:t1")
        val review =
            harness.phone.sent
                .filterIsInstance<WatchMessage.Review>()
                .single()
        assertEquals(WatchReviewAction.CONFIRM, review.action)
        assertEquals(listOf("t1"), review.itemIds)
        // The oldest approval left at once: the tile now names the next one, and the count fell.
        val texts = harness.texts(layout.root)
        assertTrue(texts.toString(), texts.contains("1 to approve"))
    }

    @Test
    fun `a Tick tap queues the child's tick, which shows waiting`() {
        harness.start(child())
        harness.request(ChoresTileService(), "tick:${WatchGalleryV2.CHORES}:c1")
        val toggle = harness.phone.toggles().single()
        assertEquals("c1", toggle.toggle.itemId)
        assertTrue(toggle.toggle.targetChecked)
        val after = harness.request(ChoresTileService())
        assertTrue(harness.texts(after.root).toString(), harness.texts(after.root).any { it.contains("2 waiting for approval") })
    }

    @Test
    fun `a click that names nothing, or an item the rules refuse, queues nothing`() {
        harness.start(child())
        harness.request(ChoresTileService(), "tick:${WatchGalleryV2.CHORES}:nope")
        harness.request(ChoresTileService(), "tick:${WatchGalleryV2.CHORES}:c2")
        harness.request(ChoresTileService(), "open")
        harness.request(ChoresTileService(), "approve:${WatchGalleryV2.CHORES}:c2")
        assertTrue(harness.phone.sent.none { it is WatchMessage.Toggle || it is WatchMessage.Review })
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun looks(): List<Array<Any>> = TileHarness.looks()
    }
}
