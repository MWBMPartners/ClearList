package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.ClearlistTokens
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.type.AppFont

// The pieces of the recipe, meal plan and cooking pages (iOS ViewsComponentsPageKit.swift), each drawn the style's own
// way: a page's title, its sections and their cards, rows, tags, chips and the button at its foot.

private fun <T> ClearlistTokens.byStyle(
    ledger: T,
    other: T,
): T = if (style == ClearlistStyle.LEDGER) ledger else other

private val ClearlistTokens.isCompact: Boolean get() = style == ClearlistStyle.COMPACT
private val ClearlistTokens.isTint: Boolean get() = style == ClearlistStyle.TINT

public val ClearlistTokens.pageInset: Dp
    get() = byStyle(24.dp, if (style == ClearlistStyle.SOFT) 20.dp else 16.dp)
public val ClearlistTokens.cardInset: Dp get() = byStyle(0.dp, if (isCompact) 12.dp else 16.dp)
public val ClearlistTokens.pageGap: Dp get() = byStyle(30.dp, if (isCompact) 18.dp else 24.dp)

/** Tint's page is white, so its cards take the field grey; Ledger has rules and no cards. */
public val ClearlistTokens.cardFill: Color
    get() = if (isTint) colors.field else byStyle(Color.Transparent, colors.surface)
public val ClearlistTokens.bodySize: Float get() = if (isCompact) 15f else 17f
public val ClearlistTokens.noteSize: Float get() = if (isCompact) 12f else 13f
public val ClearlistTokens.rowHeight: Dp get() = if (isCompact) 44.dp else 52.dp
public val ClearlistTokens.rowWeight: FontWeight
    get() =
        when (style) {
            ClearlistStyle.TINT, ClearlistStyle.SOFT -> FontWeight.SemiBold
            ClearlistStyle.COMPACT -> FontWeight.Medium
            else -> FontWeight.Normal
        }

/** The largest text, where what stands beside the words goes under them. */
@Composable
@ReadOnlyComposable
public fun isLargeText(): Boolean = LocalDensity.current.fontScale >= LARGE_FONT

private const val LARGE_FONT = 1.5f

/** The colour of what the page or row is about (a recipe's, a plan's). Only Tint shows it. */
public val LocalPageHex: ProvidableCompositionLocal<String?> = compositionLocalOf { null }

/**
 * A page's colours (iOS `PageColors`): [accent] for what can be tapped, [fill] and [onFill] for a solid button, [tag]
 * and [onTag] for a tag or quiet button, [wash] behind a title or a row.
 */
public data class PageColors(
    val accent: Color,
    val fill: Color,
    val onFill: Color,
    val tag: Color,
    val onTag: Color,
    val wash: Color,
)

@Composable
@ReadOnlyComposable
public fun pageColors(hex: String? = LocalPageHex.current): PageColors {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val own = if (tokens.isTint) hex?.let(tokens::listColors) else null
    val (tag, onTag) =
        when (tokens.style) {
            ClearlistStyle.NATIVE -> colors.accent.copy(alpha = 0.12f) to colors.accent
            ClearlistStyle.LEDGER -> colors.field to colors.text
            ClearlistStyle.TINT -> (own?.wash ?: colors.surface) to (own?.ink ?: colors.text)
            ClearlistStyle.SOFT -> colors.selection to colors.onSelection
            ClearlistStyle.COMPACT -> colors.accentFill.copy(alpha = 0.15f) to colors.accent
        }
    return PageColors(
        accent = own?.ink ?: colors.accent,
        fill = own?.base ?: colors.accentFill,
        onFill = own?.onBase ?: colors.onAccentFill,
        tag = tag,
        onTag = onTag,
        wash = own?.wash ?: colors.field,
    )
}

/**
 * A page of sections on the style's canvas, no wider than reads well (iOS `PageScroll`), under its [bar] and over
 * what stays in reach at its [foot] (iOS `pageFoot`).
 */
@Composable
public fun PageScreen(
    modifier: Modifier = Modifier,
    tag: String? = null,
    bar: @Composable () -> Unit = {},
    foot: (@Composable () -> Unit)? = null,
    scroll: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    Column(modifier.fillMaxSize().background(tokens.colors.canvas)) {
        bar()
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .then(if (foot == null) Modifier.navigationBarsPadding() else Modifier)
                .verticalScroll(scroll),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                Modifier
                    .then(if (tag != null) Modifier.testTag(tag) else Modifier)
                    .widthIn(max = PAGE_WIDTH)
                    .fillMaxWidth()
                    .padding(start = tokens.pageInset, top = 8.dp, end = tokens.pageInset, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(tokens.pageGap),
                content = content,
            )
        }
        if (foot != null) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.colors.rule))
            Box(Modifier.fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
                Box(Modifier.widthIn(max = PAGE_WIDTH).fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    foot()
                }
            }
        }
    }
}

