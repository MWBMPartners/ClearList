package com.mwbm.clearlist.feature.listdetail

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.PersonAvatar
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.ListDetailContent
import com.mwbm.clearlist.core.featureslogic.ShareOut
import com.mwbm.clearlist.core.featureslogic.ShareOutStrategy
import com.mwbm.clearlist.core.model.ListType
import java.util.UUID
import kotlin.math.max

/** The Share Out sheet's choices, as it opens (iOS starts with everyone helping, By Aisle and claims kept). */
internal data class ShareOutChoices(
    val deselected: Set<String> = emptySet(),
    val strategy: ShareOutStrategy = ShareOutStrategy.BY_CATEGORY,
    val keepsClaims: Boolean = true,
)

/**
 * Share Out (iOS `ShareOutSheet`, ViewsShareOutSheet.swift), large with a grabber over the list: "Who's helping?" with
 * a card per person (chosen ones in their colour, a tap leaves them out or brings them back) and Add Someone; with two
 * or more helping, "How?" (By Aisle or By Category, and Evenly, with what each does), "Keep what people already have"
 * once anything open is someone's, and the Preview; at the foot "Share Out N Items" ([onShareOut] with the plan, then
 * it slides away), off and grey with nothing to give out. Add Someone's name goes to [onAddPerson]. The people and items
 * follow [content] as it changes; the list going closes the screen and the sheet with it.
 */
@Composable
internal fun ShareOutSheet(
    content: ListDetailContent,
    onShareOut: (Map<UUID, AssignablePerson>) -> Unit,
    onAddPerson: (String) -> Unit,
    onDismiss: () -> Unit,
    initial: ShareOutChoices = ShareOutChoices(),
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    var deselected by rememberSaveable { mutableStateOf(initial.deselected.toList()) }
    var strategy by rememberSaveable { mutableStateOf(initial.strategy) }
    var keepsClaims by rememberSaveable { mutableStateOf(initial.keepsClaims) }
    var addingSomeone by remember { mutableStateOf(false) }
    val sheet =
        remember(content.items, content.people, deselected, strategy, keepsClaims) {
            ShareOut.of(content.items, content.people, deselected.toSet(), strategy, keepsClaims)
        }
    val listType = content.list.listType
    LargeSheet(onDismiss, showsGrabber = true) { close ->
        val inPlace = LocalSheetsInPlace.current
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(R.string.share_out_title),
                leading = { SheetButton(stringResource(R.string.cancel), colors.text, FontWeight.Normal, onClick = close) },
                trailing = {},
            )
            Box(Modifier.weight(1f)) {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(start = 20.dp, end = 20.dp, top = CONTENT_TOP, bottom = 20.dp + FOOT_HEIGHT),
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    PeopleSection(sheet, onToggle = { deselected = sheet.toggled(it).toList() }, onAddSomeone = { addingSomeone = true })
                    if (!sheet.needsMorePeople) {
                        StrategySection(strategy, listType) { strategy = it }
                        if (sheet.showsKeepClaims) KeepClaimsToggle(sheet.claimedItems.size, keepsClaims) { keepsClaims = it }
                        PreviewSection(sheet)
                    }
                }
                // The foot (iOS `safeAreaInset(edge: .bottom)`): the button over the content, which scrolls on beneath it.
                val count = sheet.plan.size
                AccentButton(
                    if (count == 0) {
                        stringResource(R.string.share_out_title)
                    } else {
                        pluralStringResource(R.plurals.share_out_button, count, count)
                    },
                    onClick = {
                        onShareOut(sheet.plan)
                        close()
                    },
                    // Off, iOS draws its plain-style button at half strength over the systemGray4 fill.
                    modifier =
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(start = 20.dp, end = 20.dp, bottom = 8.dp)
                            .alpha(if (count == 0) DISABLED_ALPHA else 1f),
                    color = tokens.brand,
                    symbol = "person.2.fill",
                    enabled = count > 0,
                )
            }
            if (inPlace != null) {
                Spacer(Modifier.height(inPlace.bottomInset))
            } else {
                Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
            }
        }
    }
    if (addingSomeone) {
        SomeoneElseAlert(
            title = stringResource(R.string.share_out_add_someone),
            onAdd = onAddPerson,
            onDismiss = { addingSomeone = false },
        )
    }
}

