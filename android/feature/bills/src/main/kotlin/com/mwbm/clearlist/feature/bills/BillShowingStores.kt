package com.mwbm.clearlist.feature.bills

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import java.util.UUID

/**
 * The view model stores of the bill screens' showings, kept in the host's own store (a navigation entry's or the Activity's) so
 * a showing outlives a configuration change; a showing's store is cleared when it ends, and all of them when the host goes (as
 * `:feature:receipts`'s `ShowingStores` does for the scanner).
 */
internal class BillShowingStores : ViewModel() {
    private val stores = HashMap<String, ViewModelStore>()

    /** The store of [showing], its view models made by [parent]'s factory and extras (Hilt's). */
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

    /** How many showings are alive (for the test). */
    fun alive(): Int = stores.size

    override fun onCleared() {
        stores.values.forEach { it.clear() }
        stores.clear()
    }

    companion object {
        private const val KEY = "com.mwbm.clearlist.feature.bills.BillShowingStores"

        /** The holder in [parent]'s own store. */
        fun of(parent: ViewModelStoreOwner): BillShowingStores =
            ViewModelProvider.create(parent.viewModelStore, ViewModelProvider.NewInstanceFactory())[KEY, BillShowingStores::class]
    }
}

/**
 * The store for this showing of a bill screen: its view models live as long as the screen does, and are cleared when it leaves
 * (not on a rotation). A cleared view model stops collecting, so a screen that is gone never takes a refusal.
 */
@Composable
internal fun rememberBillShowing(): ViewModelStoreOwner {
    val showing = rememberSaveable { UUID.randomUUID().toString() }
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "The bill screens need a ViewModelStoreOwner" }
    val stores = remember(parent) { BillShowingStores.of(parent) }
    val owner = remember(stores, showing, parent) { stores.owner(showing, parent) }
    val activity = LocalActivity.current
    DisposableEffect(stores, showing) { onDispose { if (activity?.isChangingConfigurations != true) stores.clear(showing) } }
    return owner
}
