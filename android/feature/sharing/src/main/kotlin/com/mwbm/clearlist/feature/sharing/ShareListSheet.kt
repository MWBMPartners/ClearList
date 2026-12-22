package com.mwbm.clearlist.feature.sharing

import android.content.ClipData
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.SwipeActionsRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formCardColor
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.currentLocale
import com.mwbm.clearlist.core.designsystem.type.FontDesign
import com.mwbm.clearlist.core.featureslogic.MembershipRules
import com.mwbm.clearlist.core.featureslogic.RelativeAge
import com.mwbm.clearlist.core.featureslogic.RelativeNamed
import com.mwbm.clearlist.core.featureslogic.TripAiAdminRules
import com.mwbm.clearlist.core.model.Collaborator
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.GroupAdminText
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.MembersStateMember
import com.mwbm.clearlist.core.network.MembershipText
import com.mwbm.clearlist.core.network.OutgoingShare
import com.mwbm.clearlist.core.network.ShareInvite
import com.mwbm.clearlist.core.network.TripAiText
import com.mwbm.clearlist.feature.auth.SignInSheet
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Duration
import com.mwbm.clearlist.feature.groups.ShareChoice
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * The Share List sheet's view model for one showing of it: it lives in a store of the sheet's own, cleared when the
 * sheet leaves (iOS's sheet state goes with the sheet), and Hilt makes it for [listId].
 */
@Composable
public fun shareListViewModel(listId: UUID): ShareListViewModel {
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "Share List needs a ViewModelStoreOwner" }
    val owner = remember(parent) { SheetViewModelStoreOwner(parent) }
    DisposableEffect(owner) { onDispose { owner.viewModelStore.clear() } }
    return hiltViewModel<ShareListViewModel, ShareListViewModel.Factory>(owner, key = "share/$listId") { it.create(listId) }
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

/** What the sheet's controls do. */
@Immutable
public class ShareListActions(
    public val setNewInviteRole: (InviteRole) -> Unit = {},
    public val share: () -> Unit = {},
    public val retry: () -> Unit = {},
    public val createInvite: (InviteRole) -> Unit = {},
    public val revoke: (ShareInvite) -> Unit = {},
    /** The row's share button: the Android share sheet with the message and the link. */
    public val send: (InviteRow) -> Unit = {},
    /** The row's "Copy Link". */
    public val copy: (InviteRow) -> Unit = {},
    public val setRole: (ListShareMember, InviteRole) -> Unit = { _, _ -> },
    public val remove: (ListShareMember) -> Unit = {},
    /** Make Trip Admin (true) or Remove Admin and Step Down as Admin (false), once confirmed (AI trips A3). */
    public val setAdmin: (ListShareMember, Boolean) -> Unit = { _, _ -> },
    /** The AI Planning Privacy row's Revoke, once confirmed. */
    public val revokeAiPlanning: () -> Unit = {},
    /** "Transfer Ownership", once confirmed (owner only). */
    public val transfer: (ListShareMember) -> Unit = {},
    public val stopSharing: () -> Unit = {},
    /** Leave's first step: the members are read again, then [show] opens the confirmation (the owner's names its successor). */
    public val prepareLeave: (show: () -> Unit) -> Unit = { it() },
    public val leave: () -> Unit = {},
    /** The last person's Leave, once confirmed: the list or trip is deleted. */
    public val deleteList: () -> Unit = {},
    public val dismissDeletePrompt: () -> Unit = {},
    public val dismissAlert: () -> Unit = {},
    /** "Code for a Watch": makes a one-time code for the newest invite link (DESIGN §8.6). */
    public val makeWatchCode: () -> Unit = {},
    /** The code's dialog closed. */
    public val dismissWatchCode: () -> Unit = {},
)

/**
 * Share List (iOS `ShareListSheet`, ViewsShareListSheet.swift) over the list's screen, at the medium and large detents
 * with a grabber. Signed out, "Sign In" opens the sign-in sheet, which comes back to this list once signed in. Done, a
 * drag, the dim or Back close it ([onDismiss], once it has slid away); Stop Sharing closes it too and the list stays
 * open (under its new id); leaving the list, or the list going any other way, closes it and its screen ([onLeave]).
 * A list in a group this person owns asks first which to share ([ShareEntrySheet]).
 */
@Composable
public fun ShareListSheet(
    viewModel: ShareListViewModel,
    onDismiss: () -> Unit,
    onLeave: () -> Unit,
) {
    val entry by viewModel.entry.collectAsStateWithLifecycle()
    ShareEntrySheet(entry, onDismiss) { group ->
        ListShareSheet(if (group == null) viewModel else shareListViewModel(group), onDismiss, onLeave)
    }
}

/**
 * The choice of [entry] (iOS `ShareEntrySheet`), then [sheet] for the group's id, or for the list itself (null); [sheet]
 * straight away when there is nothing to choose. Cancel, a drag, the dim or Back close it ([onDismiss]).
 */
@Composable
internal fun ShareEntrySheet(
    entry: ShareEntry?,
    onDismiss: () -> Unit,
    sheet: @Composable (UUID?) -> Unit,
) {
    // The answer: the group (true) or this list only (false); null until asked.
    var pickedGroup by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val choice = entry?.choice
    when {
        entry == null -> Unit
        choice == null || pickedGroup == false -> sheet(null)
        pickedGroup == true -> sheet(choice.groupId)
        else -> {
            val detents = rememberClearlistSheetState(DETENTS, SheetDetent.Medium)
            val scope = rememberCoroutineScope()
            val dismissed by rememberUpdatedState(onDismiss)
            LocalSheetWindow.current.Show(
                detents,
                { dismissed() },
                showsGrabber = true,
                containerColor = ClearlistTheme.colors.canvas,
            ) {
                ShareChoice(
                    choice.groupName,
                    choice.listName,
                    onShareGroup = { pickedGroup = true },
                    onShareListOnly = { pickedGroup = false },
                    onCancel = {
                        scope.launch {
                            detents.hide()
                            dismissed()
                        }
                    },
                )
            }
        }
    }
}

/** Share List itself, for the list or group [viewModel] was made for. */
@Composable
private fun ListShareSheet(
    viewModel: ShareListViewModel,
    onDismiss: () -> Unit,
    onLeave: () -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    // The invite on its way out through the share sheet, held back from joining until shortly after it closes.
    var sending by remember { mutableStateOf<OutgoingShare.Prepared?>(null) }
    val shareSheet =
        rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            sending?.let(viewModel::sendFinished)
            sending = null
        }
    val listName = state.list?.name.orEmpty()
    val message = stringResource(R.string.share_invite_message, listName)
    val actions =
        remember(viewModel, message) {
            ShareListActions(
                setNewInviteRole = viewModel::setNewInviteRole,
                share = viewModel::share,
                retry = viewModel::retry,
                createInvite = viewModel::createInvite,
                revoke = viewModel::revoke,
                send = { row ->
                    // One share sheet at a time (iOS returns while its activity controller is up).
                    if (sending == null) {
                        viewModel.send(row, message)?.let { prepared ->
                            sending = prepared
                            val text = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, prepared.text)
                            shareSheet.launch(Intent.createChooser(text, null))
                        }
                    }
                },
                copy = { row ->
                    row.link?.let { link -> scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(link, link))) } }
                },
                setRole = viewModel::setRole,
                remove = viewModel::remove,
                setAdmin = viewModel::setAdmin,
                revokeAiPlanning = viewModel::revokeAiPlanning,
                transfer = viewModel::transfer,
                stopSharing = viewModel::stopSharing,
                prepareLeave = viewModel::prepareLeave,
                leave = viewModel::leave,
                deleteList = viewModel::deleteList,
                dismissDeletePrompt = viewModel::dismissDeletePrompt,
                dismissAlert = viewModel::dismissAlert,
                makeWatchCode = viewModel::makeWatchCode,
                dismissWatchCode = viewModel::dismissWatchCode,
            )
        }
    // A link just made goes straight to the share sheet, as its row's send button does (iOS `send(_:)`, F3 §5); the row
    // stays for sending again.
    val toSend = state.toSend
    LaunchedEffect(toSend) {
        if (toSend != null) {
            viewModel.sendTaken()
            actions.send(toSend)
        }
    }
    var signingIn by rememberSaveable { mutableStateOf(false) }
    // The group's own Share List sheet over this one (iOS `groupSheet`): "Open {group}" on the leave note and on the
    // "Do it on the group" alert; leaving through it closes both sheets and the list's screen.
    var groupSheet by remember { mutableStateOf<UUID?>(null) }
    ShareListSheet(state, actions, onDismiss, onLeave, onSignIn = { signingIn = true }, onOpenGroup = { groupSheet = it })
    groupSheet?.let { group ->
        ShareListSheet(
            shareListViewModel(group),
            onDismiss = { groupSheet = null },
            onLeave = {
                groupSheet = null
                onDismiss()
                onLeave()
            },
        )
    }
    // The sign-in sheet over this one (iOS `AuthView(returnToListID:)`); signing in rebuilds the app for the account.
    val listId = state.list?.id
    if (signingIn) SignInSheet(hiltViewModel(), onDismiss = { signingIn = false }, returnToListId = listId)
    DisplayNamePromptHost(viewModel.namePrompter)
}