/** "Who's helping?": a card per person and Add Someone in an adaptive grid (columns at least 96 wide, 12 apart). */
@Composable
private fun PeopleSection(
    sheet: ShareOut,
    onToggle: (AssignablePerson) -> Unit,
    onAddSomeone: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BasicText(stringResource(R.string.share_out_helping), style = appText(17f, colors.text, FontWeight.SemiBold))
        AdaptiveGrid {
            sheet.people.forEach { person -> PersonCard(person, sheet.isHelping(person)) { onToggle(person) } }
            AddSomeoneCard(onAddSomeone)
        }
        if (sheet.needsMorePeople) {
            BasicText(
                stringResource(R.string.share_out_two_people),
                style = AppFont.app(AppTextStyle.CAPTION).copy(color = tokens.system.orange),
            )
        }
    }
}

/**
 * SwiftUI's `LazyVGrid(columns: [GridItem(.adaptive(minimum: 96), spacing: 12)], spacing: 12)`: as many columns as fit
 * at 96 or wider, sharing the width; each row as tall as its tallest card.
 */
@Composable
private fun AdaptiveGrid(content: @Composable () -> Unit) {
    Layout(content) { measurables, constraints ->
        val gap = GRID_SPACING.roundToPx()
        val width = constraints.maxWidth
        val columns = max(1, (width + gap) / (GRID_MINIMUM.roundToPx() + gap))
        val cell = (width - gap * (columns - 1)) / columns
        val placeables = measurables.map { it.measure(Constraints.fixedWidth(cell)) }
        val rows = placeables.chunked(columns)
        val heights = rows.map { row -> row.maxOf { it.height } }
        val height = heights.sum() + gap * (rows.size - 1).coerceAtLeast(0)
        layout(width, height) {
            var y = 0
            rows.forEachIndexed { index, row ->
                row.forEachIndexed { column, placeable -> placeable.place(column * (cell + gap), y) }
                y += heights[index] + gap
            }
        }
    }
}

/**
 * A person's card: their 40 avatar and name (13 medium); chosen, on their colour at 12% inside a 2 pt line of it,
 * otherwise on the surface inside a 1 pt systemGray4 line. TalkBack reads the name and whether they're chosen.
 */
