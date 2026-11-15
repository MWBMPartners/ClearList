package com.mwbm.clearlist.feature.receipts

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.ClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.featureslogic.ReceiptItem
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

/** iOS has no identifiers on the sheet; these are the tags tests find its parts by. */
internal object BuyAgainTags {
    const val PICKER = "buy-again-receipts"
    const val ITEMS = "buy-again-items"
    const val ADD = "buy-again-add"

    fun receipt(store: String): String = "buy-again-receipt-$store"

    fun item(name: String): String = "buy-again-item-$name"
}

/**
 * Buy Again (iOS `BuyAgainSheet` in a sheet) for [request], over whichever screen opened it: its view model lives as
 * long as this showing does. [onDismiss] runs once it has slid away: after Cancel, a drag, Back, a second after Add,
 * or when Home's list has gone.
 */
@Composable
public fun BuyAgainSheet(
    request: BuyAgainRequest,
    onDismiss: () -> Unit,
) {
    val showing = rememberSaveable { UUID.randomUUID().toString() }
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "Buy Again needs a ViewModelStoreOwner" }
    val stores = remember(parent) { ShowingStores.of(parent) }
    val owner = remember(stores, showing, parent) { stores.owner(showing, parent) }
    val viewModel = hiltViewModel<BuyAgainViewModel, BuyAgainViewModel.Factory>(owner, key = "buy-again") { it.create(request) }
    // Taken away without closing (the host's screens rebuilt for another account): the showing ends. A rotation keeps it.
    val activity = LocalActivity.current
    DisposableEffect(stores, showing) { onDispose { if (activity?.isChangingConfigurations != true) stores.clear(showing) } }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(viewModel) { BuyAgainActions(viewModel::choose, viewModel::toggle, viewModel::add) }
    BuyAgainSheet(state, actions, onDismiss = {
        stores.clear(showing)
        onDismiss()
    })
}

/** What the sheet's controls do. */
@Immutable
internal class BuyAgainActions(
    val choose: (Receipt) -> Unit = {},
    val toggle: (ReceiptItem) -> Unit = {},
    val add: () -> Unit = {},
)

/**
 * The sheet for [state]: once read, "No List to Add To" when a receipt's Buy Again has no list to add to, else Buy
 * Again at the medium and large detents with a grabber, Cancel and the inline title (iOS `NavigationStack`): the
 * receipt picker, the lines or "All items already on list", Add; or "No Receipts Yet". [initialDetent] opens it as
 * screenshots need it.
 */
@Composable
internal fun BuyAgainSheet(
    state: BuyAgainState,
    actions: BuyAgainActions,
    onDismiss: () -> Unit,
    initialDetent: SheetDetent = SheetDetent.Medium,
    items: LazyListState = rememberLazyListState(),
) {
    if (!state.loaded && !state.isFinished) return
    if (state.hasNoList) {
        NoListSheet(onDismiss)
        return
    }
    val sheet = rememberClearlistSheetState(DETENTS, initialDetent)
    val close = rememberClose(sheet, onDismiss)
    LaunchedEffect(state.isFinished) { if (state.isFinished) close() }
    val haptics = rememberClearlistHaptics()
    LaunchedEffect(state.isAdded) { if (state.isAdded) haptics(ClearlistHaptic.SUCCESS) }
    val tokens = ClearlistTheme.tokens
    val accent =
        state.target?.accentColorHex?.let { hex ->
            if (state.accentAsStored) Rgb.fromHex(hex).toColor() else tokens.listBaseColor(hex)
        }
    LocalSheetWindow.current.Show(sheet, onDismiss, showsGrabber = true, containerColor = glassColor(sheet)) {
        val form = state.form
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(R.string.buy_again_title),
                height = if (sheet.currentDetent == SheetDetent.Large) LARGE_BAR_HEIGHT else MEDIUM_BAR_HEIGHT,
                centre = SHEET_BAR_CENTRE,
                titleStyle = sheetBarTitle(),
                centredOnly = true,
                leading = {
                    SheetButton(stringResource(R.string.buy_again_cancel), sheetButtonText(), glassDarkFill = SystemGlass, onClick = close)
                },
            )
            when {
                form.hasNoReceipts -> {
                    NoReceipts(Modifier.weight(1f))
                    BottomClearance(Color.Transparent)
                }
                else -> {
                    if (form.showsPicker) ReceiptPicker(state, accent ?: tokens.brand, actions)
                    if (form.allOnList) {
                        AllOnList(Modifier.weight(1f))
                        BottomClearance(Color.Transparent)
                    } else {
                        Lines(state, accent ?: tokens.brand, actions, items, Modifier.weight(1f))
                        AddBar(state, accent ?: tokens.brand, actions)
                    }
                }
            }
        }
    }
}

