package com.mwbm.clearlist.feature.itemdetail

import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import coil3.ImageLoader
import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Size
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.network.LinkPreview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import kotlin.coroutines.EmptyCoroutineContext

/**
 * iOS `LinkPreviewTests.aHugePictureIsDecodedAtTheCardSizeNotItsOwn` and `aKnownPictureLoadsWithNoNetworkAndDownsampled`: the
 * preview's picture is decoded at the size the card draws it (iOS `ImageDownsampler`; Android hands the bytes to Coil, which
 * decodes to the size its view measures), never at its own, and bytes already in hand need no request. A recording interceptor
 * on the real card's loader sees what Coil was asked for and what it decoded.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class LinkPictureDecodePortTest {
    @get:Rule
    val compose = createComposeRule()

    private class Seen {
        val sizes = mutableListOf<Size>()
        val decoded = mutableListOf<Pair<Int, Int>>()
    }

    private fun png(
        width: Int,
        height: Int,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGB_565)
        bitmap.eraseColor(0xFF5B7DB1.toInt())
        return ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    /** Draws Item Details' link card with [bytes] as its picture, and what the loader decoded for it. */
    private fun decodedFor(bytes: ByteArray): Seen {
        val seen = Seen()
        val interceptor =
            object : Interceptor {
                override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                    seen.sizes += chain.size
                    val result = chain.proceed()
                    (result as? SuccessResult)?.image?.let { seen.decoded += it.width to it.height }
                    return result
                }
            }
        val state =
            ItemGallery
                .state(ItemGallery.loml, ItemGallery.play.copy(link = "https://www.johnlewis.com/kettle/p123"))
                .copy(linkPreview = LinkPreview(title = "Le Creuset Signature Kettle"), linkPicture = LinkPicture(bytes))
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(
                    LocalSheetWindow provides inPlaceSheetWindow(),
                    LocalItemDetailZone provides ItemGallery.ZONE,
                    LocalPhotoImageLoader provides
                        ImageLoader
                            .Builder(LocalContext.current)
                            .coroutineContext(EmptyCoroutineContext)
                            .allowHardware(false)
                            .components { add(interceptor) }
                            .build(),
                ) {
                    ItemDetailSheet(state, ItemDetailActions(), onDismiss = {}, initialDetent = SheetDetent.Large)
                }
            }
        }
        compose.waitForIdle()
        return seen
    }

    @Test
    fun `a huge picture is decoded at the card size not its own`() {
        val seen = decodedFor(png(4000, 3000))
        assertTrue("the picture was decoded", seen.decoded.isNotEmpty())
        val (width, height) = seen.decoded.last()
        // The card is 160 dp tall and the sheet's width across: far below the picture's own 4000 x 3000.
        assertTrue("decoded $width x $height", maxOf(width, height) < 1_000)
        assertTrue("decoded $width x $height", maxOf(width, height) >= 160)
    }

    @Test
    fun `a known picture loads with no network and downsampled`() {
        // The bytes are in hand (iOS seeds its image loader): Coil is given them as the request's data and fetches nothing.
        val seen = decodedFor(png(3000, 2000))
        assertEquals(1, seen.decoded.size)
        val (width, height) = seen.decoded.single()
        assertTrue("decoded $width x $height", maxOf(width, height) < 1_000)
    }
}
