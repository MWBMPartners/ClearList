package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formTextStyle
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle

/**
 * A group screen's page: the style's canvas, a bar with the [title] and its buttons, and the scrolling [content]
 * (iOS `NavigationStack` pages over `styledCanvas()`). Every screen of this module is one, so each follows the five styles
 * through the same tokens.
 */
@Composable
internal fun GroupsPage(
    title: String,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(modifier.fillMaxSize().background(colors.canvas)) {
        SheetBar(title = title, height = 56.dp, leading = leading, trailing = trailing)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) { content() }
    }
}

/** The bar's text button: [text] in the style's accent on the glass capsule. */
@Composable
internal fun BarButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    bold: Boolean = false,
) {
    val colors = ClearlistTheme.colors
    SheetButton(
        text = text,
        style = appText(17f, if (enabled) colors.accent else formSecondaryText(), if (bold) FontWeight.SemiBold else FontWeight.Normal),
        modifier = modifier,
        enabled = enabled,
        onClick = onClick,
    )
}

/** A line under a section, in the Form's footer type. */
@Composable
internal fun Footnote(
    text: String,
    modifier: Modifier = Modifier,
) {
    BasicText(
        text,
        modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 8.dp),
        style = formTextStyle(AppTextStyle.FOOTNOTE, ClearlistTheme.colors.text.copy(alpha = 0.6f)),
    )
}

/** A section header above a form card, in the style's section-title look through the Form's own header type. */
@Composable
internal fun SectionLabel(
    text: String,
    modifier: Modifier = Modifier,
) {
    BasicText(
        if (ClearlistTheme.metrics.capitalHeaders) text.uppercase() else text,
        modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 24.dp, bottom = 6.dp),
        style = formTextStyle(AppTextStyle.FOOTNOTE, ClearlistTheme.colors.textSecondary),
    )
}

/** A person's initials on a small circle: who is in a shared group, and who ticked. */
@Composable
internal fun Initials(
    name: String,
    modifier: Modifier = Modifier,
    size: Dp = 28.dp,
    fill: Color = ClearlistTheme.colors.accent,
) {
    val colors = ClearlistTheme.colors
    val letters =
        name
            .trim()
            .split(' ')
            .filter { it.isNotEmpty() }
            .take(2)
            .joinToString("") { it.first().uppercase() }
    Box(
        modifier.size(size).clip(CircleShape).background(fill.copy(alpha = 0.18f), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(letters.ifEmpty { "?" }, style = appText(size.value * 0.42f, colors.text, FontWeight.SemiBold))
    }
}

/** A trailing role or state tag on a row: a small text in the secondary colour. */
@Composable
internal fun Tag(
    text: String,
    modifier: Modifier = Modifier,
) {
    BasicText(text, modifier, style = formBody(formSecondaryText()), maxLines = 1)
}

/** Two items side by side with the gap a row uses. */
@Composable
internal fun RowGap(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { content() }
}

@Composable
internal fun Gap(width: Dp) = Spacer(Modifier.width(width))
