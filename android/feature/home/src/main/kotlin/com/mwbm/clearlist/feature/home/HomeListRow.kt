package com.mwbm.clearlist.feature.home

import android.icu.text.DisplayContext
import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ListMarker
import com.mwbm.clearlist.core.designsystem.component.StyleProgressBar
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.currentLocale
import com.mwbm.clearlist.core.featureslogic.HomeRowSummary
import com.mwbm.clearlist.core.featureslogic.RelativeAge
import com.mwbm.clearlist.core.model.ClearList
import java.time.Instant
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * One list on the Lists screen, drawn the current style's way (iOS `HomeListRow`, ViewsComponentsListCard.swift:11-220):
 * Native a grouped row with an icon tile, Ledger a ruled entry with a large count, Tint a card washed in the list's
 * colour, Soft a row with a progress bar (or a pinned card, [asCard]), Compact a dense row with a colour square
 * ([isHighlighted]: the list the quick-add field adds to). [showsDivider]: a Soft row inside a grouped card draws its
 * own divider. [now] dates Ledger's "1 hr ago".
 */
@Composable
internal fun HomeListRow(
    summary: HomeRowSummary,
    now: Instant,
    modifier: Modifier = Modifier,
    asCard: Boolean = false,
    isHighlighted: Boolean = false,
    showsDivider: Boolean = false,
) {
    when (ClearlistTheme.style) {
        ClearlistStyle.NATIVE -> NativeRow(summary, modifier)
        ClearlistStyle.LEDGER -> LedgerRow(summary, now, modifier)
        ClearlistStyle.TINT -> TintRow(summary, modifier)
        ClearlistStyle.SOFT -> if (asCard) SoftCard(summary, modifier) else SoftRow(summary, showsDivider, modifier)
        ClearlistStyle.COMPACT -> CompactRow(summary, isHighlighted, modifier)
    }
}

@Composable
private fun Marker(
    list: ClearList,
    size: Int = 30,
) = ListMarker(list.accentColorHex, list.emoji, list.listType, size = size.dp)

@Composable
private fun Name(
    list: ClearList,
    size: Float,
    weight: FontWeight,
    modifier: Modifier = Modifier,
) = Row(modifier, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
    BasicText(
        list.name,
        Modifier.weight(1f, fill = false),
        style = appText(size, ClearlistTheme.colors.text, weight),
        // Two lines for a name of several words; a single word can't wrap between words, so it ends in "…" rather than
        // splitting ("Grocerie / s") at the largest text sizes.
        maxLines = if (list.name.trim().any { it.isWhitespace() }) 2 else 1,
        overflow = TextOverflow.Ellipsis,
    )
    PrivateListMark(list.id.toString())
}

@Composable
private fun NativeRow(
    summary: HomeRowSummary,
    modifier: Modifier,
) {
    val colors = ClearlistTheme.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Marker(summary.list, 30)
        Name(summary.list, 17f, FontWeight.Normal, Modifier.weight(1f).padding(end = spacerGap(12)))
        if (summary.yours > 0) {
            BasicText(yoursText(summary.yours), style = appText(13f, colors.accent, FontWeight.SemiBold))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (summary.isShared) SharedIcon(14f, colors.textSecondary)
            BasicText("${summary.remaining}", style = numberText(17f, colors.textSecondary))
        }
        Symbol("chevron.right", 14f, colors.textTertiary.copy(alpha = colors.textTertiary.alpha * 0.7f))
    }
}

