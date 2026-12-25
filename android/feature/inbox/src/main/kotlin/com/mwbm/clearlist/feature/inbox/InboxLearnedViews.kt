package com.mwbm.clearlist.feature.inbox

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.inbox.FilingOffer
import com.mwbm.clearlist.core.data.inbox.InboxProviders
import com.mwbm.clearlist.core.data.inbox.InboxReason
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.featureslogic.DestinationContainer
import com.mwbm.clearlist.core.featureslogic.DestinationRule
import com.mwbm.clearlist.core.featureslogic.DestinationSuggestion
import com.mwbm.clearlist.core.featureslogic.InboxLearnedScope

// What ClearList has learned on this device (ClearList V2 G8; iOS ViewsInboxLearned.swift): what a learned place is called,
// and the weekly "What I learned" card in the inbox. The Learned Rules page (:feature:settings) says the same things.

/** A learned rule in words. */
public object InboxLearnedWords {
    /** "type:event" as "Event"; "sender:event:ticketmaster" as "Event from Ticketmaster". */
    public fun scope(
        context: Context,
        key: String,
    ): String {
        val scope = InboxLearnedScope.of(key) ?: return key
        val type = context.getString(InboxDestinationText.typeLabel(scope.type, null))
        val provider = scope.provider ?: return type
        return context.getString(R.string.inbox_learned_scope_sender, type, InboxProviders.name(provider))
    }

    /** The place by the name it goes by now; a rule whose place is gone says so. */
    public fun placeName(
        context: Context,
        rule: DestinationRule,
        containers: List<DestinationContainer>,
    ): String = InboxDestinationText.title(context, rule.choice, containers.firstOrNull { it.id == rule.choice.id }?.name)

    public fun reason(
        context: Context,
        rule: DestinationRule,
    ): String {
        val choice = rule.choice
        val suggestion = DestinationSuggestion(choice.calendar, choice.kind, choice.id, "learned", count = rule.count, by = rule.by)
        return InboxDestinationText.reason(context, InboxReason.Suggestion(suggestion, null))
    }
}

/** "What I Learned": only when there is something new, and at most weekly. */
@Composable
internal fun InboxLearnedCardView(
    news: List<DestinationRule>,
    containers: List<DestinationContainer>,
    /** Null where the Learned Rules page can't be opened from here. */
    open: (() -> Unit)?,
    dismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val context = LocalContext.current
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .styledCard()
            .padding(12.dp)
            .testTag("inbox-learned-card"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        StyleSectionTitle(stringResource(R.string.inbox_learned_card_title))
        for (rule in news.take(3)) {
            BasicText(
                stringResource(
                    R.string.inbox_learned_card_line,
                    InboxLearnedWords.scope(context, rule.key),
                    InboxLearnedWords.placeName(context, rule, containers),
                ),
                style = appText(15f, colors.text),
            )
        }
        if (news.size > 3) {
            BasicText(stringResource(R.string.inbox_learned_more, news.size - 3), style = appText(13f, colors.textSecondary))
        }
        if (open != null) CardAction(stringResource(R.string.inbox_learned_see), "inbox-learned-card-open", open)
        CardAction(stringResource(R.string.inbox_learned_dismiss), "inbox-learned-card-dismiss", dismiss)
    }
}

/**
 * "File These by Itself?" (iOS `FilingOfferSection`): asked once, when enough of the person's own filing has shown a pattern.
 * A yes files what waits too.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FilingOfferCard(
    offer: FilingOffer,
    working: Boolean,
    answer: (Boolean) -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        StyleSectionTitle(stringResource(R.string.inbox_offer_title), Modifier.padding(bottom = 8.dp))
        Column(Modifier.fillMaxWidth().styledCard().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(
                Modifier.semantics(mergeDescendants = true) {}.testTag("filing-offer"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BasicText(offer.about, style = appText(17f, colors.text, FontWeight.SemiBold))
                BasicText(stringResource(R.string.inbox_offer_detail, offer.found.run, offer.list), style = appText(15f, colors.text))
                if (offer.shared) BasicText(stringResource(R.string.inbox_offer_shared), style = appText(13f, colors.textSecondary))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PillButton(stringResource(R.string.inbox_offer_yes), true, !working, "filing-offer-yes", { answer(true) }, MinTouch)
                PillButton(stringResource(R.string.inbox_offer_no), false, !working, "filing-offer-no", { answer(false) }, MinTouch)
            }
        }
    }
}

@Composable
private fun CardAction(
    title: String,
    tag: String,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(tag),
        contentAlignment = Alignment.CenterStart,
    ) { BasicText(title, style = appText(15f, ClearlistTheme.colors.accent)) }
}