/**
 * The sheet showing [state]. [now] and [zone] say when invites expire and when activity happened (a clock that ticks
 * each minute, by default); [initialDetent] opens it as screenshots need it.
 */
@Composable
internal fun ShareListSheet(
    state: ShareListState,
    actions: ShareListActions,
    onDismiss: () -> Unit,
    onLeave: () -> Unit,
    onSignIn: () -> Unit = {},
    onOpenGroup: (UUID) -> Unit = {},
    now: Instant? = null,
    zone: ZoneId = ZoneId.systemDefault(),
    initialDetent: SheetDetent = SheetDetent.Medium,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val sheet = rememberClearlistSheetState(DETENTS, initialDetent)
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    val left by rememberUpdatedState(onLeave)
    var closed by remember { mutableStateOf(false) }
    val finish: (leaving: Boolean) -> Unit = { leaving ->
        if (!closed) {
            closed = true
            dismissed()
            if (leaving) left()
        }
    }
    val close: (leaving: Boolean) -> Unit = { leaving ->
        scope.launch {
            sheet.hide()
            finish(leaving)
        }
    }
    // The list has gone (left, deleted, removed elsewhere): the sheet and the list's screen go (iOS `dismiss(); onLeave()`).
    LaunchedEffect(state.isGone) { if (state.isGone) close(true) }
    LaunchedEffect(state.close) {
        when (state.close) {
            ShareListClose.DONE -> close(false)
            ShareListClose.LEFT -> close(true)
            null -> Unit
        }
    }
    val time = now ?: tickingNow()
    var confirmingStop by rememberSaveable { mutableStateOf(false) }
    var confirmingLeave by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf<ListShareMember?>(null) }
    var transferring by remember { mutableStateOf<ListShareMember?>(null) }
    // A trip admin change waiting for its confirmation, and the Revoke of AI planning (AI trips A3).
    var adminChange by remember { mutableStateOf<Pair<ListShareMember, TripAiAdminRules.Action>?>(null) }
    var revoking by rememberSaveable { mutableStateOf(false) }
    // Signed out the sheet is iOS 26's glass (no list behind it); the lists draw on the style's canvas (`styledList`).
    val background = if (state.isSignedIn) colors.canvas else glassColor(sheet.currentDetent, tokens.darkMode)

    LocalSheetWindow.current.Show(sheet, { finish(false) }, showsGrabber = true, containerColor = background) {
        val inPlace = LocalSheetsInPlace.current
        val insets =
            if (inPlace !=
                null
            ) {
                Modifier.padding(bottom = inPlace.bottomInset)
            } else {
                Modifier.windowInsetsPadding(WindowInsets.navigationBars)
            }
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(
                    when {
                        state.isTrip -> if (state.isShared) R.string.share_title_trip_shared else R.string.share_title_trip
                        else -> if (state.isShared) R.string.share_title_shared else R.string.share_title
                    },
                ),
                BAR_HEIGHT,
                BAR_CENTRE,
                trailing = {
                    SheetButton(
                        stringResource(R.string.share_done),
                        appText(17f, colors.text, FontWeight.Normal),
                    ) { close(false) }
                },
            )
            val list = state.list
            when {
                !state.loaded || list == null -> Unit
                !state.isSignedIn -> SignInPrompt(list.accentColorHex, onSignIn, Modifier.weight(1f))
                else ->
                    Column(
                        Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .then(insets)
                            .padding(bottom = 32.dp),
                    ) {
                        if (!state.isShared) {
                            NotSharedYet(state, actions)
                        } else {
                            SharedManagement(
                                state,
                                actions,
                                time,
                                zone,
                                onRemove = { removing = it },
                                onAdmin = { member, action -> adminChange = member to action },
                                onTransfer = { transferring = it },
                                onRevoke = { revoking = true },
                                onStopSharing = { confirmingStop = true },
                                onLeave = { actions.prepareLeave { confirmingLeave = true } },
                                onOpenGroup = onOpenGroup,
                            )
                        }
                    }
            }
        }
    }

    val listName = state.list?.name.orEmpty()
    val trip = state.isTrip
    if (confirmingStop) {
        Confirmation(
            title = stringResource(R.string.share_stop_sharing_title, listName),
            message = stringResource(if (trip) R.string.share_stop_sharing_message_trip else R.string.share_stop_sharing_message),
            action = stringResource(R.string.share_stop_sharing),
            onConfirm = actions.stopSharing,
            onDismiss = { confirmingStop = false },
        )
    }
    // The last person on it: leaving deletes it (the owner's rule), asked from Leave itself or when the server refuses a leave `sole_member`.
    if ((confirmingLeave && state.leave == MembershipRules.Leave.DeletesList) || state.soleMemberRefused) {
        val text = MembershipRules.deleteInsteadConfirmation(listName, trip)
        Confirmation(
            title = text.title,
            message = text.message,
            action = text.button,
            onConfirm = actions.deleteList,
            onDismiss = {
                confirmingLeave = false
                actions.dismissDeletePrompt()
            },
            tag = "share-leave-delete-confirm",
        )
    } else if (confirmingLeave) {
        val viewer = state.viewer
        val successor = state.successor?.displayName ?: MembershipText.SOMEONE
        when {
            // The owner's: names the successor the server has now (read just before this opened). If it has gone, the dialog goes.
            viewer.isOwner && state.leave == MembershipRules.Leave.Enabled -> {
                val text = MembershipRules.ownerLeaveConfirmation(successor, listName, trip)
                Confirmation(
                    title = text.title,
                    message = text.message,
                    action = text.button,
                    onConfirm = actions.leave,
                    onDismiss = { confirmingLeave = false },
                    tag = "share-leave-confirm",
                )
            }
            viewer.isOwner -> confirmingLeave = false
            else ->
                Confirmation(
                    title = stringResource(R.string.share_leave_title, listName),
                    message = stringResource(if (trip) R.string.share_leave_message_trip else R.string.share_leave_message),
                    action = stringResource(if (trip) R.string.share_leave_trip else R.string.share_leave),
                    onConfirm = actions.leave,
                    onDismiss = { confirmingLeave = false },
                    tag = "share-leave-confirm",
                )
        }
    }
    transferring?.let { member ->
        val text = MembershipRules.transferConfirmation(member.displayName ?: stringResource(R.string.share_member), listName, trip)
        Confirmation(
            title = text.title,
            message = text.message,
            action = text.button,
            onConfirm = { actions.transfer(member) },
            onDismiss = { transferring = null },
            tag = "transfer-ownership-confirm",
            destructive = false,
        )
    }
    removing?.let { member ->
        Confirmation(
            title =
                member.displayName?.let { stringResource(R.string.share_remove_title, it) }
                    ?: stringResource(R.string.share_remove_title_unnamed),
            message = stringResource(if (trip) R.string.share_remove_message_trip else R.string.share_remove_message),
            action = stringResource(if (trip) R.string.share_remove_from_trip else R.string.share_remove_from_list),
            onConfirm = { actions.remove(member) },
            onDismiss = { removing = null },
        )
    }
    adminChange?.let { (member, action) ->
        val named = member.displayName ?: stringResource(R.string.share_member)
        val text =
            if (trip) {
                TripAiAdminRules.confirmation(action, named, member.role)
            } else {
                TripAiAdminRules.groupConfirmation(action, named, member.role)
            }
        Confirmation(
            title = text.title,
            message = text.message,
            action = adminTitle(action, trip),
            onConfirm = { actions.setAdmin(member, action == TripAiAdminRules.Action.MAKE) },
            onDismiss = { adminChange = null },
            tag = "trip-admin-confirm",
        )
    }
    if (revoking) {
        Confirmation(
            title = stringResource(R.string.ai_admin_revoke_title),
            message = stringResource(R.string.ai_admin_revoke_note),
            action = stringResource(R.string.ai_admin_revoke),
            onConfirm = actions.revokeAiPlanning,
            onDismiss = { revoking = false },
            tag = "trip-ai-revoke-confirm",
        )
    }
    state.watchCode.code?.let { code ->
        WatchCodeDialog(code, state.watchCode.expiresAt, now, onNewCode = actions.makeWatchCode, onDismiss = actions.dismissWatchCode)
    }
    state.alert?.let { alert ->
        AlertDialog(
            onDismissRequest = actions.dismissAlert,
            title = { Text(alert.step.title(trip)) },
            text = { Text(if (alert.revokeFailed) stringResource(R.string.share_revoke_failed, alert.message) else alert.message) },
            confirmButton = { TextButton(actions.dismissAlert) { Text(stringResource(R.string.share_ok)) } },
            dismissButton =
                alert.openGroup?.let { group ->
                    state.groupName?.let { name ->
                        {
                            TextButton(
                                {
                                    actions.dismissAlert()
                                    onOpenGroup(group)
                                },
                                Modifier.testTag("share-alert-open-group"),
                            ) { Text(GroupAdminText.openGroup(name)) }
                        }
                    }
                },
        )
    }
}

