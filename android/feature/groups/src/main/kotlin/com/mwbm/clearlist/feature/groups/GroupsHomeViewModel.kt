package com.mwbm.clearlist.feature.groups

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.GroupRepository
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.SharedListError
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.V2Switch
import com.mwbm.clearlist.core.data.inbox.isKeptPrivate
import com.mwbm.clearlist.core.featureslogic.GroupActionRules
import com.mwbm.clearlist.core.featureslogic.GroupLogic
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.ListStats
import com.mwbm.clearlist.core.featureslogic.MembershipRules
import com.mwbm.clearlist.core.featureslogic.SameItem
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.MembershipError
import com.mwbm.clearlist.core.network.MembershipText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/** A group on the Groups tab. [people] is null for a group that isn't shared. */
@Immutable
public data class GroupsHomeRow(
    val id: UUID,
    val name: String,
    val emoji: String,
    val listCount: Int,
    val left: Int,
    val listNames: List<String>,
    val people: Int?,
    val accentColorHex: String = "#007AFF",
    /** What "more" and a long press offer ([GroupActionRules]). */
    val actions: List<GroupActionRules.Action> = emptyList(),
    val isShared: Boolean = false,
)

/** The prompt or sheet one of a group's actions opened. */
public sealed interface GroupPrompt {
    public val id: UUID

    public data class Rename(
        override val id: UUID,
        val name: String,
    ) : GroupPrompt

    public data class Colour(
        override val id: UUID,
        val accentColorHex: String,
    ) : GroupPrompt

    public data class Archive(
        override val id: UUID,
        val name: String,
        val isShared: Boolean,
    ) : GroupPrompt

    public data class Leave(
        override val id: UUID,
        val name: String,
        val message: String,
    ) : GroupPrompt

    /** Asked for, or the sole owner's way out: delete the folder, keeping its [count] lists or with them. */
    public data class Delete(
        override val id: UUID,
        val name: String,
        val count: Int,
        val message: String,
    ) : GroupPrompt

    public data class Failed(
        override val id: UUID,
        val message: String,
    ) : GroupPrompt
}

/** A project in no group, on the Groups tab (iOS `GroupsHomeView.projectRow`). */
@Immutable
public data class GroupsHomeProject(
    val id: UUID,
    val name: String,
    val emoji: String,
    val type: String,
    val done: Int,
    val total: Int,
)

/** The Groups tab; [eligible] are the lists a new group can take. */
@Immutable
public data class GroupsHomeState(
    val groups: List<GroupsHomeRow> = emptyList(),
    val eligible: List<AddListChoice> = emptyList(),
    val loaded: Boolean = false,
    /** Projects on their own: one in a group shows on that group's page. */
    val projects: List<GroupsHomeProject> = emptyList(),
)

