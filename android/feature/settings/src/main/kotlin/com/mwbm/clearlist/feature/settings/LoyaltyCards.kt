package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.SwipeActionsRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.systemSheetBackground
import com.mwbm.clearlist.core.featureslogic.LoyaltyCardForm
import com.mwbm.clearlist.core.model.LoyaltyCard
import java.util.UUID

// Settings ▸ Loyalty Cards (iOS `LoyaltyCardsView`, ViewsLoyaltyCardsView.swift:15-164), measured against
// docs/ios-reference/loyalty/loyalty-*.

/** What Loyalty Cards' controls do: the view model's Save and Delete. */
@Immutable
internal class LoyaltyCardsActions(
    /** Add Loyalty Card ▸ Save: false when the card can't be saved yet (no card name or store name). */
    val save: (LoyaltyCardForm) -> Boolean = { it.canSave },
    /** A row's Delete, once confirmed. */
    val delete: (UUID) -> Unit = {},
)

/** Settings ▸ Loyalty Cards on its own view model, made as the page is pushed and cleared once it has been popped. */
@Composable
internal fun LoyaltyCardsRoute(onBack: () -> Unit) {
    val viewModel = pageViewModel<LoyaltyCardsViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(viewModel) { LoyaltyCardsActions(save = viewModel::save, delete = viewModel::delete) }
    LoyaltyCardsPage(state, actions, onBack)
}

/**
 * Loyalty Cards, pushed from Settings ▸ Features: "Loyalty Cards" with Back and + ("Add Card"); the cards newest first
 * as cards of their own, a tap opening a card's detail and a swipe (or TalkBack's action) revealing Delete, which asks
 * first; with none, "No Loyalty Cards" and Add Card on the sheet's own background, as iOS draws its empty state.
 * Nothing shows until the cards have been read. [initialDeleting] opens it asking, as screenshots need it.
 */
@Composable
internal fun LoyaltyCardsPage(
    state: LoyaltyCardsState,
    actions: LoyaltyCardsActions,
    onBack: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    initialDeleting: UUID? = null,
) {
    var adding by rememberSaveable { mutableStateOf(false) }
    var detail by rememberSaveable { mutableStateOf<UUID?>(null) }
    var deleting by rememberSaveable { mutableStateOf(initialDeleting) }
    val title = stringResource(R.string.loyalty_title)
    val empty = state.loaded && state.cards.isEmpty()
    Column(
        Modifier
            .fillMaxSize()
            .background(if (empty) systemSheetBackground() else Color.Transparent)
            .semantics { paneTitle = title },
    ) {
        SheetBar(
            title,
            BAR_HEIGHT,
            BAR_CENTRE,
            leading = { SheetBackButton(stringResource(R.string.currency_back), onBack) },
            trailing = { SheetIconButton("plus", stringResource(R.string.loyalty_add_card)) { adding = true } },
        )
        when {
            !state.loaded -> Spacer(Modifier.weight(1f))
            empty -> LoyaltyCardsEmpty(onAdd = { adding = true }, Modifier.weight(1f))
            else ->
                LazyColumn(
                    Modifier.weight(1f),
                    state = listState,
                    contentPadding = PaddingValues(top = LIST_TOP, bottom = footInset() + 16.dp),
                ) {
                    items(state.cards, key = { it.id }) { card ->
                        LoyaltyCardRow(card, onOpen = { detail = card.id }, onDelete = { deleting = card.id })
                    }
                }
        }
    }
    if (adding) {
        AddLoyaltyCardSheet(state.currencyCode, onSave = actions.save, onDismiss = { adding = false })
    }
    detail?.let { id ->
        val card = state.card(id)
        if (card != null) {
            LoyaltyCardDetailSheet(card, state.currencyCode, onDismiss = { detail = null })
        } else if (state.loaded) {
            // Deleted while its sheet was up (iOS dismisses it).
            LaunchedEffect(id) { detail = null }
        }
    }
    deleting?.let { id ->
        // iOS's confirmation dialog (:61-78): the card's name while it's still there, Delete in red, Cancel.
        val name = state.card(id)?.cardName ?: stringResource(R.string.loyalty_delete_fallback)
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.loyalty_delete_title, name)) },
            text = { Text(stringResource(R.string.loyalty_delete_message)) },
            confirmButton = {
                TextButton({
                    deleting = null
                    actions.delete(id)
                }) { Text(stringResource(R.string.loyalty_delete), color = ClearlistTheme.tokens.system.red) }
            },
            dismissButton = { TextButton({ deleting = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

/**
 * A card's row (iOS `loyaltyCardRow`, :106-135): its emoji (32) on a 44-point tile of its colour at 15%, its name and
 * store, the barcode mark when it has a number, and the chevron, on the style's surface rounded 14, 16 in from the
 * sides. iOS's plain List rows are 102 apart. TalkBack reads the row as one button, with Delete as an action.
 */
@Composable
private fun LoyaltyCardRow(
    card: LoyaltyCard,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val delete = stringResource(R.string.loyalty_delete)
    SwipeActionsRow(
        trailing = listOf(SwipeAction(delete, "trash", tokens.system.red, onDelete)),
        allowsFullSwipeTrailing = false,
        onClick = onOpen,
    ) {
        Box(Modifier.fillMaxWidth().padding(horizontal = ROW_INSET, vertical = ROW_GAP / 2)) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(colors.surface, RoundedCornerShape(ROW_RADIUS))
                    .padding(ROW_PADDING),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(TILE_SIZE)
                        .background(Rgb.fromHex(card.accentColorHex).toColor().copy(alpha = 0.15f), RoundedCornerShape(TILE_RADIUS)),
                    contentAlignment = Alignment.Center,
                ) { BasicText(card.emoji, style = appText(32f, colors.text), maxLines = 1) }
                Spacer(Modifier.width(ROW_SPACING))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    BasicText(card.cardName, style = appText(16f, colors.text, FontWeight.SemiBold))
                    BasicText(card.storeName, style = appText(14f, colors.textSecondary))
                }
                if (card.cardNumber != null) {
                    Spacer(Modifier.width(ROW_SPACING))
                    Symbol("barcode.viewfinder", 17f, colors.textSecondary)
                }
                Spacer(Modifier.width(ROW_SPACING))
                // SF's 13-point semibold chevron is taller than Material's glyph at the same size.
                Symbol("chevron.right", CHEVRON_POINTS, colors.textTertiary)
            }
        }
    }
}