/** The failure alert's title: what didn't happen, a [trip]'s in its noun. */
@Composable
private fun SharingStep.title(trip: Boolean): String =
    when (this) {
        SharingStep.SHARE -> stringResource(if (trip) R.string.share_error_share_trip else R.string.share_error_share)
        SharingStep.CREATE_LINK -> stringResource(R.string.share_error_create_link)
        SharingStep.REVOKE_LINK -> stringResource(R.string.share_error_revoke)
        SharingStep.CHANGE_ROLE -> stringResource(R.string.share_error_role)
        SharingStep.REMOVE_MEMBER -> stringResource(R.string.share_error_remove)
        SharingStep.STOP_SHARING -> stringResource(R.string.share_error_stop)
        SharingStep.LEAVE -> stringResource(if (trip) R.string.share_error_leave_trip else R.string.share_error_leave)
        SharingStep.CHANGE_ADMIN -> stringResource(R.string.ai_admin_error_change)
        SharingStep.REVOKE_AI -> stringResource(R.string.ai_admin_error_revoke)
        SharingStep.TRANSFER -> MembershipText.TRANSFER_ERROR
        SharingStep.DELETE -> MembershipText.deleteError(trip)
        SharingStep.IN_GROUP -> GroupAdminText.DO_IT_ON_THE_GROUP
        SharingStep.WATCH_CODE -> stringResource(R.string.share_error_watch_code)
    }

/** Now, moving on each minute while the sheet shows, so "expires in 6 days" and "2 min ago" stay true. */
@Composable
internal fun tickingNow(): Instant {
    var now by remember { mutableStateOf(Clock.systemUTC().instant()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000)
            now = Clock.systemUTC().instant()
        }
    }
    return now
}

/** "Stop sharing …?", "Leave …?" and "Remove …?" (iOS confirmation dialogs): the step in red, and Cancel. */
@Composable
private fun Confirmation(
    title: String,
    message: String,
    action: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    tag: String? = null,
    /** The step in red; a handover isn't (iOS `Button("Transfer Ownership")` has no destructive role). */
    destructive: Boolean = true,
) {
    val red = if (destructive) ClearlistTheme.tokens.system.red else ClearlistTheme.tokens.brand
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(
                {
                    onConfirm()
                    onDismiss()
                },
                if (tag != null) Modifier.testTag(tag) else Modifier,
            ) { Text(action, color = red) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.share_cancel)) } },
    )
}

