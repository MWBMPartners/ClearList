package com.mwbm.clearlist.core.designsystem.screenshot

import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.ListDetailBackground
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.model.ListType

/** The design's lists (iOS `StyleGallery`), for components that show a list's colour or icon. */
object GalleryLists {
    data class GalleryList(
        val name: String,
        val emoji: String,
        val type: ListType,
        val hex: String,
    )

    val groceries = GalleryList("Groceries", "🛒", ListType.GROCERY, "#34C759")
    val packing = GalleryList("Generic packing", "🧳", ListType.PACKING, "#FF9500")
    val loml = GalleryList("Things to do with the LOML", "❤️", ListType.TODO, "#FF2D55")
    val example = GalleryList("Example", "💼", ListType.GENERAL, "#007AFF")
    val weekend = GalleryList("Weekend away", "🏕️", ListType.PACKING, "#5856D6")
    val all = listOf(groceries, packing, loml, example, weekend)
}

/** What a list's screen draws behind its rows: Native pure white or black, Tint its surface sheet, else the canvas. */
@Composable
fun listBackground(): Color {
    val tokens = ClearlistTheme.tokens
    return when (tokens.metrics.listDetail.background) {
        ListDetailBackground.PLAIN -> if (tokens.darkMode) Color.Black else Color.White
        ListDetailBackground.LIST_WASH -> tokens.colors.surface
        ListDetailBackground.CANVAS -> tokens.colors.canvas
    }
}

/**
 * Shows [content] and makes sure its window has drawn it. Robolectric sometimes leaves a Compose window that opens
 * after another in the same run undrawn (the capture is only the window background, and waiting doesn't help), so
 * the view is invalidated and the main looper idled before anything is captured.
 */
fun ComposeContentTestRule.setContentForCapture(content: @Composable () -> Unit) {
    var view: View? = null
    setContent {
        view = LocalView.current
        content()
    }
    runOnUiThread { view?.invalidate() }
    waitForIdle()
}

/** A 360 dp column of a component's states on [background], each under a small caption naming it. */
@Composable
fun ComponentFrame(
    background: Color = ClearlistTheme.colors.canvas,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier
            .width(360.dp)
            .background(background)
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/** A state's name, small and quiet, so a reviewer knows what each strip shows. */
@Composable
fun Caption(text: String) {
    val style = ClearlistTheme.style
    BasicText(
        "${text.uppercase()} · ${style.raw}",
        Modifier.padding(horizontal = 16.dp),
        style = AppFont.appNumber(ClearlistStyle.LEDGER, 9f).copy(color = ClearlistTheme.colors.textTertiary),
    )
}
