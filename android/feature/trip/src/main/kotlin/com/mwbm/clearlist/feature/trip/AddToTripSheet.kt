package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_CENTRE
import com.mwbm.clearlist.feature.listdetail.FORM_BAR_HEIGHT
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/** One place a list can be filed under: a trip or one of its stops at depth 1 or 2 (iOS `AddToTripSheet`'s rows, ViewsAddToTripSheet.swift:23-39). */
public data class TripPlace(
    val parent: ClearList,
    val depth: Int,
    val enabled: Boolean,
)

/** The trips and stops "Add to Trip…" offers, and the move itself ([TripRepository.moveIntoTrip]). */
@HiltViewModel
public class AddToTripViewModel
    @Inject
    constructor(
        store: ListStore,
        private val trips: TripRepository,
        auth: AuthClient,
    ) : ViewModel() {
        private val scope: String = auth.account.value.lease.scope

        /** The personal trips (not the list itself), each with its stops; null until read. */
        @OptIn(ExperimentalCoroutinesApi::class)
        public val places: StateFlow<List<TripPlace>?> =
            store
                .activeLists(scope)
                .map { lists -> lists.filter { it.isItinerary && it.parentListId == null } }
                .flatMapLatest { roots ->
                    if (roots.isEmpty()) {
                        flowOf(
                            emptyList(),
                        )
                    } else {
                        combine(roots.map { store.observeTree(it.id, scope) }) { trees -> trees.toList() }
                    }
                }.map { trees ->
                    trees.flatMap { tree ->
                        val root = tree.firstOrNull { it.parentListId == null } ?: return@flatMap emptyList()
                        TripTree.tree(root.id, tree).filter { TripTree.depth(it, tree) < TripLayout.MAX_DEPTH }.map { parent ->
                            TripPlace(parent, TripTree.depth(parent, tree), TripTree.canAddChild(parent, tree) && parent.canShapeTree)
                        }
                    }
                }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

        /** Files [list] under [parent]; true once it is. */
        public fun add(
            list: UUID,
            parent: ClearList,
            done: () -> Unit,
        ) {
            viewModelScope.launch {
                val current = lookup.list(list) ?: return@launch
                if (trips.moveIntoTrip(current, parent) != null) done()
            }
        }

        private val lookup = ListLookup(store, scope)
    }

/** One list of this account by id. */
internal class ListLookup(
    private val store: ListStore,
    private val scope: String,
) {
    suspend fun list(id: UUID): ClearList? = store.copies(id).firstOrNull { it.isVisible(scope) }
}

/**
 * "Add to Trip…" (iOS `AddToTripSheet`, ViewsAddToTripSheet.swift): files a personal, childless list under a trip or one of its stops
 * (depth below 3) as a new stop. Each row is `add-to-trip-<uuid>`; off where the trip is full or this person can't shape it.
 */
@Composable
public fun AddToTripSheet(
    listId: UUID,
    onDismiss: () -> Unit,
) {
    val model = hiltViewModel<AddToTripViewModel>()
    val places by model.places.collectAsStateWithLifecycle()
    AddToTripContent(places.orEmpty().filter { it.parent.id != listId }, onAdd = { place ->
        model.add(listId, place.parent, onDismiss)
    }, onDismiss)
}

@Composable
internal fun AddToTripContent(
    places: List<TripPlace>,
    onAdd: (TripPlace) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Medium, SheetDetent.Large), SheetDetent.Medium)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheet.hide()
            dismiss()
        }
    }
    val title = stringResource(R.string.list_add_to_trip_title)
    LocalSheetWindow.current.Show(sheet, { dismiss() }, showsGrabber = true, containerColor = colors.canvas) {
        Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
            SheetBar(
                title,
                height = FORM_BAR_HEIGHT,
                centre = FORM_BAR_CENTRE,
                leading = { SheetButton(stringResource(R.string.trip_cancel), appText(17f, colors.text)) { close() } },
            )
            if (places.isEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Symbol("signpost.right.and.left", 34f, colors.textSecondary)
                    BasicText(stringResource(R.string.list_add_to_trip_none), style = appText(17f, colors.text, FontWeight.SemiBold))
                    BasicText(stringResource(R.string.list_add_to_trip_none_message), style = appText(15f, colors.textSecondary))
                }
            } else {
                LazyColumn(Modifier.weight(1f)) {
                    items(places, key = { it.parent.id }) { place ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .alpha(if (place.enabled) 1f else 0.4f)
                                .clickable(enabled = place.enabled, role = Role.Button) { onAdd(place) }
                                .testTag("add-to-trip-${place.parent.id.toString().lowercase()}")
                                .padding(start = 16.dp + 16.dp * (place.depth - 1).coerceAtLeast(0), end = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Symbol(if (place.parent.isStop) "mappin" else "signpost.right.and.left", 17f, colors.textSecondary)
                            BasicText(place.parent.name, style = appText(17f, colors.text))
                        }
                    }
                }
            }
        }
    }
}
