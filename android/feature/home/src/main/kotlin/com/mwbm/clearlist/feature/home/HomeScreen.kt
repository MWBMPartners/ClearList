package com.mwbm.clearlist.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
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
import com.mwbm.clearlist.core.featureslogic.GroupLogic
import com.mwbm.clearlist.core.featureslogic.LearnedStoreLayout
import com.mwbm.clearlist.core.featureslogic.ListFilter
import com.mwbm.clearlist.core.featureslogic.ListTidy
import com.mwbm.clearlist.core.featureslogic.Receipt
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.feature.groups.MoveConfirmKind
import com.mwbm.clearlist.feature.groups.MoveConfirmation
import com.mwbm.clearlist.feature.groups.NewGroupState
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Everything the Lists screen can ask for. The view model answers most; the shell answers what opens elsewhere (a
 * list, New List, Settings, Buy Again). A null template entry hides it.
 */
internal data class HomeActions(
    val onSearch: (String) -> Unit = {},
    val onOpenList: (ClearList) -> Unit = {},
    val onNewList: () -> Unit = {},
    val onShowArchive: () -> Unit = {},
    val onShowSettings: () -> Unit = {},
    /** The Smart Inbox's icon (hidden unless smart filing is on or the inbox holds something). */
    val inbox: HomeInbox = HomeInbox.Hidden,
    /** ClearList V2's recipes; null hides the button (iOS `recipes-button`). */
    val onShowRecipes: (() -> Unit)? = null,
    /** ClearList V2's receipts; null hides the button (iOS `receipts-button`). */
    val onShowReceipts: (() -> Unit)? = null,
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
    /** The "Start List" prompt → Start: the new list from the template and the name typed, to open; null if the template went. */
    val onStartFromTemplate: (suspend (ClearList, String) -> ClearList?)? = null,
    val onSaveCopyAsTemplate: ((ClearList) -> Unit)? = null,
    val onMoveToTemplates: ((ClearList) -> Unit)? = null,
    val onMoveToLists: ((ClearList) -> Unit)? = null,
    // The archive (delete is [onDelete], undo [onUndoDelete]).
    val onRestore: (ClearList) -> Unit = {},
    /** A trip in the archive opens as the trip's own screens, read-only (iOS `ArchivedListDetailView`, ViewsArchivedListDetailView.swift:25-34). */
    val onOpenArchivedTrip: (UUID) -> Unit = {},
    /** The route learned for an archived list's store, which orders its read-only view. */
    val learnedLayout: suspend (ClearList) -> LearnedStoreLayout? = { null },
    /** The emoji the person chose per item name: only those show on the read-only view's rows. */
    val rememberedEmoji: suspend () -> Map<String, String> = { emptyMap() },
    val onMoveToGroup: ((ClearList, ClearList) -> Unit)? = null,
    val isKept: (ClearList) -> Boolean = { false },
    /** Whether the person moves lists in and out of a folder on the server (its owner or an admin). */
    val canManage: (ClearList) -> Boolean = { true },
    /** "Remove from Group": the list leaves its group. Null hides the entry. */
    val onRemoveFromGroup: ((ClearList) -> Unit)? = null,
    val onDismissGroupMessage: () -> Unit = {},
    /** "New Folder…" on the Move to Folder sheet: makes the folder, then moves the list in. */
    val onMoveToNewFolder: (ClearList, NewGroupState) -> Unit = { _, _ -> },
    // Keeping Lists tidy (D49).
    val onChooseFilter: (ListFilter) -> Unit = {},
    val onAcceptSuggestion: (ListTidy.Suggestion) -> Unit = {},
    val onDismissSuggestion: (ListTidy.Suggestion) -> Unit = {},
    val onUndoSuggestion: () -> Unit = {},
    /** V2 has no Analytics tab: Lists' search finds Insights. Null in V1. */
    val onShowInsights: (() -> Unit)? = null,
)

/**
 * The Lists screen in the current style (iOS `HomeView`, ViewsHomeView.swift): the toolbar, search, the cards above
 * the lists, the lists and templates themselves with every row action, the dialogs those actions open, the Undo bar
 * after a delete, the Archive sheet, and at the foot Native's New List button or the style's tab bar ([tabBar], told
 * whether there are lists: New list shows only then). [onOpenList] opens a list (also one just started from a
 * template); [onShowSettings] opens Settings and [onBuyAgain] Buy Again for a receipt (M11). (iOS's receipt-detected
 * card, Find Receipts in Photos, is iPhone-only by owner decision: PLAN §6.3.)
 */
