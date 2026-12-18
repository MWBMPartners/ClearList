package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.type.AppFont

/**
 * The AI hint (iOS `AIHintBanner`, ViewsComponentsAIHintBanner.swift): yellow `sparkles` (14), [message] in secondary
 * text (13), and the `xmark` (11 medium, tertiary) in a 48 dp target (iOS 44) that overhangs the banner above and below
 * (iOS's `.padding(.vertical, -12)`), "Dismiss Tip" for TalkBack; 12 across and 8 down inside, on the field colour with
 * corners of 10, 16 in from its container's edges. The screen shows it only while AI & Automation is on and its hint
 * hasn't been dismissed (`clearlist.ai.hint.*.dismissed`).
 */
@Composable
public fun AiHintBanner(
    message: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val label = stringResource(R.string.ai_hint_dismiss)
    val sparkles = symbolSize(14f)
    val xmark = symbolSize(11f)
    Row(
        modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .background(tokens.colors.field, RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SymbolIcon("sparkles", null, tokens.system.yellow, size = sparkles)
        BasicText(message, Modifier.weight(1f), style = AppFont.app(13f).copy(color = tokens.colors.textSecondary))
        Box(
            Modifier
                .layout { measurable, constraints ->
                    // 48 tall to touch (iOS 44), 20 in the row, as iOS's negative padding lays it out.
                    val placeable = measurable.measure(constraints)
                    val overhang = OVERHANG.roundToPx()
                    layout(placeable.width, placeable.height - 2 * overhang) { placeable.placeRelative(0, -overhang) }
                }.size(MinTouch)
                .clickable(interactionSource = null, indication = ripple(bounded = false), role = Role.Button, onClick = onDismiss)
                .semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) { SymbolIcon("xmark", null, tokens.colors.textTertiary, size = xmark) }
    }
}

private val OVERHANG = 14.dp
