package com.mwbm.clearlist.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.ask.AskCommandCard
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.styledCard

/** Buttons side by side while they fit, else one under another (the largest text sizes). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AskFlow(
    modifier: Modifier = Modifier,
    content: @Composable FlowRowScope.() -> Unit,
) {
    FlowRow(
        modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

@Composable
internal fun AskButton(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    prominent: Boolean = false,
    enabled: Boolean = true,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val shape = RoundedCornerShape(tokens.metrics.fieldRadius)
    Box(
        modifier
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .background(if (prominent) colors.accentFill else colors.field, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            title,
            style =
                appText(15f, if (prominent) colors.onAccentFill else colors.accent, FontWeight.SemiBold)
                    .copy(textAlign = TextAlign.Center),
        )
    }
}

/** What a command did, or offers to do, under the box. */
@Composable
internal fun AskCommandCardView(
    card: AskCommandCard,
    onPress: (AskCommandCard.Press) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val context = LocalContext.current
    val close = stringResource(R.string.ask_close)
    Column(
        Modifier
            .fillMaxWidth()
            .styledCard()
            .testTag("ask-card")
            .padding(start = 14.dp, end = 2.dp, bottom = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            BasicText(
                askString(context, card.title),
                Modifier
                    .weight(1f)
                    .padding(top = 14.dp)
                    .semantics {
                        heading()
                        liveRegion = LiveRegionMode.Polite
                    },
                style = appText(15f, colors.text, FontWeight.SemiBold),
            )
            Box(
                Modifier
                    .size(48.dp)
                    .clickable(role = Role.Button) { onPress(AskCommandCard.Press.Dismiss) }
                    .semantics { contentDescription = close },
                contentAlignment = Alignment.Center,
            ) { Symbol("xmark", 13f, colors.textTertiary) }
        }
        for (row in card.rows) {
            val words = askString(context, row.text)
            val listId = row.listId
            val modifier =
                if (listId == null) {
                    Modifier.padding(end = 12.dp)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { onPress(AskCommandCard.Press.Open(listId)) }
                        .heightIn(min = 48.dp)
                        .padding(end = 12.dp)
                }
            Box(modifier, contentAlignment = Alignment.CenterStart) {
                BasicText(words, style = appText(14f, colors.textSecondary))
            }
        }
        if (card.buttons.isNotEmpty()) {
            AskFlow(Modifier.padding(end = 12.dp)) {
                for (button in card.buttons) {
                    AskButton(askString(context, button.title), { onPress(button.press) }, prominent = button.prominent)
                }
            }
        }
    }
}