@Composable
public fun HomeScreen(
    viewModel: HomeViewModel,
    onOpenList: (ClearList) -> Unit,
    onNewList: () -> Unit,
    tabBar: @Composable (hasAnyLists: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onShowSettings: () -> Unit = {},
    onBuyAgain: (Receipt) -> Unit = {},
    onOpenArchivedTrip: (UUID) -> Unit = {},
    inbox: HomeInbox = HomeInbox.Hidden,
    onShowRecipes: (() -> Unit)? = null,
    onShowInsights: (() -> Unit)? = null,
    onShowReceipts: (() -> Unit)? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // iOS's calendar scan each time Home shows (a list opened over it and closed again included).
    LaunchedEffect(viewModel) { viewModel.scanCalendar() }
    // iOS `showArchive`; kept across Activity recreation.
    var archiveShown by rememberSaveable { mutableStateOf(false) }
    val actions =
        remember(
            viewModel,
            onOpenList,
            onNewList,
            onShowSettings,
            onBuyAgain,
            onOpenArchivedTrip,
            inbox,
            onShowRecipes,
            onShowInsights,
            onShowReceipts,
        ) {
            homeActions(viewModel, onOpenList).copy(
                onNewList = onNewList,
                onShowArchive = { archiveShown = true },
                onShowSettings = onShowSettings,
                inbox = inbox,
                onShowRecipes = onShowRecipes,
                onShowReceipts = onShowReceipts,
                onBuyAgain = onBuyAgain,
                onOpenArchivedTrip = onOpenArchivedTrip,
                onShowInsights = onShowInsights,
            )
        }
    CompositionLocalProvider(LocalPrivateLists provides privateListIds()) {
        HomeScreen(
            state,
            actions,
            tabBar,
            modifier,
            archiveShown = archiveShown,
            onArchiveClosed = { archiveShown = false },
        )
    }
}

/** What a list's row does, wherever it shows; what only Lists' own screen does is left for it to add. */
private fun homeActions(
    viewModel: HomeViewModel,
    onOpenList: (ClearList) -> Unit,
): HomeActions =
    HomeActions(
        onSearch = viewModel::search,
        onOpenList = onOpenList,
        onNewList = {},
        onShowArchive = {},
        onShowSettings = {},
        onTogglePin = viewModel::togglePin,
        onTogglePermanent = viewModel::togglePermanent,
        onArchive = viewModel::archive,
        onRename = viewModel::rename,
        onClearCollected = viewModel::clearCollected,
        onDelete = viewModel::delete,
        onUndoDelete = viewModel::undoDelete,
        onDismissDeleteError = viewModel::dismissDeleteError,
        onDismissBuyAgain = viewModel::dismissBuyAgain,
        onDismissNudge = viewModel::dismissNudge,
        onDismissTrip = viewModel::dismissTrip,
        onCreatePackingList = viewModel::createPackingList,
        onChooseQuickAddList = viewModel::chooseQuickAddList,
        onQuickAdd = viewModel::quickAdd,
        onStartFromTemplate = viewModel::startFromTemplate,
        onSaveCopyAsTemplate = viewModel::saveCopyAsTemplate,
        onMoveToTemplates = viewModel::moveToTemplates,
        onMoveToLists = viewModel::moveToLists,
        onRestore = viewModel::restore,
        learnedLayout = viewModel::learnedLayout,
        rememberedEmoji = viewModel::rememberedEmoji,
        onMoveToGroup = viewModel::moveToGroup,
        onMoveToNewFolder = viewModel::moveToNewFolder,
        isKept = viewModel::isKept,
        canManage = viewModel::canManage,
        onRemoveFromGroup = viewModel::removeFromGroup,
        onDismissGroupMessage = viewModel::dismissGroupMessage,
        onChooseFilter = viewModel::chooseFilter,
        onAcceptSuggestion = viewModel::acceptSuggestion,
        onDismissSuggestion = viewModel::dismissSuggestion,
        onUndoSuggestion = viewModel::undoSuggestion,
    )

/**
 * [page] with the rows Lists has to hand, for a screen that shows some lists itself (a folder's page, D47): the same
 * row, menu, swipes, prompts and Undo. A delete still waiting is done when the page goes.
 */
@Composable
public fun ListRowsHost(
    viewModel: HomeViewModel,
    onOpenList: (ClearList) -> Unit,
    page: @Composable (rows: @Composable (List<UUID>) -> Unit) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(viewModel, onOpenList) { homeActions(viewModel, onOpenList) }
    DisposableEffect(viewModel) { onDispose { viewModel.commitDelete() } }
    CompositionLocalProvider(LocalPrivateLists provides privateListIds()) { ListRowsHost(state, actions, page) }
}

@Composable
internal fun ListRowsHost(
    state: HomeState,
    actions: HomeActions,
    page: @Composable (rows: @Composable (List<UUID>) -> Unit) -> Unit,
) {
    val appeared = remember { mutableStateMapOf<UUID, Boolean>() }
    RowPrompts(state, actions, Modifier) { rowActions, requests ->
        page { ids ->
            val wanted = ids.toSet()
            val lists = state.content.lists.filter { it.id in wanted }
            Column {
                lists.forEachIndexed { index, list ->
                    key(list.id) {
                        ListRow(list, index, lists.size, index, state, rowActions, appeared, requests, isHighlighted = false)
                    }
                }
            }
        }
        UndoBarHost(state.pendingDelete, actions.onUndoDelete, Modifier.align(Alignment.BottomCenter))
    }
}

/** "Moved to Japan" with Undo, after a suggestion is accepted. */
@Composable
private fun FiledToastHost(
    filed: FiledLists?,
    onUndo: () -> Unit,
    modifier: Modifier,
) {
    // Keeps the message while the bar leaves.
    var shown by remember { mutableStateOf(filed) }
    if (filed != null) shown = filed
    ToastVisibility(filed != null, modifier.padding(horizontal = 16.dp).padding(bottom = UNDO_BAR_PADDING), listDeletion = true) {
        shown?.let {
            val message =
                if (it.lists.size == 1) {
                    stringResource(R.string.home_filed_one, it.folder.name)
                } else {
                    stringResource(R.string.home_filed_many, it.lists.size, it.folder.name)
                }
            UndoBar(message, onUndo, Modifier.testTag("folder-undo"), symbol = "folder")
        }
    }
}

/**
 * The "Start List" prompt for template [templateId] over whatever shows (the template's own screen's Start List, iOS
 * `startFromTemplateAlert` on `ListDetailView`): Start makes the list from the template as stored now and hands it
 * to [onStarted] to open, with the success haptic; Cancel, or a template sync has removed, ends it ([onDismiss]).
 */
@Composable
public fun StartFromTemplatePrompt(
    viewModel: HomeViewModel,
    templateId: UUID,
    onStarted: (ClearList) -> Unit,
    onDismiss: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val haptics = rememberClearlistHaptics()
    var starting by remember { mutableStateOf(false) }
    // Waits for Home's lists, then reads the template once (iOS `TemplateStartRequest.templateName`): the prompt never
    // reads a template that has gone.
    if (!state.loaded) return
    val template = remember(viewModel, templateId) { viewModel.template(templateId) }
    if (template == null) {
        LaunchedEffect(templateId) { onDismiss() }
        return
    }
    // While the list is made the prompt has gone but stays composed, so the work isn't cancelled with it.
    if (starting) return
    StartFromTemplateDialog(
        template.name,
        onStart = { name ->
            starting = true
            scope.launch {
                val started = viewModel.startFromTemplate(template, name)
                if (started != null) {
                    haptics(ClearlistHaptic.SUCCESS)
                    onStarted(started)
                }
                onDismiss()
            }
        },
        onCancel = onDismiss,
    )
}

/** A prompt a row action opened (ViewsHomeView.swift:518-574). */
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

    data class StartFromTemplate(
        override val list: ClearList,
    ) : HomeDialog

    /** Move to Group…: the picker, then the confirmation (docs/groups/DESIGN.md §5.3 4). */
    data class MoveToGroup(
        override val list: ClearList,
    ) : HomeDialog

    data class RemoveFromGroup(
        override val list: ClearList,
    ) : HomeDialog
}

