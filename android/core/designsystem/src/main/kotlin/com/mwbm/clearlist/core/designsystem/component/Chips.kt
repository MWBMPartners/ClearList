package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.catalog.QuickAddChip
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion

/**
 * The style's pill behind chips and small buttons (iOS `glassPill`, UtilitiesGlass.swift:16-29): a capsule
 * (Compact's rounded rectangle). Selected, it's [accent] (or the style's accent) at 18%; otherwise the chip fill,
 * with Ledger's hairline border.
 */
@Composable
public fun Modifier.glassPill(
    accent: Color? = null,
    selected: Boolean = false,
): Modifier {
    val tokens = ClearlistTheme.tokens
    val chip = tokens.metrics.chip
    val fill = if (selected) (accent ?: tokens.colors.accent).copy(alpha = chip.selectedAlpha) else chip.fill
    return this
        .background(fill, chip.shape)
        .then(if (!selected && chip.border != null) Modifier.border(1.dp, chip.border, chip.shape) else Modifier)
}

/** iOS `chipStyle(color:isSelected:)` (UtilitiesTheme.swift:132-149): the chip's padding on a [glassPill]. */
@Composable
public fun Modifier.chipStyle(
    color: Color,
    isSelected: Boolean = false,
): Modifier {
    val chip = ClearlistTheme.metrics.chip
    return glassPill(color, isSelected).padding(horizontal = chip.horizontalPadding, vertical = chip.verticalPadding)
}

/**
 * A text chip on a [glassPill] (the add bar's suggestion strip, ViewsListDetailView.swift:3111-3136): 14 pt
 * medium, padded 14 × 8.
 */
@Composable
public fun PillChip(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Color? = null,
    selected: Boolean = false,
) {
    val tokens = ClearlistTheme.tokens
    BasicText(
        text,
        modifier
            .clip(tokens.metrics.chip.shape)
            .glassPill(accent, selected)
            .clickable(role = Role.Button, onClick = onClick)
            // Selected only when it is: TalkBack says "Not selected" for false, on every suggestion (iOS says nothing).
            .semantics { if (selected) this.selected = true }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        style = appText(14f, tokens.colors.text, FontWeight.Medium),
        maxLines = 1,
    )
}

/**
 * A Quick Add chip (iOS `QuickAddChipsRow.chipButton`, ViewsComponentsQuickAddChips.swift:72-124): a plus (an
 * orange dot on seasonal ones) and the name; once tapped, a tick in the list's [accentColor], the name in its [ink]
 * (`ListColors.ink`: the base shade of a light list colour is 2.4–4.4:1 on white) and a little growth. Tint washes
 * every chip in the list's colour; Soft sits them on the surface. A seasonal chip reads "Asparagus, Seasonal", the
 * dot in words, in place of its name (iOS's accessibilityLabel).
 */
@Composable
public fun QuickAddChipButton(
    name: String,
    checked: Boolean,
    accentColor: Color,
    ink: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isSeasonal: Boolean = false,
    interactionSource: MutableInteractionSource? = null,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val compact = tokens.style == ClearlistStyle.COMPACT
    val shape = quickAddShape(compact)
    val fill =
        when (tokens.style) {
            ClearlistStyle.TINT -> accentColor.copy(alpha = if (checked) 0.22f else 0.12f)
            ClearlistStyle.SOFT -> if (checked) accentColor.copy(alpha = 0.18f) else colors.surface
            else -> if (checked) accentColor.copy(alpha = 0.18f) else colors.field
        }
    val scale by animateFloatAsState(if (checked) 1.06f else 1f, ClearlistMotion.chipTap(), label = "chip tick")
    val seasonalLabel = if (isSeasonal) stringResource(R.string.chips_seasonal, name) else null
    Row(
        modifier
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }.clip(shape)
            .background(fill, shape)
            .clickable(interactionSource = interactionSource, indication = ripple(), role = Role.Button, onClick = onClick)
            // Ticked reads "Selected"; TalkBack would say "Not selected" on every other chip, where iOS says nothing.
            .semantics {
                if (checked) selected = true
                seasonalLabel?.let { contentDescription = it }
            }
            .height(if (compact) 30.dp else 34.dp)
            .padding(horizontal = if (compact) 10.dp else 12.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(12.dp), contentAlignment = Alignment.Center) {
            if (checked) {
                Symbol("checkmark", 11f, accentColor)
            } else {
                Symbol("plus", 11f, colors.textSecondary)
                if (isSeasonal) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .offset(x = 3.dp, y = (-2).dp)
                            .size(6.dp)
                            .background(tokens.system.orange, CircleShape),
                    )
                }
            }
        }
        BasicText(
            name,
            // The label says the name for a seasonal chip, so TalkBack doesn't read it twice; tests still find it.
            if (seasonalLabel != null) Modifier.semantics { hideFromAccessibility() } else Modifier,
            style =
                appText(
                    if (compact) 13f else 14f,
                    if (checked) ink else colors.text.copy(alpha = 0.85f),
                    if (compact) FontWeight.SemiBold else FontWeight.Medium,
                ),
            maxLines = 1,
        )
    }
}

