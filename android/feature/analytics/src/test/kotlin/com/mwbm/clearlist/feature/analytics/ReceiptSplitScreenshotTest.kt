package com.mwbm.clearlist.feature.analytics

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.GrocerySplitRequest
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.inPlaceSheetWindow
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.captureScreen
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

// Receipt details' grocery split (holiday plan M9.9; new baselines only, src/test/screenshots/analytics/): Split This Receipt at the foot of a
// receipt, `Split With`, and "This receipt is already split.". iOS: ViewsReceiptDetailView.swift:613-627, ViewsGrocerySplitSheet.swift:333-365.

private val splitFlat = ClearList(name = "Flat", emoji = "🏠", isSharedRemotely = true)
private val splitWeekend = ClearList(name = "Weekend", emoji = "🏕️", isSharedRemotely = true)

@Composable
private fun SplitFrame(
    dark: Boolean,
    rtl: Boolean,
    content: @Composable () -> Unit,
) {
    ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = dark) {
        CompositionLocalProvider(
            LocalSheetWindow provides inPlaceSheetWindow(62.dp),
            LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        ) { content() }
    }
}

/** The receipt at its foot with Split This Receipt, `Split With`, and "already split": light, dark and right to left. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = ANALYTICS_QUALIFIERS)
class ReceiptSplitScreenshotTest : LondonTest() {
    @get:Rule
    val compose = createComposeRule()

    private fun foot(
        name: String,
        dark: Boolean = false,
        rtl: Boolean = false,
    ) {
        val scroll = ScrollState(Int.MAX_VALUE)
        compose.setContentForCapture {
            SplitFrame(dark, rtl) {
                ReceiptDetailFrame(
                    ReceiptSamples.detail().copy(splitLists = listOf(splitFlat)),
                    ReceiptDetailActions(onBuyAgain = {}),
                    scroll = scroll,
                )
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/analytics/$name.png")
    }

    private fun splitWith(
        name: String,
        dark: Boolean = false,
        rtl: Boolean = false,
    ) {
        compose.setContentForCapture {
            SplitFrame(dark, rtl) {
                ReceiptDetailFrame(
                    ReceiptSamples.detail().copy(splitLists = listOf(splitFlat, splitWeekend), choosingList = true),
                    ReceiptDetailActions(onBuyAgain = {}),
                )
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/analytics/$name.png")
    }

    @Test
    fun splitButton() = foot("receipt-split")

    @Test
    fun splitButtonDark() = foot("receipt-split-dark", dark = true)

    @Test
    fun splitButtonRightToLeft() = foot("receipt-split-rtl", rtl = true)

    @Test
    fun splitWith() = splitWith("receipt-split-with")

    @Test
    fun splitWithDark() = splitWith("receipt-split-with-dark", dark = true)

    @Test
    fun splitWithRightToLeft() = splitWith("receipt-split-with-rtl", rtl = true)

    @Test
    fun alreadySplit() {
        compose.setContentForCapture {
            SplitFrame(dark = false, rtl = false) {
                ReceiptDetailFrame(
                    ReceiptSamples
                        .detail()
                        .copy(
                            splitLists = listOf(splitFlat),
                            alreadySplit = GrocerySplitRequest(splitFlat, GrocerySplitRequest.Kind.Open(UUID.randomUUID())),
                        ),
                    ReceiptDetailActions(onBuyAgain = {}),
                )
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureScreen("src/test/screenshots/analytics/receipt-already-split.png")
    }
}

/** `Split With` at the largest font scale. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = ANALYTICS_QUALIFIERS, fontScale = 2.0f)
class ReceiptSplitLargeTextScreenshotTest : LondonTest() {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun splitWithAtFontScale2() {
        compose.setContentForCapture {
            SplitFrame(dark = false, rtl = false) {
                ReceiptDetailFrame(
                    ReceiptSamples.detail().copy(splitLists = listOf(splitFlat, splitWeekend), choosingList = true),
                    ReceiptDetailActions(onBuyAgain = {}),
                )
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/analytics/receipt-split-with-font-2.png")
    }
}