/**
 * Home for [state]; [archiveShown] shows the Archive sheet over it ([onArchiveClosed] once it has gone), which then
 * holds the Undo bar (iOS `listDeletionUndo(deleter, frontmost: !showArchive)`).
 */
@Composable
internal fun HomeScreen(
    state: HomeState,
    actions: HomeActions,
    tabBar: @Composable (hasAnyLists: Boolean) -> Unit,
    modifier: Modifier = Modifier,
    archiveShown: Boolean = false,
    onArchiveClosed: () -> Unit = {},
) {
    val tokens = ClearlistTheme.tokens
    val style = tokens.style
    val haptics = rememberClearlistHaptics()
    val scope = rememberCoroutineScope()
    val appeared = remember { mutableStateMapOf<UUID, Boolean>() }
    val content = state.content
    val quickAdd = QuickAddState(state.quickAddLists, state.quickAddTarget, actions.onChooseQuickAddList, onAdd = actions.onQuickAdd)

    RowPrompts(state, actions, modifier) { rowActions, requests ->
        Column(Modifier.fillMaxSize().background(tokens.colors.canvas)) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                Column(Modifier.fillMaxSize()) {
                    HomeTopBar(
                        content.archivedCount,
                        actions.onNewList,
                        actions.onShowArchive,
                        actions.onShowSettings,
                        actions.inbox,
                        actions.onShowRecipes,
                        actions.onShowReceipts,
                    )
                    if (style == ClearlistStyle.NATIVE) NativeLargeTitle() else Spacer(Modifier.height(SEARCH_TOP_GAP))
                    HomeSearchField(state.query, actions.onSearch)
                    val topCards = @Composable {
                        TopCards(
                            state,
                            rowActions,
                            onOpened = actions.onOpenList,
                            haptic = { haptics(ClearlistHaptic.SUCCESS) },
                            scope = scope,
                        )
                    }
                    // They scroll away with the lists: fixed above them, three took half the screen (as on iOS).
                    if (!content.hasAnyLists) topCards()
                    when {
                        !state.loaded -> Unit
                        !content.hasAnyLists -> HomeEmptyState(actions.onNewList, content.allInFolders, Modifier.weight(1f))
                        state.showsNoResults && !findsInsights(state.query, actions) -> HomeNoResults(state.query, Modifier.weight(1f))
                        else ->
                            HomeListContent(
                                state,
                                rowActions,
                                appeared,
                                requests,
                                quickAdd,
                                Modifier.weight(1f),
                                topCards,
                            )
                    }
                }
                UndoBarHost(state.pendingDelete.takeIf { !archiveShown }, actions.onUndoDelete, Modifier.align(Alignment.BottomCenter))
                // A delete's bar takes its place.
                FiledToastHost(
                    state.filed.takeIf { state.pendingDelete == null },
                    actions.onUndoSuggestion,
                    Modifier.align(Alignment.BottomCenter),
                )
            }
            if (tokens.metrics.usesSystemTabBar) {
                if (content.hasAnyLists) NativeNewListButton(actions.onNewList)
            } else {
                tabBar(content.hasAnyLists)
            }
        }
        if (archiveShown) ArchiveSheet(state, actions, onDismiss = onArchiveClosed)
    }
}

