package com.mwbm.clearlist.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.ListDeleter
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ToastVisibility
import com.mwbm.clearlist.core.designsystem.component.UndoBar
import com.mwbm.clearlist.core.designsystem.haptics.ClearlistHaptic
import com.mwbm.clearlist.core.designsystem.haptics.rememberClearlistHaptics
import com.mwbm.clearlist.core.featureslogic.DetectedTrip
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Everything the Lists screen can ask for. The view model answers most; the shell answers what opens elsewhere (a
 * list, New List, the archive, Settings, Buy Again). The template entries are M7g's: null hides them.
 */
internal data class HomeActions(
    val onSearch: (String) -> Unit = {},
    val onOpenList: (ClearList) -> Unit = {},
    val onNewList: () -> Unit = {},
    val onShowArchive: () -> Unit = {},
    val onShowSettings: () -> Unit = {},
    val onTogglePin: (ClearList) -> Unit = {},
    val onTogglePermanent: (ClearList) -> Unit = {},
    val onArchive: (ClearList, String?) -> Unit = { _, _ -> },
    val onRename: (ClearList, String) -> Unit = { _, _ -> },
    val onClearCollected: (ClearList) -> Unit = {},
    val onDelete: (ClearList) -> Unit = {},
    val onUndoDelete: () -> Unit = {},
    val onDismissDeleteError: () -> Unit = {},
    val onBuyAgain: (Receipt) -> Unit = {},
    val onDismissBuyAgain: (Receipt) -> Unit = {},
    val onDismissNudge: (ClearList) -> Unit = {},
    val onDismissTrip: (DetectedTrip) -> Unit = {},
    val onCreatePackingList: suspend (DetectedTrip) -> ClearList? = { null },
    val onChooseQuickAddList: (ClearList) -> Unit = {},
    val onQuickAdd: suspend (String, ClearList) -> Boolean = { _, _ -> false },
    val onStartFromTemplate: ((ClearList) -> Unit)? = null,
    val onSaveCopyAsTemplate: ((ClearList) -> Unit)? = null,
    val onMoveToTemplates: ((ClearList) -> Unit)? = null,
    val onMoveToLists: ((ClearList) -> Unit)? = null,
)

/**
 * The Lists screen in the current style (iOS `HomeView`, ViewsHomeView.swift): the toolbar, search, the cards above
 * the lists, the lists themselves with every row action, the dialogs those actions open, the Undo bar after a
 * delete, and at the foot Native's New List button or the style's tab bar ([tabBar], told whether there are lists:
 * New list shows only then). [onShowArchive] and [onShowSettings] open the archive (M7g) and Settings; [onBuyAgain]
 * opens Buy Again for a receipt (M11).
 */
@Composable
public fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenList: (ClearList) -> Unit,
    onNewList: () -> Unit,
    tabBar: @Composable (hasAnyLists: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onShowArchive: () -> Unit = {},
    onShowSettings: () -> Unit = {},
    onBuyAgain: (Receipt) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions =
        remember(viewModel, onOpenList, onNewList, onShowArchive, onShowSettings, onBuyAgain) {
            HomeActions(
                onSearch = viewModel::search,
                onOpenList = onOpenList,
                onNewList = onNewList,
                onShowArchive = onShowArchive,
                onShowSettings = onShowSettings,
                onTogglePin = viewModel::togglePin,
                onTogglePermanent = viewModel::togglePermanent,
                onArchive = viewModel::archive,
                onRename = viewModel::rename,
                onClearCollected = viewModel::clearCollected,
                onDelete = viewModel::delete,
                onUndoDelete = viewModel::undoDelete,
                onDismissDeleteError = viewModel::dismissDeleteError,
                onBuyAgain = onBuyAgain,
                onDismissBuyAgain = viewModel::dismissBuyAgain,
                onDismissNudge = viewModel::dismissNudge,
                onDismissTrip = viewModel::dismissTrip,
                onCreatePackingList = viewModel::createPackingList,
                onChooseQuickAddList = viewModel::chooseQuickAddList,
                onQuickAdd = viewModel::quickAdd,
            )
        }
    HomeScreen(state, actions, tabBar, modifier)
}

/** A prompt a row action opened (ViewsHomeView.swift:386-442). */
private sealed interface HomeDialog {
    val list: ClearList

    data class Archive(
        override val list: ClearList,
    ) : HomeDialog

    data class Rename(
        override val list: ClearList,
    ) : HomeDialog

    data class ClearCollected(
        override val list: ClearList,
        val count: Int,
    ) : HomeDialog
}

