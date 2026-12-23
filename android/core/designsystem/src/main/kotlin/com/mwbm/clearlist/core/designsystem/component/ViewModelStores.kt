package com.mwbm.clearlist.core.designsystem.component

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

/** One showing of a sheet or screen: the store its view models live in, and [end], which clears it. */
public class Showing(
    public val owner: ViewModelStoreOwner,
    public val end: () -> Unit,
)

/**
 * This showing: its view models are kept in the host's own store (a navigation entry's or the Activity's), so they outlive a
 * configuration change; they are cleared by [Showing.end], and all of them when the host goes. With [endsWhenGone] they are
 * also cleared when the caller leaves the screen without a configuration change (a cleared view model stops collecting, so
 * a screen that is gone never takes a refusal). [missing] is the error without a host.
 */
@Composable
public fun rememberShowing(
    missing: String,
    endsWhenGone: Boolean = true,
): Showing {
    val showing = rememberSaveable { UUID.randomUUID().toString() }
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { missing }
    val stores =
        remember(parent) {
            ViewModelProvider.create(parent.viewModelStore, ViewModelProvider.NewInstanceFactory())[ShowingStores::class]
        }
    val owner = remember(stores, showing, parent) { ChildStoreOwner(parent, stores.of(showing)) }
    if (endsWhenGone) {
        val activity = LocalActivity.current
        DisposableEffect(stores, showing) { onDispose { if (activity?.isChangingConfigurations != true) stores.clear(showing) } }
    }
    return Showing(owner) { stores.clear(showing) }
}

/** A sheet's own view model store, made with [parent]'s factory and extras and cleared when the sheet leaves. */
@Composable
public fun rememberSheetStoreOwner(parent: ViewModelStoreOwner): ViewModelStoreOwner {
    val owner = remember(parent) { ChildStoreOwner(parent, ViewModelStore()) }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    return owner
}

/** [viewModelStore] with [parent]'s factory and extras (Hilt's, from the back stack entry). */
private class ChildStoreOwner(
    private val parent: ViewModelStoreOwner,
    override val viewModelStore: ViewModelStore,
) : ViewModelStoreOwner,
    HasDefaultViewModelProviderFactory {
    override val defaultViewModelProviderFactory: ViewModelProvider.Factory
        get() = (parent as? HasDefaultViewModelProviderFactory)?.defaultViewModelProviderFactory ?: ViewModelProvider.NewInstanceFactory()

    override val defaultViewModelCreationExtras: CreationExtras
        get() = (parent as? HasDefaultViewModelProviderFactory)?.defaultViewModelCreationExtras ?: CreationExtras.Empty
}

/** The stores of the showings under way, held in the host's own store. */
internal class ShowingStores : ViewModel() {
    private val stores = HashMap<String, ViewModelStore>()

    fun of(showing: String): ViewModelStore = stores.getOrPut(showing) { ViewModelStore() }

    fun clear(showing: String) {
        stores.remove(showing)?.clear()
    }

    override fun onCleared() {
        stores.values.forEach { it.clear() }
        stores.clear()
    }
}