/** V2's Groups tab (iOS `GroupsHomeView`, ViewsGroupsHomeView.swift): the account's groups, their lists and what is left. */
@HiltViewModel
public class GroupsHomeViewModel
    @Inject
    constructor(
        private val store: ListStore,
        auth: AuthClient,
        private val groups: GroupRepository,
        private val engine: SharedListSyncEngine,
        private val lists: ListRepository,
        v2: V2Switch,
    ) : ViewModel() {
        private val scope: String = auth.account.value.lease.scope
        private val myUserId: String? = auth.currentUserId
        private val promptFlow = MutableStateFlow<GroupPrompt?>(null)
        internal val prompt: StateFlow<GroupPrompt?> = promptFlow.asStateFlow()

        /** Who may do what is read again when the server answers, or the members change. */
        private val permissions = combine(engine.members, engine.membersState, engine.membershipAvailable, ::Triple)

        public val state: StateFlow<GroupsHomeState> =
            combine(store.activeLists(scope), store.visibleItems(scope), permissions, v2.on) { all, items, (members, _, available), smart ->
                val inOrder = ListDetail.inHomeOrder(all)
                val rows =
                    GroupLogic.home(inOrder).sections.map { section ->
                        val group = section.group
                        GroupsHomeRow(
                            id = group.id,
                            name = group.name,
                            emoji = group.emoji,
                            listCount = section.lists.size,
                            left = SameItem.across(items, section.lists) { !it.isCrossedOut }.left,
                            listNames = section.lists.take(NAMED_LISTS).map { it.name },
                            people =
                                if (group.isSharedRemotely) {
                                    maxOf(members[group.id].orEmpty().count { it.displayName != null }, 1)
                                } else {
                                    null
                                },
                            accentColorHex = group.accentColorHex,
                            actions =
                                GroupActionRules.actions(
                                    group.isSharedRemotely,
                                    group.shareRole,
                                    engine.itemActor(group).isAdmin,
                                    available,
                                ),
                            isShared = group.isSharedRemotely,
                        )
                    }
                val eligible =
                    GroupLogic.eligibleToAdd(inOrder, folderIsShared = false).filterNot { isKeptPrivate(it, scope) }.map {
                        AddListChoice(it.id, it.name, it.emoji, it.listType, it.accentColorHex)
                    }
                val folders = GroupLogic.folders(inOrder)
                val projects =
                    // Projects are V2's: with it off they are ordinary lists (D48).
                    inOrder.filter { smart && it.isProject && GroupLogic.folderOf(it, folders) == null }.map { project ->
                        val stats = ListStats(items[project.key].orEmpty(), project.budget)
                        GroupsHomeProject(
                            project.id,
                            project.name,
                            project.emoji,
                            project.projectKind.title,
                            stats.checkedCount,
                            stats.countedCount,
                        )
                    }
                GroupsHomeState(rows, eligible, loaded = true, projects = projects)
            }.stateIn(viewModelScope, SharingStarted.Eagerly, GroupsHomeState())

        /** Opens the prompt behind [action]; People is the screen's (the share sheet). */
        internal fun start(
            id: UUID,
            action: GroupActionRules.Action,
        ) {
            viewModelScope.launch {
                val group = group(id) ?: return@launch
                when (action) {
                    GroupActionRules.Action.COLOUR -> promptFlow.value = GroupPrompt.Colour(id, group.accentColorHex)
                    GroupActionRules.Action.RENAME -> promptFlow.value = GroupPrompt.Rename(id, group.name)
                    GroupActionRules.Action.ARCHIVE ->
                        promptFlow.value = GroupPrompt.Archive(id, group.name, group.isSharedRemotely)
                    GroupActionRules.Action.LEAVE -> askToLeave(group)
                    GroupActionRules.Action.DELETE -> askToDelete(group)
                    GroupActionRules.Action.PEOPLE -> Unit
                }
            }
        }

        internal fun dismissPrompt() {
            promptFlow.value = null
        }

        internal fun rename(
            id: UUID,
            name: String,
        ) {
            act { groups.rename(it, name) }(id)
        }

        internal fun setColour(
            id: UUID,
            hex: String,
        ) {
            act { group -> lists.editList(group) { it.copy(accentColorHex = hex) } }(id)
        }

        internal fun archive(id: UUID) {
            act { groups.archive(it) }(id)
        }

        internal fun delete(
            id: UUID,
            keepLists: Boolean,
        ) {
            act { group -> groups.deleteGroup(group, listsIn(group), keepLists) }(id)
        }

        private suspend fun listsIn(group: ClearList): List<ClearList> = groups.listsIn(group, store.activeLists(scope).first())

        private suspend fun askToDelete(
            group: ClearList,
            message: String? = null,
        ) {
            val inside = listsIn(group)
            val text = message ?: GroupActionRules.deleteMessage(inside.any { it.isSharedRemotely })
            promptFlow.value = GroupPrompt.Delete(group.id, group.name, inside.size, text)
        }

        internal fun leave(id: UUID) {
            promptFlow.value = null
            viewModelScope.launch {
                val group = group(id) ?: return@launch
                try {
                    engine.leaveList(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: MembershipError) {
                    if (e.reason == MembershipError.Reason.SOLE_MEMBER) {
                        askToDelete(group, GroupActionRules.SOLE_OWNER_MESSAGE)
                    } else {
                        promptFlow.value = e.text(leaving = true)?.let { GroupPrompt.Failed(id, it) }
                    }
                } catch (e: Exception) {
                    promptFlow.value = GroupPrompt.Failed(id, SharedListError.describe(e))
                }
            }
        }

        /** An owner's leave reads the members first, so the prompt names who would take over. */
        private suspend fun askToLeave(group: ClearList) {
            val id = group.id
            if (group.shareRole != ShareRole.OWNER) {
                promptFlow.value = GroupPrompt.Leave(id, group.name, GroupActionRules.MEMBER_LEAVE_MESSAGE)
                return
            }
            try {
                engine.refreshMembers(id)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                promptFlow.value = GroupPrompt.Failed(id, GroupActionRules.CHECK_CONNECTION)
                return
            }
            val state = engine.membersState.value[id]
            val leave =
                if (engine.membershipAvailable.value == true && state != null) {
                    MembershipRules.leave(MembershipRules.Viewer.from(state, myUserId, false), state.successorId?.toString())
                } else {
                    MembershipRules.Leave.Hidden
                }
            if (leave == MembershipRules.Leave.DeletesList) return askToDelete(group, GroupActionRules.SOLE_OWNER_MESSAGE)
            promptFlow.value =
                when (leave) {
                    MembershipRules.Leave.Enabled -> {
                        val successor =
                            engine.members.value[id]
                                .orEmpty()
                                .firstOrNull { it.userId.equals(state?.successorId?.toString(), ignoreCase = true) }
                                ?.displayName
                        GroupPrompt.Leave(id, group.name, GroupActionRules.ownerLeaveMessage(successor ?: MembershipText.SOMEONE))
                    }
                    else ->
                        GroupPrompt.Failed(id, GroupActionRules.OWNER_CANT_LEAVE)
                }
        }

        /** Closes the prompt and does [change] to the group, if it is still here. */
        private fun act(change: suspend (ClearList) -> Unit): (UUID) -> Unit =
            { id ->
                promptFlow.value = null
                viewModelScope.launch { group(id)?.let { change(it) } }
            }

        private suspend fun group(id: UUID): ClearList? = store.activeLists(scope).first().firstOrNull { it.id == id && it.isGroup }

        /** New Group: a personal group; [onCreated] opens it or offers lists for it. */
        public fun create(
            draft: NewGroupState,
            onCreated: (UUID) -> Unit,
        ) {
            viewModelScope.launch {
                groups.createGroup(draft.name, draft.emoji, draft.accentColorHex)?.let { onCreated(it.id) }
            }
        }

        /** Add Lists, straight after New Group: the group is personal, so nothing can be refused. */
        public fun addLists(
            groupId: UUID,
            ids: Set<UUID>,
        ) {
            viewModelScope.launch {
                val all = store.activeLists(scope).first()
                val group = all.firstOrNull { it.id == groupId } ?: return@launch
                for (list in all.filter { it.id in ids }) groups.addList(group, list)
            }
        }

        private companion object {
            const val NAMED_LISTS = 3
        }
    }