// 1. Signed out

/**
 * "Sign In to Share Lists" (ViewsShareListSheet.swift:152-177): `person.2.circle` 56 in the list's colour, the title
 * (20 bold rounded), the explanation, and "Sign In" in the brand colour, centred a little above the middle.
 */
@Composable
private fun SignInPrompt(
    accentHex: String,
    onSignIn: () -> Unit,
    modifier: Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    Column(modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        Symbol("person.2.circle", 56f, tokens.listBaseColor(accentHex))
        Spacer(Modifier.height(18.dp))
        BasicText(
            stringResource(R.string.share_sign_in_title),
            style = appText(20f, colors.text, FontWeight.Bold, FontDesign.ROUNDED),
        )
        Spacer(Modifier.height(18.dp))
        BasicText(
            stringResource(R.string.share_sign_in_message),
            Modifier.padding(horizontal = 32.dp),
            style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(18.dp))
        AccentButton(stringResource(R.string.share_sign_in), onSignIn, Modifier.padding(horizontal = 32.dp), color = tokens.brand)
        Spacer(Modifier.weight(2f))
    }
}

// 2. First share

/**
 * The list not shared yet (:194-238): "How Sharing Works" and its three promises, "New members can" (Add & check
 * items, or View only), "Share This List" (a spinner while sharing), and what will be uploaded; a trip's in its words
 * (its plans, "Share This Trip").
 */
@Composable
private fun NotSharedYet(
    state: ShareListState,
    actions: ShareListActions,
) {
    val colors = ClearlistTheme.colors
    val trip = state.isTrip
    GroupedSection(
        header = stringResource(R.string.share_together),
        first = true,
        rows =
            listOf { position ->
                GroupedRow(position, vertical = ROW_PADDING + 1.dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Promise("bolt.fill", stringResource(R.string.share_together_live))
                        Promise(
                            "checkmark.circle",
                            stringResource(if (trip) R.string.share_together_checked_trip else R.string.share_together_checked),
                        )
                        Promise("link", stringResource(R.string.share_together_links))
                    }
                }
            },
    )
    val list = state.list ?: return
    GroupedSection(
        header = null,
        first = false,
        rows =
            listOf(
                { position -> RolePicker(position, state.newInviteRole, trip, actions.setNewInviteRole) },
                { position ->
                    GroupedRow(
                        position,
                        Modifier.clickable(enabled = !state.isWorking, role = Role.Button, onClick = actions.share),
                    ) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            if (state.isWorking) {
                                CircularProgressIndicator(Modifier.size(20.dp), color = colors.textSecondary, strokeWidth = 2.dp)
                            } else {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Symbol("person.badge.plus", 16f, colors.text)
                                    BasicText(
                                        stringResource(if (trip) R.string.share_this_trip else R.string.share_this_list),
                                        style = appText(16f, colors.text, FontWeight.SemiBold),
                                    )
                                }
                            }
                        }
                    }
                },
            ),
        footer =
            pluralStringResource(
                if (trip) R.plurals.share_upload_footer_trip else R.plurals.share_upload_footer,
                state.itemCount,
                list.name,
                state.itemCount,
            ),
    )
}

/** One of "How Sharing Works"'s promises (a `Label` at 15). */
@Composable
private fun Promise(
    symbol: String,
    text: String,
) {
    val colors = ClearlistTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(LABEL_ICON_WIDTH), contentAlignment = Alignment.CenterStart) { Symbol(symbol, 15f, colors.text) }
        BasicText(text, style = appText(15f, colors.text))
    }
}

/**
 * "New members can" with the role chosen and iOS's up-down chevrons; a tap opens the two choices (a menu `Picker`), a
 * [trip]'s editors adding and editing plans.
 */
@Composable
private fun RolePicker(
    position: RowPosition,
    role: InviteRole,
    trip: Boolean,
    onPick: (InviteRole) -> Unit,
) {
    val colors = ClearlistTheme.colors
    var open by remember { mutableStateOf(false) }
    val label = stringResource(R.string.share_new_members_can)
    val editor = stringResource(if (trip) R.string.share_role_add_edit_plans else R.string.share_role_add_check)
    val chosen = if (role == InviteRole.VIEWER) stringResource(R.string.share_role_view_only) else editor
    Box {
        GroupedRow(
            position,
            Modifier
                .clickable(role = Role.DropdownList) { open = true }
                .semantics(mergeDescendants = true) { stateDescription = chosen },
            separatorStart = CARD_PADDING,
        ) {
            BasicText(label, Modifier.weight(1f), style = appText(17f, colors.text))
            BasicText(chosen, style = appText(17f, colors.text), maxLines = 1)
            Spacer(Modifier.width(4.dp))
            Symbol("chevron.up.chevron.down", 13f, colors.text)
        }
        ContextMenu(
            open,
            onDismiss = { open = false },
            entries =
                listOf(
                    MenuEntry(
                        editor,
                        null,
                        checked = role == InviteRole.EDITOR,
                    ) { onPick(InviteRole.EDITOR) },
                    MenuEntry(
                        stringResource(R.string.share_role_view_only),
                        null,
                        checked = role == InviteRole.VIEWER,
                    ) { onPick(InviteRole.VIEWER) },
                ),
        )
    }
}

// 3. Shared

@Composable
private fun SharedManagement(
    state: ShareListState,
    actions: ShareListActions,
    now: Instant,
    zone: ZoneId,
    onRemove: (ListShareMember) -> Unit,
    onAdmin: (ListShareMember, TripAiAdminRules.Action) -> Unit,
    onTransfer: (ListShareMember) -> Unit,
    onRevoke: () -> Unit,
    onStopSharing: () -> Unit,
    onLeave: () -> Unit,
    onOpenGroup: (UUID) -> Unit,
) {
    var first = true
    if (state.loadFailed) {
        LoadErrorSection(actions.retry)
        first = false
    }
    if (state.isOwner) {
        InviteSection(state, actions, now, zone, first)
        first = false
    }
    // The invite links' footer, when they show, spaces them from the members.
    MembersSection(state, actions, onRemove, onAdmin, onTransfer, first, afterFooter = state.isOwner)
    state.membership
        ?.groupMembers
        ?.takeIf { it.isNotEmpty() }
        ?.let { ThroughGroupSection(it, state.groupName) }
    if (state.isTrip && state.ai.showsPrivacy) PrivacySection(onRevoke)
    if (state.recentActivity.isNotEmpty()) ActivitySection(state.recentActivity, now, zone)
    DangerSection(state.isOwner, state.isTrip, state.leave, onStopSharing, onLeave, state.groupName, state.groupId, onOpenGroup)
}

