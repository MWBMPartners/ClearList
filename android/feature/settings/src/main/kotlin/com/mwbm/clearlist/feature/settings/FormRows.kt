package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormMetrics
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormRowTitle
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.SwipeActionsRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formCardColor
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formSeparator
import com.mwbm.clearlist.core.designsystem.component.formTertiaryLabel
import com.mwbm.clearlist.core.designsystem.component.formTextStyle
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle

// iOS 26's inset-grouped Form as Settings draws it (`styledList` and `styledRow`, UtilitiesStyle.swift:492-517), as the
// share sheet's lists (`:feature:sharing` GroupedList.kt), measured against docs/ios-reference/settings/settings-*:
// the design system's Form (FormSections, FormRow, FormToggleRow, FormValueRow), and Settings' own rows here.

/** A row's place in its section's card (iOS `RowPosition`): which corners it rounds, and whether a separator follows. */
internal typealias RowPosition = FormRowPosition

/**
 * A row with iOS swipe actions in a Form (SwiftUI `.swipeActions(edge: .trailing, allowsFullSwipe: false)` on a
 * section's row, or [allowsFullSwipe] for `.onDelete`'s, where a full swipe deletes): the row slides inside its card, which clips it and the [trailing] buttons it reveals to its rounded
 * corners; TalkBack offers each button as an action of the row ([SwipeActionsRow]).
 */
@Composable
internal fun SwipeFormRow(
    position: RowPosition,
    trailing: List<SwipeAction>,
    modifier: Modifier = Modifier,
    separatorStart: Dp = FormMetrics.CardPadding,
    vertical: Dp = FormMetrics.RowVerticalPadding,
    allowsFullSwipe: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = position.shape(FormMetrics.CardRadius)
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = FormMetrics.CardInset)
            .clip(shape),
    ) {
        SwipeActionsRow(modifier, trailing = trailing, allowsFullSwipeTrailing = allowsFullSwipe) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(formCardColor())
                    .formSeparator(position, separatorStart)
                    .heightIn(min = FormMetrics.RowMinHeight)
                    .padding(horizontal = FormMetrics.CardPadding, vertical = vertical),
                verticalAlignment = Alignment.CenterVertically,
                content = content,
            )
        }
    }
}

/**
 * A tappable row (iOS `Button` or `NavigationLink` in a Form): the title with its icon, then [value] (a
 * `LabeledContent`'s, which iOS 26 sets in the text colour, as settings-0's "£ GBP") and, for a push, the chevron. Off,
 * it greys out, as iOS dims a disabled button. Its separator starts under its title, or at [separatorStart] (iOS 26
 * starts the one above a row whose text starts further out there: settings-1's Store Locations over Find Receipts).
 * The design system's [com.mwbm.clearlist.core.designsystem.component.FormActionRow] less [valueStyle] and the dimmed
 * value.
 */
@Composable
internal fun ActionRow(
    position: RowPosition,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    symbol: String? = null,
    value: String? = null,
    chevron: Boolean = false,
    enabled: Boolean = true,
    titleStyle: TextStyle? = null,
    role: Role = Role.Button,
    valueStyle: TextStyle? = null,
    separatorStart: Dp = if (symbol != null) FormMetrics.CardPadding + FormMetrics.LabelIconWidth else FormMetrics.CardPadding,
) {
    val colors = ClearlistTheme.colors
    val color = if (enabled) colors.text else formSecondaryText()
    FormRow(
        position,
        modifier.clickable(enabled = enabled, role = role, onClick = onClick),
        separatorStart = separatorStart,
    ) {
        FormRowTitle(title, symbol, color, titleStyle?.copy(color = color) ?: formBody(color))
        value?.let {
            Spacer(Modifier.width(8.dp))
            // A disabled button dims its whole label, a secondary value with it (settings-4's "Empty").
            val style = valueStyle ?: formBody(colors.text)
            BasicText(
                it,
                style = if (enabled) style else style.copy(color = style.color.copy(alpha = style.color.alpha * DISABLED_ALPHA)),
                maxLines = 1,
            )
        }
        if (chevron) {
            Spacer(Modifier.width(CHEVRON_GAP))
            Symbol("chevron.right", 17f, formTertiaryLabel())
        }
    }
}

/**
 * A text style in the style's typeface (iOS `.app(_:)`): the design system's [formTextStyle], whose Native lines carry
 * Apple's leading, with the 15-point subheadline's 20-point line too (Settings' store and loyalty rows), which the
 * design system's Form leaves to Roboto (the Event sheet's replies).
 */
@Composable
@ReadOnlyComposable
internal fun textStyle(
    textStyle: AppTextStyle,
    color: Color,
    weight: FontWeight? = null,
): TextStyle {
    val style = formTextStyle(textStyle, color, weight)
    if (textStyle != AppTextStyle.SUBHEADLINE || ClearlistTheme.style != ClearlistStyle.NATIVE) return style
    return style.copy(lineHeight = (style.fontSize.value * SUBHEADLINE_LEADING).sp)
}

/** A row tagged for tests and UI Automator (inventory §6's identifiers). */
internal fun Modifier.tagged(tag: String?): Modifier = if (tag == null) this else testTag(tag)

/** SF Pro's 20-point line for the 15-point subheadline. */
private const val SUBHEADLINE_LEADING = 20f / 15f

private val CHEVRON_GAP = 10.dp

/** iOS draws a disabled control at about half strength. */
private const val DISABLED_ALPHA = 0.5f