/** Closes [sheet] (it slides away, then [onDismiss]), once however often it's asked. */
@Composable
private fun rememberClose(
    sheet: ClearlistSheetState,
    onDismiss: () -> Unit,
): () -> Unit {
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    var closed by remember { mutableStateOf(false) }
    return {
        if (!closed) {
            closed = true
            scope.launch {
                sheet.hide()
                dismissed()
            }
        }
    }
}

private val DETENTS = listOf(SheetDetent.Medium, SheetDetent.Large)

/** iOS 26's bar in the sheet: the content starts 66 below the sheet's top at the medium detent, 71 at large (buyagain-*.png). */
private val MEDIUM_BAR_HEIGHT = 66.dp
private val LARGE_BAR_HEIGHT = 71.dp

/**
 * iOS 26's sheet glass as a flat colour, as the other sheets draw it: below the large detent the medium sheet's
 * frosted grey (#ECECEC, #1E1E1E in dark mode), at large the opaque sheet.
 */
@Composable
@ReadOnlyComposable
private fun glassColor(sheet: ClearlistSheetState): Color =
    if (sheet.currentDetent ==
        SheetDetent.Large
    ) {
        sheetBackground()
    } else if (ClearlistTheme.tokens.darkMode) {
        Color(0xFF1E1E1E)
    } else {
        Color(0xFFECECEC)
    }

/** Clear of the navigation bar (or, drawn in place, the home indicator it stands in for), on [color]. */
@Composable
private fun BottomClearance(color: Color) {
    val inPlace = LocalSheetsInPlace.current
    val clear =
        if (inPlace !=
            null
        ) {
            Modifier.height(inPlace.bottomInset)
        } else {
            Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars)
        }
    Spacer(clear.fillMaxWidth().background(color))
}

/**
 * The receipt picker (iOS `receiptPicker`): a row of 80-wide cards scrolling sideways, each the store's emoji, name and
 * date; the chosen one washed and ringed in the accent, the others on the style's field colour.
 */
