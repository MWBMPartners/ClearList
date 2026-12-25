package com.mwbm.clearlist.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.currentLocale
import com.mwbm.clearlist.core.designsystem.rememberMediumDate
import com.mwbm.clearlist.core.featureslogic.DetectedTrip
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.model.ClearList
import java.time.Instant
import java.time.ZoneId

// The cards above Home's lists (ViewsHomeView.swift:576-760). Each is the style's card, padded 12, inset 16 from the
// screen's edges. (iOS's receipt-detected card, Find Receipts in Photos, is iPhone-only: PLAN §6.3.)

/** `Date.formatted(date: .abbreviated, time: .omitted)`: the medium date in the person's language ("28 Oct 2026"). */
@Composable
private fun abbreviatedDate(instant: Instant): String = rememberMediumDate(currentLocale()).format(instant.atZone(ZoneId.systemDefault()))

/** The card's frame: [content] padded 12 on the style's card, in line with the lists and [vertical] above and below. */
@Composable
private fun CardFrame(
    vertical: Dp,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .padding(horizontal = sideInset(ClearlistTheme.style), vertical = vertical)
            .fillMaxWidth()
            .homeCard()
            .padding(12.dp),
    ) { content() }
}

/**
 * The ✕ that dismisses a card, one look on every card (iOS `CardDismissButton`, ViewsComponentsStyleKit.swift): a small
 * glyph in a 24 dp circle, with a 48 dp tap target drawn 12 dp into the card's padding so the card stays its height.
 */
@Composable
private fun DismissButton(
    label: String,
    onClick: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    Box(
        Modifier
            .layout { measurable, constraints ->
                // iOS `.padding(.vertical, -10)`: the target reaches into the card's padding without making it taller.
                val placeable = measurable.measure(constraints)
                val trim = DISMISS_OVERHANG.roundToPx()
                layout(placeable.width, (placeable.height - 2 * trim).coerceAtLeast(0)) { placeable.placeRelative(0, -trim) }
            }.size(DISMISS_TARGET)
            .clip(StyleMetrics.Capsule)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(24.dp).background(tokens.system.fill, CircleShape), contentAlignment = Alignment.Center) {
            Symbol("xmark", 11f, tokens.colors.textSecondary)
        }
    }
}

/** The ✕'s tap target, and how far it reaches into the card's padding above and below. */
private val DISMISS_TARGET = 48.dp
private val DISMISS_OVERHANG = 12.dp

/**
 * Buy Again (ViewsHomeView.swift:649-690): 🔄, "Buy Again" and "From {store} · {date}"; the card opens Buy Again, its
 * ✕ ("Dismiss Buy Again") is a sibling so TalkBack reaches both.
 */
@Composable
internal fun BuyAgainCard(
    receipt: Receipt,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    CardFrame(6.dp) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clickable(role = Role.Button, onClick = onOpen),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText("🔄", style = appText(24f, colors.text))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    BasicText(stringResource(R.string.home_buy_again), style = appText(15f, colors.text, FontWeight.SemiBold))
                    BasicText(
                        stringResource(R.string.home_buy_again_from, receipt.storeName, abbreviatedDate(receipt.receiptDate)),
                        style = appText(13f, colors.textSecondary),
                        maxLines = if (largeText()) Int.MAX_VALUE else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            DismissButton(stringResource(R.string.home_dismiss_buy_again), onDismiss)
        }
    }
}

/**
 * A trip found in the calendar (ViewsHomeView.swift:694-750): its emoji, "Trip to {place} detected!", the dates and
 * kind, an ✕ ("Dismiss trip suggestion") and "Create Packing List" in the call-to-action colour.
 */
@Composable
internal fun TripSuggestionCard(
    trip: DetectedTrip,
    onCreatePackingList: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    CardFrame(6.dp) {
        Column {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                BasicText(trip.tripType.emoji, style = appText(28f, colors.text))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    BasicText(
                        stringResource(R.string.home_trip_detected, trip.destination),
                        style = appText(15f, colors.text, FontWeight.SemiBold),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        val meta = appText(12f, colors.textSecondary)
                        BasicText(abbreviatedDate(trip.startDate), style = meta)
                        BasicText("–", style = meta)
                        BasicText(abbreviatedDate(trip.endDate), style = meta)
                        BasicText("·", style = meta)
                        BasicText(trip.tripType.displayName, style = meta)
                    }
                }
                DismissButton(stringResource(R.string.home_dismiss_trip), onDismiss)
            }
            Row(Modifier.padding(top = 10.dp)) {
                BasicText(
                    stringResource(R.string.home_create_packing_list),
                    Modifier
                        .clip(StyleMetrics.Capsule)
                        .background(colors.cta, StyleMetrics.Capsule)
                        .clickable(role = Role.Button, onClick = onCreatePackingList)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    style = appText(14f, colors.onCta, FontWeight.SemiBold),
                )
                Spacer(Modifier.weight(1f))
            }
        }
    }
}

/**
 * The nudge to archive a finished list (ViewsHomeView.swift:578-631): 🎉, "{name} is done!", "All {n} item(s) checked
 * off" (each up to two lines), Archive in the list's colour (which files it as Completed, F3 §6), and the ✕
 * ("Dismiss").
 */
@Composable
internal fun CompletionNudgeCard(
    list: ClearList,
    totalCount: Int,
    onArchive: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val large = largeText()
    val words = @Composable { modifier: Modifier ->
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicText("🎉", style = appText(24f, colors.text))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(
                    stringResource(R.string.home_nudge_title, list.name),
                    style = appText(15f, colors.text, FontWeight.SemiBold),
                    maxLines = if (large) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                )
                BasicText(
                    pluralStringResource(R.plurals.home_nudge_message, totalCount, totalCount),
                    style = appText(13f, colors.textSecondary),
                    maxLines = if (large) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    val buttons = @Composable {
        BasicText(
            stringResource(R.string.home_archive),
            Modifier
                .clip(StyleMetrics.Capsule)
                .background(tokens.listBaseColor(list.accentColorHex), StyleMetrics.Capsule)
                .clickable(role = Role.Button, onClick = onArchive)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            // White or black on the list's colour, whichever reads (`ListColors.onBase`).
            style = appText(12f, tokens.listColors(list.accentColorHex).onBase, FontWeight.SemiBold),
        )
        DismissButton(stringResource(R.string.home_dismiss), onDismiss)
    }
    CardFrame(4.dp) {
        // At large text sizes the buttons go under the words, which beside them were cut to a letter or two.
        if (large) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                words(Modifier)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { buttons() }
            }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                words(Modifier.weight(1f))
                buttons()
            }
        }
    }
}
