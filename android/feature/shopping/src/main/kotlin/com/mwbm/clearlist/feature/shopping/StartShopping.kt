package com.mwbm.clearlist.feature.shopping

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.featureslogic.PersonFilter
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Start Shopping on a list's screen (iOS `showCombineSheet`, then `showShoppingMode`, ViewsListDetailView.swift:437-451):
 * the Start Shopping sheet for the list [listId], then, once its solo button is tapped, solo shopping mode over
 * everything for [filter]'s items. Cancel, or shopping mode closing, ends it ([onDismiss]). What's shown survives the
 * Activity being recreated (a rotation): the view models live as long as this showing does, not just its screen.
 */
@Composable
public fun StartShopping(
    listId: UUID,
    filter: PersonFilter,
    onDismiss: () -> Unit,
) {
    // One showing: its view models are kept under this id until it ends.
    val showing = rememberSaveable { UUID.randomUUID().toString() }
    var shopping by rememberSaveable { mutableStateOf(false) }
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "Start Shopping needs a ViewModelStoreOwner" }
    val stores = remember(parent) { ShowingStores.of(parent) }
    val end = {
        stores.clear(showing)
        onDismiss()
    }
    val owner = remember(stores, showing, parent) { stores.owner(showing, parent) }
    if (!shopping) {
        val viewModel =
            hiltViewModel<StartShoppingViewModel, StartShoppingViewModel.Factory>(owner, key = "start/$listId") { it.create(listId) }
        StartShoppingSheet(viewModel, onStartSolo = { shopping = true }, onDismiss = end)
    } else {
        val viewModel =
            hiltViewModel<ShoppingModeViewModel, ShoppingModeViewModel.Factory>(owner, key = "shopping/$listId") {
                it.create(listId, filter)
            }
        ShoppingModeScreen(viewModel, onClose = end)
    }
}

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

/**
 * The Start Shopping sheet (iOS `CombineShoppingSheet`) at the medium and large detents with a grabber: Cancel, the
 * current list (locked, ticked) under "Current List", and "Start Shopping (n items)" in the style's brand colour
 * (`start-shopping-solo`), which slides the sheet away and starts solo shopping ([onStartSolo]). The list going
 * closes it.
 */
@Composable
public fun StartShoppingSheet(
    viewModel: StartShoppingViewModel,
    onStartSolo: () -> Unit,
    onDismiss: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    StartShoppingSheet(state, onStartSolo, onDismiss)
}

@Composable
internal fun StartShoppingSheet(
    state: StartShoppingState,
    onStartSolo: () -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val sheet = rememberClearlistSheetState(DETENTS, SheetDetent.Medium)
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    val started by rememberUpdatedState(onStartSolo)
    var closed by remember { mutableStateOf(false) }
    // Slides away, then hands over: to shopping mode, or back to the list.
    val close: (solo: Boolean) -> Unit = { solo ->
        if (!closed) {
            closed = true
            scope.launch {
                sheet.hide()
                if (solo) started() else dismissed()
            }
        }
    }
    LaunchedEffect(state.isGone) { if (state.isGone) close(false) }
    LocalSheetWindow.current.Show(sheet, { if (!closed) dismissed() }, showsGrabber = true, containerColor = colors.canvas) {
        val inPlace = LocalSheetsInPlace.current
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(R.string.start_shopping_title),
                BAR_HEIGHT,
                BAR_CENTRE,
                leading = { SheetButton(stringResource(R.string.start_shopping_cancel), colors.text, FontWeight.Normal) { close(false) } },
            )
            val list = state.list
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                if (list != null) {
                    BasicText(
                        stringResource(R.string.start_shopping_current_list),
                        Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 12.dp, bottom = 9.dp).semantics { heading() },
                        style = appText(17f, colors.text),
                    )
                    CurrentListRow(list, state.uncheckedCount)
                }
            }
            // The foot (iOS `safeAreaInset(edge: .bottom)`): a divider and the solo start, on the canvas.
            Column(
                Modifier.fillMaxWidth().background(colors.canvas).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.fillMaxWidth().height(0.5.dp).background(colors.separator))
                AccentButton(
                    pluralStringResource(R.plurals.start_shopping_solo, state.uncheckedCount, state.uncheckedCount),
                    onClick = { if (state.canStartSolo) close(true) },
                    modifier = Modifier.testTag("start-shopping-solo"),
                    color = tokens.brand,
                    enabled = state.canStartSolo,
                )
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
 * The current list on the sheet (iOS `listRow(primaryList, locked: true)`): its icon on a 36 tile of its wash, its
 * name (15 semibold) and "{n} items", and the ticked circle in its colour. It's locked, which iOS draws at half
 * strength (a disabled button). The other lists' rows, unticked in systemGray3 until chosen, come with combining
 * (M10b).
 */
@Composable
private fun CurrentListRow(
    list: ClearList,
    uncheckedCount: Int,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val listColors = tokens.listColors(list.accentColorHex)
    val selected = stringResource(R.string.start_shopping_selected)
    val card = if (tokens.style == ClearlistStyle.TINT) colors.field else colors.surface
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(CARD_RADIUS))
            .background(card)
            .heightIn(min = 52.dp)
            .padding(horizontal = 16.dp, vertical = ROW_VERTICAL_PADDING)
            .semantics(mergeDescendants = true) { stateDescription = selected }
            .alpha(LOCKED_ALPHA),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(36.dp).background(listColors.wash, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) { ListSymbol(list, 18f, listColors.base) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(list.name, style = appText(15f, colors.text, FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            BasicText(
                pluralStringResource(R.plurals.start_shopping_list_items, uncheckedCount, uncheckedCount),
                style = appText(13f, colors.textSecondary),
            )
        }
        Symbol("checkmark.circle.fill", 22f, listColors.base)
    }
}

private val DETENTS = listOf(SheetDetent.Medium, SheetDetent.Large)

/** iOS 26's bar: content 66 below the sheet's top, the title and Cancel 37 down (combine-*.png). */
private val BAR_HEIGHT = 66.dp
private val BAR_CENTRE = 37.dp

/** iOS 26's inset-grouped card corners, and a two-line row's padding (70 tall, combine-*.png). */
private val CARD_RADIUS = 26.dp
private val ROW_VERTICAL_PADDING = 17.dp

/** A disabled button's label, as iOS draws the locked current list. */
private const val LOCKED_ALPHA = 0.5f