@Composable
internal fun HomeScreen(
    state: HomeState,
    actions: HomeActions,
    tabBar: @Composable (hasAnyLists: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val style = tokens.style
    val haptics = rememberClearlistHaptics()
    val scope = rememberCoroutineScope()
    val appeared = remember { mutableStateMapOf<UUID, Boolean>() }
    var dialog by remember { mutableStateOf<HomeDialog?>(null) }
    val content = state.content
    val requests =
        remember(state.content) {
            object : HomeRequests {
                override fun archive(list: ClearList) {
                    if (!list.isPermanent) dialog = HomeDialog.Archive(list)
                }

                override fun rename(list: ClearList) {
                    dialog = HomeDialog.Rename(list)
                }

                override fun clearCollected(list: ClearList) {
                    dialog = HomeDialog.ClearCollected(list, state.content.stats(list).checkedCount)
                }
            }
        }
    // Deleting plays the medium haptic (iOS `ListDeleter.delete`).
    val rowActions =
        remember(actions) {
            actions.copy(
                onDelete = { list ->
                    if (!list.isPermanent) haptics(ClearlistHaptic.MEDIUM)
                    actions.onDelete(list)
                },
            )
        }
    val quickAdd = QuickAddState(state.quickAddLists, state.quickAddTarget, actions.onChooseQuickAddList, actions.onQuickAdd)

    Column(modifier.fillMaxSize().background(tokens.colors.canvas)) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxSize()) {
                HomeTopBar(content.archivedCount, actions.onNewList, actions.onShowArchive, actions.onShowSettings)
                if (style == ClearlistStyle.NATIVE) NativeLargeTitle() else Spacer(Modifier.height(SEARCH_TOP_GAP))
                HomeSearchField(state.query, actions.onSearch)
                TopCards(
                    state,
                    rowActions,
                    requests,
                    onOpened = actions.onOpenList,
                    haptic = { haptics(ClearlistHaptic.SUCCESS) },
                    scope = scope,
                )
                when {
                    !state.loaded -> Unit
                    !content.hasAnyLists -> HomeEmptyState(actions.onNewList, Modifier.weight(1f))
                    state.showsNoResults -> HomeNoResults(state.query, Modifier.weight(1f))
                    else -> HomeListContent(state, rowActions, appeared, requests, quickAdd, Modifier.weight(1f))
                }
            }
            UndoBarHost(state.pendingDelete, actions.onUndoDelete, Modifier.align(Alignment.BottomCenter))
        }
        if (tokens.metrics.usesSystemTabBar) {
            if (content.hasAnyLists) NativeNewListButton(actions.onNewList)
        } else {
            tabBar(content.hasAnyLists)
        }
    }

    when (val shown = dialog) {
        is HomeDialog.Archive ->
            ArchiveReasonDialog(
                shown.list.name,
                onChoose = { reason ->
                    dialog = null
                    haptics(ClearlistHaptic.LIGHT)
                    actions.onArchive(shown.list, reason)
                },
                onCancel = { dialog = null },
            )
        is HomeDialog.Rename ->
            RenameDialog(
                shown.list.name,
                onSave = { name ->
                    dialog = null
                    actions.onRename(shown.list, name)
                },
                onCancel = { dialog = null },
            )
        is HomeDialog.ClearCollected ->
            ClearCollectedDialog(
                shown.list.name,
                shown.count,
                onClear = {
                    dialog = null
                    actions.onClearCollected(shown.list)
                    haptics(ClearlistHaptic.SUCCESS)
                },
                onCancel = { dialog = null },
            )
        null -> Unit
    }
    state.deleteError?.let { message -> CouldntDeleteDialog(message, actions.onDismissDeleteError) }
}

/** Receipt detected (M11), Buy Again, the trip suggestion and up to two completion nudges, each sliding in from the top. */
@Composable
private fun TopCards(
    state: HomeState,
    actions: HomeActions,
    requests: HomeRequests,
    onOpened: (ClearList) -> Unit,
    haptic: () -> Unit,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val cards = state.cards
    TopCard(cards.buyAgain != null) {
        cards.buyAgain?.let { receipt ->
            BuyAgainCard(receipt, onOpen = { actions.onBuyAgain(receipt) }, onDismiss = { actions.onDismissBuyAgain(receipt) })
        }
    }
    TopCard(cards.trip != null) {
        cards.trip?.let { trip ->
            TripSuggestionCard(
                trip,
                onCreatePackingList = {
                    scope.launch {
                        val list = actions.onCreatePackingList(trip) ?: return@launch
                        haptic()
                        onOpened(list)
                    }
                },
                onDismiss = { actions.onDismissTrip(trip) },
            )
        }
    }
    for (list in cards.nudges) {
        CompletionNudgeCard(
            list,
            state.content.stats(list).totalCount,
            onArchive = {
                actions.onDismissNudge(list)
                requests.archive(list)
            },
            onDismiss = { actions.onDismissNudge(list) },
        )
    }
}

/** `.transition(.move(edge: .top).combined(with: .opacity))`. */
@Composable
private fun TopCard(
    visible: Boolean,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(visible, enter = slideInVertically { -it } + fadeIn(), exit = fadeOut()) { content() }
}

/**
 * The Undo bar over the foot of the lists while a deletion waits (iOS `listDeletionUndo`,
 * ViewsComponentsListDeletionUndo.swift:92-128): it rises in on the (0.35, 0.85) spring; a newer deletion replaces it.
 */
@Composable
private fun UndoBarHost(
    pending: ListDeleter.Pending?,
    onUndo: () -> Unit,
    modifier: Modifier,
) {
    // Keeps the message while the bar leaves.
    var shown by remember { mutableStateOf(pending) }
    if (pending != null) shown = pending
    ToastVisibility(pending != null, modifier.padding(horizontal = 16.dp).padding(bottom = UNDO_BAR_PADDING), listDeletion = true) {
        shown?.let { UndoBar(it.message, onUndo) }
    }
}