/**
 * [content] with the prompts its rows' actions open over it: in one box, so the prompts, when drawn in place (tests,
 * screenshots), lie over the screen.
 */
@Composable
private fun RowPrompts(
    state: HomeState,
    actions: HomeActions,
    modifier: Modifier,
    content: @Composable BoxScope.(rowActions: HomeActions, requests: HomeRequests) -> Unit,
) {
    val haptics = rememberClearlistHaptics()
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<HomeDialog?>(null) }
    // A prompt for a list sync has since deleted goes, as Save, Archive or Start would have nothing to act on (iOS
    // `dropUnavailableListReferences`, ViewsHomeView.swift:1471-1485).
    val prompted = dialog?.list
    if (prompted != null && state.loaded && !state.stillHas(prompted)) {
        LaunchedEffect(prompted) { dialog = null }
    }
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

                override fun moveToGroup(list: ClearList) {
                    dialog = HomeDialog.MoveToGroup(list)
                }

                override fun removeFromGroup(list: ClearList) {
                    dialog = HomeDialog.RemoveFromGroup(list)
                }

                override fun startFromTemplate(template: ClearList) {
                    if (actions.onStartFromTemplate != null) dialog = HomeDialog.StartFromTemplate(template)
                }
            }
        }
    // Deleting plays the medium haptic (iOS `ListDeleter.delete`); Move to Templates the light one (iOS `markAsTemplate`).
    val rowActions =
        remember(actions) {
            actions.copy(
                onDelete = { list ->
                    if (!list.isPermanent) haptics(ClearlistHaptic.MEDIUM)
                    actions.onDelete(list)
                },
                onMoveToTemplates =
                    actions.onMoveToTemplates?.let { move ->
                        { list: ClearList ->
                            haptics(ClearlistHaptic.LIGHT)
                            move(list)
                        }
                    },
            )
        }
    Box(modifier.fillMaxSize()) {
        content(rowActions, requests)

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
                    shown.list.isTemplate,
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
                    isProject = shown.list.isProject,
                    onClear = {
                        dialog = null
                        actions.onClearCollected(shown.list)
                        haptics(ClearlistHaptic.SUCCESS)
                    },
                    onCancel = { dialog = null },
                )
            is HomeDialog.StartFromTemplate ->
                StartFromTemplateDialog(
                    shown.list.name,
                    onStart = { name ->
                        dialog = null
                        val start = actions.onStartFromTemplate ?: return@StartFromTemplateDialog
                        scope.launch {
                            val started = start(shown.list, name) ?: return@launch
                            haptics(ClearlistHaptic.SUCCESS)
                            actions.onOpenList(started)
                        }
                    },
                    onCancel = { dialog = null },
                )
            is HomeDialog.MoveToGroup ->
                MoveToGroupDialogs(
                    shown.list,
                    state.folderOf(shown.list),
                    GroupLogic.movableTargets(state.content.groups.map { it.group }),
                    actions.canManage,
                    onMove = { group ->
                        dialog = null
                        actions.onMoveToGroup?.invoke(shown.list, group)
                    },
                    onNewFolder = { draft ->
                        dialog = null
                        actions.onMoveToNewFolder(shown.list, draft)
                    },
                    onCancel = { dialog = null },
                )
            is HomeDialog.RemoveFromGroup -> {
                val folder = state.folderOf(shown.list)
                val remove = {
                    dialog = null
                    actions.onRemoveFromGroup?.invoke(shown.list)
                    Unit
                }
                // Only leaving a shared folder's `group_id` takes anyone's access away (D14).
                if (folder != null && folder.isSharedRemotely && shown.list.groupId == folder.id) {
                    MoveConfirmation(MoveConfirmKind.LEAVE, folder.name, null, onConfirm = remove, onDismiss = { dialog = null })
                } else {
                    LaunchedEffect(shown) { remove() }
                }
            }
            null -> Unit
        }
        state.deleteError?.let { message -> CouldntDeleteDialog(message, actions.onDismissDeleteError) }
        state.groupMessage?.let { message -> CouldntDeleteDialog(message, actions.onDismissGroupMessage) }
    }
}