private val PAGE_WIDTH = 720.dp

/** A page's title (iOS `PageTitle`); in Tint, on the wash of what the page is about. */
@Composable
public fun PageTitle(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val tokens = ClearlistTheme.tokens
    val hex = LocalPageHex.current
    val tinted = tokens.isTint && hex != null
    val colors = pageColors()
    Row(
        modifier
            .fillMaxWidth()
            .then(
                if (tinted) {
                    Modifier.background(colors.wash, RoundedCornerShape(tokens.metrics.cardRadius)).padding(18.dp)
                } else {
                    Modifier
                },
            ),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            Modifier.weight(1f).semantics(mergeDescendants = true) { heading() },
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            BasicText(
                title,
                style =
                    appText(
                        if (tokens.isCompact) 23f else 30f,
                        tokens.colors.text,
                        tokens.byStyle(FontWeight.Normal, FontWeight.Bold),
                    ),
            )
            if (detail != null) {
                val color = if (tinted) colors.accent else tokens.colors.textSecondary
                BasicText(detail, style = appText(if (tokens.isCompact) 13f else 15f, color))
            }
        }
        trailing?.invoke()
    }
}

/** A titled card, and what there is to know about it (iOS `PageSection`). [trailing] stands beside the title. */
@Composable
public fun PageSection(
    title: String,
    modifier: Modifier = Modifier,
    note: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(tokens.byStyle(0.dp, 8.dp))) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StyleSectionTitle(title, Modifier.weight(1f).align(Alignment.CenterVertically), hasRule = false)
            trailing?.invoke()
        }
        if (tokens.style == ClearlistStyle.LEDGER) {
            Box(
                Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(tokens.colors.rule),
            )
        }
        PageCard(content = content)
        if (note != null) PageNote(note, Modifier.padding(top = tokens.byStyle(8.dp, 0.dp)))
    }
}

/** Small words on the page itself (iOS `PageNote`). */
@Composable
public fun PageNote(
    text: String,
    modifier: Modifier = Modifier,
    warning: Boolean = false,
) {
    val color = if (warning) WarningText.color() else ClearlistTheme.colors.textSecondary
    BasicText(text, modifier.fillMaxWidth(), style = appText(ClearlistTheme.tokens.noteSize, color))
}

/** Rows on a card, a hairline between each two (iOS `PageCard`). A row that draws nothing takes no line. */
@Composable
public fun PageCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    LinedColumn(modifier.pageCard().padding(horizontal = tokens.cardInset), content = content)
}

/** A card's fill, and Compact's outline. */
@Composable
public fun Modifier.pageCard(fill: Color = ClearlistTheme.tokens.cardFill): Modifier {
    val tokens = ClearlistTheme.tokens
    val shape = RoundedCornerShape(tokens.metrics.cardRadius)
    val filled = background(fill, shape)
    return if (tokens.isCompact) filled.border(1.dp, tokens.colors.separator, shape) else filled
}

/** A column with the separator between each two of its children, from [lineStart]. */
@Composable
private fun LinedColumn(
    modifier: Modifier,
    lineStart: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    val line = ClearlistTheme.colors.separator
    var lines by remember { mutableStateOf(emptyList<Int>()) }
    Layout(
        content,
        modifier.fillMaxWidth().drawBehind {
            val start = lineStart.toPx()
            lines.forEach { y -> drawRect(line, Offset(start, y.toFloat()), Size(size.width - start, 1.dp.toPx())) }
        },
    ) { measurables, constraints ->
        val rows =
            measurables
                .map { it.measure(constraints.copy(minHeight = 0, minWidth = constraints.maxWidth)) }
                .filter { it.height > 0 }
        val gap = 1.dp.roundToPx()
        val height = rows.sumOf { it.height } + gap * (rows.size - 1).coerceAtLeast(0)
        layout(constraints.maxWidth, height) {
            var y = 0
            val at = mutableListOf<Int>()
            rows.forEachIndexed { index, row ->
                if (index > 0) {
                    at += y
                    y += gap
                }
                row.placeRelative(0, y)
                y += row.height
            }
            lines = at
        }
    }
}

/**
 * Things to open, one row each (iOS `PageRows`): Tint gives each a card in its own colour ([hex]), the others keep them
 * together. [plain]: Compact puts them on the page itself, as rows are on Lists.
 */