/** "Couldn't load sharing details. Check your connection." and "Try Again" (:257-266). */
@Composable
private fun LoadErrorSection(onRetry: () -> Unit) {
    val colors = ClearlistTheme.colors
    GroupedSection(
        header = null,
        first = true,
        rows =
            listOf(
                { position ->
                    GroupedRow(position, separatorStart = CARD_PADDING + LABEL_ICON_WIDTH) {
                        Box(Modifier.width(LABEL_ICON_WIDTH), contentAlignment = Alignment.CenterStart) {
                            Symbol("exclamationmark.triangle", 14f, colors.textSecondary)
                        }
                        BasicText(stringResource(R.string.share_load_failed), style = appText(14f, colors.textSecondary))
                    }
                },
                { position ->
                    GroupedRow(position, Modifier.clickable(role = Role.Button, onClick = onRetry)) {
                        BasicText(stringResource(R.string.share_try_again), style = appText(17f, colors.text))
                    }
                },
            ),
    )
}

/** "Invite Links" for the owner (:270-293): each link, then "New Invite Link" with its two roles, and the rules. */
@Composable
private fun InviteSection(
    state: ShareListState,
    actions: ShareListActions,
    now: Instant,
    zone: ZoneId,
    first: Boolean,
) {
    val links: List<@Composable (RowPosition) -> Unit> =
        state.invites.map<
            InviteRow,
            @Composable (
                RowPosition,
            ) -> Unit,
        > { invite -> { position -> InviteRowView(invite, position, state, actions, now, zone) } }
    val newLink: @Composable (RowPosition) -> Unit = { position ->
        NewInviteLink(position, enabled = !state.isWorking, trip = state.isTrip, onCreate = actions.createInvite)
    }
    // "Code for a Watch" only while the app's and the server's switches are on (DESIGN §8.6, §13).
    val watchCode: @Composable (RowPosition) -> Unit = { position ->
        CodeForWatchRow(position, enabled = !state.isWorking && !state.watchCode.working, onClick = actions.makeWatchCode)
    }
    val rows = links + newLink + listOfNotNull(watchCode.takeIf { state.watchCode.available })
    GroupedSection(
        header = stringResource(R.string.share_invite_links),
        first = first,
        rows = rows,
        footer = stringResource(if (state.isTrip) R.string.share_invite_links_footer_trip else R.string.share_invite_links_footer),
    )
}

/**
 * An invite link (:295-356): the link glyph in the list's colour, "Editor link" or "View-only link" over when it
 * expires (or that it was made on another device), and the send button when this device has its link. Long press:
 * "Copy Link"; swipe: "Revoke". TalkBack reads "Editor invite link" with the detail, and offers both as actions.
 */
@Composable
private fun InviteRowView(
    row: InviteRow,
    position: RowPosition,
    state: ShareListState,
    actions: ShareListActions,
    now: Instant,
    zone: ZoneId,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val locale = currentLocale()
    val kind = stringResource(if (row.isViewOnly) R.string.share_invite_kind_viewer else R.string.share_invite_kind_editor)
    val detail =
        when {
            row.link == null -> stringResource(R.string.share_invite_elsewhere)
            row.expiresAt == null -> stringResource(R.string.share_invite_single_use)
            else ->
                stringResource(
                    R.string.share_invite_expires,
                    namedRelativeText(RelativeNamed.of(row.expiresAt, now, zone, firstDayOfWeek(locale)), locale),
                )
        }
    val label = stringResource(R.string.share_invite_link_label, kind)
    val accent = state.list?.let { tokens.listBaseColor(it.accentColorHex) } ?: colors.accent
    var menuOpen by remember { mutableStateOf(false) }
    val revoke = SwipeAction(stringResource(R.string.share_revoke), "xmark.circle", tokens.system.red) { actions.revoke(row.invite) }
    val shape = position.shape(CARD_RADIUS)
    Box(Modifier.fillMaxWidth().padding(horizontal = CARD_INSET)) {
        SwipeActionsRow(
            Modifier.fillMaxWidth().clip(shape),
            trailing = listOf(revoke),
            allowsFullSwipeTrailing = true,
            onLongClick = if (row.link != null) ({ menuOpen = true }) else null,
            onLongClickLabel = if (row.link != null) stringResource(R.string.share_copy_link) else null,
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(formCardColor())
                    .separator(position, CARD_PADDING + INVITE_TEXT_OFFSET)
                    .padding(start = CARD_PADDING, end = 8.dp, top = ROW_PADDING, bottom = ROW_PADDING),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol("link", 14f, accent)
                Spacer(Modifier.width(10.dp))
                Column(
                    Modifier
                        .weight(1f)
                        .clearAndSetSemantics {
                            contentDescription = label
                            stateDescription = detail
                        },
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    BasicText(stringResource(R.string.share_invite_link, kind), style = appText(15f, colors.text, FontWeight.Medium))
                    BasicText(detail, style = appText(12f, colors.textSecondary))
                }
                if (row.link != null) {
                    val send = stringResource(R.string.share_invite_send, kind.lowercase(locale))
                    Box(
                        Modifier
                            .size(44.dp)
                            .clickable(
                                interactionSource = null,
                                indication = ripple(bounded = false),
                                role = Role.Button,
                            ) { actions.send(row) }
                            .semantics { contentDescription = send },
                        contentAlignment = Alignment.Center,
                    ) { Symbol("square.and.arrow.up", 15f, colors.text) }
                }
            }
        }
        ContextMenu(
            menuOpen,
            onDismiss = { menuOpen = false },
            entries = listOf(MenuEntry(stringResource(R.string.share_copy_link), "doc.on.doc") { actions.copy(row) }),
        )
    }
}

/**
 * "New Invite Link" (`plus.circle.fill`, 15 medium) with "Can add & check items" ("Can add & edit plans" on a [trip]) and
 * "View only" (:311-322).
 */
@Composable
private fun NewInviteLink(
    position: RowPosition,
    enabled: Boolean,
    trip: Boolean,
    onCreate: (InviteRole) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val tokens = ClearlistTheme.tokens
    var open by remember { mutableStateOf(false) }
    Box {
        GroupedRow(position, Modifier.clickable(enabled = enabled, role = Role.Button) { open = true }) {
            Box(Modifier.width(LABEL_ICON_WIDTH), contentAlignment = Alignment.CenterStart) {
                Symbol("plus.circle.fill", 15f, if (enabled) tokens.system.gray else tokens.system.gray4)
            }
            BasicText(
                stringResource(R.string.share_new_invite_link),
                style = appText(15f, if (enabled) colors.text else colors.textTertiary, FontWeight.Medium),
            )
        }
        ContextMenu(
            open,
            onDismiss = { open = false },
            entries =
                listOf(
                    MenuEntry(
                        stringResource(if (trip) R.string.share_invite_role_editor_trip else R.string.share_invite_role_editor),
                        "pencil",
                    ) { onCreate(InviteRole.EDITOR) },
                    MenuEntry(stringResource(R.string.share_invite_role_viewer), "eye") { onCreate(InviteRole.VIEWER) },
                ),
        )
    }
}

