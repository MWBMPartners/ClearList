package com.mwbm.clearlist.feature.cooking

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.styledCard

/** Cooking's big buttons: at least 52 high, and their words wrap. */
@Composable
internal fun CookingButton(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = ClearlistTheme.colors
    val shape = RoundedCornerShape(ClearlistTheme.metrics.cardRadius)
    Box(
        modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.4f)
            .clip(shape)
            .background(if (primary) colors.cta else colors.field, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 52.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val text = if (primary) colors.onCta else colors.accent
        BasicText(title, style = appText(18f, text, FontWeight.SemiBold).copy(textAlign = TextAlign.Center))
    }
}

/** A button of words alone, 48 high. */
@Composable
internal fun CookingTextButton(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    symbol: String? = null,
) {
    val accent = ClearlistTheme.colors.accent
    Row(
        modifier
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (symbol != null) Symbol(symbol, 15f, accent, Modifier.padding(end = 8.dp))
        BasicText(title, style = appText(15f, accent, FontWeight.Medium))
    }
}

@Composable
internal fun CookingCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .styledCard()
            .padding(16.dp),
        verticalArrangement =
            androidx.compose.foundation.layout.Arrangement
                .spacedBy(8.dp),
        content = content,
    )
}

/** A card's or a section's heading, for TalkBack too. */
@Composable
internal fun CookingHeading(
    text: String,
    modifier: Modifier = Modifier,
) {
    BasicText(
        text,
        modifier.fillMaxWidth().semantics { heading() },
        style = appText(13f, ClearlistTheme.colors.textSecondary, FontWeight.SemiBold),
    )
}

/** A line with its symbol, in the secondary or the warning colour. */
@Composable
internal fun CookingNote(
    text: String,
    symbol: String,
    modifier: Modifier = Modifier,
    warning: Boolean = false,
) {
    val color = if (warning) WarningText.color() else ClearlistTheme.colors.textSecondary
    Row(modifier.fillMaxWidth()) {
        Symbol(symbol, 14f, color, Modifier.padding(end = 8.dp, top = 2.dp))
        BasicText(text, style = appText(14f, color))
    }
}

@Composable
internal fun CookingText(
    text: String,
    size: Float,
    modifier: Modifier = Modifier,
    secondary: Boolean = false,
    weight: FontWeight = FontWeight.Normal,
) {
    val colors = ClearlistTheme.colors
    BasicText(text, modifier, style = appText(size, if (secondary) colors.textSecondary else colors.text, weight))
}
