package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.RunningLow
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.featureslogic.HomeCard
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.UUID
import javax.inject.Inject

/** The running-low hints' data (iOS `RunningLowHints`, ViewsRunningLowHints.swift). */
@HiltViewModel
public class RunningLowViewModel
    @Inject
    constructor(
        private val runningLow: RunningLow,
    ) : ViewModel() {
        internal fun cards(listId: UUID) = runningLow.cards(listId)

        internal suspend fun dismiss(card: HomeCard) = runningLow.dismiss(card)
    }

/** V2: up to two hints on a grocery list; [add] puts the item on this list, as typing it would. */
@Composable
public fun RunningLowHints(
    listId: UUID,
    add: (String) -> Boolean,
    viewModel: RunningLowViewModel = hiltViewModel(),
) {
    val flow = remember(viewModel, listId) { viewModel.cards(listId) }
    val cards by flow.collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val words = stringResource(R.string.running_low_added)
    RunningLowCards(
        cards,
        onAdd = { card ->
            val name = card.name.replaceFirstChar { it.titlecase(Locale.getDefault()) }
            if (add(name)) {
                @Suppress("DEPRECATION")
                view.announceForAccessibility(words.format(name, card.otherName.orEmpty()))
            }
        },
        onDismiss = { card -> scope.launch { viewModel.dismiss(card) } },
    )
}

@Composable
internal fun RunningLowCards(
    cards: List<HomeCard>,
    onAdd: (HomeCard) -> Unit,
    onDismiss: (HomeCard) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val locale = LocalLocale.current.platformLocale
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        cards.forEach { card ->
            val name = card.name.replaceFirstChar { it.titlecase(locale) }
            Row(
                Modifier
                    .padding(start = 16.dp, end = 16.dp, top = 8.dp)
                    .fillMaxWidth()
                    .styledCard()
                    .padding(start = 14.dp, top = 4.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol("cart", 15f, colors.textSecondary)
                Column(
                    Modifier.weight(1f).testTag("running-low-${card.name}").semantics(mergeDescendants = true) {},
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    BasicText(stringResource(R.string.running_low_title, name), style = appText(14f, colors.text, FontWeight.Medium))
                    BasicText(stringResource(R.string.running_low_reason), style = appText(12f, colors.textSecondary))
                }
                val spoken = stringResource(R.string.running_low_add_to, card.name, card.otherName.orEmpty())
                Box(
                    Modifier
                        .clickable(role = Role.Button) { onAdd(card) }
                        .semantics { contentDescription = spoken }
                        .testTag("running-low-add-${card.name}")
                        .heightIn(min = 48.dp)
                        .widthIn(min = 48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        stringResource(R.string.running_low_add),
                        Modifier.semantics { hideFromAccessibility() },
                        style = appText(15f, colors.accent, FontWeight.SemiBold),
                    )
                }
                val dismiss = stringResource(R.string.running_low_dismiss, card.name)
                Box(
                    Modifier
                        .size(48.dp)
                        .clickable(role = Role.Button) { onDismiss(card) }
                        .semantics { contentDescription = dismiss }
                        .testTag("running-low-dismiss-${card.name}"),
                    contentAlignment = Alignment.Center,
                ) { Symbol("xmark", 13f, colors.textTertiary) }
            }
        }
    }
}