@Composable
private fun LedgerRow(
    summary: HomeRowSummary,
    now: Instant,
    modifier: Modifier,
) {
    val colors = ClearlistTheme.colors
    Row(
        modifier.fillMaxWidth().padding(vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = spacerGap(12)), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Name(summary.list, 19f, FontWeight.Medium)
            BasicText(
                ledgerLine(summary, now),
                style = appText(13f, colors.textSecondary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        BasicText(
            "${summary.remaining}",
            style = numberText(19f, if (summary.remaining == 0) colors.textTertiary else colors.text),
        )
    }
}

@Composable
private fun TintRow(
    summary: HomeRowSummary,
    modifier: Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.listColors(summary.list.accentColorHex)
    Row(
        modifier
            .fillMaxWidth()
            .background(colors.wash, RoundedCornerShape(tokens.metrics.cardRadius))
            .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Marker(summary.list, 40)
        Column(Modifier.weight(1f).padding(end = spacerGap(14)), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Name(summary.list, 17f, FontWeight.SemiBold)
            BasicText(tintLine(summary), style = appText(13f, colors.ink), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (summary.list.isPinned) {
            val pinned = stringResource(R.string.home_pinned)
            Symbol("pin.fill", 14f, colors.tile, Modifier.semantics { contentDescription = pinned })
        }
    }
}

@Composable
private fun SoftRow(
    summary: HomeRowSummary,
    showsDivider: Boolean,
    modifier: Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val separator = tokens.colors.separator
    Column(
        modifier
            .fillMaxWidth()
            .drawBehind {
                if (showsDivider) {
                    val inset = 18.dp.toPx()
                    val y = size.height - 0.5.dp.toPx()
                    drawLine(separator, Offset(inset, y), Offset(size.width - inset, y), strokeWidth = 1.dp.toPx())
                }
            }.padding(horizontal = 18.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val count: @Composable () -> Unit = {
            BasicText(
                if (summary.total == 0) stringResource(R.string.home_empty_list) else "${summary.checked}/${summary.total}",
                style = numberText(14f, tokens.colors.textSecondary),
            )
        }
        // At the largest text the count beside the name left it too little width and split its words ("Generi / c").
        val stacked = LocalDensity.current.fontScale >= STACKED_FONT_SCALE
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Marker(summary.list)
            Name(summary.list, 17f, FontWeight.SemiBold, Modifier.weight(1f).padding(end = if (stacked) 0.dp else spacerGap(10)))
            if (!stacked) count()
        }
        if (stacked) count()
        if (summary.total > 0) {
            StyleProgressBar(
                summary.progress.toFloat(),
                tokens.listBaseColor(summary.list.accentColorHex),
                Modifier.padding(start = 20.dp),
            )
        }
    }
}

@Composable
private fun SoftCard(
    summary: HomeRowSummary,
    modifier: Modifier,
) {
    val tokens = ClearlistTheme.tokens
    Column(
        modifier
            .fillMaxWidth()
            .background(tokens.colors.surface, RoundedCornerShape(tokens.metrics.cardRadius))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        Marker(summary.list)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Name(summary.list, 17f, FontWeight.SemiBold)
            BasicText(softLine(summary), style = appText(13f, tokens.colors.textSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun CompactRow(
    summary: HomeRowSummary,
    isHighlighted: Boolean,
    modifier: Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val toGet = stringResource(R.string.home_to_get_count, summary.remaining)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .background(if (isHighlighted) colors.field else Color.Transparent, RoundedCornerShape(tokens.metrics.cardRadius))
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Marker(summary.list)
        Name(summary.list, 15f, FontWeight.SemiBold, Modifier.weight(1f).padding(end = spacerGap(12)))
        if (summary.yours > 0) BasicText(yoursText(summary.yours), style = numberText(12f, colors.accent))
        if (summary.isShared) SharedIcon(13f, colors.textTertiary)
        Box(Modifier.widthIn(min = 28.dp).clearAndSetSemantics { contentDescription = toGet }, contentAlignment = Alignment.CenterEnd) {
            BasicText(
                if (summary.remaining == 0) "—" else "${summary.remaining}",
                style =
                    numberText(13f, if (summary.remaining == 0) colors.textTertiary else colors.textSecondary)
                        .copy(textAlign = TextAlign.End),
            )
        }
    }
}

@Composable
private fun SharedIcon(
    pointSize: Float,
    tint: Color,
) {
    val shared = stringResource(R.string.home_shared)
    Symbol("person.2", pointSize, tint, Modifier.semantics { contentDescription = shared })
}

// What the rows say (ViewsComponentsListCard.swift:240-265).

@Composable
@ReadOnlyComposable
private fun yoursText(count: Int): String = stringResource(R.string.home_yours, count)

/** "2 yours", when any of the list's items are the person's. */
@Composable
@ReadOnlyComposable
private fun yoursPart(summary: HomeRowSummary): String? = if (summary.yours > 0) yoursText(summary.yours) else null

/**
 * A row's line from its parts, " · " between them as iOS joins them (`home_row_join`, M14b): each part is a whole
 * phrase and the join a pattern, so a translation can reorder them where iOS adds suffixes to a string.
 */
@Composable
@ReadOnlyComposable
private fun joined(vararg parts: String?): String {
    val present = parts.filterNotNull()
    return present.drop(1).fold(present.first()) { line, part -> stringResource(R.string.home_row_join, line, part) }
}

/** "Shared · 51 min. ago · 2 yours". */
@Composable
@ReadOnlyComposable
internal fun ledgerLine(
    summary: HomeRowSummary,
    now: Instant,
): String {
    val age = relativeText(RelativeAge.of(summary.list.updatedAt, now), currentLocale())
    return joined(if (summary.isShared) stringResource(R.string.home_ledger_shared, age) else age, yoursPart(summary))
}

/** "1 to get · with Aleesha", "Nothing yet", "All done". */
@Composable
@ReadOnlyComposable
internal fun tintLine(summary: HomeRowSummary): String =
    when (summary.tintLine) {
        HomeRowSummary.Line.NOTHING_YET, HomeRowSummary.Line.EMPTY -> stringResource(R.string.home_nothing_yet)
        HomeRowSummary.Line.ALL_DONE -> stringResource(R.string.home_all_done)
        HomeRowSummary.Line.REMAINING -> {
            val remaining =
                stringResource(
                    when (summary.verb) {
                        HomeRowSummary.Verb.TO_GET -> R.string.home_to_get_count
                        HomeRowSummary.Verb.TO_DO -> R.string.home_to_do_count
                        HomeRowSummary.Verb.LEFT -> R.string.home_left_count
                    },
                    summary.remaining,
                )
            val who =
                when {
                    !summary.isShared -> null
                    summary.otherMember != null -> stringResource(R.string.home_with_member, summary.otherMember!!)
                    else -> stringResource(R.string.home_shared_part)
                }
            joined(remaining, who, yoursPart(summary))
        }
    }

/** "1 item · shared", "Empty", "All done". */
@Composable
@ReadOnlyComposable
internal fun softLine(summary: HomeRowSummary): String =
    when (summary.softLine) {
        HomeRowSummary.Line.EMPTY, HomeRowSummary.Line.NOTHING_YET -> stringResource(R.string.home_empty_list)
        HomeRowSummary.Line.ALL_DONE -> stringResource(R.string.home_all_done)
        HomeRowSummary.Line.REMAINING ->
            joined(
                pluralStringResource(R.plurals.home_items, summary.remaining, summary.remaining),
                if (summary.isShared) stringResource(R.string.home_shared_part) else null,
                yoursPart(summary),
            )
    }

/**
 * [age] in words, as iOS's `RelativeDateTimeFormatter` with `.abbreviated` units says it ("1 hr ago", "6 days ago",
 * "in 0 sec."): ICU's short style, which is the same CLDR data Apple's formatter reads.
 */
internal fun relativeText(
    age: RelativeAge,
    locale: Locale,
): String {
    val formatter =
        relativeFormatters.getOrPut(locale) {
            RelativeDateTimeFormatter.getInstance(
                ULocale.forLocale(locale),
                null,
                RelativeDateTimeFormatter.Style.SHORT,
                DisplayContext.CAPITALIZATION_NONE,
            )
        }
    val unit =
        when (age.unit) {
            RelativeAge.Field.YEAR -> RelativeDateTimeFormatter.RelativeUnit.YEARS
            RelativeAge.Field.MONTH -> RelativeDateTimeFormatter.RelativeUnit.MONTHS
            RelativeAge.Field.WEEK -> RelativeDateTimeFormatter.RelativeUnit.WEEKS
            RelativeAge.Field.DAY -> RelativeDateTimeFormatter.RelativeUnit.DAYS
            RelativeAge.Field.HOUR -> RelativeDateTimeFormatter.RelativeUnit.HOURS
            RelativeAge.Field.MINUTE -> RelativeDateTimeFormatter.RelativeUnit.MINUTES
            RelativeAge.Field.SECOND -> RelativeDateTimeFormatter.RelativeUnit.SECONDS
        }
    val direction = if (age.isPast) RelativeDateTimeFormatter.Direction.LAST else RelativeDateTimeFormatter.Direction.NEXT
    return formatter.format(abs(age.amount).toDouble(), direction, unit)
}

/**
 * [relativeText]'s formatters, one per locale, made once rather than for every row drawn. ICU's formatter is immutable
 * and safe to share between threads (it guards its own number format and break iterator).
 */
private val relativeFormatters = ConcurrentHashMap<Locale, RelativeDateTimeFormatter>()

private const val STACKED_FONT_SCALE = 1.5f

/**
 * What SwiftUI's `Spacer(minLength: 8)` adds after a row's name, beyond the stack's [spacing] the Row already puts
 * between the name and what follows: the stack's spacing on the spacer's far side, and the spacer itself.
 */
private fun spacerGap(spacing: Int) = (spacing + 8).dp