@Composable
private fun PersonCard(
    person: AssignablePerson,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val color = Rgb.fromHex(person.colorHex).toColor()
    val line = if (selected) color else tokens.system.gray4
    val width = if (selected) 2.dp else 1.dp
    Column(
        Modifier
            .fillMaxWidth()
            // SwiftUI strokes the rounded rectangle on its edge: half the line falls outside the card.
            .drawWithContent {
                drawContent()
                val stroke = width.toPx()
                drawRoundRect(line, Offset.Zero, Size(size.width, size.height), CornerRadius(CARD_RADIUS.toPx()), style = Stroke(stroke))
            }.clip(CARD_SHAPE)
            .background(if (selected) color.copy(alpha = 0.12f) else colors.surface, CARD_SHAPE)
            .selectable(selected, role = Role.Button, onClick = onClick)
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        PersonAvatar(person, 40.dp)
        BasicText(
            person.displayName,
            Modifier.padding(horizontal = 4.dp),
            style = appText(13f, colors.text, FontWeight.Medium),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** "Add Someone": `person.badge.plus` (22 in a 40 frame) and the words in the brand colour, on the surface. */
@Composable
private fun AddSomeoneCard(onClick: () -> Unit) {
    val tokens = ClearlistTheme.tokens
    Column(
        Modifier
            .fillMaxWidth()
            .clip(CARD_SHAPE)
            .background(tokens.colors.surface, CARD_SHAPE)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) { Symbol("person.badge.plus", 22f, tokens.brand) }
        BasicText(stringResource(R.string.share_out_add_someone), style = appText(13f, tokens.brand, FontWeight.Medium), maxLines = 1)
    }
}

/** "How?": iOS's segmented control (By Aisle or By Category, then Evenly) and what the chosen way does. */
@Composable
private fun StrategySection(
    strategy: ShareOutStrategy,
    listType: ListType,
    onChoose: (ShareOutStrategy) -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BasicText(stringResource(R.string.share_out_how), style = appText(17f, colors.text, FontWeight.SemiBold))
        SegmentedControl(ShareOutStrategy.entries.map { it to it.displayName(listType) }, strategy, onChoose)
        BasicText(strategy.description(listType), style = AppFont.app(AppTextStyle.CAPTION).copy(color = colors.textSecondary))
    }
}

/**
 * UIKit's segmented control as iOS 26 draws it: a 32 pt capsule of tertiarySystemFill with the chosen segment on a
 * raised capsule 2.5 pt in, sliding between segments; the segments' titles in the system font, 13 pt, the chosen one
 * semibold. TalkBack reads it as tabs.
 */
@Composable
private fun <T> SegmentedControl(
    options: List<Pair<T, String>>,
    selected: T,
    onChoose: (T) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val dark = tokens.darkMode
    val track = if (dark) Color(0x3D767680) else Color(0x1F767680)
    val thumb = if (dark) Color(0xFF5C5C60) else Color.White
    val index = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    Layout(
        content = {
            Box(
                Modifier
                    .dropShadow(
                        SEGMENT_SHAPE,
                        Shadow(radius = 4.dp, color = Color.Black.copy(alpha = if (dark) 0f else 0.08f), offset = DpOffset(0.dp, 1.dp)),
                    ).background(thumb, SEGMENT_SHAPE),
            )
            Row(Modifier.selectableGroup()) {
                options.forEach { (value, title) ->
                    val chosen = value == selected
                    Box(
                        Modifier
                            .weight(1f)
                            .height(SEGMENT_HEIGHT)
                            .selectable(chosen, interactionSource = null, indication = null, role = Role.Tab) { onChoose(value) },
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(
                            title,
                            style =
                                TextStyle(
                                    fontFamily = FontFamily.Default,
                                    fontSize = 13.sp,
                                    fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium,
                                    color = tokens.colors.text,
                                ),
                            maxLines = 1,
                        )
                    }
                }
            }
        },
        modifier = Modifier.fillMaxWidth().height(SEGMENT_HEIGHT).background(track, SEGMENT_SHAPE),
    ) { measurables, constraints ->
        val inset = SEGMENT_INSET.roundToPx()
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val segment = width / options.size
        val thumbPlaceable =
            measurables[0].measure(Constraints.fixed((segment - 2 * inset).coerceAtLeast(0), (height - 2 * inset).coerceAtLeast(0)))
        val row = measurables[1].measure(Constraints.fixed(width, height))
        layout(width, height) {
            thumbPlaceable.place(index * segment + inset, inset)
            row.place(0, 0)
        }
    }
}

/**
 * "Keep what people already have" with "N items are already someone's", and iOS 26's switch in the brand colour, on a
 * surface card; the whole row toggles, read by TalkBack as a switch.
 */
@Composable
private fun KeepClaimsToggle(
    claimed: Int,
    on: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(CARD_SHAPE)
            .background(colors.surface, CARD_SHAPE)
            .toggleable(on, role = Role.Switch, onValueChange = onChange)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(stringResource(R.string.share_out_keep), style = appText(15f, colors.text, FontWeight.Medium))
            BasicText(
                pluralStringResource(R.plurals.share_out_claimed, claimed, claimed),
                style = AppFont.app(AppTextStyle.CAPTION).copy(color = colors.textSecondary),
            )
        }
        Spacer(Modifier.width(12.dp))
        IosSwitch(on)
    }
}

