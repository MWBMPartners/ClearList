package com.mwbm.clearlist.feature.home

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.graphics.createBitmap
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.InMemoryAppSettings
import com.mwbm.clearlist.core.data.ReceiptPhotoLibrary
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.featureslogic.LibraryPhoto
import com.mwbm.clearlist.core.featureslogic.PhotoLibraryAccess
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

/** The photo the receipt-detected card offers in tests: tools/ios_gallery_receiptphoto.patch's till receipt. */
internal object ReceiptPhotoSamples {
    val photo: LibraryPhoto = LibraryPhoto("photo-1", "content://media/external/images/media/1", Instant.parse("2026-10-29T20:00:00Z"))

    /** iOS `StyleGallery.receiptImage()`: TESCO, five lines and the total, 600 × 900, in the platform's monospace. */
    fun image(): ImageBitmap {
        val bitmap = createBitmap(600, 900)
        val canvas = Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.WHITE)
        val title =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                textSize = 64f
                color = android.graphics.Color.BLACK
            }
        val body =
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = Typeface.MONOSPACE
                textSize = 34f
                color = android.graphics.Color.BLACK
            }
        // UIKit draws text from its top; Android from its baseline.
        canvas.drawText("TESCO", 205f, 60f - title.ascent(), title)
        val rows =
            listOf(
                "MILK" to "1.45",
                "BREAD" to "1.40",
                "EGGS" to "3.70",
                "BANANAS" to "0.95",
                "CHEDDAR" to "3.25",
                "" to "",
                "TOTAL" to "10.75",
            )
        rows.forEachIndexed { index, (name, price) ->
            val y = 220f + index * 70f - body.ascent()
            canvas.drawText(name, 50f, y, body)
            canvas.drawText(price, 550f - body.measureText(price), y, body)
        }
        return bitmap.asImageBitmap()
    }

    val thumbnails: ReceiptThumbnails = ReceiptThumbnails { image() }
}

/**
 * Home's receipt-detected card (iOS `receiptDetectedBanner`, ViewsHomeView.swift:631-678) and its view model over a
 * scripted photo library: the card's words, its TalkBack labels, where it sits, and what Scan and ✕ do; the setting
 * followed as iOS's `.onChange` follows it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = HOME_QUALIFIERS)
class ReceiptDetectedTest {
    @get:Rule
    val compose = createComposeRule()

    private val asked = mutableListOf<String>()
    private var detected by mutableStateOf<LibraryPhoto?>(ReceiptPhotoSamples.photo)
    private var cards by mutableStateOf(HomeCards())

    private fun show() {
        compose.setContent {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalReceiptThumbnails provides ReceiptPhotoSamples.thumbnails) {
                    HomeScreen(
                        HomeSamples.state(cards = cards),
                        HomeActions(
                            onScanDetectedReceipt = { asked += "scan" },
                            onDismissDetectedReceipt = { asked += "dismiss" },
                        ),
                        tabBar = {},
                        detectedReceipt = detected,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun `the card says what it found, and Scan and its ✕ say what they do`() {
        show()
        compose.onNodeWithTag(RECEIPT_DETECTED_TAG).assertIsDisplayed()
        compose.onNodeWithText("Receipt detected").assertIsDisplayed()
        compose.onNodeWithText("Found a receipt in your photos").assertIsDisplayed()
        compose.onNodeWithText("Scan").performClick()
        compose.onNodeWithContentDescription("Dismiss detected receipt").performClick()
        assertEquals(listOf("scan", "dismiss"), asked)
        detected = null
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        assertTrue(compose.onAllNodes(hasText("Receipt detected")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `it leads the cards, above Buy Again`() {
        cards = HomeCards(buyAgain = Receipt(storeName = "Tesco", receiptDate = HomeSamples.now, total = 2.0))
        show()
        val receipt = compose.onNodeWithText("Receipt detected").fetchSemanticsNode().boundsInRoot
        val buyAgain = compose.onNodeWithText("Buy Again").fetchSemanticsNode().boundsInRoot
        assertTrue("$receipt above $buyAgain", receipt.bottom <= buyAgain.top)
    }

    // The view model

    private val settings = InMemoryAppSettings()

    private inner class FakeLibrary : ReceiptPhotoLibrary {
        var reads = 0

        override fun access(asked: Boolean): PhotoLibraryAccess = PhotoLibraryAccess.AUTHORIZED

        override suspend fun recentPhotos(
            since: Instant,
            limit: Int,
        ): List<LibraryPhoto> = listOf(ReceiptPhotoSamples.photo)

        override suspend fun recognisedText(photo: LibraryPhoto): List<String> {
            reads++
            return listOf("TOTAL £10.75", "SUBTOTAL", "VAT", "CARD")
        }
    }

    private val library = FakeLibrary()
    private val store = ViewModelStore()

    @After
    fun tearDown() {
        store.clear()
        Dispatchers.resetMain()
    }

    private fun TestScope.viewModel(): ReceiptDetectedViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val clock = Clock.fixed(Instant.parse("2026-10-29T21:00:00Z"), ZoneOffset.UTC)
        return ViewModelProvider
            .create(
                store,
                viewModelFactory { initializer { ReceiptDetectedViewModel(settings, library, InMemoryPreferenceStore(), clock) } },
            )[
            "detected",
            ReceiptDetectedViewModel::class,
        ].also { runCurrent() }
    }

    @Test
    fun `it looks as Home shows only with the setting on, and Scan hands over the photo`() =
        runTest {
            val vm = viewModel()
            vm.shown()
            runCurrent()
            assertEquals(0, library.reads)
            assertNull(vm.state.value.photo)
            // Turned on in Settings: it looks at once.
            settings.set(AppSetting.AUTO_DETECT_RECEIPTS, true)
            runCurrent()
            assertEquals(ReceiptPhotoSamples.photo, vm.state.value.photo)
            assertEquals(ReceiptPhotoSamples.photo, vm.scan())
            runCurrent()
            assertNull(vm.state.value.photo)
            assertEquals(listOf(ReceiptPhotoSamples.photo.id), settings[AppSetting.DISMISSED_RECEIPT_PHOTOS])
        }

    @Test
    fun `the card goes when the setting goes off, and ✕ dismisses it`() =
        runTest {
            settings.set(AppSetting.AUTO_DETECT_RECEIPTS, true)
            val vm = viewModel()
            vm.shown()
            runCurrent()
            assertEquals(ReceiptPhotoSamples.photo, vm.state.value.photo)
            settings.set(AppSetting.AUTO_DETECT_RECEIPTS, false)
            runCurrent()
            assertNull(vm.state.value.photo)
            settings.set(AppSetting.AUTO_DETECT_RECEIPTS, true)
            runCurrent()
            assertEquals(ReceiptPhotoSamples.photo, vm.state.value.photo)
            vm.dismiss()
            runCurrent()
            assertNull(vm.state.value.photo)
            assertEquals(1, settings[AppSetting.RECEIPT_DISMISSAL_COUNT])
        }
}
