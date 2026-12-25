package com.mwbm.clearlist.feature.sharing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.data.DisplayNamePrompter
import com.mwbm.clearlist.core.data.InviteSharing
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.SharedListError
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.TripAiAction
import com.mwbm.clearlist.core.data.TripAiStore
import com.mwbm.clearlist.core.data.WatchCodeResult
import com.mwbm.clearlist.core.data.WatchCodes
import com.mwbm.clearlist.core.data.observeListFollowingRekeys
import com.mwbm.clearlist.core.featureslogic.GroupLogic
import com.mwbm.clearlist.core.featureslogic.MembershipRules
import com.mwbm.clearlist.core.featureslogic.TripAiAdminRules
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.InviteRole
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AccountState
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.core.network.MembersState
import com.mwbm.clearlist.core.network.MembershipError
import com.mwbm.clearlist.core.network.OutgoingShare
import com.mwbm.clearlist.core.network.ShareInvite
import com.mwbm.clearlist.core.network.ShareInviteList
import com.mwbm.clearlist.core.network.TripAiState
import com.mwbm.clearlist.core.network.TripAiText
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** An invite link's row (iOS `inviteRow`). */
public data class InviteRow(
    val invite: ShareInvite,
    /** The link to send, when this device made the invite (only it holds the token); else null. */
    val link: String?,
    /** When it stops working; null when the server's date can't be read ("Single use"). */
    val expiresAt: Instant?,
) {
    /** "View-only link", else "Editor link". */
    val isViewOnly: Boolean get() = invite.role == InviteRole.VIEWER.raw
}

/** What didn't happen, which titles the failure alert (iOS `fail`, ViewsShareListSheet.swift:229-237). */
public enum class SharingStep {
    SHARE,
    CREATE_LINK,
    REVOKE_LINK,
    CHANGE_ROLE,
    REMOVE_MEMBER,
    STOP_SHARING,
    LEAVE,
    CHANGE_ADMIN,
    REVOKE_AI,
    TRANSFER,
    DELETE,

    /** A leave or hand-over refused with `in_group`: it is done on the group (iOS "Do it on the group"). */
    IN_GROUP,

    /** "Code for a Watch" couldn't make a code. */
    WATCH_CODE,
}

/**
 * Why the failure alert shows: the [step] that failed, titling it ("Couldn't Share List", …), and its own wording, or a
 * revoke that failed (worded around it).
 */
public data class SharingAlert(
    val message: String,
    val revokeFailed: Boolean = false,
    val step: SharingStep = if (revokeFailed) SharingStep.REVOKE_LINK else SharingStep.SHARE,
    /** For the `in_group` refusal: the group the alert offers to open ("Open {group}"), when this account holds it. */
    val openGroup: UUID? = null,
)

/** The sheet closes: after Stop Sharing (the list stays open), or after leaving (the list's screen goes too). */
public enum class ShareListClose { DONE, LEFT }

/**
 * What the sheet knows of the trip's AI planning (AI trips A3): whether the server has the feature and the trip's held state, from which
 * the admin badges and actions and the privacy row come (`TripAiAdminRules`). Nothing for a list that isn't a shared trip.
 */
public data class TripAiShareUi(
    val isAvailable: Boolean? = null,
    val state: TripAiState? = null,
) {
    /** The badges, the admin actions and the privacy row show. */
    val showsAdmins: Boolean get() = TripAiAdminRules.shows(isAvailable, state)

    /** The "AI Planning Privacy" row, with Revoke, shows. */
    val showsPrivacy: Boolean get() = showsAdmins && TripAiAdminRules.showsPrivacyRow(isAvailable, state)
}

/**
 * "Code for a Watch" (docs/widgets/DESIGN.md §8.6, W37): whether the row shows, and the code once made. The row shows only while the
 * app's switch is on and the server hasn't said its own is off, for an owner with a link to make a code for.
 */
public data class WatchCodeUi(
    val available: Boolean = false,
    /** A code is being made. */
    val working: Boolean = false,
    /** The code on show, `ABCDE-FGHJK`; null when none is. */
    val code: String? = null,
    /** When it stops working; null when unknown. */
    val expiresAt: Instant? = null,
)

/** A list in a group this person owns: the group, or this list only? */
public data class ShareGroupChoice(
    val groupId: UUID,
    val groupName: String,
    val listName: String,
)