/** iOS 26's switch, drawn only (its row toggles it): a 64 × 28 capsule, brand when on, with a 36 × 22 white knob. */
@Composable
private fun IosSwitch(on: Boolean) {
    val tokens = ClearlistTheme.tokens
    val off = if (tokens.darkMode) Color(0xFF5A5A5E) else Color(0xFFC5C5C7)
    val travel by animateDpAsState(if (on) SWITCH_TRAVEL else 0.dp, ClearlistMotion.snappy(), label = "switch knob")
    val fill by animateFloatAsState(if (on) 1f else 0f, ClearlistMotion.snappy(), label = "switch fill")
    Box(
        Modifier
            .size(SWITCH_WIDTH, SWITCH_HEIGHT)
            .background(off, SWITCH_SHAPE)
            .background(tokens.brand.copy(alpha = fill), SWITCH_SHAPE),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .offset(x = SWITCH_INSET + travel)
                .size(SWITCH_KNOB_WIDTH, SWITCH_KNOB_HEIGHT)
                .dropShadow(SWITCH_SHAPE, Shadow(radius = 2.dp, color = Color.Black.copy(alpha = 0.12f), offset = DpOffset(0.dp, 1.dp)))
                .background(Color.White, SWITCH_SHAPE),
        )
    }
}

/**
 * "Preview": per helper, their 30 avatar and name (15 medium), the first eight items' emoji (13) when the plan gives
 * them any, and "N items" or "+N (has K)" when they keep some, on their colour at 8%; "Nothing left to share out: …"
 * when there's no plan.
 */
@Composable
private fun PreviewSection(sheet: ShareOut) {
    val colors = ClearlistTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BasicText(stringResource(R.string.share_out_preview), style = appText(17f, colors.text, FontWeight.SemiBold))
        if (sheet.plan.isEmpty()) {
            BasicText(
                stringResource(R.string.share_out_nothing_left),
                style = AppFont.app(AppTextStyle.SUBHEADLINE).copy(color = colors.textSecondary),
            )
        }
        sheet.preview.forEach { row -> PreviewRow(row) }
    }
}

@Composable
private fun PreviewRow(row: ShareOut.Row) {
    val colors = ClearlistTheme.colors
    val color = Rgb.fromHex(row.person.colorHex).toColor()
    val shape = RoundedCornerShape(10.dp)
    val count = row.items.size
    Row(
        Modifier
            .fillMaxWidth()
            .background(color.copy(alpha = 0.08f), shape)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PersonAvatar(row.person, 30.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(row.person.displayName, style = appText(15f, colors.text, FontWeight.Medium))
            if (row.items.isNotEmpty()) BasicText(row.emojis, style = appText(13f, colors.text), maxLines = 1)
        }
        BasicText(
            if (row.kept > 0) {
                stringResource(R.string.share_out_more_kept, count, row.kept)
            } else {
                pluralStringResource(R.plurals.share_out_items, count, count)
            },
            style = appText(13f, colors.textSecondary, FontWeight.Medium),
        )
    }
}

/** Between the bar and the first section (iOS's `.padding(20)` under an inline navigation bar). */
private val CONTENT_TOP = 14.dp

/** What the foot's button covers: its 16 + 16 padding around a 17 pt line, and 8 below. */
private val FOOT_HEIGHT = 62.dp
private const val DISABLED_ALPHA = 0.5f
private val GRID_MINIMUM = 96.dp
private val GRID_SPACING = 12.dp
private val CARD_RADIUS = 12.dp
private val CARD_SHAPE = RoundedCornerShape(CARD_RADIUS)
private val SEGMENT_HEIGHT = 32.dp
private val SEGMENT_INSET = 2.5.dp
private val SEGMENT_SHAPE = RoundedCornerShape(50)
private val SWITCH_WIDTH = 64.dp
private val SWITCH_HEIGHT = 28.dp
private val SWITCH_KNOB_WIDTH = 36.dp
private val SWITCH_KNOB_HEIGHT = 22.dp
private val SWITCH_INSET = 3.dp
private val SWITCH_TRAVEL = SWITCH_WIDTH - SWITCH_KNOB_WIDTH - SWITCH_INSET * 2
private val SWITCH_SHAPE = RoundedCornerShape(50)
