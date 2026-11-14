package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performScrollToIndex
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
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

// The grocery split's sheet (holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md §1.7.2): "Matching items to people…" and
// the Split Receipt editor with Who Had What, over the iOS UI test's shop. New baselines only, under src/test/screenshots/bills/.
// iOS: ViewsGrocerySplitSheet.swift, ViewsBillEditorView.swift:288-348.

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
        ) { Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() } }
    }
}

/** Where and When (4 items: its head and 3 rows) and Lines (5) come first, so Who Had What's head is item 9, and the list brings it to the top. */
private fun SemanticsNodeInteractionsProvider.scrollToWhoHadWhat() {
    onNode(hasScrollToIndexAction()).performScrollToIndex(9)
}

private val splitTarget = ClearList(name = "Split shop", isSharedRemotely = true)

@Composable
private fun Matching() {
    GrocerySplitContent(
        GrocerySplitRequest(splitTarget, GrocerySplitRequest.Kind.Open(UUID.randomUUID())),
        GrocerySplitState(),
        onSaved = {},
        onAlreadySplit = {},
        onOpenSplit = {},
        onDismissAlreadySplit = {},
        onClosed = {},
    )
}

@Composable
private fun SplitEditor() {
    BillSheet(onDismiss = {}, dismissible = false) {
        BillEditorPage(BillEditorState(form = splitShopForm(), loaded = true), BillEditorActions(), {}, {}, {})
    }
}

/** Matching, and the Split Receipt editor scrolled to Who Had What: light, dark and right to left. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SPLIT_QUALIFIERS)
class GrocerySplitScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private fun matching(
        name: String,
        dark: Boolean = false,
        rtl: Boolean = false,
    ) {
        compose.mainClock.autoAdvance = false
        compose.setContentForCapture { SplitFrame(dark, rtl) { Matching() } }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/bills/$name.png")
    }

    private fun editor(
        name: String,
        dark: Boolean = false,
        rtl: Boolean = false,
    ) {
        compose.setContentForCapture { SplitFrame(dark, rtl) { SplitEditor() } }
        compose.waitForIdle()
        compose.scrollToWhoHadWhat()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/bills/$name.png")
    }

    @Test
    fun matching() = matching("split-matching")

    @Test
    fun matchingDark() = matching("split-matching-dark", dark = true)

    @Test
    fun matchingRightToLeft() = matching("split-matching-rtl", rtl = true)

    @Test
    fun editor() = editor("split-editor")

    @Test
    fun editorDark() = editor("split-editor-dark", dark = true)

    @Test
    fun editorRightToLeft() = editor("split-editor-rtl", rtl = true)
}

/** The same at the largest font scale: the rows stack the who under the name. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = SPLIT_QUALIFIERS, fontScale = 2.0f)
class GrocerySplitLargeTextScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun matchingAtFontScale2() {
        compose.mainClock.autoAdvance = false
        compose.setContentForCapture { SplitFrame(dark = false, rtl = false) { Matching() } }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/bills/split-matching-font-2.png")
    }

    @Test
    fun editorAtFontScale2() {
        compose.setContentForCapture { SplitFrame(dark = false, rtl = false) { SplitEditor() } }
        compose.waitForIdle()
        compose.scrollToWhoHadWhat()
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/bills/split-editor-font-2.png")
    }
}
