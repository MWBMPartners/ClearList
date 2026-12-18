package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.common.TripAiStamp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.TripAiDecisions
import com.mwbm.clearlist.core.featureslogic.TripAiDraftText
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiSuggestion
import com.mwbm.clearlist.core.network.TripAiSuggestionStatus
import com.mwbm.clearlist.core.network.TripAiText
import com.mwbm.clearlist.core.network.TripAiValidation
import com.mwbm.clearlist.core.network.TripAiVote
import java.time.ZoneId

// AI suggestions on the trip screens (AI trips A2; iOS ViewsTripAIDraftCard.swift `TripAIDraftCard`): the draft card, its decisions
// (Accept, Edit, Discard, Ask Group to Vote), the poll's Interested and Not for Me, and the Ideas section's label. Placement and
// wording are pure (`TripAiPlacement.kt` in :core:features-logic); the state and every action go through `TripAiSource`.
//
// A draft never looks confirmed: a dashed border, the sparkles icon and the words "AI suggestion" and "Opening hours not checked"
// say so (never colour alone), and TalkBack reads "not confirmed". Names, places and reasons are the server's plain text, drawn by
// BasicText from a String, never parsed as markup or turned into a link. Every control is at least 48 dp tall ([MinTouch]; iOS 44 pt).

/** The dash and gap of the card's border, in dp (iOS `StrokeStyle(dash: [6, 4])`). */
private const val DASH_ON = 6f
private const val DASH_OFF = 4f

/**
 * One draft: its details and decisions, or, once discarded, its name struck through with Undo Discard for someone who can decide
 * (iOS `TripAIDraftCard`; `trip-ai-card-<uuid>`).
 */
@Composable
internal fun TripAiDraftCard(
    draft: TripAiSuggestion,
    state: TripAiState,
    zone: ZoneId,
    accent: Color,
    busy: Boolean,
    onAccept: () -> Unit,
    onEdit: () -> Unit,
    onDiscard: () -> Unit,
    onPoll: () -> Unit,
    onVote: (TripAiVote?) -> Unit,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    val radius = ClearlistTheme.metrics.cardRadius
    // Native keeps the shape its goldens pin (12 percent of the card, drawn since A2); the other styles take their radius in dp.
    val shape = if (ClearlistTheme.style == ClearlistStyle.NATIVE) RoundedCornerShape(NATIVE_CORNER_PERCENT) else RoundedCornerShape(radius)
    val uuid = TripAiStamp.lower(draft.id)
    val discarded = draft.statusValue == TripAiSuggestionStatus.DISCARDED
    Column(
        modifier
            .fillMaxWidth()
            .background(colors.surface.copy(alpha = SURFACE_ALPHA), shape)
            .dashedBorder(accent, radius)
            .padding(12.dp)
            .semantics { testTag = "trip-ai-card-$uuid" },
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (discarded) {
            DiscardedRow(draft, state, busy, uuid, onUndo)
        } else {
            Details(draft, state, zone, uuid)
            Controls(draft, state, accent, busy, uuid, onAccept, onEdit, onDiscard, onPoll, onVote)
        }
    }
}

private const val NATIVE_CORNER_PERCENT = 12
private const val SURFACE_ALPHA = 0.55f

