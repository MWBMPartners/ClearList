package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.catalog.ListIcon
import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.ListColors
import com.mwbm.clearlist.core.designsystem.component.ListColourSwatches
import com.mwbm.clearlist.core.designsystem.component.ListKindPicker
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.launch

/**
 * More ▸ Icon & Colour (iOS `ListLookSheet`, ViewsComponentsListKinds.swift:245-330) for [list] as stored now: at the
 * medium detent (large too) with the grabber, "Icon & Colour" and Done, then the list's icon on its 76 × 76 tile, the
 * kinds (New List's picker, in the list's colour, the list's kind chosen) and the ten colours. A kind sets the list's
 * emoji (its type stays as it is) and a colour its accent, at once ([onPickKind], [onPickColour]); Done, a drag down
 * or Back slide it away and [onDismiss] runs.
 */
@Composable
internal fun ListLookSheet(
    list: ClearList,
    onPickKind: (ListKind) -> Unit,
    onPickColour: (String) -> Unit,
    onDismiss: () -> Unit,
    initialDetent: SheetDetent = SheetDetent.Medium,
) {
    val sheet = rememberClearlistSheetState(LOOK_DETENTS, initialDetent)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismiss()
        }
    }
    val tokens = ClearlistTheme.tokens
    val listColors = tokens.listColors(list.accentColorHex)
    val title = stringResource(R.string.look_title)
    LocalSheetWindow.current.Show(sheet, { dismiss() }, showsGrabber = true, containerColor = lookSheetBackground()) {
        Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
            SheetBar(title, height = FORM_BAR_HEIGHT, centre = FORM_BAR_CENTRE, trailing = {
                SheetButton(stringResource(R.string.list_done), appText(17f, tokens.colors.text, FontWeight.SemiBold), onClick = close)
            })
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                // The tile says nothing TalkBack doesn't hear from the chosen kind (iOS `accessibilityHidden`).
                Box(Modifier.fillMaxWidth().clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                    Box(Modifier.size(76.dp).background(listColors.tile, RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
                        Symbol(
                            ListIcon.symbol(list.emoji, list.listType),
                            34f,
                            ListColors.onTile(list.accentColorHex, ClearlistStyle.NATIVE, tokens.darkMode),
                            scales = false,
                        )
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionLabel(stringResource(R.string.look_icon))
                    ListKindPicker(ListKind.matching(list.emoji), listColors.base, onPickKind)
                }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionLabel(stringResource(R.string.look_colour))
                    ListColourSwatches(list.accentColorHex, onPickColour)
                }
            }
        }
    }
}

/** A section's label (iOS `sectionLabel`): 13 semibold, upper case, tracked 0.5, secondary. */
@Composable
private fun SectionLabel(title: String) {
    BasicText(
        title.uppercase(LocalLocale.current.platformLocale),
        style = appText(13f, ClearlistTheme.colors.textSecondary, FontWeight.SemiBold, tracking = 0.5f),
        maxLines = 1,
    )
}

/**
 * iOS 26's medium sheet, glass over the dimmed list, as it comes out over a list's screen: measured from
 * docs/ios-reference/components/look-*.
 */
@Composable
@ReadOnlyComposable
private fun lookSheetBackground(): Color = if (ClearlistTheme.tokens.darkMode) Color(0xFF1E1E1E) else Color(0xFFECECEC)

private val LOOK_DETENTS = listOf(SheetDetent.Medium, SheetDetent.Large)