/**
 * "No Loyalty Cards" (iOS's `ContentUnavailableView`, ViewsLoyaltyCardsView.swift:138-147): the card outline, the title, the
 * hint and Add Card on the accent capsule, centred as the app's other empty states draw it.
 */
@Composable
private fun LoyaltyCardsEmpty(
    onAdd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    Column(
        // Under the bar of a plain view and above the home indicator, as the card's detail lays out.
        modifier.fillMaxWidth().padding(start = 32.dp, top = PLAIN_VIEW_TOP, end = 32.dp, bottom = footInset()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Spacer(Modifier.weight(1f))
        Symbol("creditcard", 44f, colors.textSecondary)
        Spacer(Modifier.height(14.dp))
        BasicText(
            stringResource(R.string.loyalty_empty_title),
            Modifier.semantics { heading() },
            style = appText(22f, colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(4.dp))
        BasicText(
            stringResource(R.string.loyalty_empty_message),
            style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(16.dp))
        AccentCapsuleButton(stringResource(R.string.loyalty_add_card_action), "plus", onAdd)
        Spacer(Modifier.weight(1f))
    }
}

/** iOS's `Label(title, systemImage:)` button at 15 semibold on the accent fill's capsule, 24 by 12 inside. */
@Composable
internal fun AccentCapsuleButton(
    text: String,
    symbol: String,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Row(
        Modifier
            .background(colors.accentFill, StyleMetrics.Capsule)
            .clip(StyleMetrics.Capsule)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(LABEL_SPACING),
    ) {
        Symbol(symbol, 15f, colors.onAccentFill)
        BasicText(text, style = appText(15f, colors.onAccentFill, FontWeight.SemiBold))
    }
}

/** The first card's top below the bar, and the rows' pitch: loyalty-native-light's cards are 72 tall, 102 apart. */
private val LIST_TOP = 4.dp
private val ROW_GAP = 30.dp
private val ROW_INSET = 16.dp
private val ROW_PADDING = 14.dp
private val ROW_RADIUS = 14.dp
private val ROW_SPACING = 14.dp
private val TILE_SIZE = 44.dp
private val TILE_RADIUS = 10.dp
private const val CHEVRON_POINTS = 16f

/** iOS's bar over a plain view (no Form or List) ends a little lower than over a Form: 71 below the sheet's top. */
internal val PLAIN_VIEW_TOP = 5.dp

/** A `Label`'s gap between its icon and its title. */
private val LABEL_SPACING = 8.dp
