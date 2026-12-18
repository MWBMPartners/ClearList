package com.mwbm.clearlist.feature.shopping

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.PersonFilter
import com.mwbm.clearlist.core.featureslogic.ShoppingChoice
import com.mwbm.clearlist.feature.receipts.ReceiptScanner
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Start Shopping on a list's screen (iOS `showCombineSheet`, then `showShoppingMode` or `combinedSession`,
 * ViewsListDetailView.swift:539-553): solo shopping mode at once when no other list can be combined (F3 §2); else the
 * Start Shopping sheet for the list [listId]; then, once its solo button is
 * tapped, solo shopping mode over everything for [filter]'s items, or once Start Combined is, combined shopping mode
 * over the lists chosen (everyone's items, as iOS's session takes them). Cancel, or shopping mode closing, ends it
 * ([onDismiss]). What's shown survives the Activity being recreated (a rotation): the view models live as long as
 * this showing does, not just its screen.
 */
@Composable
public fun StartShopping(
    listId: UUID,
    filter: PersonFilter,
    onDismiss: () -> Unit,
) {
    // One showing: its view models are kept under this id until it ends.
    val showing = rememberSaveable { UUID.randomUUID().toString() }
    // Null while the sheet shows; SOLO once solo shopping starts; else the combined lists' ids, the current one first.
    var shopping by rememberSaveable { mutableStateOf<String?>(null) }
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "Start Shopping needs a ViewModelStoreOwner" }
    val stores = remember(parent) { ShowingStores.of(parent) }
    val end = {
        stores.clear(showing)
        onDismiss()
    }
    val owner = remember(stores, showing, parent) { stores.owner(showing, parent) }
    when (val mode = shopping) {
        null -> {
            val viewModel =
                hiltViewModel<StartShoppingViewModel, StartShoppingViewModel.Factory>(owner, key = "start/$listId") { it.create(listId) }
            val state by viewModel.state.collectAsStateWithLifecycle()
            // F3 §2 (iOS `CombineShoppingSheet.hasCombinable`): with no other list to combine, solo shopping opens at once,
            // with no sheet of one choice. Decided once, when the lists have been read, so a list emptied while the sheet
            // shows doesn't jump to shopping mode.
            var sheetShown by rememberSaveable { mutableStateOf(false) }
            LaunchedEffect(state.loaded) {
                if (state.loaded && !sheetShown) {
                    if (state.combinable.isEmpty() && state.canStartSolo) shopping = SOLO else sheetShown = true
                }
            }
            if (sheetShown) {
                StartShoppingSheet(
                    viewModel,
                    onStartSolo = { shopping = SOLO },
                    onStartCombined = { ids -> shopping = ids.joinToString(",") },
                    onDismiss = end,
                )
            }
        }
        SOLO -> {
            val viewModel =
                hiltViewModel<ShoppingModeViewModel, ShoppingModeViewModel.Factory>(owner, key = "shopping/$listId") {
                    it.create(listId, filter)
                }
            val state by viewModel.state.collectAsStateWithLifecycle()
            // The summary's Scan Receipt opens the receipt scanner for the list, over shopping mode; once it closes,
            // whatever it read, the trip finishes (iOS `showReceiptScanner`, ViewsShoppingModeView.swift:286-299).
            var scanClosed by rememberSaveable { mutableStateOf(false) }
            ShoppingModeScreen(viewModel, onClose = end, onScanReceipt = viewModel::scanReceipt)
            if (state.scanningReceipt && !scanClosed) {
                ReceiptScanner(
                    onDismiss = {
                        scanClosed = true
                        viewModel.receiptScanClosed()
                    },
                    targetListId = listId,
                )
            }
        }
        else -> {
            val ids = remember(mode) { mode.split(",").map(UUID::fromString) }
            val viewModel =
                hiltViewModel<CombinedShoppingViewModel, CombinedShoppingViewModel.Factory>(owner, key = "combined/$mode") {
                    it.create(ids)
                }
            CombinedShoppingModeScreen(viewModel, onClose = end)
        }
    }
}

private const val SOLO = "solo"

/**
 * The view model stores of the showings under way, kept in the screen's own store (a navigation entry's), so they
 * outlive a configuration change; a showing's store is cleared when it ends, and all of them when the screen goes.
 */
internal class ShowingStores : ViewModel() {
    private val stores = HashMap<String, ViewModelStore>()

