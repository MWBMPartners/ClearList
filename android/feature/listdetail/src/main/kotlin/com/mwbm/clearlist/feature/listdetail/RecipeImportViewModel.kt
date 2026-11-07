package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.RecipeFetch
import com.mwbm.clearlist.core.data.RecipeImports
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.observeListFollowingRekeys
import com.mwbm.clearlist.core.featureslogic.RecipeImportForm
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.network.AuthClient
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/** What the Import Recipe sheet draws. */
public data class RecipeImportState(
    /** The list the ingredients go into, as stored now; null before it's read and once it has gone. */
    val list: ClearList? = null,
    /** The list was deleted, left, or made view-only meanwhile: the sheet closes (iOS `ListViewSafety.isAvailable`). */
    val isGone: Boolean = false,
    val form: RecipeImportForm = RecipeImportForm(),
    /** The ingredients went in: the sheet closes with the success haptic. */
    val added: Boolean = false,
)

/**
 * The Import Recipe sheet over a list (iOS `RecipeImportSheet`, ViewsRecipeImportSheet.swift): the URL typed, fetched
 * and read ([RecipeImports]), the ingredients chosen, then added to the list [listId] names (followed through Stop
 * Sharing) with the recipe kept beside them. One per opening.
 */
@HiltViewModel(assistedFactory = RecipeImportViewModel.Factory::class)
public class RecipeImportViewModel
    @AssistedInject
    constructor(
        @Assisted private val listId: UUID,
        store: ListStore,
        engine: SharedListSyncEngine,
        auth: AuthClient,
        private val imports: RecipeImports,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(listId: UUID): RecipeImportViewModel
        }

        /** The list as last read; null until it is. */
        private val list = MutableStateFlow<Read?>(null)
        private val form = MutableStateFlow(RecipeImportForm())
        private val added = MutableStateFlow(false)

        /** The write closing the sheet doesn't cancel, as iOS's model write is done when the button returns. */
        private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

        private data class Read(
            val list: ClearList?,
        )

        init {
            val scope = auth.account.value.lease.scope
            viewModelScope.launch { store.observeListFollowingRekeys(listId, scope, engine::rekeyedId).collect { list.value = Read(it) } }
        }

        public val state: StateFlow<RecipeImportState> =
            combine(list, form, added) { read, typed, done ->
                val current = read?.list
                RecipeImportState(
                    list = current,
                    isGone = read != null && (current == null || current.isSharedViewer),
                    form = typed,
                    added = done,
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, RecipeImportState())

        public fun typeUrl(text: String) {
            form.update { it.typing(text) }
        }

        /** "Import Recipe": the page fetched and read; every ingredient chosen, or why there's none in red. */
        public fun importRecipe() {
            val typed = form.value
            if (!typed.canImport) return
            form.value = typed.loading()
            viewModelScope.launch {
                when (val fetched = imports.fetch(typed.urlText)) {
                    is RecipeFetch.Found -> form.update { it.found(fetched.recipe) }
                    is RecipeFetch.Failed -> form.update { it.failed(fetched.message) }
                }
            }
        }

        /** An ingredient's row. */
        public fun toggle(index: Int) {
            form.update { it.toggling(index) }
        }

        /** "Select All" / "Deselect All". */
        public fun toggleAll() {
            form.update { it.togglingAll() }
        }

        /**
         * "Add n Items to {list}": the chosen ingredients go into the list and the recipe is kept with it; nothing on a
         * list that has gone or become view-only meanwhile (the sheet closes either way, as iOS's does).
         */
        public fun add() {
            val chosen = form.value
            val recipe = chosen.recipe ?: return
            if (!chosen.canAdd || added.value) return
            val current = list.value?.list?.takeIf { !it.isSharedViewer }
            if (current == null) {
                list.value = Read(null)
                return
            }
            work.launch {
                imports.add(current, recipe, chosen.included)
                added.value = true
            }
        }
    }

/**
 * Import Recipe's view model for one showing of the sheet: it lives in a store of the sheet's own, cleared when the
 * sheet leaves (iOS's sheet state goes with the sheet), and Hilt makes it for [listId].
 */
@Composable
public fun recipeImportViewModel(listId: UUID): RecipeImportViewModel {
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "Import Recipe needs a ViewModelStoreOwner" }
    val owner = remember(parent) { SheetViewModelStoreOwner(parent) }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    return hiltViewModel<RecipeImportViewModel, RecipeImportViewModel.Factory>(owner, key = "recipe/$listId") { it.create(listId) }
}

/** A sheet's own view model store, made with its screen's factory and extras (Hilt's, from the back stack entry). */
private class SheetViewModelStoreOwner(
    private val parent: ViewModelStoreOwner,
) : ViewModelStoreOwner,
    HasDefaultViewModelProviderFactory {
    override val viewModelStore: ViewModelStore = ViewModelStore()

    override val defaultViewModelProviderFactory: ViewModelProvider.Factory
        get() = (parent as? HasDefaultViewModelProviderFactory)?.defaultViewModelProviderFactory ?: ViewModelProvider.NewInstanceFactory()

    override val defaultViewModelCreationExtras: CreationExtras
        get() = (parent as? HasDefaultViewModelProviderFactory)?.defaultViewModelCreationExtras ?: CreationExtras.Empty
}
