package com.mwbm.clearlist.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListDeleter
import com.mwbm.clearlist.core.data.ListDeleterFactory
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.featureslogic.HomeContent
import com.mwbm.clearlist.core.featureslogic.HomeListSections
import com.mwbm.clearlist.core.featureslogic.OpenListRequest
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.network.AuthClient
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.Locale
import java.util.UUID
import javax.inject.Inject

/** The lists, templates and archive as stored for this screen's account, with their items. */
internal data class StoredLists(
    val active: List<ClearList>,
    val templates: List<ClearList>,
    val archived: List<ClearList>,
    val items: Map<ListKey, List<ListItem>>,
    val householdMe: String?,
) {
    /** What an open request can name: any list that isn't archived, templates too (iOS `requestedList`). */
    val open: List<ClearList> get() = active + templates

    /** Everything the screen has, for the deleter's availability check (lists hidden while a delete waits included). */
    val all: List<ClearList> get() = active + templates + archived
}

/** What the Lists screen draws (iOS `HomeView`). */
public data class HomeState(
    /** False until the stored lists have been read once: nothing to show yet, rather than "No lists yet". */
    val loaded: Boolean,
    val content: HomeContent,
    /** The search box's text. */
    val query: String,
    /** The list waiting out its Undo window, for the Undo bar. */
    val pendingDelete: ListDeleter.Pending?,
    /** A shared list couldn't be deleted and is back: "Couldn't Delete List" with this message. */
    val deleteError: String?,
) {
    /** "No results for …" replaces the lists while the search box isn't empty and nothing matched. */
    val showsNoResults: Boolean get() = HomeListSections.showsNoResults(query, content.sections)
}

/**
 * The Lists screen (iOS `HomeView`): this account's lists in iOS's order, search, counts, the list deleter, and
 * the list Home is asked to open. One per account generation, as the shell rebuilds the tabs for each; it reads
 * the account it was made for and stays on it.
 */
@HiltViewModel
public class HomeViewModel
    @Inject
    constructor(
        store: ListStore,
        auth: AuthClient,
        private val settings: AppSettings,
        deleters: ListDeleterFactory,
    ) : ViewModel() {
        private val scope: String = auth.account.value.lease.scope
        private val myUserId: String? = auth.currentUserId
        private val query = MutableStateFlow("")

        private val stored: StateFlow<StoredLists?> =
            combine(
                store.activeLists(scope),
                store.templates(scope),
                store.archivedLists(scope),
                store.visibleItems(scope),
                store.householdMeName(),
                ::StoredLists,
            ).stateIn(viewModelScope, SharingStarted.Eagerly, null)

        /** Deletes with Undo; Home and the archive share it (iOS passes Home's deleter to `ArchivedListsView`). */
        public val deleter: ListDeleter = deleters.create(viewModelScope) { stored.value?.all.orEmpty() }

        public val state: StateFlow<HomeState> =
            combine(stored, deleter.state, query) { lists, deletion, text ->
                HomeState(
                    loaded = lists != null,
                    content =
                        lists?.let {
                            HomeContent.of(
                                it.active,
                                it.templates,
                                it.archived,
                                it.items,
                                scope,
                                deletion.hiddenIds,
                                text,
                                myUserId,
                                it.householdMe,
                                Locale.getDefault(),
                            )
                        } ?: HomeContent.EMPTY,
                    query = text,
                    pendingDelete = deletion.pending,
                    deleteError = deletion.errorMessage,
                )
            }.stateIn(
                viewModelScope,
                SharingStarted.Eagerly,
                HomeState(loaded = false, HomeContent.EMPTY, "", pendingDelete = null, deleteError = null),
            )

        /**
         * The lists to open, as `clearlist.openListID` names them (a widget, a link, a join, a notification;
         * ViewsHomeView.swift:243-256): each once it's on this device and active, retried on every change to the
         * stored lists, the request cleared once it's used and dropped if it hasn't resolved after
         * [OpenListRequest.EXPIRY]. Ids compare ignoring case. Collect while the Lists tab shows, and open each.
         */
        public val openRequests: Flow<UUID> =
            channelFlow {
                launch {
                    settings.flow(AppSetting.OPEN_LIST_ID).collectLatest { id ->
                        if (id.isEmpty()) return@collectLatest
                        delay(OpenListRequest.EXPIRY)
                        if (settings[AppSetting.OPEN_LIST_ID] == id) clearOpenRequest()
                    }
                }
                combine(settings.flow(AppSetting.OPEN_LIST_ID), stored.filterNotNull()) { id, lists ->
                    OpenListRequest.resolve(id, lists.open, scope)?.let { id to it.id }
                }.distinctUntilChanged()
                    .filterNotNull()
                    .map { (_, listId) -> listId }
                    .collect { listId ->
                        clearOpenRequest()
                        send(listId)
                    }
            }

        public fun search(text: String) {
            query.value = text
        }

        public fun delete(list: ClearList): Unit = deleter.delete(list)

        public fun undoDelete(): Unit = deleter.undo()

        /** Leaving the foreground ends the Undo window now, so a waiting deletion can't outlive the app. */
        public fun commitDelete(): Unit = deleter.commit()

        public fun dismissDeleteError(): Unit = deleter.dismissError()

        private suspend fun clearOpenRequest() {
            try {
                settings.set(AppSetting.OPEN_LIST_ID, "")
            } catch (_: IOException) {
                // Not saved: it isn't opened twice (the pair is seen once), and its expiry tries again.
            }
        }
    }
