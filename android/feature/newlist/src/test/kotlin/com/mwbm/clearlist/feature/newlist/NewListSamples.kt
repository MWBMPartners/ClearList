package com.mwbm.clearlist.feature.newlist

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.featureslogic.NewListForm
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import java.util.UUID

/** The sheet's states for tests and screenshots: the iOS style gallery opens it with a grocery default and no templates or receipts. */
internal object NewListSamples {
    val grocery: NewListForm = NewListForm.start(ListType.GROCERY, defaultAccentHex = "")

    val opened: NewListState = NewListState(grocery)

    /** Two templates, as Home's gallery sample has them: "Weekly basics" (grocery, two items) and "Party basics". */
    val templates: List<NewListTemplate> =
        listOf(
            NewListTemplate(
                ClearList(
                    id = UUID.fromString("00000000-0000-4000-8000-000000000901"),
                    name = "Party basics",
                    emoji = "🎉",
                    listType = ListType.GENERAL,
                    accentColorHex = "#AF52DE",
                    isTemplate = true,
                ),
                itemCount = 1,
            ),
            NewListTemplate(
                ClearList(
                    id = UUID.fromString("00000000-0000-4000-8000-000000000900"),
                    name = "Weekly basics",
                    emoji = "🛒",
                    listType = ListType.GROCERY,
                    accentColorHex = "#34C759",
                    isTemplate = true,
                    budget = 80.0,
                ),
                itemCount = 2,
            ),
        )
}

/**
 * The sheet over a screen, drawn in place: 62 dp at the top and 34 dp at the foot stand in for the iPhone 17 Pro's
 * status bar and home indicator, so it lines up with docs/ios-reference/components/newlist-*.png. Large by default,
 * as iOS's is once the field's keyboard is up.
 */
@Composable
internal fun NewListFrame(
    state: NewListState,
    actions: NewListActions = NewListActions(),
    detent: SheetDetent = SheetDetent.Large,
    focusesName: Boolean = true,
    onDismiss: () -> Unit = {},
) {
    CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
        Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
            NewListSheet(
                state,
                actions,
                onDismiss = onDismiss,
                sheetState = rememberClearlistSheetState(NewListDetents, detent),
                focusesName = focusesName,
            )
        }
    }
}

/** Shows the sheet in [style], light or [dark]. */
internal fun ComposeContentTestRule.showNewList(
    style: ClearlistStyle,
    dark: Boolean,
    content: @Composable () -> Unit,
) {
    setContentForCapture { ClearlistTheme(style = style, darkMode = dark) { content() } }
}

/**
 * Shows [content] and makes sure its window has drawn it (the design system's `setContentForCapture`, M6b): Robolectric
 * sometimes leaves a Compose window that opens after another undrawn, so the view is invalidated and the main looper
 * idled before anything is captured.
 */
internal fun ComposeContentTestRule.setContentForCapture(content: @Composable () -> Unit) {
    var view: View? = null
    setContent {
        view = LocalView.current
        content()
    }
    runOnUiThread { view?.invalidate() }
    waitForIdle()
}

/** An iPhone 17 Pro's screen in dp (402 × 874 pt), at 1.5×, in British English as the iOS references were taken. */
internal const val IPHONE_QUALIFIERS: String = "en-rGB-w402dp-h874dp-hdpi"
