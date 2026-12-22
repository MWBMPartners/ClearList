package com.mwbm.clearlist.feature.groups

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.ActivityEntry
import com.mwbm.clearlist.core.data.GroupRepository
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.featureslogic.GroupLogic
import com.mwbm.clearlist.core.featureslogic.SameItem
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListRules
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.RulesPreset
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.GroupError
import com.mwbm.clearlist.core.network.GroupText
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** What the group screen holds besides the stored lists: the line to say, and whether rules are being saved. */
internal data class GroupTransient(
    val saving: Boolean = false,
    val message: String? = null,
    val rulesError: Boolean = false,
)

/** The group screen's whole state (docs/groups/DESIGN.md §5.3 3). */
public data class GroupScreenState(
    val group: ClearList,
    val page: GroupPageState,
    val eligible: List<AddListChoice>,
    val people: List<GroupPerson>,
    val rules: ListRulesState,
    val message: String? = null,
)

/**
 * The group page's view model: the group and its lists from the store, the people from the engine's members state, and the
 * actions: add and remove lists, a new list in the group, the rules (owner only, D30) and sharing. A refusal from the server shows
 * as its words (`GroupError.text`); a failed call leaves what was shown.
 */
@HiltViewModel(assistedFactory = GroupViewModel.Factory::class)
public class GroupViewModel
    @AssistedInject
    constructor(
        @Assisted private val groupId: UUID,
        private val store: ListStore,
        auth: AuthClient,
        private val groups: GroupRepository,
        private val lists: ListRepository,
        private val engine: SharedListSyncEngine,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(groupId: UUID): GroupViewModel
        }

        private val scope: String = auth.account.value.lease.scope
        private val transient = MutableStateFlow(GroupTransient())

        public val state: StateFlow<GroupScreenState?> =
            combine(
                store.observeList(groupId, scope),
                combine(store.activeLists(scope), store.visibleItems(scope), ::Pair),
                engine.membersState,
                engine.members,
                transient,
            ) { group, (all, items), memberStates, members, extra ->
                if (group == null || !group.isGroup) return@combine null
                val inGroup = groups.listsIn(group, all)
                val admin = groups.canManage(group)
                val people =
                    (members[groupId].orEmpty()).map { row ->
                        val state = memberStates[groupId]
                        GroupPerson(
                            row.userId,
                            row.displayName ?: "",
                            row.role,
                            state?.member(row.userId)?.isAdmin == true,
                        )
                    }
                GroupScreenState(
                    group = group,
                    page =
                        GroupPageState(
                            group = group,
                            lists =
                                inGroup.map {
                                    // Not ticked and not crossed out, one thing once (iOS `countedCount - checkedCount`).
                                    val open = SameItem.across(items, listOf(it)) { item -> !item.isCrossedOut }.left
                                    GroupPageList(it.id, it.name, it.emoji, it.listType, it.accentColorHex, open)
                                },
                            memberNames = people.map { it.name },
                            isShared = group.isSharedRemotely,
                            canManage = admin,
                            rulesPresetName =
                                group.rules.preset.name
                                    .lowercase()
                                    .replaceFirstChar { it.uppercase() },
                        ),
                    eligible =
                        GroupLogic.eligibleToAdd(all, group.isSharedRemotely).filterNot { lists.isKept(it) }.map {
                            AddListChoice(it.id, it.name, it.emoji, it.listType, it.accentColorHex)
                        },
                    people = people,
                    rules =
                        ListRulesState(
                            name = group.name,
                            rules = group.rules,
                            canEdit = groups.canSetRules(group),
                            ownerName = people.firstOrNull { it.role == ShareRole.OWNER.raw }?.name,
                            saving = extra.saving,
                            error = extra.rulesError,
                        ),
                    message = extra.message,
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

        /** The group's feed, its root's activity as iOS reads it (ViewsGroupPage.swift `activityByList[group.id]`). */
        public val activity: StateFlow<List<ActivityEntry>> =
            engine.activity
                .map { it[groupId].orEmpty() }
                .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

        private var holdsChannel = false

        init {
            // The group's channel is open while its page is (docs/groups/DESIGN.md §5.2): a list added to the group, taken out of it
            // or a rule changed shows here at once. A group that is shared later opens it then.
            viewModelScope.launch {
                val group =
                    store
                        .observeList(groupId, scope)
                        .filterNotNull()
                        .first { it.isGroup && it.isSharedRemotely && it.shareRole != ShareRole.REVOKED }
                engine.subscribe(group)
                holdsChannel = true
                engine.refreshActivity(groupId)
            }
        }

        override fun onCleared() {
            if (holdsChannel) engine.unsubscribe(groupId)
            holdsChannel = false
        }

        /** Puts the chosen lists in the group; the first refusal's words are said, the rest still go. */
        public fun addLists(ids: Set<UUID>) {
            val group = state.value?.group ?: return
            viewModelScope.launch {
                for (id in ids) {
                    val list = visible(id) ?: continue
                    groups.addList(group, list)?.let { text -> say(text) }
                }
            }
        }

        /** Takes a list out of the group (§5.3 4). */
        public fun removeList(id: UUID) {
            viewModelScope.launch {
                val list = visible(id) ?: return@launch
                groups.removeList(list)?.let { say(it) }
            }
        }

        /** "New list in this group": a personal list that starts by following the group's rules. */
        public fun newListInGroup(name: String) {
            val group = state.value?.group ?: return
            viewModelScope.launch {
                val made = lists.createList(ClearList(name = name.trim().ifEmpty { return@launch }, listType = ListType.GENERAL))
                groups.addList(group, made)?.let { say(it) }
            }
        }

        /** The owner sets the rules ([rules]), or null resets a grouped list to follow its group. */
        public fun setRules(rules: ListRules?) {
            val group = state.value?.group ?: return
            viewModelScope.launch {
                transient.update { it.copy(saving = true, rulesError = false) }
                try {
                    groups.setRules(group, rules)
                    transient.update { it.copy(saving = false) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: GroupError) {
                    transient.update { it.copy(saving = false, rulesError = true, message = e.text()) }
                } catch (_: Exception) {
                    transient.update { it.copy(saving = false, rulesError = true, message = GroupText.OFFLINE) }
                }
            }
        }

        public fun setPreset(preset: RulesPreset) {
            preset.rules?.let(::setRules)
        }

        public fun dismissMessage() {
            transient.update { it.copy(message = null) }
        }

        /** The copy of list [id] this account sees (its own shared copy, else the personal list). */
        private suspend fun visible(id: UUID): ClearList? = store.copies(id).firstOrNull { it.isVisible(scope) }

        private fun say(text: String) {
            transient.update { it.copy(message = text) }
        }
    }
