package com.mwbm.clearlist.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.ListFilter
import com.mwbm.clearlist.core.featureslogic.ListTidy

// Lists' filter row, "Not Used Lately" and the folder suggestion (docs/groups/DESIGN.md D49; the rules are ListTidy).

private val ListFilter.label: Int
    get() =
        when (this) {
            ListFilter.ALL -> R.string.home_filter_all
            ListFilter.SHARED -> R.string.home_filter_shared
            ListFilter.GROCERY -> R.string.home_filter_grocery
            ListFilter.TODO -> R.string.home_filter_todo
            ListFilter.PACKING -> R.string.home_filter_packing
            ListFilter.GIFT -> R.string.home_filter_gift
            ListFilter.TRIP -> R.string.home_filter_trip
            ListFilter.PROJECT -> R.string.home_filter_project
            ListFilter.OTHER -> R.string.home_filter_other
        }

@Composable
internal fun ListFilterRow(
    filters: List<ListFilter>,
    selected: ListFilter,
    onSelect: (ListFilter) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val plain = if (tokens.style == ClearlistStyle.NATIVE || tokens.style == ClearlistStyle.SOFT) colors.surface else colors.field
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = sideInset(tokens.style)),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (filter in filters) {
            val chosen = filter == selected
            Box(
                Modifier
                    .selectable(chosen, role = Role.Tab) { onSelect(filter) }
                    .testTag("list-filter-${filter.raw}")
                    .heightIn(min = 48.dp)
                    .widthIn(min = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    stringResource(filter.label),
                    Modifier
                        .background(if (chosen) colors.accentFill else plain, StyleMetrics.Capsule)
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    style =
                        appText(
                            14f,
                            if (chosen) colors.onAccentFill else colors.text,
                            if (chosen) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                )
            }
        }
    }
}

/** The lists not used lately: one row, which opens them in place. */
@Composable
internal fun QuietListsButton(
    count: Int,
    open: Boolean,
    onToggle: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val state = stringResource(if (open) R.string.home_quiet_expanded else R.string.home_quiet_collapsed)
    val hint = stringResource(R.string.home_quiet_hint)
    Row(
        Modifier
            .padding(horizontal = sideInset(tokens.style))
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onToggle)
            .testTag("lists-quiet")
            .semantics {
                stateDescription = state
                onClick(hint, null)
            }.heightIn(min = 48.dp)
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("clock.arrow.circlepath", 15f, colors.textSecondary)
        BasicText(
            stringResource(R.string.home_quiet, count),
            Modifier.weight(1f),
            style = appText(15f, colors.textSecondary, FontWeight.Medium),
        )
        Symbol(if (open) "chevron.up" else "chevron.down", 12f, colors.textSecondary)
    }
}

/** The one folder worth suggesting: a tap makes the move, "Not Now" turns it down ("suggest, don't decide"). */
@Composable
internal fun FolderSuggestionCard(
    suggestion: ListTidy.Suggestion,
    entries: List<ListTidy.Entry>,
    actions: HomeActions,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val names = entries.filter { it.id in suggestion.lists }.map { it.name }
    val new = suggestion.folder == null
    val title =
        if (names.size == 1) {
            stringResource(if (new) R.string.home_suggest_new_one else R.string.home_suggest_move_one, names[0], suggestion.name)
        } else {
            stringResource(if (new) R.string.home_suggest_new_many else R.string.home_suggest_move_many, names.size, suggestion.name)
        }
    Column(
        Modifier
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .fillMaxWidth()
            .homeCard()
            .testTag("folder-suggestion")
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            Modifier.semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Symbol("folder.badge.plus", 20f, colors.accent)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(title, style = appText(15f, colors.text, FontWeight.SemiBold))
                if (names.size > 1) {
                    BasicText(
                        names.joinToString(", "),
                        style = appText(13f, colors.textSecondary),
                        maxLines = if (largeText()) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        // The buttons wrap at large text sizes.
        FlowRow(Modifier.padding(start = 32.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier
                    .clip(StyleMetrics.Capsule)
                    .clickable(role = Role.Button) { actions.onAcceptSuggestion(suggestion) }
                    .testTag("folder-suggestion-accept")
                    .heightIn(min = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    stringResource(if (new) R.string.home_suggest_make else R.string.home_suggest_move),
                    Modifier.background(colors.cta, StyleMetrics.Capsule).padding(horizontal = 16.dp, vertical = 7.dp),
                    style = appText(14f, colors.onCta, FontWeight.SemiBold),
                )
            }
            Box(
                Modifier
                    .clip(StyleMetrics.Capsule)
                    .clickable(role = Role.Button) { actions.onDismissSuggestion(suggestion) }
                    .testTag("folder-suggestion-dismiss")
                    .heightIn(min = 48.dp)
                    .widthIn(min = 48.dp),
                contentAlignment = Alignment.Center,
            ) { BasicText(stringResource(R.string.home_suggest_not_now), style = appText(14f, colors.accent, FontWeight.Medium)) }
        }
    }
}