/**
 * "Code for a Watch" (docs/widgets/DESIGN.md §8.6, W37; OWNER REVIEW): a short one-time code for a watch with no phone to type in
 * and join through the newest invite link.
 */
@Composable
private fun CodeForWatchRow(
    position: RowPosition,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val tokens = ClearlistTheme.tokens
    GroupedRow(position, Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick).testTag("share-watch-code")) {
        Box(Modifier.width(LABEL_ICON_WIDTH), contentAlignment = Alignment.CenterStart) {
            Symbol("number", 15f, if (enabled) tokens.system.gray else tokens.system.gray4)
        }
        BasicText(
            stringResource(R.string.share_code_for_watch),
            style = appText(15f, if (enabled) colors.text else colors.textTertiary, FontWeight.Medium),
        )
    }
}

/**
 * The code, in 34 pt monospace with the minutes and seconds it has left (DESIGN §8.6). When it runs out it says so and offers a
 * new one. [now] is the clock to count from; without one it ticks each second.
 */
@Composable
internal fun WatchCodeDialog(
    code: String,
    expiresAt: Instant?,
    now: Instant?,
    onNewCode: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val clock = now ?: tickingSeconds()
    val left = expiresAt?.let { Duration.between(clock, it) }
    val expired = left != null && (left.isNegative || left.isZero)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_code_for_watch)) },
        text = {
            Column(
                Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BasicText(
                    code,
                    Modifier.testTag("share-watch-code-value"),
                    style = appText(34f, if (expired) colors.textTertiary else colors.text, FontWeight.Medium, FontDesign.MONOSPACED),
                )
                val detail =
                    when {
                        expired -> stringResource(R.string.share_watch_code_expired)
                        left != null ->
                            stringResource(
                                R.string.share_watch_code_expires,
                                "%d:%02d".format(
                                    left.toMinutes(),
                                    left.seconds % 60,
                                ),
                            )
                        else -> null
                    }
                detail?.let {
                    BasicText(
                        it,
                        Modifier.testTag("share-watch-code-expires"),
                        style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
                    )
                }
                BasicText(
                    stringResource(R.string.share_watch_code_note),
                    style = appText(13f, colors.textSecondary).copy(textAlign = TextAlign.Center),
                )
            }
        },
        confirmButton = { TextButton(onDismiss, Modifier.testTag("share-watch-code-done")) { Text(stringResource(R.string.share_done)) } },
        dismissButton =
            if (expired) {
                { TextButton(onNewCode, Modifier.testTag("share-watch-code-new")) { Text(stringResource(R.string.share_watch_code_new)) } }
            } else {
                null
            },
    )
}

/** The clock, each second, for a countdown. */
@Composable
private fun tickingSeconds(): Instant {
    var now by remember { mutableStateOf(Clock.systemUTC().instant()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            now = Clock.systemUTC().instant()
        }
    }
    return now
}

/** "Members" (:382-415): "Loading members…" until they arrive (unless loading failed), then each member. */
@Composable
private fun MembersSection(
    state: ShareListState,
    actions: ShareListActions,
    onRemove: (ListShareMember) -> Unit,
    onAdmin: (ListShareMember, TripAiAdminRules.Action) -> Unit,
    onTransfer: (ListShareMember) -> Unit,
    first: Boolean,
    afterFooter: Boolean,
) {
    val colors = ClearlistTheme.colors
    val rows: List<@Composable (RowPosition) -> Unit> =
        if (state.members.isEmpty() && !state.loadFailed) {
            listOf { position ->
                GroupedRow(
                    position,
                ) { BasicText(stringResource(R.string.share_loading_members), style = appText(14f, colors.textSecondary)) }
            }
        } else {
            state.members.map<
                ListShareMember,
                @Composable (
                    RowPosition,
                ) -> Unit,
            > { member -> { position -> MemberRow(member, position, state, actions, onRemove, onAdmin, onTransfer) } }
        }
    GroupedSection(header = stringResource(R.string.share_members), first = first, rows = rows, afterFooter = afterFooter)
}

/**
 * "Through {group}": the people who reach a list in a group through the group, read-only (iOS ViewsShareListSheet.swift:495,
 * docs/groups/DESIGN.md D8). A list-only member has no group name, so the heading is plain.
 */