/** The "More" chip at the end of the strip (ViewsComponentsQuickAddChips.swift:126-142). */
@Composable
public fun QuickAddMoreChip(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val compact = tokens.style == ClearlistStyle.COMPACT
    val shape = quickAddShape(compact)
    Row(
        modifier
            .clip(shape)
            .background(if (tokens.style == ClearlistStyle.SOFT) colors.surface else colors.field, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .height(if (compact) 30.dp else 34.dp)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("ellipsis", 12f, colors.textSecondary)
        BasicText(stringResource(R.string.chips_more), style = appText(13f, colors.textSecondary, FontWeight.Medium), maxLines = 1)
    }
}

/**
 * The Quick Add strip above the add bar (iOS `QuickAddChipsRow`, ViewsComponentsQuickAddChips.swift:14-70): the
 * chips and More, scrolling sideways; chips slide into place on the iOS spring as the set changes. Ledger writes
 * them as words instead: "Suggested: Vacuum, Mop floors, More…", underlined until tapped, then struck through.
 *
 * @param tapped the names of chips tapped on this screen (a chip's id is its name, as on iOS).
 * @param ink the list's colour as text (`ListColors.ink`), for a tapped chip's name.
 */
@Composable
public fun QuickAddChipsRow(
    chips: List<QuickAddChip>,
    tapped: Set<String>,
    accentColor: Color,
    ink: Color,
    onTap: (QuickAddChip) -> Unit,
    onMoreTap: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val style = ClearlistTheme.style
    if (style == ClearlistStyle.LEDGER) {
        LedgerLinks(chips, tapped, onTap, onMoreTap, modifier)
        return
    }
    val placement = ClearlistMotion.iosSpring<IntOffset>(0.35, 0.75)
    val listState = rememberLazyListState()
    // iOS's ScrollView keeps its offset as the chips change, so a strip at its start stays there. LazyRow instead keeps
    // the first item it showed in view: More, before the list screen has read the chips, which opened the strip
    // scrolled to its end.
    val names = chips.map { it.name }
    val shown = remember { ShownChips(names) }
    SideEffect {
        if (shown.names != names) {
            shown.names = names
            if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) listState.requestScrollToItem(0)
        }
    }
    LazyRow(
        modifier,
        state = listState,
        // iOS's 8 above and below; Compact's 30 dp chips take 9, the half of 48 dp they don't fill, to touch (M14a).
        contentPadding =
            PaddingValues(
                horizontal = if (style == ClearlistStyle.SOFT) 20.dp else 16.dp,
                vertical = if (style == ClearlistStyle.COMPACT) 9.dp else 8.dp,
            ),
        horizontalArrangement = Arrangement.spacedBy(if (style == ClearlistStyle.COMPACT) 6.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(chips, key = { it.name }) { chip ->
            QuickAddChipButton(
                chip.name,
                chip.name in tapped,
                accentColor,
                ink,
                onClick = { onTap(chip) },
                modifier = Modifier.animateItem(placementSpec = placement),
                isSeasonal = chip.isSeasonal,
            )
        }
        item(key = MORE_KEY) { QuickAddMoreChip(onMoreTap, Modifier.animateItem(placementSpec = placement)) }
    }
}

/** The chips a [QuickAddChipsRow] last drew, by name. */
private class ShownChips(
    var names: List<String>,
)

@Composable
private fun LedgerLinks(
    chips: List<QuickAddChip>,
    tapped: Set<String>,
    onTap: (QuickAddChip) -> Unit,
    onMoreTap: () -> Unit,
    modifier: Modifier,
) {
    val colors = ClearlistTheme.colors
    val secondary = appText(13f, colors.textSecondary)
    Row(
        modifier
            .horizontalScroll(rememberScrollState())
            // iOS's 2 above and below; 6 gives each 36 dp link the 48 dp Android touches (M14a).
            .padding(horizontal = 24.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(stringResource(R.string.chips_suggested), style = secondary)
        chips.forEach { chip ->
            val done = chip.name in tapped
            var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
            Box(
                Modifier
                    .heightIn(min = 36.dp)
                    .clickable(role = Role.Button) { onTap(chip) }
                    .semantics { if (done) selected = true },
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    chip.name,
                    Modifier.drawBehind {
                        // An underline in the tertiary ink (Compose underlines only in the text's colour).
                        val text = layout ?: return@drawBehind
                        if (done) return@drawBehind
                        val y = text.firstBaseline + 2.dp.toPx()
                        drawLine(colors.textTertiary, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                    },
                    style =
                        appText(13f, colors.text).copy(textDecoration = if (done) TextDecoration.LineThrough else null),
                    onTextLayout = { layout = it },
                    maxLines = 1,
                )
            }
            BasicText(", ", style = secondary)
        }
        // As tall as a link, to touch (iOS's is its line).
        Box(
            Modifier
                .heightIn(min = 36.dp)
                .clickable(role = Role.Button, onClick = onMoreTap),
            contentAlignment = Alignment.Center,
        ) { BasicText(stringResource(R.string.chips_more_ellipsis), style = secondary) }
    }
}

private fun quickAddShape(compact: Boolean): Shape = RoundedCornerShape(if (compact) 8.dp else 17.dp)

private const val MORE_KEY = "clearlist.quickadd.more"
