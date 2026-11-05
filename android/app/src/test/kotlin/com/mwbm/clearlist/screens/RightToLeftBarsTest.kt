package com.mwbm.clearlist.screens

import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.ReceiptPhoto
import com.mwbm.clearlist.core.featureslogic.OcrFragment
import com.mwbm.clearlist.feature.receipts.ReceiptImages
import com.mwbm.clearlist.feature.receipts.ReceiptTextRecognizer
import com.mwbm.clearlist.feature.receipts.ReceiptsModule
import dagger.hilt.android.testing.BindValue
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import dagger.hilt.android.testing.UninstallModules
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import com.mwbm.clearlist.feature.itemdetail.R as ItemR
import com.mwbm.clearlist.feature.receipts.R as ReceiptsR
import com.mwbm.clearlist.feature.settings.R as SettingsR

/**
 * A sheet's bar right to left (ar-XB), as UIKit lays out a navigation bar's items: the leading one (Cancel) on the right,
 * the trailing one (Done) on the left. The bars placed theirs from the left whatever the direction (iteration 115:
 * Scan List on the emulator in ar-XB, and `RightToLeftScreensTest`'s Item Details and Settings had recorded it).
 */
@HiltAndroidTest
@UninstallModules(ReceiptsModule::class)
@Config(application = HiltTestApplication::class, qualifiers = "ar-rXB-w360dp-h780dp-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class RightToLeftBarsTest : MainScreensTest() {
    @BindValue
    @JvmField
    val images: ReceiptImages =
        object : ReceiptImages {
            override suspend fun load(uri: Uri): Bitmap = createBitmap(8, 8)

            override fun photo(bitmap: Bitmap): ReceiptPhoto = error("Scan List reads the text itself")
        }

    @BindValue
    @JvmField
    val recognizer: ReceiptTextRecognizer = ReceiptTextRecognizer { listOf(OcrFragment("milk", 1f, null)) }

    /** Where the button reading [label] sits across the window: 0 at its left edge, 1 at its right. */
    private fun across(
        @StringRes label: Int,
    ): Float {
        val window = compose.onAllNodes(isRoot()).fetchSemanticsNodes().maxOf { it.boundsInRoot.width }
        val button = compose.onAllNodes(hasText(word(label)) and hasClickAction()).fetchSemanticsNodes().last()
        return button.boundsInRoot.center.x / window
    }

    @Test
    fun `Item Details' Done is on the left`() {
        open(Screen.ITEM_DETAILS)
        assertTrue("Done at ${across(ItemR.string.item_done)} across", across(ItemR.string.item_done) < 0.5f)
    }

    @Test
    fun `Settings' Done is on the left`() {
        open(Screen.SETTINGS)
        assertTrue("Done at ${across(SettingsR.string.settings_done)} across", across(SettingsR.string.settings_done) < 0.5f)
    }

    @Test
    fun `Scan List's Cancel is on the right`() {
        open(Screen.SCAN_TEXT)
        assertTrue("Cancel at ${across(ReceiptsR.string.ocr_cancel)} across", across(ReceiptsR.string.ocr_cancel) > 0.5f)
    }
}