    /** The store of [showing], its view models made by [parent]'s factory and extras (Hilt's, from the back stack entry). */
    fun owner(
        showing: String,
        parent: ViewModelStoreOwner,
    ): ViewModelStoreOwner {
        val store = stores.getOrPut(showing) { ViewModelStore() }
        return object : ViewModelStoreOwner, HasDefaultViewModelProviderFactory {
            override val viewModelStore: ViewModelStore = store

            override val defaultViewModelProviderFactory: ViewModelProvider.Factory
                get() =
                    (parent as? HasDefaultViewModelProviderFactory)?.defaultViewModelProviderFactory
                        ?: ViewModelProvider.NewInstanceFactory()

            override val defaultViewModelCreationExtras: CreationExtras
                get() = (parent as? HasDefaultViewModelProviderFactory)?.defaultViewModelCreationExtras ?: CreationExtras.Empty
        }
    }

    fun clear(showing: String) {
        stores.remove(showing)?.clear()
    }

    override fun onCleared() {
        stores.values.forEach { it.clear() }
        stores.clear()
    }

    companion object {
        private const val KEY = "com.mwbm.clearlist.feature.shopping.ShowingStores"

        /** The holder in [parent]'s own store. */
        fun of(parent: ViewModelStoreOwner): ShowingStores =
            ViewModelProvider.create(parent.viewModelStore, ViewModelProvider.NewInstanceFactory())[KEY, ShowingStores::class]
    }
}

/** Where the sheet goes once it has slid away. */
private sealed interface SheetExit {
    data object Dismiss : SheetExit

    data object Solo : SheetExit

    data class Combined(
        val listIds: List<UUID>,
    ) : SheetExit
}

/**
 * The Start Shopping sheet (iOS `CombineShoppingSheet`) at the medium and large detents with a grabber: Cancel; the
 * current list (locked, ticked) under "Current List"; the other grocery lists to shop with it under "Combine With",
 * each ticked or not with a tap ([StartShoppingViewModel.toggle]), and the merge rule under them; with two or more
 * chosen, "Summary" (Lists). At the foot, "Start Combined (n items)" in the style's brand colour once two
 * or more are chosen ([onStartCombined] with their ids, the current list first), and the solo start
 * (`start-shopping-solo`): "Start Shopping (n items)" in the brand colour, or "Just {name}" once combining
 * ([onStartSolo]). The sheet slides away before either starts. The list going closes it.
 */
@Composable
public fun StartShoppingSheet(
    viewModel: StartShoppingViewModel,
    onStartSolo: () -> Unit,
    onStartCombined: (listIds: List<UUID>) -> Unit,
    onDismiss: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    StartShoppingSheet(state, onStartSolo, onStartCombined, viewModel::toggle, onDismiss)
}