@Composable
public fun <T> PageRows(
    items: List<T>,
    modifier: Modifier = Modifier,
    hex: (T) -> String? = { null },
    plain: Boolean = false,
    row: @Composable (T) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val bare = tokens.isCompact && plain
    val rows: @Composable () -> Unit = {
        items.forEach { item ->
            CompositionLocalProvider(LocalPageHex provides hex(item)) {
                val wash = if (tokens.isTint) pageColors().wash else Color.Transparent
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(wash, RoundedCornerShape(tokens.metrics.cardRadius))
                        .padding(
                            start = if (bare) 0.dp else tokens.cardInset,
                            end = if (bare) 0.dp else tokens.cardInset,
                        ),
                ) { row(item) }
            }
        }
    }
    Column(modifier.fillMaxWidth()) {
        if (tokens.style == ClearlistStyle.LEDGER) Box(Modifier.fillMaxWidth().height(1.dp).background(tokens.colors.rule))
        when {
            tokens.isTint -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { rows() }
            bare -> Column { rows() }
            else -> LinedColumn(Modifier.pageCard(), lineStart = tokens.cardInset, content = rows)
        }
    }
}

/** A row's name and what there is to know about it (iOS `PageRow`). */
@Composable
public fun PageRow(
    title: String,
    modifier: Modifier = Modifier,
    detail: String? = null,
    /** Something to look at before it counts. */
    quiet: Boolean = false,
    /** A sentence to read, not a name. */
    prose: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val detailColor = if (tokens.isTint && LocalPageHex.current != null) pageColors().accent else colors.textSecondary
    val words: @Composable (Modifier) -> Unit = { wordsModifier ->
        Row(wordsModifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            leading?.invoke()
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(
                    title,
                    style =
                        appText(
                            tokens.bodySize,
                            if (quiet) colors.textSecondary else colors.text,
                            if (prose) FontWeight.Normal else tokens.rowWeight,
                        ),
                )
                if (detail != null) BasicText(detail, style = appText(tokens.noteSize, detailColor))
            }
        }
    }
    val padded =
        modifier
            .fillMaxWidth()
            .heightIn(min = tokens.rowHeight)
            .padding(vertical = if (tokens.isCompact) 8.dp else 10.dp)
    if (isLargeText()) {
        Column(padded, verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
            words(Modifier.fillMaxWidth())
            trailing?.invoke()
        }
    } else {
        Row(padded, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            words(Modifier.weight(1f))
            trailing?.invoke()
        }
    }
}

/** A name and what sets it, side by side while they fit (iOS `PageField`). */
@Composable
public fun PageField(
    title: String,
    modifier: Modifier = Modifier,
    control: @Composable RowScope.() -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    FlowRow(
        modifier.fillMaxWidth().heightIn(min = tokens.rowHeight).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(title, Modifier.padding(end = 12.dp), style = appText(tokens.bodySize, tokens.colors.text))
        control()
    }
}

/** A chevron at the end of a row that opens something. */
@Composable
public fun PageChevron(symbol: String = "chevron.forward") {
    if (!isLargeText()) Symbol(symbol, 13f, ClearlistTheme.colors.textTertiary)
}