/** What Share opens with: [choice] first, or (null) the list's own sheet. */
public data class ShareEntry(
    val choice: ShareGroupChoice? = null,
)

/** What the Share List sheet draws (iOS `ShareListSheet`'s list, engine state and `@State`). */
public data class ShareListState(
    /** False until the list has been read once. */
    val loaded: Boolean,
    val list: ClearList?,
    /** Every item on the list, or a trip's plans in all its stops (the first share's footer counts them). */
    val itemCount: Int,
    /** The list has gone from this account (deleted, left, revoked away): the sheet closes, and the list's screen. */
    val isGone: Boolean,
    val isSignedIn: Boolean,
    val myUserId: String?,
    val newInviteRole: InviteRole,
    /** Sharing or making an invite: Share This List shows a spinner and New Invite Link is off. */
    val isWorking: Boolean,
    /** Members or invite links couldn't be fetched: a retry instead of a spinner. */
    val loadFailed: Boolean,
    val invites: List<InviteRow>,
    val members: List<ListShareMember>,
    val onlineUserIds: Set<String>,
    /** The feed's newest three. */
    val recentActivity: List<ActivityEntry>,
    val alert: SharingAlert?,
    val close: ShareListClose?,
    /** A link just made (Share This List, New Invite Link): the sheet opens the share sheet with it at once (F3 §5). */
    val toSend: InviteRow? = null,
    val ai: TripAiShareUi = TripAiShareUi(),
    /** Whether the server has the membership RPCs (null until asked): without them only the owner has member controls, as before. */
    val membershipPresent: Boolean? = null,
    /** The list's members state as the server last said it: what this person may do, and who would take over if the owner left. */
    val membership: MembersState? = null,
    /** The server answered a leave with `sole_member` (the backstop of [leave]'s `DeletesList`): the sheet asks to delete instead. */
    val soleMemberRefused: Boolean = false,
    /** For a list in a group, the group's name when this person is in the group (a list-only member never sees it, D8). */
    val groupName: String? = null,
    /** The group's id, to open its People sheet ("Open {group}"). */
    val groupId: UUID? = null,
    /** "Code for a Watch" (DESIGN §8.6): hidden unless the app's and the server's switches are on. */
    val watchCode: WatchCodeUi = WatchCodeUi(),
) {
    /** What the member rows and the danger section decide from (`MembershipRules`). */
    val viewer: MembershipRules.Viewer
        get() {
            val canMakeAdmins = ai.isAvailable == true && ai.state?.available == true
            val state = membership
            return if (membershipPresent == true && state != null) {
                MembershipRules.Viewer.from(state, myUserId, canMakeAdmins)
            } else {
                MembershipRules.Viewer.legacy(myUserId, isOwner, isTrip, canMakeAdmins)
            }
        }

    /** Who would take over if the owner left now; null when nobody could (or nothing is known). */
    val successor: ListShareMember? get() =
        membership?.successorId?.let { id ->
            members.firstOrNull {
                it.userId.lowercase() ==
                    id.toString()
            }
        }

    /** The owner's Leave: hidden without the RPCs, disabled without a successor. */
    val leave: MembershipRules.Leave get() = MembershipRules.leave(viewer, membership?.successorId?.toString())

    val isShared: Boolean get() = list?.isSharedRemotely == true

    /** A trip's root, which shares as a whole: the sheet calls it a trip and counts its plans (iOS `isTrip`). */
    val isTrip: Boolean get() = list?.isItinerary == true

    /** Owns the list, or it isn't shared yet (iOS `isOwner`). */
    val isOwner: Boolean get() = list?.isOwnedHere == true

    public fun isMe(member: ListShareMember): Boolean = myUserId != null && member.userId.lowercase() == myUserId.lowercase()

    public companion object {
        public val LOADING: ShareListState =
            ShareListState(
                loaded = false,
                list = null,
                itemCount = 0,
                isGone = false,
                isSignedIn = false,
                myUserId = null,
                newInviteRole = InviteRole.EDITOR,
                isWorking = false,
                loadFailed = false,
                invites = emptyList(),
                members = emptyList(),
                onlineUserIds = emptySet(),
                recentActivity = emptyList(),
                alert = null,
                close = null,
            )

        /** iOS shows the three newest entries. */
        public const val RECENT_ACTIVITY: Int = 3
    }
}