@Composable
internal fun StartShoppingSheet(
    state: StartShoppingState,
    onStartSolo: () -> Unit,
    onStartCombined: (listIds: List<UUID>) -> Unit,
    onToggle: (listId: UUID) -> Unit,
    onDismiss: () -> Unit,
    /** Where the sheet opens: medium, as iOS opens it (large for screenshots of the whole sheet). */
    initialDetent: SheetDetent = SheetDetent.Medium,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val sheet = rememberClearlistSheetState(DETENTS, initialDetent)
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    val startedSolo by rememberUpdatedState(onStartSolo)
    val startedCombined by rememberUpdatedState(onStartCombined)
    var closed by remember { mutableStateOf(false) }
    // Slides away, then hands over: to shopping mode, or back to the list.
    val close: (SheetExit) -> Unit = { exit ->
        if (!closed) {
            closed = true
            scope.launch {
                sheet.hide()
                when (exit) {
                    SheetExit.Dismiss -> dismissed()
                    SheetExit.Solo -> startedSolo()
                    is SheetExit.Combined -> startedCombined(exit.listIds)
                }
            }
        }
    }
    LaunchedEffect(state.isGone) { if (state.isGone) close(SheetExit.Dismiss) }
    LocalSheetWindow.current.Show(sheet, { if (!closed) dismissed() }, showsGrabber = true, containerColor = colors.canvas) {
        val inPlace = LocalSheetsInPlace.current
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(R.string.start_shopping_title),
                BAR_HEIGHT,
                BAR_CENTRE,
                leading = {
                    SheetButton(
                        stringResource(R.string.start_shopping_cancel),
                        appText(17f, colors.text, FontWeight.Normal),
                    ) { close(SheetExit.Dismiss) }
                },
            )
            val list = state.list
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                if (list != null) {
                    // iOS 26 spaces a list a little more once the sheet is docked at its large detent: a section's title
                    // further from its card, and two-line rows taller (combine-two-large-*.png against combine-two-*).
                    val docked = sheet.currentDetent == SheetDetent.Large
                    val rowPadding = if (docked) ROW_VERTICAL_PADDING_LARGE else ROW_VERTICAL_PADDING
                    SectionTitle(stringResource(R.string.start_shopping_current_list), top = 12.dp, docked)
                    Card { ListChoiceRow(ShoppingChoice(list, state.uncheckedCount), selected = true, locked = true, rowPadding) {} }
                    if (state.combinable.isNotEmpty()) {
                        SectionTitle(stringResource(R.string.start_shopping_combine_with), top = SECTION_GAP, docked)
                        Card {
                            state.combinable.forEachIndexed { index, choice ->
                                if (index > 0) CardSeparator(ROW_SEPARATOR_INSET)
                                ListChoiceRow(choice, selected = choice.list.id in state.selectedIds, locked = false, rowPadding) {
                                    onToggle(choice.list.id)
                                }
                            }
                        }
                        BasicText(
                            stringResource(R.string.start_shopping_combine_footer),
                            Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = FOOTER_TOP),
                            style = bodyLines(colors.text),
                        )
                    }
                    if (state.isCombining) SummarySection(state, afterFooter = state.combinable.isNotEmpty(), docked)
                    Spacer(Modifier.height(12.dp))
                }
            }
            // The foot (iOS `safeAreaInset(edge: .bottom)`): a divider, Start Combined and the solo start, on the canvas.
            Column(
                Modifier.fillMaxWidth().background(colors.canvas).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
                if (state.isCombining) {
                    AccentButton(
                        pluralStringResource(R.plurals.start_shopping_combined, state.totalUnchecked, state.totalUnchecked),
                        onClick = { if (state.canStartCombined) close(SheetExit.Combined(state.selectedLists.map { it.list.id })) },
                        color = tokens.brand,
                        enabled = state.canStartCombined,
                    )
                    // "Just Groceries": a plain button in the secondary colour, half strength when it can't start.
                    BasicText(
                        stringResource(R.string.start_shopping_just, list?.name.orEmpty()),
                        Modifier
                            .alpha(if (state.canStartSolo) 1f else DISABLED_ALPHA)
                            // The way back to a solo shop was the smallest thing on the sheet: 48 dp to hit, as the words stay (FL2-L7).
                            .heightIn(min = MinTouch)
                            .clickable(enabled = state.canStartSolo, role = Role.Button) { close(SheetExit.Solo) }
                            .wrapContentHeight()
                            .testTag("start-shopping-solo"),
                        style = appText(15f, colors.textSecondary, FontWeight.Medium),
                    )
                } else {
                    AccentButton(
                        pluralStringResource(R.plurals.start_shopping_solo, state.uncheckedCount, state.uncheckedCount),
                        onClick = { if (state.canStartSolo) close(SheetExit.Solo) },
                        modifier = Modifier.testTag("start-shopping-solo"),
                        color = tokens.brand,
                        enabled = state.canStartSolo,
                    )
                }
            }
            if (inPlace !=
                null
            ) {
                Spacer(Modifier.height(inPlace.bottomInset))
            } else {
                Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
            }
        }
    }
}

/**
 * A section's title (an inset-grouped list's header, in the app's body font), [top] below what's above it and a
 * little further from its card when the sheet is [docked] at its large detent.
 */
@Composable
private fun SectionTitle(
    title: String,
    top: Dp,
    docked: Boolean,
) {
    BasicText(
        title,
        Modifier
            .fillMaxWidth()
            .padding(start = 32.dp, end = 32.dp, top = top, bottom = if (docked) TITLE_BOTTOM_LARGE else TITLE_BOTTOM)
            .semantics { heading() },
        style = appText(AppTextStyle.BODY, ClearlistTheme.colors.text, FontWeight.Normal),
    )
}

/** An inset-grouped section's card: iOS 26's rounded corners on the style's surface (Tint's field). */
@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    val tokens = ClearlistTheme.tokens
    val card = if (tokens.style == ClearlistStyle.TINT) tokens.colors.field else tokens.colors.surface
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(CARD_RADIUS))
            .background(card),
        content = content,
    )
}

/** The line between a card's rows, from the leading edge of their text. */
@Composable
private fun CardSeparator(inset: Dp) {
    Box(
        Modifier
            .padding(start = inset)
            .fillMaxWidth()
            .height(0.5.dp)
            .background(ClearlistTheme.colors.separator),
    )
}