/** The dashed outline: 1.5 dp in [color], the dash 6 on and 4 off (iOS's strokeBorder with its dash). */
private fun Modifier.dashedBorder(
    color: Color,
    radius: Dp,
): Modifier =
    drawBehind {
        val width = 1.5.dp.toPx()
        val inset = width / 2
        drawRoundRect(
            color,
            topLeft =
                androidx.compose.ui.geometry
                    .Offset(inset, inset),
            size =
                androidx.compose.ui.geometry
                    .Size(size.width - width, size.height - width),
            cornerRadius = CornerRadius(radius.toPx()),
            style = Stroke(width, pathEffect = PathEffect.dashPathEffect(floatArrayOf(DASH_ON.dp.toPx(), DASH_OFF.dp.toPx()))),
        )
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Details(
    draft: TripAiSuggestion,
    state: TripAiState,
    zone: ZoneId,
    uuid: String,
) {
    val colors = ClearlistTheme.colors
    val locale = LocalLocale.current.platformLocale
    val use24Hour = rememberUse24Hour()
    val label = TripAiDraftText.accessibilityLabel(draft, zone, locale, use24Hour)
    val spoken = TripAiDraftText.spoken(draft, zone, locale, use24Hour)
    val unchecked = draft.validationValue != TripAiValidation.CURRENT
    Column(
        Modifier
            .fillMaxWidth()
            // One element for TalkBack: "AI suggestion, <name>, <time or Idea>, not confirmed", then the rest as its value.
            .clearAndSetSemantics {
                testTag = "trip-ai-suggestion-$uuid"
                contentDescription = label
                stateDescription = spoken
            },
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // The two labels sit side by side, and the second goes under the first where they don't fit (the largest font).
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Symbol("sparkles", 13f, colors.textSecondary)
                BasicText(stringResource(R.string.trip_ai_suggestion), style = appText(13f, colors.textSecondary, FontWeight.SemiBold))
            }
            if (unchecked) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Symbol("exclamationmark.triangle", 13f, WarningText.color())
                    BasicText(
                        stringResource(R.string.trip_ai_needs_checking),
                        style = appText(13f, WarningText.color(), FontWeight.SemiBold),
                    )
                }
            }
        }
        BasicText(draft.name, style = appText(17f, colors.text, FontWeight.SemiBold))
        Line(TripAiDraftText.timeRange(draft, zone, locale, use24Hour) ?: stringResource(R.string.trip_ai_idea), "clock")
        TripAiDraftText.placeLine(draft)?.let { Line(it, "mappin.and.ellipse") }
        TripAiDraftText.travel(draft, zone, locale, use24Hour)?.let { Line(it, travelSymbol(draft.travelMode)) }
        if (draft.reason.isNotEmpty()) BasicText(draft.reason, style = appText(14f, colors.textSecondary))
        Line(stringResource(R.string.trip_ai_opening_hours), "info.circle", size = 13f)
    }
    // The tallies are a separate element: they change while the poll runs.
    TripAiDecisions.tallies(state, draft)?.let { tallies ->
        BasicText(tallies, Modifier.testTag("trip-ai-tallies-$uuid"), style = appText(13f, colors.text, FontWeight.Medium))
    }
}

private fun travelSymbol(mode: String): String =
    when (mode) {
        "drive" -> "car"
        "transit" -> "tram.fill"
        else -> "figure.walk"
    }

@Composable
private fun Line(
    text: String,
    symbol: String,
    size: Float = 14f,
) {
    val colors = ClearlistTheme.colors
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
        Symbol(symbol, size, colors.textSecondary, Modifier.padding(top = 1.dp))
        BasicText(text, Modifier.weight(1f), style = appText(size, colors.textSecondary))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Controls(
    draft: TripAiSuggestion,
    state: TripAiState,
    accent: Color,
    busy: Boolean,
    uuid: String,
    onAccept: () -> Unit,
    onEdit: () -> Unit,
    onDiscard: () -> Unit,
    onPoll: () -> Unit,
    onVote: (TripAiVote?) -> Unit,
) {
    if (TripAiDecisions.canVote(state, draft)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            VoteButton(draft, TripAiVote.YES, stringResource(R.string.trip_ai_interested), accent, busy, uuid, onVote)
            VoteButton(draft, TripAiVote.NO, stringResource(R.string.trip_ai_not_for_me), accent, busy, uuid, onVote)
        }
    }
    if (TripAiDecisions.showsDecisions(state)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TripAiButton(
                stringResource(R.string.trip_ai_accept),
                "checkmark.circle",
                "trip-ai-accept-$uuid",
                accent,
                busy,
                prominent = true,
                onClick = onAccept,
            )
            TripAiButton(stringResource(R.string.trip_ai_edit), "pencil", "trip-ai-edit-$uuid", accent, busy, onClick = onEdit)
            TripAiButton(
                stringResource(R.string.trip_ai_discard),
                "trash",
                "trip-ai-discard-$uuid",
                accent,
                busy,
                destructive = true,
                onClick = onDiscard,
            )
            if (TripAiDecisions.canPoll(state)) {
                TripAiButton(
                    stringResource(if (draft.pollOpen) R.string.trip_ai_close_voting else R.string.trip_ai_ask_vote),
                    if (draft.pollOpen) "lock" else "person.3",
                    "trip-ai-poll-$uuid",
                    accent,
                    busy,
                    onClick = onPoll,
                )
            }
        }
    }
}