/** Owned by this account, or not shared yet (iOS `isOwner`). */
private val ClearList.isOwnedHere: Boolean get() = shareRole == ShareRole.OWNER || !isSharedRemotely

/** The sheet's own choices and results. */
private data class Local(
    val newInviteRole: InviteRole = InviteRole.EDITOR,
    val isWorking: Boolean = false,
    val loadFailed: Boolean = false,
    val invites: List<ShareInvite> = emptyList(),
    val alert: SharingAlert? = null,
    val close: ShareListClose? = null,
    /** The id of the invite to send at once, until the sheet takes it ([ShareListViewModel.sendTaken]). */
    val toSend: String? = null,
    /** The server refused a leave with `sole_member`: this person is the last one, and leaving means deleting. */
    val soleMember: Boolean = false,
    /** The server's switch for standalone watches is off: "Code for a Watch" is gone for this showing (API_CONTRACT §3.43). */
    val watchCodesOff: Boolean = false,
    val watchCodeWorking: Boolean = false,
    val watchCode: WatchCodeResult.Made? = null,
)

/** The first four of what the state is made of (a `combine` takes five). */
private data class Head(
    val stored: Read?,
    val count: Int,
    val account: AccountState,
    val ai: TripAiShareUi,
    val membership: Pair<Boolean?, MembersState?>,
)

/** The list as last read: null until read. */
private data class Read(
    val list: ClearList?,
)

