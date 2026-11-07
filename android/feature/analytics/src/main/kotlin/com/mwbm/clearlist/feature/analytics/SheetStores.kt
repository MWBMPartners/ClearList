package com.mwbm.clearlist.feature.analytics

import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.CreationExtras

/**
 * The view model stores of a sheet's showings (the Export sheet's), kept in the host's own store (a navigation entry's or the
 * Activity's), so a showing outlives a configuration change; a showing's store is cleared when it ends, and all of them
 * when the host goes (as `:feature:receipts`' scanner and Buy Again keep theirs).
 */
internal class SheetStores : ViewModel() {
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

    override fun onCleared() {
        stores.values.forEach { it.clear() }
        stores.clear()
    }

    companion object {
        private const val KEY = "com.mwbm.clearlist.feature.analytics.SheetStores"

        /** The holder in [parent]'s own store. */
        fun of(parent: ViewModelStoreOwner): SheetStores =
            ViewModelProvider.create(parent.viewModelStore, ViewModelProvider.NewInstanceFactory())[KEY, SheetStores::class]
    }
}