@Composable
private fun ThroughGroupSection(
    people: List<MembersStateMember>,
    groupName: String?,
) {
    val colors = ClearlistTheme.colors
    val rows: List<@Composable (RowPosition) -> Unit> =
        people.map { person ->
            { position ->
                val name = person.displayName ?: stringResource(R.string.share_member)
                GroupedRow(position, Modifier.testTag("share-through-${person.userId}"), separatorStart = CARD_PADDING + 44.dp) {
                    Avatar(name, Collaborator.avatarColorHex(person.userId), 32.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        BasicText(
                            name,
                            style = appText(15f, colors.text, FontWeight.Medium),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        BasicText(roleLabel(person.role), style = appText(12f, colors.textSecondary))
                    }
                }
            }
        }
    GroupedSection(
        header =
            groupName?.let { stringResource(R.string.share_through_group, it) },
        first = false,
        rows = rows,
    )
}

/**
 * A member (:417-476): their avatar (32, with a green dot while online), "Name (You)" for this account, "Online now" or
 * their role in grey, and, when [MembershipRules] gives this person something to do to the row, a role capsule whose menu
 * changes the role, makes or removes an admin, transfers ownership or removes them; otherwise the role in grey.
 */
@Composable
private fun MemberRow(
    member: ListShareMember,
    position: RowPosition,
    state: ShareListState,
    actions: ShareListActions,
    onRemove: (ListShareMember) -> Unit,
    onAdmin: (ListShareMember, TripAiAdminRules.Action) -> Unit,
    onTransfer: (ListShareMember) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val isMe = state.isMe(member)
    // Trip admins (AI trips A3): the badge, only on a shared trip's sheet. With the members state, the server's `isAdmin` says who is one.
    val members = state.membership?.takeIf { state.membershipPresent == true }
    val aiState = state.ai.state.takeIf { state.isTrip && state.isShared && state.ai.showsAdmins }
    val delegated =
        members?.member(member.userId)?.isAdmin
            ?: aiState?.let { it.ownerId.toString() != member.userId.lowercase() && TripAiAdminRules.isAdmin(member.userId, it) }
            ?: false
    val badgeWords =
        when {
            state.isTrip && state.isShared && members != null && (aiState != null || members.members.any { it.isAdmin }) ->
                when {
                    members.isOwner(member.userId) -> TripAiText.OWNER_ADMIN
                    delegated -> TripAiText.ADMIN
                    else -> null
                }
            // An admin on a plain shared list or a group (P2): "Admin".
            !state.isTrip && state.isShared && delegated -> TripAiText.ADMIN
            else -> aiState?.let { TripAiAdminRules.badge(member.userId, it) }
        }
    val badge =
        badgeWords?.let {
            stringResource(if (it == TripAiText.OWNER_ADMIN) R.string.ai_admin_owner_badge else R.string.ai_admin_badge)
        }
    val menu = MembershipRules.actions(MembershipRules.Row(member.userId, member.role, delegated), state.viewer)
    val isOnline = member.userId in state.onlineUserIds
    val name = member.displayName ?: stringResource(R.string.share_member)
    val shown = if (isMe) stringResource(R.string.share_member_you, name) else name
    val role = roleLabel(member.role)
    val online = stringResource(R.string.share_online_now)
    val label =
        if (badge != null) {
            listOf(shown, badge, role).joinToString(", ")
        } else {
            stringResource(R.string.share_member_label, shown, role)
        }
    GroupedRow(position, separatorStart = CARD_PADDING + 44.dp) {
        Box(Modifier.clearAndSetSemantics {}) {
            Avatar(name, Collaborator.avatarColorHex(member.userId), 32.dp)
            if (isOnline) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(10.dp)
                        .background(tokens.system.green, CircleShape)
                        .border(1.5.dp, colors.surface, CircleShape),
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(
            Modifier
                .weight(1f)
                .clearAndSetSemantics {
                    contentDescription = label
                    if (isOnline) stateDescription = online
                },
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            BasicText(shown, style = appText(15f, colors.text, FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (badge != null) {
                BasicText(badge, Modifier.testTag("trip-admin-badge"), style = appText(12f, colors.textSecondary, FontWeight.SemiBold))
            }
            // The green dot on the avatar says online; green words were 2.2:1.
            BasicText(if (isOnline) online else role, style = appText(12f, colors.textSecondary))
        }
        if (menu.isNotEmpty()) {
            RoleMenu(member, name, role, state.isTrip, actions, onRemove, menu, onAdmin, onTransfer)
        } else {
            BasicText(role, Modifier.clearAndSetSemantics {}, style = appText(12f, colors.textSecondary, FontWeight.SemiBold))
        }
    }
}

/**
 * The capsule for a member, with the entries [menu] allows, in its order: "Can add & check items", "View only" (the current one
 * ticked), Make Trip Admin / Remove Admin / Step Down as Admin, "Transfer Ownership…", "Remove from List"; on a [trip], "Can add &
 * edit plans" and "Remove from Trip".
 */
@Composable
private fun RoleMenu(
    member: ListShareMember,
    name: String,
    role: String,
    trip: Boolean,
    actions: ShareListActions,
    onRemove: (ListShareMember) -> Unit,
    menu: List<MembershipRules.Action>,
    onAdmin: (ListShareMember, TripAiAdminRules.Action) -> Unit,
    onTransfer: (ListShareMember) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    var open by remember { mutableStateOf(false) }
    val manage = stringResource(R.string.share_manage_member, name)
    Box {
        BasicText(
            role,
            Modifier
                .background(tokens.system.fill, StyleMetrics.Capsule)
                .clickable(role = Role.Button) { open = true }
                .semantics {
                    contentDescription = manage
                    stateDescription = role
                }.padding(horizontal = 10.dp, vertical = 5.dp),
            style = appText(12f, tokens.colors.text, FontWeight.SemiBold),
        )
        val entries =
            menu.map { action ->
                when (action) {
                    MembershipRules.Action.SET_EDITOR ->
                        MenuEntry(
                            stringResource(if (trip) R.string.share_invite_role_editor_trip else R.string.share_invite_role_editor),
                            if (member.role == ShareRole.EDITOR.raw) "checkmark" else "pencil",
                            tag = "member-role-editor",
                        ) { actions.setRole(member, InviteRole.EDITOR) }
                    MembershipRules.Action.SET_VIEWER ->
                        MenuEntry(
                            stringResource(R.string.share_invite_role_viewer),
                            if (member.role == ShareRole.VIEWER.raw) "checkmark" else "eye",
                            tag = "member-role-viewer",
                        ) { actions.setRole(member, InviteRole.VIEWER) }
                    MembershipRules.Action.MAKE_ADMIN -> adminEntry(member, TripAiAdminRules.Action.MAKE, trip, onAdmin)
                    MembershipRules.Action.REMOVE_ADMIN -> adminEntry(member, TripAiAdminRules.Action.REMOVE, trip, onAdmin)
                    MembershipRules.Action.STEP_DOWN -> adminEntry(member, TripAiAdminRules.Action.STEP_DOWN, trip, onAdmin)
                    MembershipRules.Action.TRANSFER ->
                        MenuEntry(
                            MembershipText.TRANSFER_OWNERSHIP,
                            "arrow.left.arrow.right",
                            divided = true,
                            tag = "member-transfer-ownership",
                        ) { onTransfer(member) }
                    MembershipRules.Action.REMOVE ->
                        MenuEntry(
                            stringResource(if (trip) R.string.share_remove_from_trip else R.string.share_remove_from_list),
                            "person.badge.minus",
                            destructive = true,
                            divided = true,
                            tag = "member-remove",
                        ) { onRemove(member) }
                }
            }
        ContextMenu(open, onDismiss = { open = false }, entries = entries)
    }
}

@Composable
private fun adminEntry(
    member: ListShareMember,
    action: TripAiAdminRules.Action,
    trip: Boolean,
    onAdmin: (ListShareMember, TripAiAdminRules.Action) -> Unit,
): MenuEntry =
    MenuEntry(
        adminTitle(action, trip),
        if (action == TripAiAdminRules.Action.MAKE) "person.badge.plus" else "person.badge.minus",
        tag =
            when (action) {
                TripAiAdminRules.Action.MAKE -> "trip-admin-make"
                TripAiAdminRules.Action.REMOVE -> "trip-admin-remove"
                TripAiAdminRules.Action.STEP_DOWN -> "trip-admin-stepDown"
            },
    ) { onAdmin(member, action) }

/** An admin action's words (iOS `TripAIAdminRules.title`). */
@Composable
private fun adminTitle(
    action: TripAiAdminRules.Action,
    trip: Boolean,
): String =
    stringResource(
        when (action) {
            TripAiAdminRules.Action.MAKE -> if (trip) R.string.ai_admin_make else R.string.share_make_admin
            TripAiAdminRules.Action.REMOVE -> R.string.ai_admin_remove
            TripAiAdminRules.Action.STEP_DOWN -> R.string.ai_admin_step_down
        },
    )

/**
 * "AI Planning Privacy" (iOS `privacySection`): this person's own permission for the trip, shown while it is "always", with Revoke
 * (once confirmed) that stops future sharing.
 */
@Composable
private fun PrivacySection(onRevoke: () -> Unit) {
    val colors = ClearlistTheme.colors
    val red = ClearlistTheme.tokens.system.red
    val title = stringResource(R.string.ai_admin_privacy)
    val revoke = stringResource(R.string.ai_admin_revoke)
    GroupedSection(
        header = null,
        first = false,
        rows =
            listOf { position ->
                GroupedRow(position, Modifier.testTag("trip-ai-privacy")) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        BasicText(title, style = appText(15f, colors.text, FontWeight.Medium))
                        BasicText(stringResource(R.string.ai_admin_privacy_detail), style = appText(12f, colors.textSecondary))
                    }
                    Spacer(Modifier.width(8.dp))
                    BasicText(
                        revoke,
                        Modifier
                            .heightIn(min = 48.dp)
                            .widthIn(min = 48.dp)
                            .background(ClearlistTheme.tokens.system.fill, StyleMetrics.Capsule)
                            .clickable(role = Role.Button, onClick = onRevoke)
                            .semantics { contentDescription = "$revoke, $title" }
                            .testTag("trip-ai-revoke")
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        style = appText(15f, red, FontWeight.SemiBold),
                    )
                }
            },
    )
}

/** "Owner", "Viewer", else "Editor" (iOS `roleLabel`). */
@Composable
private fun roleLabel(raw: String): String =
    stringResource(
        when (raw) {
            ShareRole.OWNER.raw -> R.string.share_role_owner
            ShareRole.VIEWER.raw -> R.string.share_role_viewer
            else -> R.string.share_role_editor
        },
    )

/** A member's initial on their colour (iOS `AvatarCircle`): decorative, the name is beside it. */
@Composable
internal fun Avatar(
    name: String,
    colorHex: String,
    size: Dp,
) {
    Box(Modifier.size(size).background(Rgb.fromHex(colorHex).toColor(), CircleShape), contentAlignment = Alignment.Center) {
        BasicText(name.take(1).uppercase(), style = appText(size.value * 0.4f, Color.White, FontWeight.Bold), maxLines = 1)
    }
}

/** "Recent Activity" (:496-515): the newest three, each read as one line by TalkBack. */
@Composable
private fun ActivitySection(
    entries: List<ActivityEntry>,
    now: Instant,
    zone: ZoneId,
) {
    val colors = ClearlistTheme.colors
    val locale = currentLocale()
    GroupedSection(
        header = stringResource(R.string.share_recent_activity),
        first = false,
        rows =
            entries.map<ActivityEntry, @Composable (RowPosition) -> Unit> { entry ->
                { position ->
                    GroupedRow(position, Modifier.semantics(mergeDescendants = true) {}) {
                        BasicText(entry.collaboratorName, style = appText(14f, colors.text, FontWeight.SemiBold), maxLines = 1)
                        Spacer(Modifier.width(8.dp))
                        BasicText(
                            entry.description,
                            Modifier.weight(1f),
                            style = appText(14f, colors.text),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(8.dp))
                        BasicText(
                            abbreviatedRelativeText(RelativeAge.of(entry.timestamp, now, zone), locale),
                            style = appText(12f, colors.textTertiary),
                            maxLines = 1,
                        )
                    }
                }
            },
    )
}

/**
 * "Stop Sharing" for the owner, and "Leave List" ("Leave Trip" on a [trip]) for everyone (:566-620), in red. The owner's Leave shows only
 * while the server has the membership RPCs; with nobody to take over, leaving asks to delete the list or trip instead.
 */
@Composable
private fun DangerSection(
    isOwner: Boolean,
    trip: Boolean,
    leave: MembershipRules.Leave,
    onStopSharing: () -> Unit,
    onLeave: () -> Unit,
    groupName: String? = null,
    groupId: UUID? = null,
    onOpenGroup: (UUID) -> Unit = {},
) {
    val red = ClearlistTheme.tokens.system.red
    val rows = mutableListOf<@Composable (RowPosition) -> Unit>()
    if (isOwner) {
        rows +=
            { position ->
                GroupedRow(position, Modifier.testTag("share-stop-sharing").clickable(role = Role.Button, onClick = onStopSharing)) {
                    Box(Modifier.width(LABEL_ICON_WIDTH), contentAlignment = Alignment.CenterStart) {
                        Symbol("person.2.slash", 17f, red)
                    }
                    BasicText(stringResource(R.string.share_stop_sharing), style = appText(17f, red))
                }
            }
    }
    if (leave == MembershipRules.Leave.ViaGroup) {
        // The owner of a list in a group leaves or hands over the group, not the list (iOS `GroupText.leaveViaGroup`; OWNER REVIEW).
        rows +=
            { position ->
                GroupedRow(position) {
                    BasicText(GroupAdminText.LEAVE_VIA_GROUP, style = appText(13f, ClearlistTheme.colors.textSecondary))
                }
            }
        if (groupName != null && groupId != null) {
            rows +=
                { position ->
                    GroupedRow(
                        position,
                        Modifier
                            .testTag("share-open-group")
                            .clickable(role = Role.Button) { onOpenGroup(groupId) },
                    ) {
                        Box(Modifier.width(LABEL_ICON_WIDTH), contentAlignment = Alignment.CenterStart) {
                            Symbol("person.2", 17f, ClearlistTheme.colors.accent)
                        }
                        BasicText(GroupAdminText.openGroup(groupName), style = appText(17f, ClearlistTheme.colors.accent))
                    }
                }
        }
    } else if (leave != MembershipRules.Leave.Hidden) {
        val tint = red
        rows +=
            { position ->
                GroupedRow(
                    position,
                    Modifier
                        .testTag("share-leave")
                        .clickable(role = Role.Button, onClick = onLeave),
                ) {
                    Box(Modifier.width(LABEL_ICON_WIDTH), contentAlignment = Alignment.CenterStart) {
                        Symbol("rectangle.portrait.and.arrow.right", 17f, tint)
                    }
                    BasicText(stringResource(if (trip) R.string.share_leave_trip else R.string.share_leave), style = appText(17f, tint))
                }
            }
    }
    GroupedSection(
        header = null,
        first = false,
        rows = rows,
    )
}

/**
 * iOS 26's sheet with nothing of its own behind its content (the signed-out state): glass at the medium detent
 * (#ECECEC, #1E1E1E in dark, share-signin-*.png) and opaque at large, as Item Details measures it.
 */
internal fun glassColor(
    detent: SheetDetent,
    dark: Boolean,
): Color =
    when {
        detent == SheetDetent.Large -> if (dark) Color(0xFF1C1C1E) else Color.White
        else -> if (dark) Color(0xFF1E1E1E) else Color(0xFFECECEC)
    }

internal val DETENTS = listOf(SheetDetent.Medium, SheetDetent.Large)

/** iOS 26's bar: content 66 below the sheet's top, the title and Done 37 down (share-*.png). */
private val BAR_HEIGHT = 66.dp
private val BAR_CENTRE = 37.dp

/** A `Label`'s icon column in a list row: the title starts this far in. */
private val LABEL_ICON_WIDTH = 40.dp

/** A row's padding above and below its content (iOS 26's inset-grouped rows). */
private val ROW_PADDING = 14.5.dp

/** Where an invite row's text starts after its glyph (14 pt box, 10 apart). */
private val INVITE_TEXT_OFFSET = 27.5.dp
