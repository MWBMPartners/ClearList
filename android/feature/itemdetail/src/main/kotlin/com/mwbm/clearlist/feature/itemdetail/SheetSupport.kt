package com.mwbm.clearlist.feature.itemdetail

import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.mwbm.clearlist.core.designsystem.component.rememberSheetStoreOwner
import java.util.UUID

/**
 * Item Details' view model for one showing of the sheet: it lives in a store of the sheet's own, cleared when the
 * sheet leaves (iOS's sheet state goes with the sheet), and Hilt makes it for [listId] and [itemId].
 */
@Composable
public fun itemDetailViewModel(
    listId: UUID,
    itemId: UUID,
): ItemDetailViewModel {
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "Item Details needs a ViewModelStoreOwner" }
    val owner = rememberSheetStoreOwner(parent)
    return hiltViewModel<ItemDetailViewModel, ItemDetailViewModel.Factory>(owner, key = "$listId/$itemId") { it.create(listId, itemId) }
}