/** A small card that opens a page (iOS `PageTile`). */
@Composable
public fun PageTile(
    title: String,
    detail: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val shape = RoundedCornerShape(tokens.metrics.cardRadius)
    val outline =
        when (tokens.style) {
            ClearlistStyle.LEDGER -> tokens.colors.rule
            ClearlistStyle.COMPACT -> tokens.colors.separator
            else -> null
        }
    Column(
        modifier
            .heightIn(min = 72.dp)
            .clip(shape)
            .background(tokens.cardFill, shape)
            .then(if (outline != null) Modifier.border(1.dp, outline, shape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BasicText(title, style = appText(16f, tokens.colors.text, FontWeight.SemiBold))
        BasicText(detail, style = appText(tokens.noteSize, tokens.colors.textSecondary))
    }
}

/** The last row of a card, which does something: "Add Ingredient" (iOS `PageAction`). */
@Composable
public fun PageAction(
    title: String,
    symbol: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    enabled: Boolean = true,
) {
    val tokens = ClearlistTheme.tokens
    val color =
        when {
            !enabled -> tokens.colors.textTertiary
            destructive -> tokens.system.red
            else -> pageColors().accent
        }
    Row(
        modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.widthIn(min = 24.dp), contentAlignment = Alignment.Center) { Symbol(symbol, tokens.bodySize, color) }
        BasicText(title, style = appText(tokens.bodySize, color, FontWeight.SemiBold))
    }
}

/** "10 min", "Add" (iOS `PageTag`). */
@Composable
public fun PageTag(
    text: String,
    modifier: Modifier = Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val colors = pageColors()
    val radius =
        when (tokens.style) {
            ClearlistStyle.LEDGER -> 0.dp
            ClearlistStyle.NATIVE -> 8.dp
            ClearlistStyle.COMPACT -> 6.dp
            else -> 14.dp
        }
    BasicText(
        text,
        modifier.background(colors.tag, RoundedCornerShape(radius)).padding(horizontal = 10.dp, vertical = 5.dp),
        style = AppFont.appNumber(13f, FontWeight.SemiBold).copy(color = colors.onTag),
        maxLines = 1,
    )
}

/** How much is left, from 0 to 1, as a short bar (iOS `PageLevel`). */
@Composable
public fun PageLevel(
    left: Float,
    modifier: Modifier = Modifier,
) {
    val height = ClearlistTheme.tokens.byStyle(3.dp, 5.dp)
    StyleProgressBar(left, pageColors().fill, modifier.width(56.dp), height)
}

/** The style's tick box, for a row that is itself the button (iOS `PageTick`): decorative, so the row says it's selected. */
@Composable
public fun PageTick(
    isOn: Boolean,
    modifier: Modifier = Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val colors = pageColors()
    val shape =
        RoundedCornerShape(
            when (tokens.style) {
                ClearlistStyle.LEDGER -> 0.dp
                ClearlistStyle.COMPACT -> 6.dp
                else -> 12.dp
            },
        )
    Box(
        modifier
            .clearAndSetSemantics {}
            .size(24.dp)
            .then(
                if (isOn) {
                    Modifier.background(colors.fill, shape)
                } else {
                    Modifier.border(1.6.dp, tokens.colors.textTertiary, shape)
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (isOn) Symbol("checkmark", 12f, colors.onFill, scales = false)
    }
}

/** One of a few choices, in a line that scrolls when they don't fit (iOS `PageChips`). */
@Composable
public fun <T> PageChips(
    choices: List<T>,
    title: @Composable (T) -> String,
    chosen: T,
    onChoose: (T) -> Unit,
    modifier: Modifier = Modifier,
    tag: (T) -> String = { "chip-$it" },
    enabled: Boolean = true,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val shape =
        RoundedCornerShape(
            when (tokens.style) {
                ClearlistStyle.LEDGER -> 0.dp
                ClearlistStyle.COMPACT -> 8.dp
                else -> 22.dp
            },
        )
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).alpha(if (enabled) 1f else DISABLED_ALPHA),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        choices.forEach { choice ->
            val on = choice == chosen
            val fill =
                if (on) {
                    colors.cta
                } else if (tokens.isTint) {
                    colors.field
                } else {
                    colors.surface
                }
            val outline = if (on) Color.Transparent else tokens.byStyle(colors.rule, colors.separator)
            Box(
                Modifier
                    .testTag(tag(choice))
                    .heightIn(min = 44.dp)
                    .clip(shape)
                    .background(fill, shape)
                    .border(1.dp, outline, shape)
                    .selectable(on, enabled, role = Role.RadioButton) { onChoose(choice) }
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    title(choice),
                    style = appText(if (tokens.isCompact) 13f else 14f, if (on) colors.onCta else colors.text, FontWeight.Medium),
                    maxLines = 1,
                )
            }
        }
    }
}

/** A page's big buttons: at least 52 dp high, and their words wrap (iOS `PageButton`). */
@Composable
public fun PageButton(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = ClearlistTheme.colors
    val source = remember { MutableInteractionSource() }
    Box(
        modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .tactile(source)
            .alpha(if (enabled) 1f else DISABLED_ALPHA)
            .bigButtonShape(if (primary) colors.cta else null)
            .clickable(source, ripple(), enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            title,
            style =
                appText(17f, if (primary) colors.onCta else colors.accent, FontWeight.SemiBold)
                    .copy(textAlign = TextAlign.Center),
        )
    }
}

private const val DISABLED_ALPHA = 0.4f

/**
 * "− Serves 2 +": a number changed where it is read (iOS `PageStepper`). The buttons are `<tag>-Decrement` and
 * `-Increment`, and say the number they change.
 */
@Composable
public fun PageStepper(
    text: String,
    tag: String,
    value: Int,
    range: IntRange,
    onValue: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        StepButton("minus", stringResource(R.string.page_fewer, text), "$tag-Decrement", value - 1, range, onValue)
        BasicText(
            text,
            Modifier.padding(horizontal = 2.dp).clearAndSetSemantics {},
            style = appText(14f, ClearlistTheme.colors.text, FontWeight.SemiBold),
        )
        StepButton("plus", stringResource(R.string.page_more, text), "$tag-Increment", value + 1, range, onValue)
    }
}

@Composable
private fun StepButton(
    symbol: String,
    label: String,
    tag: String,
    to: Int,
    range: IntRange,
    onValue: (Int) -> Unit,
) {
    val enabled = to in range
    val color = if (enabled) pageColors().accent else ClearlistTheme.colors.textTertiary.copy(alpha = 0.5f)
    Box(
        Modifier
            .testTag(tag)
            .size(44.dp)
            .clickable(enabled = enabled, role = Role.Button) { onValue(to) }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Symbol(symbol, 15f, color)
    }
}