/**
 * A list on the sheet (iOS `listRow`): its icon on a 36 tile of its wash, its name (15 semibold, up to 2 lines) and
 * "{n} items", and the circle on the right: ticked in its colour when chosen, an empty ring in the secondary ink when
 * not. A tap chooses it or not; the current list is [locked], which iOS draws at half strength (a disabled button).
 */
@Composable
private fun ListChoiceRow(
    choice: ShoppingChoice,
    selected: Boolean,
    locked: Boolean,
    verticalPadding: Dp,
    onTap: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val list = choice.list
    val listColors = tokens.listColors(list.accentColorHex)
    val value =
        stringResource(
            when {
                locked -> R.string.start_shopping_always_included
                selected -> R.string.start_shopping_selected
                else -> R.string.start_shopping_not_selected
            },
        )
    Row(
        Modifier
            .fillMaxWidth()
            // The list you're in is always part of the shop: its tap does nothing, but it isn't "disabled" (a fault to
            // TalkBack), and it isn't drawn dimmed (FL2-L7).
            .clickable(role = Role.Button) { if (!locked) onTap() }
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = verticalPadding)
            .semantics(mergeDescendants = true) { stateDescription = value },
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(36.dp).background(listColors.wash, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) { ListSymbol(list, 18f, listColors.base) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(list.name, style = appText(15f, colors.text, FontWeight.SemiBold), maxLines = 2, overflow = TextOverflow.Ellipsis)
            BasicText(
                pluralStringResource(R.plurals.start_shopping_list_items, choice.uncheckedCount, choice.uncheckedCount),
                style = appText(13f, colors.textSecondary),
            )
        }
        Symbol(if (selected) "checkmark.circle.fill" else "circle", 22f, if (selected) listColors.base else colors.textSecondary)
    }
}

/** "Summary" with two or more lists chosen (iOS `Section("Summary")`): how many lists (Start Combined says the items). */
@Composable
private fun SummarySection(
    state: StartShoppingState,
    afterFooter: Boolean,
    docked: Boolean,
) {
    SectionTitle(stringResource(R.string.start_shopping_summary), top = if (afterFooter) SUMMARY_AFTER_FOOTER else SECTION_GAP, docked)
    Card {
        SummaryRow(stringResource(R.string.start_shopping_summary_lists), state.selectedLists.size)
    }
}

@Composable
private fun SummaryRow(
    label: String,
    value: Int,
) {
    val colors = ClearlistTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp)
            .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(label, Modifier.weight(1f), style = appText(AppTextStyle.BODY, colors.textSecondary, FontWeight.Normal))
        BasicText("$value", style = appText(AppTextStyle.BODY, colors.text, FontWeight.SemiBold))
    }
}

/** The app's body text (the sheet's titles, footer and rows take it from the app's root), on iOS's line spacing. */
@Composable
private fun bodyLines(color: Color): TextStyle {
    val style = appText(AppTextStyle.BODY, color, FontWeight.Normal)
    return style.copy(lineHeight = (style.fontSize.value * BODY_LINE_SPACING).sp)
}

/** SF Pro's body: 22 pt lines for 17 pt text. */
private const val BODY_LINE_SPACING = 22f / 17f

private val DETENTS = listOf(SheetDetent.Medium, SheetDetent.Large)

/** iOS 26's bar: content 66 below the sheet's top, the title and Cancel 37 down (combine-*.png). */
private val BAR_HEIGHT = 66.dp
private val BAR_CENTRE = 37.dp

/** iOS 26's inset-grouped card corners, and a two-line row's padding: 70 tall at the medium detent (combine-*.png), 74 at the large one (combine-two-large-*.png). */
private val CARD_RADIUS = 26.dp
private val ROW_VERTICAL_PADDING = 17.dp
private val ROW_VERTICAL_PADDING_LARGE = 18.75.dp

/** A list row's separator starts at its text: the card's 16, the 36 tile and the 12 between them. */
private val ROW_SEPARATOR_INSET = 64.dp

/** Between a card and the next section's title, and from a card to its footer (combine-two-large-*.png). */
private val SECTION_GAP = 28.dp
private val TITLE_BOTTOM = 9.dp
private val TITLE_BOTTOM_LARGE = 10.75.dp
private val FOOTER_TOP = 8.dp
private val SUMMARY_AFTER_FOOTER = 15.dp

/** A disabled button's label, as iOS draws the locked current list. */
private const val DISABLED_ALPHA = 0.5f
