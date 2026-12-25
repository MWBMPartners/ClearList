package com.mwbm.clearlist.core.designsystem.component

import android.content.Context
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** The pictures in the assets: every drawing readable on its 48 × 48 square (iOS `ItemIconTests`). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ItemIconTest {
    @Test
    fun everyDrawingCanBeReadAndStaysOnItsSquare() {
        val assets = ApplicationProvider.getApplicationContext<Context>().assets
        val text = assets.open("item-icons.txt").bufferedReader().use { it.readText() }
        val drawings = text.lines().filter { it.isNotEmpty() }.map { it.split('|', limit = 3) }
        assertTrue(drawings.size > 3000)
        val square = RectF(-0.01f, -0.01f, 48.01f, 48.01f)
        for ((name, _, drawing) in drawings) {
            val paths = ItemIcons.paths(drawing)
            assertEquals(name, 4, paths.size)
            assertTrue(name, paths.any { !it.isEmpty })
            for (path in paths) {
                // Points on the lines themselves (fraction, x, y), not the curves' control points, which may lie outside.
                val points = path.approximate(0.1f)
                for (at in points.indices step 3) {
                    assertTrue("$name: ${points[at + 1]}, ${points[at + 2]}", square.contains(points[at + 1], points[at + 2]))
                }
            }
        }
    }

    /** Pictures Next to Items: off, not even an emoji someone chose (iOS `ItemIconTests`). */
    @Test
    fun picturesOffShowNothing() {
        val library = ItemIcons.library(ApplicationProvider.getApplicationContext())
        val on = ItemPictures(library, ItemPictureSettings())
        assertEquals("🐙", on.named("Zzqx", "🐙")?.emoji)
        assertNotNull(on.named("Milk")?.drawing)
        // With no item behind the name, the emoji the person saved for it.
        assertEquals("🐙", ItemPictures(library, ItemPictureSettings(remembered = mapOf("zzqx" to "🐙"))).named("Zzqx")?.emoji)
        val off = ItemPictures(library, ItemPictureSettings(isOn = false))
        assertNull(off.named("Zzqx", "🐙"))
        assertNull(off.named("Milk"))
    }
}
