package com.mwbm.clearlist.feature.analytics

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.SwipeActionsRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.tactile
import com.mwbm.clearlist.core.featureslogic.BasketCard
import java.util.UUID

/** iOS gives the Basket Tracker's screens no identifiers; these are the tags tests find their parts by. */
internal object BasketTags {
    const val LIST = "basket-list"
    const val NAME_FIELD = "basket-name"
    const val EMOJI_FIELD = "basket-emoji"
    const val SEARCH_FIELD = "basket-search"
    const val TEMPLATE = "basket-template"
    const val SAVE = "basket-save"
    const val CANCEL = "basket-cancel"
    const val DETAIL = "basket-detail"

    fun card(name: String): String = "basket-$name"

    fun match(key: String): String = "basket-match-$key"

    fun chip(name: String): String = "basket-chip-$name"

    fun item(key: String): String = "basket-item-$key"
}

/** What the Basket Tracker can ask for: back, a basket opened, one deleted (confirmed). */
@Immutable
internal class BasketTrackerActions(
    val onBack: () -> Unit = {},
    val onOpenBasket: (UUID) -> Unit = {},
    val onDelete: (UUID) -> Unit = {},
)

/**
 * The Basket Tracker, pushed from Analytics' Overview (iOS `BasketTrackerView`, ViewsBasketTrackerView.swift:14-149):
 * back, "Basket Tracker" inline and + (Create Basket); a card per basket, newest first, opening its detail
 * ([onOpenBasket]), each swiped to Delete (confirmed first); without any, "Track Basket Costs" and Create Basket.
 * Create Basket opens over it ([CreateBasketSheet]).
 */
@Composable
public fun BasketTrackerScreen(
    viewModel: BasketTrackerViewModel,
    onBack: () -> Unit,
    onOpenBasket: (UUID) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(viewModel, onBack, onOpenBasket) { BasketTrackerActions(onBack, onOpenBasket, viewModel::delete) }
    // Create Basket while it shows (iOS `showCreateSheet`): a new showing each time it opens.
    var creating by rememberSaveable { mutableStateOf<String?>(null) }
    BasketTrackerFrame(state, actions, onCreate = { creating = UUID.randomUUID().toString() }, modifier = modifier)
    creating?.let { showing -> key(showing) { CreateBasketSheet(onDismiss = { creating = null }) } }
}

/** The screen for [state]; [initialDelete] opens with a basket's confirmation up, for screenshots. */
@Composable
internal fun BasketTrackerFrame(
    state: BasketTrackerState,
    actions: BasketTrackerActions,
    onCreate: () -> Unit,
    modifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(),
    initialDelete: UUID? = null,
) {
    val colors = ClearlistTheme.colors
    // The basket whose Delete was swiped to, while its confirmation is up (iOS `basketToDelete`).
    var deleting by rememberSaveable { mutableStateOf(initialDelete?.toString()) }
    Column(modifier.fillMaxSize().background(colors.canvas)) {
        NavigationBar(onBack = actions.onBack, title = stringResource(R.string.basket_tracker_title)) {
            BarButton("plus", stringResource(R.string.basket_create), onCreate)
        }
        when {
            !state.loaded -> Unit
            state.isEmpty -> BasketsEmptyState(onCreate, Modifier.weight(1f))
            else ->
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(scroll)
                        .testTag(BasketTags.LIST)
                        .padding(top = LIST_TOP),
                ) {
                    for (card in state.cards) {
                        BasketCardRow(card, state.currencyCode, onOpen = { actions.onOpenBasket(card.basket.id) }) {
                            deleting = card.basket.id.toString()
                        }
                    }
                    // Clear of the system navigation bar, which a pushed screen draws behind (edge to edge).
                    Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                }
        }
    }
    deleting?.let { id ->
        val basketId = UUID.fromString(id)
        DeleteBasketDialog(
            name = state.basket(basketId)?.name,
            onDelete = {
                deleting = null
                actions.onDelete(basketId)
            },
            onCancel = { deleting = null },
        )
    }
}

/**
 * A basket's card (`basketCard`, :113-146) in its list row (iOS's plain `List` row, 16 in from the sides and 15 above
 * and below): the emoji at 32, the name and "N items", today's cost in the brand colour when anything is priced, the
 * chevron. Tapping opens it (pressed, it shrinks, as `.tactile`); swiped, it shows Delete (no full swipe).
 */
@Composable
private fun BasketCardRow(
    card: BasketCard,
    currencyCode: String,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val money = money(currencyCode)
    val source = remember { MutableInteractionSource() }
    val delete = stringResource(R.string.basket_delete)
    SwipeActionsRow(
        Modifier.testTag(BasketTags.card(card.basket.name)),
        trailing = listOf(SwipeAction(delete, "trash", tokens.system.red, onDelete)),
        allowsFullSwipeTrailing = false,
        onClick = onOpen,
        interactionSource = source,
    ) {
        Box(Modifier.padding(horizontal = 16.dp, vertical = ROW_INSET)) {
            Row(
                Modifier.tactile(source).analyticsCard(14.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(card.basket.emoji, style = appText(32f, colors.text))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Line(card.basket.name, appText(16f, colors.text, FontWeight.SemiBold))
                    Line(
                        pluralStringResource(R.plurals.basket_items_count, card.itemCount, card.itemCount),
                        appText(13f, colors.textSecondary),
                    )
                }
                card.latestCost?.let { Line(money.of(it), digitsText(16f, tokens.brand, FontWeight.Bold)) }
                Symbol("chevron.right", 13f, quaternaryLabel())
            }
        }
    }
}

/**
 * No baskets (iOS's `ContentUnavailableView`, ViewsBasketTrackerView.swift:145-154): the basket glyph, "Track Basket Costs",
 * what a basket is for, and Create Basket, centred as the app's other empty states draw it.
 */
@Composable
private fun BasketsEmptyState(
    onCreate: () -> Unit,
    modifier: Modifier,
) {
    val colors = ClearlistTheme.colors
    Column(
        modifier.fillMaxWidth().padding(horizontal = 32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(1f))
        Symbol("basket.fill", 44f, colors.textSecondary)
        Spacer(Modifier.height(14.dp))
        BasicText(
            stringResource(R.string.basket_empty_title),
            Modifier.semantics { heading() },
            style = appText(22f, colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(4.dp))
        BasicText(
            stringResource(R.string.basket_empty_message),
            style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(16.dp))
        AccentButton(stringResource(R.string.basket_create_action), onCreate, Modifier.padding(horizontal = 16.dp), symbol = "plus")
        Spacer(Modifier.weight(1f))
    }
}

/**
 * `Delete "{name}"?` (iOS's `confirmationDialog`, titled, as Android's alert): what goes and what stays, Delete in red
 * and Cancel. A basket that has gone meanwhile is called "basket", and Delete then deletes nothing.
 */
@Composable
private fun DeleteBasketDialog(
    name: String?,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.basket_delete_title, name ?: stringResource(R.string.basket_delete_fallback))) },
        text = { Text(stringResource(R.string.basket_delete_message)) },
        confirmButton = {
            TextButton(onClick = onDelete) { Text(stringResource(R.string.basket_delete), color = ClearlistTheme.tokens.system.red) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}

/** iOS 26's inline bar is 54 tall where this one is 44, and the list's first row starts 15 below it. */
private val LIST_TOP = 10.dp

/** A plain `List` row's inset above and below its card (basket-*: the cards 30 apart, the first 15 below the bar). */
private val ROW_INSET = 15.dp