/** Interested or Not for me: the chosen one is filled and says "Your vote"; tapping it again takes the vote back. */
@Composable
private fun VoteButton(
    draft: TripAiSuggestion,
    value: TripAiVote,
    title: String,
    accent: Color,
    busy: Boolean,
    uuid: String,
    onVote: (TripAiVote?) -> Unit,
) {
    val chosen = draft.myVoteValue == value
    val yes = value == TripAiVote.YES
    val yourVote = stringResource(R.string.trip_ai_your_vote)
    TripAiButton(
        title,
        symbol = "hand.thumbsup" + if (chosen) ".fill" else "",
        tag = "trip-ai-vote-${value.raw}-$uuid",
        accent = accent,
        busy = busy,
        prominent = chosen,
        // SF Symbols' thumbs-down is a thumbs-up turned over; the icon set has the one.
        symbolModifier = if (yes) Modifier else Modifier.rotate(180f),
        semantics = {
            selected = chosen
            if (chosen) stateDescription = yourVote
        },
        onClick = { onVote(TripAiDecisions.voteAfterTap(draft, value)) },
    )
}

/**
 * A card's button (iOS's bordered `Label` button, 44 pt tall at least): a pill with its icon and title, [accent]-tinted when it is the
 * prominent one, red when it discards, 48 dp tall at least. Off while an action on the trip is under way ([busy]).
 */
@Composable
internal fun TripAiButton(
    title: String,
    symbol: String,
    tag: String,
    accent: Color,
    busy: Boolean,
    modifier: Modifier = Modifier,
    prominent: Boolean = false,
    destructive: Boolean = false,
    symbolModifier: Modifier = Modifier,
    semantics: androidx.compose.ui.semantics.SemanticsPropertyReceiver.() -> Unit = {},
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val tint =
        if (destructive) {
            ClearlistTheme.tokens.system.red
        } else if (prominent) {
            accent
        } else {
            colors.text
        }
    Row(
        modifier
            .heightIn(min = MinTouch)
            .widthIn(min = MinTouch)
            .background(if (prominent) accent.copy(alpha = 0.15f) else colors.field, RoundedCornerShape(MinTouch))
            .clickable(enabled = !busy, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp)
            .semantics {
                testTag = tag
                semantics()
            },
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol(symbol, 15f, tint, symbolModifier)
        BasicText(title, style = appText(15f, tint, FontWeight.Medium))
    }
}

/** A discarded draft: its name struck through and, for someone who can decide, Undo Discard (iOS `discardedRow`). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiscardedRow(
    draft: TripAiSuggestion,
    state: TripAiState,
    busy: Boolean,
    uuid: String,
    onUndo: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    // The name, then Undo Discard beside it, or under it where they don't fit (never a name broken mid-word).
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Symbol("trash", 15f, colors.textSecondary)
            BasicText(
                TripAiText.discardedName(draft.name),
                style = appText(15f, colors.textSecondary).copy(textDecoration = TextDecoration.LineThrough),
            )
        }
        if (TripAiDecisions.showsDecisions(state)) {
            TripAiButton(
                stringResource(R.string.trip_ai_undo_discard),
                "arrow.uturn.backward",
                "trip-ai-undo-$uuid",
                colors.accent,
                busy,
                onClick = onUndo,
            )
        }
    }
}

/** The Ideas section's AI drafts under a small label (iOS `TripAIIdeasHeader`; `trip-ai-ideas`). */
@Composable
internal fun TripAiIdeasHeader(modifier: Modifier = Modifier) {
    val colors = ClearlistTheme.colors
    Row(
        modifier.fillMaxWidth().semantics { heading() }.testTag("trip-ai-ideas"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("sparkles", 13f, colors.textSecondary)
        BasicText(stringResource(R.string.trip_ai_suggestions), style = appText(13f, colors.textSecondary, FontWeight.SemiBold))
    }
}
