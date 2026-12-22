package com.mwbm.clearlist.feature.groups

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.GroupRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.featureslogic.GroupLogic
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.ListStats
import com.mwbm.clearlist.core.network.AuthClient
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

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
)

/** The Groups tab; [eligible] are the lists a new group can take. */
@Immutable
public data class GroupsHomeState(
    val groups: List<GroupsHomeRow> = emptyList(),
    val eligible: List<AddListChoice> = emptyList(),
    val loaded: Boolean = false,
)

/** V2's Groups tab (iOS `GroupsHomeView`, ViewsGroupsHomeView.swift): the account's groups, their lists and what is left. */
@HiltViewModel
public class GroupsHomeViewModel
    @Inject
    constructor(
        private val store: ListStore,
        auth: AuthClient,
        private val groups: GroupRepository,
        engine: SharedListSyncEngine,
    ) : ViewModel() {
        private val scope: String = auth.account.value.lease.scope

        public val state: StateFlow<GroupsHomeState> =
            combine(store.activeLists(scope), store.visibleItems(scope), engine.members) { all, items, members ->
                val inOrder = ListDetail.inHomeOrder(all)
                val rows =
                    GroupLogic.home(inOrder).sections.map { section ->
                        val group = section.group
                        GroupsHomeRow(
                            id = group.id,
                            name = group.name,
                            emoji = group.emoji,
                            listCount = section.lists.size,
                            left =
                                section.lists.sumOf {
                                    val stats = ListStats(items[it.key].orEmpty(), it.budget)
                                    maxOf(0, stats.countedCount - stats.checkedCount)
                                },
                            listNames = section.lists.take(NAMED_LISTS).map { it.name },
                            people =
                                if (group.isSharedRemotely) {
                                    maxOf(members[group.id].orEmpty().count { it.displayName != null }, 1)
                                } else {
                                    null
                                },
                        )
                    }
                val eligible =
                    GroupLogic.eligibleToAdd(inOrder, groupIsShared = false).map {
                        AddListChoice(it.id, it.name, it.emoji, it.listType, it.accentColorHex)
                    }
                GroupsHomeState(rows, eligible, loaded = true)
            }.stateIn(viewModelScope, SharingStarted.Eagerly, GroupsHomeState())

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