/**
 * Share List (iOS `ShareListSheet`, ViewsShareListSheet.swift) for the list [listId] names, as this account sees it.
 * Signed out, it offers sign-in; not shared yet, it shares the list (after the name prompt) for members who can add
 * and check items or only view; shared, it shows the invite links (owners: send, copy, revoke, make another), the
 * members (owners: change a role, remove someone), who's online, recent activity, and Stop Sharing or Leave List.
 * Everything goes through the sync engine's sharing flows (J1d). While shown, a shared list holds its realtime
 * channel. Stop Sharing gives the list new ids (iOS keeps the same model): the sheet, like the list's screen, follows
 * them. One per sheet: it goes when the sheet closes.
 *
 * Server steps run on a scope of their own that closing the sheet doesn't cancel, as iOS's `Task`s outlive the sheet:
 * a share or Stop Sharing under way finishes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = ShareListViewModel.Factory::class)
public class ShareListViewModel
    @AssistedInject
    constructor(
        @Assisted private val listId: UUID,
        private val store: ListStore,
        private val engine: SharedListSyncEngine,
        private val auth: AuthClient,
        prefs: PreferenceStore,
        private val inviteSharing: InviteSharing,
        private val ai: TripAiStore,
        private val watchCodes: WatchCodes,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(listId: UUID): ShareListViewModel
        }

        private val scope: String = auth.account.value.lease.scope
        private val work = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        private val local = MutableStateFlow(Local())
        private val read = MutableStateFlow<Read?>(null)

        /** "What should others call you?" before the first share (ViewsShareListSheet.swift:104, :204). */
        public val namePrompter: DisplayNamePrompter = DisplayNamePrompter(auth, engine, prefs, viewModelScope)

        /** Balances this sheet's own subscribe when it goes. */
        private var subscribedListId: UUID? = null

        init {
            // Ownership moved on (a transfer here or on another device, a succession): the links made as owner are revoked.
            viewModelScope.launch {
                read
                    .map { it?.list?.shareRole }
                    .distinctUntilChanged()
                    .collect { role -> if (role != null && role != ShareRole.OWNER && local.value.invites.isNotEmpty()) forgetInvites() }
            }
            viewModelScope.launch {
                store.observeListFollowingRekeys(listId, scope, engine::rekeyedId).collect { read.value = Read(it) }
            }
            // iOS `.task`: a shared list's channel, members, activity and (for its owner) invite links.
            viewModelScope.launch {
                val first = read.filterNotNull().first().list ?: return@launch
                if (!first.isSharedRemotely || !auth.isAuthenticated) return@launch
                subscribedListId = first.id
                // A trip's AI planning (who is an admin, the permission this person gave) is read with its members (iOS `ai.open`).
                if (first.isItinerary) launch { ai.open(first.id) }
                engine.subscribe(first)
                loadSharedState()
            }
        }

        /**
         * What the share sheet opens with (iOS `ShareEntrySheet`, ViewsGroupPage.swift): null until the list has been read. A
         * list in a group this person owns asks first which to share; anything else goes straight to the list.
         */
        public val entry: StateFlow<ShareEntry?> =
            read
                .filterNotNull()
                .flatMapLatest { stored ->
                    val list = stored.list
                    val id = list?.takeIf { it.isGrouped }?.groupId
                    if (list == null || id == null) {
                        flowOf(ShareEntry())
                    } else {
                        store.observeList(id, scope).map { group ->
                            val owned = group?.takeIf { it.isGroup && (!it.isSharedRemotely || it.shareRole == ShareRole.OWNER) }
                            ShareEntry(owned?.let { ShareGroupChoice(it.id, it.name, list.name) })
                        }
                    }
                }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

        /** The list's items, or a trip's plans in every stop (iOS: the trip's screen counts them for the sheet). */
        private val itemCount =
            read
                .map { stored -> stored?.list?.let { it.key to it.isItinerary } }
                .distinctUntilChanged()
                .flatMapLatest { target ->
                    when {
                        target == null -> flowOf(0)
                        target.second -> store.observeTreeItems(target.first.id, scope).map { plans -> plans.values.sumOf { it.size } }
                        else -> store.observeItems(target.first).map { items -> items.size }
                    }
                }

        /** A shared trip's AI planning state: the probe's answer and the held state; nothing for any other list. */
        private val aiUi: Flow<TripAiShareUi> =
            read
                .map { stored -> stored?.list?.takeIf { it.isItinerary && it.isSharedRemotely }?.id }
                .distinctUntilChanged()
                .flatMapLatest { trip ->
                    if (trip == null) {
                        flowOf(TripAiShareUi())
                    } else {
                        combine(ai.isAvailable, ai.observeState(trip), ::TripAiShareUi)
                    }
                }

        /** Whether the server has the membership RPCs, and the members state of the list's root. */
        private val membershipUi: Flow<Pair<Boolean?, MembersState?>> =
            read
                .map { stored -> stored?.list?.id }
                .distinctUntilChanged()
                .flatMapLatest { id ->
                    combine(engine.membershipAvailable, engine.membersState) { present, states ->
                        present to
                            id?.let { states[it] }
                    }
                }

        /** The number of lists in the group being shared, for its invite link (docs/groups/DESIGN.md P5); null for any other list. */
        private val groupListCount = MutableStateFlow<Int?>(null)

        /** The name of the group a grouped list is in, when this account holds the group. */
        private val groupName = MutableStateFlow<String?>(null)
        private val groupId = MutableStateFlow<UUID?>(null)

        init {
            viewModelScope.launch {
                combine(read, store.activeLists(scope)) { stored, all ->
                    stored?.list?.takeIf { it.isGroup }?.let { group ->
                        // What sharing the folder gives: its `group_id` lists, and before the first share this person's own lists
                        // held by `folderID`, trips aside (D46).
                        all.count {
                            it.groupId == group.id ||
                                !group.isSharedRemotely &&
                                GroupLogic.folderOf(it, mapOf(group.id to group)) == group.id &&
                                !it.isItinerary &&
                                (!it.isSharedRemotely || it.shareRole == ShareRole.OWNER)
                        }
                    }
                }.collect { groupListCount.value = it }
            }
            viewModelScope.launch {
                combine(read, store.activeLists(scope)) { stored, all ->
                    stored?.list?.groupId?.let { id -> all.firstOrNull { it.id == id && it.isGroup } }
                }.collect {
                    groupName.value = it?.name
                    groupId.value = it?.id
                }
            }
        }

        public val state: StateFlow<ShareListState> =
            combine(
                combine(read, itemCount, auth.account, aiUi, membershipUi, ::Head),
                local,
                engine.members,
                engine.onlineUserIds,
                engine.activity,
            ) { (stored, count, account, aiShare, membership), chosen, members, online, activity ->
                val list = stored?.list
                val id = list?.id
                ShareListState(
                    loaded = stored != null,
                    list = list,
                    itemCount = count,
                    isGone = stored != null && list == null,
                    isSignedIn = account.isAuthenticated,
                    myUserId = auth.currentUserId,
                    newInviteRole = chosen.newInviteRole,
                    isWorking = chosen.isWorking,
                    loadFailed = chosen.loadFailed,
                    invites = chosen.invites.map(::row),
                    members = id?.let { members[it] }.orEmpty(),
                    onlineUserIds = id?.let { online[it] }.orEmpty(),
                    recentActivity = id?.let { activity[it] }.orEmpty().take(ShareListState.RECENT_ACTIVITY),
                    alert = chosen.alert,
                    close = chosen.close,
                    toSend = chosen.toSend?.let { sent -> chosen.invites.firstOrNull { it.id == sent } }?.let(::row),
                    ai = aiShare,
                    membershipPresent = membership.first,
                    membership = membership.second,
                    soleMemberRefused = chosen.soleMember,
                    groupName = groupName.value,
                    groupId = groupId.value,
                    watchCode =
                        WatchCodeUi(
                            available =
                                watchCodes.isOn && !chosen.watchCodesOff && list?.isOwnedHere == true && chosen.invites.isNotEmpty(),
                            working = chosen.watchCodeWorking,
                            code = chosen.watchCode?.code,
                            expiresAt = chosen.watchCode?.expiresAt,
                        ),
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, ShareListState.LOADING)

        private val current: ClearList? get() = read.value?.list

        private fun row(invite: ShareInvite): InviteRow =
            InviteRow(invite, inviteSharing.link(invite, groupListCount.value), SupabaseTimestamp.parse(invite.expiresAt))

        private fun update(change: (Local) -> Local) {
            local.value = change(local.value)
        }

        // Loading (iOS `loadSharedState`)

        /** "Try Again" after the members or links couldn't be fetched. */
        public fun retry() {
            viewModelScope.launch { loadSharedState() }
        }

        private suspend fun loadSharedState() {
            val list = current ?: return
            update { it.copy(loadFailed = false) }
            try {
                engine.refreshMembers(list.id)
                current ?: return
                engine.refreshActivity(list.id)
                val now = current ?: return
                if (now.isOwnedHere) {
                    val refreshed = engine.refreshInvites(now.id)
                    current ?: return
                    update { it.copy(invites = ShareInviteList.unique(refreshed)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                update { it.copy(loadFailed = true) }
            }
        }

        // First share

        /** "New members can": the role the first invite link grants. */
        public fun setNewInviteRole(role: InviteRole) {
            update { it.copy(newInviteRole = role) }
        }

        /** "Share This List": after the name prompt, when one is needed. */
        public fun share() {
            namePrompter.request(::shareNow)
        }

        private fun shareNow() {
            val list = current ?: return
            val role = local.value.newInviteRole
            update { it.copy(isWorking = true) }
            work.launch {
                try {
                    val invite = engine.shareList(list.id, role)
                    if (current == null) return@launch
                    update { it.copy(invites = listOf(invite), toSend = invite.id) }
                    try {
                        engine.refreshMembers(list.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        update { it.copy(loadFailed = true) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fail(SharingStep.SHARE, e)
                } finally {
                    update { it.copy(isWorking = false) }
                }
            }
        }

        // Invite links

        /** "New Invite Link" ▸ "Can add & check items" or "View only". */
        public fun createInvite(role: InviteRole) {
            val list = current ?: return
            update { it.copy(isWorking = true) }
            work.launch {
                try {
                    val invite = engine.createInvite(list.id, role)
                    if (current == null) return@launch
                    // A load or Try Again running meanwhile may already have fetched it.
                    update { it.copy(invites = ShareInviteList.inserting(invite, it.invites), toSend = invite.id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fail(SharingStep.CREATE_LINK, e)
                } finally {
                    update { it.copy(isWorking = false) }
                }
            }
        }

        /**
         * "Code for a Watch": a one-time code for the newest link (API_CONTRACT §3.43), shown in a dialog with its countdown. If the
         * server's switch is off (`join_codes_off`) the row goes and nothing is said; a link that no longer works says so.
         */
        public fun makeWatchCode() {
            val invite = local.value.invites.firstOrNull() ?: return
            if (!watchCodes.isOn || local.value.watchCodeWorking) return
            update { it.copy(watchCodeWorking = true) }
            work.launch {
                try {
                    val id = runCatching { UUID.fromString(invite.id) }.getOrNull() ?: return@launch
                    when (val result = watchCodes.create(id)) {
                        is WatchCodeResult.Made -> update { it.copy(watchCode = result) }
                        WatchCodeResult.Off -> update { it.copy(watchCodesOff = true) }
                        WatchCodeResult.InviteUnusable ->
                            update { it.copy(alert = SharingAlert(WATCH_CODE_UNUSABLE, step = SharingStep.WATCH_CODE)) }
                        is WatchCodeResult.Failed -> fail(SharingStep.WATCH_CODE, result.error)
                        is WatchCodeResult.Forbidden -> fail(SharingStep.WATCH_CODE, result.error)
                        is WatchCodeResult.SignedOut -> fail(SharingStep.WATCH_CODE, result.error)
                    }
                } finally {
                    update { it.copy(watchCodeWorking = false) }
                }
            }
        }

        /** The code's dialog closed: the code is forgotten (it is shown once, and never stored). */
        public fun dismissWatchCode() {
            update { it.copy(watchCode = null) }
        }

        /** Swipe ▸ "Revoke": the link stops working. */
        public fun revoke(invite: ShareInvite) {
            current ?: return
            work.launch {
                try {
                    engine.revokeInvite(invite)
                    update { it.copy(invites = it.invites.filter { kept -> kept.id != invite.id }) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    update { it.copy(alert = SharingAlert(SharedListError.describe(e), revokeFailed = true)) }
                }
            }
        }

        /**
         * The text to hand the share sheet for [row]'s link ([message] then the link), its token kept from coming back as
         * a join until shortly after the share sheet closes ([sendFinished]); null without a link.
         */
        public fun send(
            row: InviteRow,
            message: String,
        ): OutgoingShare.Prepared? {
            current ?: return null
            val link = row.link ?: return null
            return inviteSharing.prepare(link, message)
        }

        /** The share sheet closed. */
        public fun sendFinished(prepared: OutgoingShare.Prepared) {
            inviteSharing.finished(prepared)
        }

        /** The sheet took [ShareListState.toSend] to the share sheet (or found nothing to send): it isn't offered again. */
        public fun sendTaken() {
            update { it.copy(toSend = null) }
        }

        // Members

        /** A member's menu ▸ "Can add & check items" or "View only". */
        public fun setRole(
            member: ListShareMember,
            role: InviteRole,
        ) {
            val list = current ?: return
            work.launch { attempt(SharingStep.CHANGE_ROLE, member) { engine.updateRole(member, role, list.id) } }
        }

        /** "Remove from List", once confirmed. */
        public fun remove(member: ListShareMember) {
            val list = current ?: return
            work.launch { attempt(SharingStep.REMOVE_MEMBER, member) { engine.removeMember(member, list.id) } }
        }

        /**
         * "Transfer Ownership", once confirmed (owner only): [member] owns the list, this person stays an editor (a trip's delegated
         * admin). The trip's AI state is read again, and the invite links made here are forgotten: the server revoked them.
         */
        public fun transfer(member: ListShareMember) {
            val list = current ?: return
            work.launch {
                attempt(SharingStep.TRANSFER, member) {
                    engine.transferOwnership(member.userId, list.id)
                    forgetInvites()
                    if (list.isItinerary) ai.refresh(list.id)
                }
            }
        }

        /**
         * Leave's first step: the members are read again, so the confirmation names the successor as the server has it now, then
         * [show] runs (the sheet opens its dialog). A read that fails shows what's held.
         */
        public fun prepareLeave(show: () -> Unit) {
            val list = current ?: return
            viewModelScope.launch {
                try {
                    engine.refreshMembers(list.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // What is held is shown.
                }
                show()
            }
        }

        /** Every invite link this sheet holds stops working (the owner changed): their tokens are dropped. */
        private fun forgetInvites() {
            local.value.invites.forEach(inviteSharing::forget)
            update { it.copy(invites = emptyList(), toSend = null) }
        }

        // Trip admins and AI planning privacy (AI trips A3)

        /** Make Trip Admin, Remove Admin or Step Down as Admin, once confirmed; the members are read again, as a viewer made an admin also edits. */
        public fun setAdmin(
            member: ListShareMember,
            enabled: Boolean,
        ) {
            val list = current ?: return
            val id = runCatching { UUID.fromString(member.userId) }.getOrNull() ?: return
            work.launch {
                if (ai.perform(TripAiAction.SetAdmin(id, enabled), list.id) == null) {
                    update {
                        it.copy(
                            alert = SharingAlert(ai.error(list.id)?.message ?: TripAiText.TRY_AGAIN, step = SharingStep.CHANGE_ADMIN),
                        )
                    }
                }
                try {
                    engine.refreshMembers(list.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The members are read again with the next visit; the change itself was told.
                }
            }
        }

        /** "Revoke" on the AI Planning Privacy row, once confirmed. */
        public fun revokeAiPlanning() {
            val list = current ?: return
            work.launch {
                if (ai.perform(TripAiAction.RevokeConsent, list.id) == null) {
                    update {
                        it.copy(
                            alert = SharingAlert(ai.error(list.id)?.message ?: TripAiText.TRY_AGAIN, step = SharingStep.REVOKE_AI),
                        )
                    }
                }
            }
        }

        // Stop Sharing / Leave

        /** "Stop Sharing", once confirmed: the list stays here, with new ids, and the sheet closes. */
        public fun stopSharing() {
            val list = current ?: return
            work.launch {
                attempt(SharingStep.STOP_SHARING) {
                    engine.stopSharing(list.id)
                    update { it.copy(close = ShareListClose.DONE) }
                }
            }
        }

        /** "Leave List", once confirmed: the list goes from this device, and the sheet and its screen close. */
        public fun leave() {
            val list = current ?: return
            work.launch {
                attempt(SharingStep.LEAVE) {
                    engine.leaveList(list.id)
                    update { it.copy(close = ShareListClose.LEFT) }
                }
            }
        }

        /**
         * "Delete Trip" / "Delete List" from the last person's Leave, once confirmed: the existing delete path (the owner's share is
         * torn down, the server row goes), then the sheet and its screen close.
         */
        public fun deleteList() {
            val list = current ?: return
            update { it.copy(soleMember = false) }
            work.launch {
                attempt(SharingStep.DELETE) {
                    engine.deleteList(list.id)
                    update { it.copy(close = ShareListClose.LEFT) }
                }
            }
        }

        /** The delete confirmation was cancelled. */
        public fun dismissDeletePrompt() {
            update { it.copy(soleMember = false) }
        }

        /** The alert's OK. */
        public fun dismissAlert() {
            update { it.copy(alert = null) }
        }

        private suspend fun attempt(
            step: SharingStep,
            member: ListShareMember? = null,
            run: suspend () -> Unit,
        ) {
            try {
                run()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(step, e, member)
                // A refusal means the screen was behind: the trip's AI state is read again too, never the call retried.
                if (e is MembershipError) current?.takeIf { it.isItinerary }?.let { ai.refresh(it.id) }
            }
        }

        private fun fail(
            step: SharingStep,
            error: Exception,
            member: ListShareMember? = null,
        ) {
            if (error is MembershipError && error.reason == MembershipError.Reason.SOLE_MEMBER && step == SharingStep.LEAVE) {
                // The last person: leaving means deleting (the owner's rule), so the same confirmation as the sheet's own is asked.
                update { it.copy(soleMember = true) }
                return
            }
            if (error is MembershipError) {
                // Some refusals say nothing (the list is gone from this account: the members read again revoke the copy).
                val text = error.text(member?.displayName, current?.isItinerary == true, leaving = step == SharingStep.LEAVE) ?: return
                if (error.reason == MembershipError.Reason.IN_GROUP) {
                    // iOS `inGroupMessage`: "Do it on the group", offering the group when this account holds it.
                    update { it.copy(alert = SharingAlert(text, step = SharingStep.IN_GROUP, openGroup = groupId.value)) }
                    return
                }
                update { it.copy(alert = SharingAlert(text, step = step)) }
                return
            }
            update { it.copy(alert = SharingAlert(SharedListError.describe(error), step = step)) }
        }

        private companion object {
            /** OWNER REVIEW: the link the code was for no longer works. */
            const val WATCH_CODE_UNUSABLE: String = "This invite link no longer works. Make a new link, then try again."
        }

        override fun onCleared() {
            subscribedListId?.let(engine::unsubscribe)
            subscribedListId = null
        }
    }
