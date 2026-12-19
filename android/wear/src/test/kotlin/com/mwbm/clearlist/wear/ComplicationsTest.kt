package com.mwbm.clearlist.wear

import android.graphics.Canvas
import android.view.View
import androidx.test.core.app.ApplicationProvider
import androidx.wear.watchface.complications.data.ColorRamp
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.LongTextComplicationData
import androidx.wear.watchface.complications.data.NoDataComplicationData
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.rendering.ComplicationDrawable
import com.mwbm.clearlist.core.model.AppStyle
import com.mwbm.clearlist.core.wear.WatchState
import com.mwbm.clearlist.core.wear.WatchStyleColors
import com.mwbm.clearlist.wear.complication.WatchComplications
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import java.time.Instant

/**
 * The four complications (docs/widgets/DESIGN.md §9.3, W40): what each service's `ComplicationData` holds per state (types, values,
 * text, `ColorRamp`), and what a face draws, through `ComplicationDrawable` into a 200 by 200 view
 * (`src/test/screenshots/complication/<service>-<state>[-<style>].png`). The ring is drawn in each style (its ramp is the style's ring
 * colour, which a face applies to the gauge); the text services' look is the face's own, so they have one golden per state.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComplicationsTest(
    look: String,
) {
    private val context = ApplicationProvider.getApplicationContext<ClearlistWatchApp>()
    private val harness = TileHarness(round = false)
    private val style = AppStyle.fromRaw(look)!!
    private val now = WatchGalleryV2.at

    @After
    fun stop() = harness.close()

    private fun state(vararg lists: com.mwbm.clearlist.core.wear.WatchListSnapshot) =
        WatchState(
            lists.toList(),
            WatchGalleryV2.GROCERIES,
            isReadyForChanges = true,
            style = style,
            nowNext = listOf(WatchGalleryV2.nowNext()),
        )

    private val progress get() = state(WatchGalleryV2.groceries())

    private val done get() =
        state(
            WatchGalleryV2.groceries().let { l ->
                l.copy(
                    items =
                        l.items.map {
                            it.copy(isChecked = true, isPending = false, tick = "allowed")
                        },
                )
            },
        )

    private fun ColorRamp.colors(): List<Int> = colors.toList()

    // --- ListRing: RANGED_VALUE and SHORT_TEXT -------------------------------------------------------------------------

    @Test
    fun `the ring counts the ticked items over the total, with the count left as its text and the style's ring colour as its ramp`() {
        val data = WatchComplications.listRing(context, progress, ComplicationType.RANGED_VALUE) as RangedValueComplicationData
        // Groceries: 2 ticked of 6; a waiting tick isn't ticked, so 4 are left.
        assertEquals(2f, data.value, 0f)
        assertEquals(0f, data.min, 0f)
        assertEquals(6f, data.max, 0f)
        assertEquals("4", data.text!!.getTextAt(context.resources, Instant.EPOCH).toString())
        val ramp = data.colorRamp!!
        assertEquals(listOf(WatchStyleColors.ring("#34C759", style)), ramp.colors())
        assertEquals(false, ramp.interpolated)
        assertEquals(ComplicationType.RANGED_VALUE, data.type)
        draw("list-ring", "progress-${style.raw}", data)
    }

    @Test
    fun `a finished list reads Done in a full ring`() {
        val data = WatchComplications.listRing(context, done, ComplicationType.RANGED_VALUE) as RangedValueComplicationData
        assertEquals(data.max, data.value, 0f)
        assertEquals("Done", data.text!!.getTextAt(context.resources, Instant.EPOCH).toString())
        draw("list-ring", "done-${style.raw}", data)
    }

    @Test
    fun `the short text fallback reads 4 left, and no list or no items is no data`() {
        val short = WatchComplications.listRing(context, progress, ComplicationType.SHORT_TEXT) as ShortTextComplicationData
        assertEquals("4 left", short.text.getTextAt(context.resources, Instant.EPOCH).toString())
        assertTrue(WatchComplications.listRing(context, WatchState(), ComplicationType.RANGED_VALUE) is NoDataComplicationData)
        assertTrue(
            WatchComplications.listRing(
                context,
                state(WatchGalleryV2.groceries().copy(items = emptyList())),
                ComplicationType.RANGED_VALUE,
            ) is NoDataComplicationData,
        )
        assertNull(WatchComplications.listRing(context, progress, ComplicationType.LONG_TEXT))
        if (style == AppStyle.NATIVE) draw("list-ring", "short-text", short)
    }

    // --- The text services: one golden per state, in Native only (the face draws them) ---------------------------------------

    @Test
    fun `next items gives the emoji and name, then the first three names`() {
        val data = WatchComplications.nextItems(context, progress, ComplicationType.LONG_TEXT) as LongTextComplicationData
        assertEquals("🛒 Groceries", data.title!!.getTextAt(context.resources, Instant.EPOCH).toString())
        assertEquals("Milk, Bananas, Cheddar", data.text.getTextAt(context.resources, Instant.EPOCH).toString())
        val finished = WatchComplications.nextItems(context, done, ComplicationType.LONG_TEXT) as LongTextComplicationData
        assertEquals("All Done!", finished.text.getTextAt(context.resources, Instant.EPOCH).toString())
        assertNull(WatchComplications.nextItems(context, progress, ComplicationType.SHORT_TEXT))
        if (style == AppStyle.NATIVE) {
            draw("next-items", "progress", data, wide = true)
            draw("next-items", "done", finished, wide = true)
        }
    }

    @Test
    fun `next stop counts down to leaving, then to the start, and is no data with no plan`() {
        val long = WatchComplications.nextStop(context, progress, ComplicationType.LONG_TEXT, now) as LongTextComplicationData
        assertEquals("Leave in", long.title!!.getTextAt(context.resources, now).toString())
        // Two hours to leave; the text is the countdown and " · Colosseum".
        assertEquals("2h · Colosseum", long.text.getTextAt(context.resources, now).toString())
        val short = WatchComplications.nextStop(context, progress, ComplicationType.SHORT_TEXT, now) as ShortTextComplicationData
        assertEquals("2h", short.text.getTextAt(context.resources, now).toString())
        // After the leave time it counts to the start.
        val late =
            WatchComplications.nextStop(
                context,
                progress,
                ComplicationType.LONG_TEXT,
                now.plusSeconds(2 * 3_600 + 60),
            ) as LongTextComplicationData
        assertEquals("59m · Colosseum", late.text.getTextAt(context.resources, now.plusSeconds(2 * 3_600 + 60)).toString())
        assertTrue(WatchComplications.nextStop(context, WatchState(), ComplicationType.LONG_TEXT, now) is NoDataComplicationData)
        assertTrue(
            WatchComplications.nextStop(
                context,
                progress,
                ComplicationType.LONG_TEXT,
                now.plusSeconds(4 * 3_600),
            ) is NoDataComplicationData,
        )
        if (style == AppStyle.NATIVE) {
            draw("next-stop", "long", long, wide = true, at = now)
            draw("next-stop", "short", short, at = now)
        }
    }

    @Test
    fun `count gives the left count with the list's emoji`() {
        val data = WatchComplications.count(context, progress, ComplicationType.SHORT_TEXT) as ShortTextComplicationData
        assertEquals("4", data.text.getTextAt(context.resources, Instant.EPOCH).toString())
        assertEquals("🛒", data.title!!.getTextAt(context.resources, Instant.EPOCH).toString())
        assertNull(WatchComplications.count(context, progress, ComplicationType.LONG_TEXT))
        if (style == AppStyle.NATIVE) draw("count", "progress", data)
    }

    @Test
    fun `every service has a preview and each tap opens the watch app`() {
        for (kind in listOf(WatchComplications.Kind.RING, WatchComplications.Kind.COUNT)) {
            assertNotNull(WatchComplications.preview(context, ComplicationType.SHORT_TEXT, kind))
        }
        assertNotNull(WatchComplications.preview(context, ComplicationType.LONG_TEXT, WatchComplications.Kind.ITEMS))
        val data = WatchComplications.listRing(context, progress, ComplicationType.SHORT_TEXT)!!
        assertNotNull(data.tapAction)
    }

    /** Draws [data] as a face does, through `ComplicationDrawable`, into [harness]'s capture. */
    private fun draw(
        service: String,
        state: String,
        data: ComplicationData,
        wide: Boolean = false,
        at: Instant = Instant.EPOCH,
    ) {
        val drawable = ComplicationDrawable(context)
        val ramp = (data as? RangedValueComplicationData)?.colorRamp?.colors()?.firstOrNull()
        // A face draws the gauge in the ramp's colour.
        if (ramp != null) drawable.activeStyle.rangedValuePrimaryColor = ramp
        drawable.activeStyle.backgroundColor = android.graphics.Color.TRANSPARENT
        drawable.currentTime = at
        drawable.setComplicationData(data, false)
        val width = if (wide) 320 else 200
        harness.captureView("src/test/screenshots/complication/$service-$state.png", width) {
            object : View(it) {
                override fun onDraw(canvas: Canvas) {
                    drawable.setBounds(0, 0, width * 2, if (wide) 240 else 400)
                    drawable.draw(canvas)
                }
            }
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun looks(): List<Array<Any>> = AppStyle.entries.map { arrayOf<Any>(it.raw) }
    }
}