/**
 * Whether [list] is still this account's on the device: a list or template Home shows, or an archived one (iOS
 * `ListViewSafety.isAvailable`, which a list archived elsewhere still passes).
 */
private fun HomeState.folderOf(list: ClearList): ClearList? =
    content.groups.firstOrNull { section -> section.lists.any { it.id == list.id } }?.group

private fun HomeState.stillHas(list: ClearList): Boolean = list.key in content.stats || archive.entry(list.key) != null

/**
 * Buy Again, the trip suggestion and up to two completion nudges, each sliding in from the top (iOS's receipt-detected
 * card above them is iPhone-only).
 */
@Composable
private fun TopCards(
    state: HomeState,
    actions: HomeActions,
    onOpened: (ClearList) -> Unit,
    haptic: () -> Unit,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    val cards = state.cards
    val archiveHaptic = rememberClearlistHaptics()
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
            // "All N items checked off": the items that count, which on a finished list are the ticked ones, so crossed-out
            // items aren't claimed (design §7, completion nudge; iOS `checkedCount`).
            state.content.stats(list).countedCount,
            // The card has said why, so Archive files the list as Completed in one tap (iOS, F3 §6); the swipe and the
            // long press keep the reason dialog.
            onArchive = {
                actions.onDismissNudge(list)
                archiveHaptic(ClearlistHaptic.LIGHT)
                actions.onArchive(list, ClearList.archiveReasons.first())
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