@Composable
private fun ReceiptPicker(
    state: BuyAgainState,
    accent: Color,
    actions: BuyAgainActions,
) {
    val form = state.form
    val locale = LocalLocale.current.platformLocale
    val dates = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    LazyRow(
        Modifier.fillMaxWidth().testTag(BuyAgainTags.PICKER),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(form.receipts, key = { it.id }) { receipt ->
            val chosen = form.isChosen(receipt)
            val shape = RoundedCornerShape(10.dp)
            Column(
                Modifier
                    .width(80.dp)
                    .clip(shape)
                    .background(if (chosen) accent.copy(alpha = 0.12f) else ClearlistTheme.colors.field, shape)
                    .border(1.5.dp, if (chosen) accent else Color.Transparent, shape)
                    .selectable(chosen, interactionSource = null, indication = ripple(), role = Role.Button) { actions.choose(receipt) }
                    .padding(vertical = 8.dp)
                    .testTag(BuyAgainTags.receipt(receipt.storeName)),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BasicText(receipt.storeEmoji, style = appText(24f, SystemLabel.primary()))
                BasicText(
                    receipt.storeName,
                    style = appText(12f, SystemLabel.primary(), FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                BasicText(
                    dates.format(receipt.receiptDate.atZone(ZoneId.systemDefault())),
                    style = appText(10f, SystemLabel.secondary()),
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * The lines to buy again (iOS `itemsList`): each the line's emoji, name and "Qty: N" when more than one, and its tick
 * (the accent's filled circle, or systemGray4's ring), divided from the next 64 in.
 */
@Composable
private fun Lines(
    state: BuyAgainState,
    accent: Color,
    actions: BuyAgainActions,
    list: LazyListState,
    modifier: Modifier,
) {
    val form = state.form
    val available = form.availableItems
    val gray4 = ClearlistTheme.tokens.system.gray4
    LazyColumn(modifier.fillMaxWidth().testTag(BuyAgainTags.ITEMS), state = list) {
        itemsIndexed(available, key = { _, item -> item.id }) { index, item ->
            val selected = form.isSelected(item)
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(selected, interactionSource = null, indication = ripple(), role = Role.Checkbox) { actions.toggle(item) }
                    .padding(horizontal = 16.dp, vertical = 10.dp)
                    .testTag(BuyAgainTags.item(item.name)),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(36.dp), contentAlignment = Alignment.Center) {
                    BasicText(item.emoji, style = appText(28f, SystemLabel.primary()))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    BasicText(item.name, style = appText(16f, SystemLabel.primary(), FontWeight.Medium))
                    if (item.quantity > 1) {
                        BasicText(stringResource(R.string.buy_again_quantity, item.quantity), style = appText(12f, SystemLabel.secondary()))
                    }
                }
                // iOS swaps the tick inside `withAnimation(.spring(response: 0.25, dampingFraction: 0.7))`: a crossfade.
                Crossfade(selected, animationSpec = TICK_SPRING, label = "tick") { ticked ->
                    Symbol(if (ticked) "checkmark.circle.fill" else "circle", 22f, if (ticked) accent else gray4)
                }
            }
            if (index < available.lastIndex) Divider(Modifier.padding(start = 64.dp))
        }
    }
}

private val TICK_SPRING = ClearlistMotion.iosSpring<Float>(0.25, 0.7)

/**
 * The foot (iOS `addButton`) on the style's surface: "N items added" in the accent once added, sliding up and fading
 * in, then "Add N Items to List", greyed and off with nothing ticked.
 */
@Composable
private fun AddBar(
    state: BuyAgainState,
    accent: Color,
    actions: BuyAgainActions,
) {
    val form = state.form
    val surface = ClearlistTheme.colors.surface
    Column(Modifier.fillMaxWidth().background(surface)) {
        AnimatedVisibility(
            form.addedCount > 0,
            Modifier.align(Alignment.CenterHorizontally),
            enter = fadeIn(tween(ADDED_MILLIS)) + slideInVertically(tween(ADDED_MILLIS)) { it },
            exit = fadeOut(tween(ADDED_MILLIS)) + slideOutVertically(tween(ADDED_MILLIS)) { it },
        ) {
            BasicText(
                pluralStringResource(R.plurals.buy_again_added, form.addedCount, form.addedCount),
                Modifier.padding(bottom = 8.dp),
                style = appText(13f, accent),
            )
        }
        AccentButton(
            pluralStringResource(R.plurals.buy_again_add, form.addCount, form.addCount),
            actions.add,
            Modifier.padding(horizontal = 16.dp).padding(bottom = 16.dp).testTag(BuyAgainTags.ADD),
            color = accent,
            enabled = form.addCount > 0 && !state.isAdding,
        )
        BottomClearance(surface)
    }
}

/** iOS `easeInOut(duration: 0.2)` on the added count. */
private const val ADDED_MILLIS = 200

/** "🧾 No Receipts Yet" (iOS `emptyState`). */
@Composable
private fun NoReceipts(modifier: Modifier) {
    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText("🧾", style = appText(48f, SystemLabel.primary()))
        BasicText(
            stringResource(R.string.buy_again_no_receipts),
            Modifier.semantics { heading() },
            style = appText(18f, SystemLabel.primary(), FontWeight.SemiBold),
        )
        BasicText(
            stringResource(R.string.buy_again_no_receipts_message),
            style = appText(14f, SystemLabel.secondary()).copy(textAlign = TextAlign.Center),
        )
    }
}

/** "✅ All items already on list" (iOS `alreadyOnListState`). */
@Composable
private fun AllOnList(modifier: Modifier) {
    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText("✅", style = appText(48f, SystemLabel.primary()))
        BasicText(stringResource(R.string.buy_again_all_on_list), style = appText(16f, SystemLabel.secondary(), FontWeight.Medium))
    }
}

/**
 * "No List to Add To" (iOS `NoBuyAgainListView`, ViewsReceiptDetailView.swift:598-616): a `ContentUnavailableView` at
 * the medium detent, no grabber, Done on glass; in the system font, as SwiftUI sets it.
 */
@Composable
private fun NoListSheet(onDismiss: () -> Unit) {
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Medium))
    val close = rememberClose(sheet, onDismiss)
    LocalSheetWindow.current.Show(sheet, onDismiss, showsGrabber = false, containerColor = glassColor(sheet)) {
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                "",
                SHEET_BAR_HEIGHT,
                SHEET_BAR_CENTRE,
                sheetBarTitle(),
                centredOnly = true,
                trailing = {
                    SheetButton(stringResource(R.string.buy_again_done), sheetButtonText(), glassDarkFill = SystemGlass, onClick = close)
                },
            )
            // `ContentUnavailableView` sits a little above the middle (buyagain-nolist-*.png).
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(start = 32.dp, end = 32.dp, bottom = 13.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Symbol("cart.badge.questionmark", 46f, SystemLabel.secondary())
                Spacer(Modifier.height(14.dp))
                BasicText(
                    stringResource(R.string.buy_again_no_list),
                    Modifier.semantics { heading() },
                    style = systemFont(22f, SystemLabel.primary(), FontWeight.Bold).copy(textAlign = TextAlign.Center),
                )
                Spacer(Modifier.height(4.dp))
                BasicText(
                    stringResource(R.string.buy_again_no_list_message),
                    style = systemFont(15f, SystemLabel.primary()).copy(textAlign = TextAlign.Center),
                )
            }
            BottomClearance(Color.Transparent)
        }
    }
}

/** Text in the system font (SF Pro on iOS), as SwiftUI's own views draw it whatever the style. */
@Composable
@ReadOnlyComposable
private fun systemFont(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
) = AppFont.app(ClearlistStyle.NATIVE, size, weight).copy(color = color)
