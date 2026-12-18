package com.mwbm.clearlist.feature.listdetail

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Contrast
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.featureslogic.ShakeSuggest
import kotlinx.coroutines.launch

/**
 * "Forgotten something? 🤔" (iOS `ShakeSuggestSheet`, ViewsShakeSuggestSheet.swift), after a shake on a grocery list:
 * at the medium detent with iOS's own grabber drawn in it (`presentationDragIndicator(.hidden)`), the title, "Based on
 * your past purchases" or "Common items people forget", the suggestions as a two-column grid of chips, and "Dismiss"
 * (or "Done · 2 added" in the list's colour once anything's added). A chip's tap adds it at once ([onAdd], its index):
 * it fills with the list's colour and ticks, and can't be added again. However the sheet goes (the button, a drag,
 * Back), [onDismiss] runs once.
 */
@Composable
internal fun ShakeSheet(
    sheet: ShakeSuggest.Sheet,
    accent: Color,
    onAdd: (index: Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val state = rememberClearlistSheetState(listOf(SheetDetent.Medium))
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            state.hide()
            dismiss()
        }
    }
    val title = stringResource(R.string.shake_title)
    // iOS 26's medium sheet is glass over the list: flat here, in the grey it averages to (shake-*: #ECECEC, #1E1E1E in
    // dark), as the other medium sheets draw it.
    val glass = if (tokens.darkMode) Color(0xFF1E1E1E) else Color(0xFFECECEC)
    LocalSheetWindow.current.Show(state, { dismiss() }, showsGrabber = false, containerColor = glass) {
        Column(Modifier.fillMaxSize().semantics { paneTitle = title }, horizontalAlignment = Alignment.CenterHorizontally) {
            // iOS's own grabber (systemGray4, 36 × 4, 12 down).
            Box(
                Modifier
                    .padding(top = 12.dp)
                    .size(36.dp, 4.dp)
                    .background(tokens.system.gray4, StyleMetrics.Capsule),
            )
            Column(
                Modifier.padding(top = 16.dp, bottom = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BasicText(title, style = appText(20f, colors.text, FontWeight.Bold), maxLines = 1)
                BasicText(
                    stringResource(if (sheet.isPersonalized) R.string.shake_personalized else R.string.shake_common),
                    style = appText(14f, colors.textSecondary).copy(textAlign = TextAlign.Center),
                )
            }
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                sheet.suggestions.withIndex().chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        pair.forEach { (index, suggestion) ->
                            ShakeChip(suggestion, accent, Modifier.weight(1f)) { onAdd(index) }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            Spacer(Modifier.weight(1f).heightIn(min = 20.dp))
            val added = sheet.addedCount
            BasicText(
                if (added == 0) stringResource(R.string.shake_dismiss) else stringResource(R.string.shake_done, added),
                Modifier
                    .padding(start = 20.dp, end = 20.dp, bottom = 32.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (added == 0) colors.field else accent, RoundedCornerShape(14.dp))
                    .clickable(role = Role.Button, onClick = close)
                    .padding(vertical = 14.dp),
                // On the list's colour, white or black, whichever reads (white on a light list colour was 2.4:1).
                style =
                    appText(16f, if (added == 0) colors.textSecondary else Contrast.textOn(accent), FontWeight.SemiBold)
                        .copy(textAlign = TextAlign.Center),
            )
        }
    }
}

/**
 * A suggestion (iOS `ShakeChip`): ⊕ and the name on the field colour with a systemGray4 rim; added, the list's colour
 * with a tick and the name in semibold, white or black, whichever reads ([Contrast.textOn]), springing across
 * (response 0.3, damping 0.7). TalkBack reads it as a button, selected once added.
 */
@Composable
private fun ShakeChip(
    suggestion: ShakeSuggest.Suggestion,
    accent: Color,
    modifier: Modifier,
    onAdd: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val shape = RoundedCornerShape(12.dp)
    val added = suggestion.isAdded
    val onAccent = Contrast.textOn(accent)
    Row(
        modifier
            .clip(shape)
            .background(if (added) accent else colors.field, shape)
            .border(1.dp, if (added) accent else tokens.system.gray4, shape)
            .clickable(role = Role.Button, onClick = onAdd)
            // "Selected" once added; not "Not selected" on every other suggestion, where iOS says nothing.
            .semantics { if (added) selected = true }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedContent(
            added,
            Modifier.width(22.dp),
            transitionSpec = {
                (scaleIn(ClearlistMotion.iosSpring(0.3, 0.7)) + fadeIn()) togetherWith
                    (scaleOut(ClearlistMotion.iosSpring(0.3, 0.7)) + fadeOut())
            },
            contentAlignment = Alignment.Center,
            label = "shake chip",
        ) { isAdded ->
            if (isAdded) Symbol("checkmark.circle.fill", 18f, onAccent) else Symbol("plus.circle", 18f, colors.textSecondary)
        }
        BasicText(
            suggestion.name,
            Modifier.weight(1f),
            style = appText(15f, if (added) onAccent else colors.text, if (added) FontWeight.SemiBold else FontWeight.Normal),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
