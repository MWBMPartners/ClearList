package com.mwbm.clearlist.feature.receipts

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.createBitmap
import androidx.core.graphics.get
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.GraphicsMode

/**
 * Port of iOS `Cycle1ShoppingReceiptTests.everyUIImageOrientationMapsToCG` (Cycle1ShoppingReceiptTests.swift): iOS maps each of
 * UIKit's eight orientations to Core Graphics' before Vision reads the photo, so no turn or mirror is lost. Android's photo arrives
 * with its EXIF orientation (the same eight values, 1 to 8, that `CGImagePropertyOrientation` has), and [ReceiptBitmaps.upright]
 * turns each one the right way up before ML Kit reads it. A photo with a red corner, stored as each orientation says, must come out
 * with that corner where the orientation puts it, at the size it gives, and the eight outcomes must all differ.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReceiptOrientationPortTest {
    private val width = 60
    private val height = 40

    /** A white photo whose stored top-left corner is a red block. */
    private fun photo(): Bitmap =
        createBitmap(width, height).apply {
            eraseColor(Color.WHITE)
            for (x in 0 until 10) for (y in 0 until 10) setPixel(x, y, Color.RED)
        }

    /** Which corner of the upright picture holds the stored top-left: 0 top-left, 1 top-right, 2 bottom-right, 3 bottom-left. */
    private fun redCorner(bitmap: Bitmap): Int {
        val inset = 4
        val corners =
            listOf(
                inset to inset,
                bitmap.width - 1 - inset to inset,
                bitmap.width - 1 - inset to bitmap.height - 1 - inset,
                inset to bitmap.height - 1 - inset,
            )
        val red =
            corners.indices.filter {
                val pixel = bitmap[corners[it].first, corners[it].second]
                Color.red(pixel) > 200 && Color.green(pixel) < 80
            }
        assertEquals("exactly one red corner", 1, red.size)
        return red.single()
    }

    @Test
    fun everyUIImageOrientationMapsToCG() {
        // (EXIF orientation, the upright picture's width and height, where the stored top-left lands)
        val expected =
            listOf(
                Triple(ExifInterface.ORIENTATION_NORMAL, width to height, 0),
                Triple(ExifInterface.ORIENTATION_FLIP_HORIZONTAL, width to height, 1),
                Triple(ExifInterface.ORIENTATION_ROTATE_180, width to height, 2),
                Triple(ExifInterface.ORIENTATION_FLIP_VERTICAL, width to height, 3),
                Triple(ExifInterface.ORIENTATION_TRANSPOSE, height to width, 0),
                // A phone held upright records a quarter turn (6, iOS's `.right`): read without it, the receipt is sideways.
                Triple(ExifInterface.ORIENTATION_ROTATE_90, height to width, 1),
                Triple(ExifInterface.ORIENTATION_TRANSVERSE, height to width, 2),
                Triple(ExifInterface.ORIENTATION_ROTATE_270, height to width, 3),
            )
        assertEquals((1..8).toList(), expected.map { it.first })
        val outcomes =
            expected.map { (orientation, size, corner) ->
                val upright = ReceiptBitmaps.upright(photo(), orientation)
                assertEquals("orientation $orientation", size, upright.width to upright.height)
                assertEquals("orientation $orientation", corner, redCorner(upright))
                size to corner
            }
        assertEquals(8, outcomes.toSet().size)
    }
}
