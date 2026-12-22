package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.Ids
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListOpenAction
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PurchaseHistoryRecorder
import com.mwbm.clearlist.core.data.PurchaseHistoryStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.BillSnapshot
import com.mwbm.clearlist.core.featureslogic.ItemRules
import com.mwbm.clearlist.core.featureslogic.ListAdd
import com.mwbm.clearlist.core.featureslogic.ListAssignments
import com.mwbm.clearlist.core.featureslogic.ListMember
import com.mwbm.clearlist.core.featureslogic.ProjectEdits
import com.mwbm.clearlist.core.featureslogic.ProjectFacts
import com.mwbm.clearlist.core.featureslogic.ProjectSummary
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.LocalProjectLink
import com.mwbm.clearlist.core.model.ProjectRole
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ProjectWire
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.Clock
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** A link as the page shows it. [name] is null for a private link: nothing else is shown (iOS `ProjectPage.LinkRow`). */
@Immutable
internal data class ProjectLinkRow(
    val id: UUID,
    val role: ProjectRole,
    val name: String?,
    val emoji: String,
    val kind: Kind = Kind.NONE,
    /** A link kept on this device while the project is shared. */
    val isDeviceOnly: Boolean = false,
    /** The list a tap opens; null when there is nothing this person can open. */
    val listId: UUID? = null,
    /** The person's own recipe a tap opens, with V2's library. */
    val recipeId: UUID? = null,
    /** The page words these itself: the target is gone, or the server sent no name. */
    val missing: Missing = Missing.NONE,
) {
    enum class Kind { NONE, LIST, TRIP, RECIPE }

    enum class Missing { NONE, DELETED, UNNAMED }
}

/** Everything a project's page draws. */
@Immutable
internal data class ProjectUi(
    val list: ClearList,
    val tasks: List<ListItem>,
    val people: List<AssignablePerson>,
    val summary: ProjectSummary,
    val links: List<ProjectLinkRow>,
    /** The type's suggested tasks not on the project, when they may be offered. */
    val suggestions: List<String>,
    val canEdit: Boolean,
    val canAdd: Boolean,
    val canEditLinks: Boolean,
    val linksUnavailable: Boolean,
    val rules: ItemRulesUi,
)

/** What this list opens on with the V2 shell on. */
@Immutable
internal data class ProjectState(
    /** False until the lists have been read once. */
    val loaded: Boolean = false,
    /** The project's page, when this list is a project. */
    val page: ProjectUi? = null,
    /** An older app turned it into something else, and it may be offered back. */
    val offersRestore: Boolean = false,
)

/**
 * A project's page (iOS `ProjectPage` and `ProjectRestoreBanner`, ViewsProjectPage.swift): the list's own tasks, what
 * [ProjectSummary] says about them, and the links.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel(assistedFactory = ProjectViewModel.Factory::class)
public class ProjectViewModel
    @AssistedInject
    constructor(
        @Assisted private val listId: UUID,
        private val store: ListStore,
        private val repository: ListRepository,
        private val engine: SharedListSyncEngine,
        private val auth: AuthClient,
        private val settings: AppSettings,
        private val rememberedEmoji: RememberedEmoji,
        private val purchases: PurchaseHistoryStore,
        private val recorder: PurchaseHistoryRecorder,
        private val billsSource: ListBillsSource,
        private val clock: Clock,
        private val deviceZone: DeviceZone,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(listId: UUID): ProjectViewModel
        }

        private val scope: String = auth.account.value.lease.scope
        private val links = engine.projectLinks
        private val failure = MutableStateFlow<String?>(null)

        /** Why the last thing didn't go through. */
        public val error: StateFlow<String?> = failure.asStateFlow()

        /** A widget asked for something only the list does (add, shop, review): it opens as a list. */
        public val opensAsList: Boolean = ListOpenAction.forList(settings[AppSetting.OPEN_LIST_ACTION], listId) != null

        private val lists: Flow<List<ClearList>> = store.activeLists(scope)

        private fun project(all: List<ClearList>): ClearList? = all.firstOrNull { it.id == listId }

        /** The lists the project links: the server's open ones and the device's. */
        private val targets: Flow<List<UUID>> =
            combine(lists.map(::project), links.links) { project, shared ->
                if (project == null || !project.isProject) return@combine emptyList()
                val server = if (links.isShared(project)) shared[listId]?.links.orEmpty().filter { it.kind != "recipe" } else emptyList()
                server.mapNotNull { it.targetId } +
                    project.projectLinks.filter { it.kind == LocalProjectLink.Kind.LIST }.map { it.target }
            }.distinctUntilChanged()

        private data class Linked(
            val lists: List<Pair<ClearList, List<ListItem>>> = emptyList(),
            val bills: Map<UUID, List<BillSnapshot>> = emptyMap(),
        )

        /** The linked lists with their stops, and the bills of those and of the project. */
        private val linked: Flow<Linked> =
            targets
                .flatMapLatest { ids ->
                    if (ids.isEmpty()) {
                        flowOf(emptyList<Pair<ClearList, List<ListItem>>>())
                    } else {
                        combine(
                            ids.map { id ->
                                combine(store.observeTree(id, scope), store.observeTreeItems(id, scope)) { tree, items ->
                                    val top = tree.firstOrNull { it.id == id } ?: return@combine emptyList()
                                    (listOf(top) + TripTree.descendants(id, tree)).map { it to items[it.id].orEmpty() }
                                }
                            },
                        ) { trees -> trees.toList().flatten() }
                    }
                }.flatMapLatest { found ->
                    val all = found.map { it.first.id to it.first.isSharedRemotely }
                    lists.map(::project).map { it?.isSharedRemotely == true }.distinctUntilChanged().flatMapLatest { shared ->
                        val wanted = (listOf(listId to shared) + all).distinct()
                        billsSource.open(wanted.filter { it.second }.map { it.first })
                        combine(wanted.map { (id, isShared) -> billsSource.bills(id, isShared).map { id to it } }) { bills ->
                            Linked(found, bills.toMap())
                        }
                    }
                }

        private data class People(
            val household: List<HouseholdMember>,
            val members: List<ListMember>,
        )

        private val people: Flow<People> =
            combine(store.householdMembers(), engine.members) { household, members ->
                People(household, members[listId].orEmpty().map { ListMember(it.userId, it.role, it.displayName) })
            }

        private data class Stored(
            val suggestionsHidden: String,
            val restoreDismissed: String,
        )

        private val stored: Flow<Stored> =
            combine(
                settings.flow(AppSetting.V2_PROJECT_SUGGESTIONS_HIDDEN),
                settings.flow(AppSetting.V2_PROJECT_RESTORE_DISMISSED),
                ::Stored,
            )

        private data class Links(
            val server: Map<UUID, ProjectWire.Links>,
            val unavailable: Boolean,
            val recipes: List<Recipe>,
        )

        private val linkState: Flow<Links> = combine(links.links, links.isUnavailable, store.recipes(scope), ::Links)

        private data class Read(
            val lists: List<ClearList>,
            val items: List<ListItem>,
            val every: Map<ListKey, List<ListItem>>,
        )

        private val read: Flow<Read> =
            combine(lists, store.visibleItems(scope)) { all, items -> Read(all, project(all)?.let { items[it.key] }.orEmpty(), items) }

        internal val state: StateFlow<ProjectState> =
            combine(read, linked, people, linkState, stored) { read, linked, people, linkState, stored ->
                val list = project(read.lists) ?: return@combine ProjectState(loaded = true)
                if (!list.isProject) {
                    val offers = ProjectEdits.canRestore(list, read.lists) && Ids.wire(list.id) !in stored.restoreDismissed
                    return@combine ProjectState(loaded = true, offersRestore = offers)
                }
                ProjectState(loaded = true, page = page(list, read, linked, people, linkState, stored))
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(SUBSCRIBED_MILLIS), ProjectState())

        private fun page(
            list: ClearList,
            read: Read,
            linked: Linked,
            people: People,
            linkState: Links,
            stored: Stored,
        ): ProjectUi {
            val tasks = read.items.distinctBy { it.id }.sortedWith(compareBy({ it.sortOrder }, { it.createdAt }))
            val me = auth.currentUserId?.lowercase()
            val assignable =
                ListAssignments.people(
                    list,
                    tasks,
                    people.members.takeIf { list.isSharedRemotely }.orEmpty(),
                    people.household,
                    me,
                    engine.myName,
                )
            val shared = links.isShared(list)
            val server = if (shared) linkState.server[list.id] else null
            val rows = linkRows(list, shared, server, read.lists, linkState.recipes)
            val now = clock.instant()
            val zone = deviceZone.current()
            val tomorrow =
                now
                    .atZone(zone)
                    .toLocalDate()
                    .plusDays(1)
                    .atStartOfDay(zone)
                    .toInstant()
            val costed = listOf(list to tasks) + linked.lists
            val summary =
                ProjectSummary.make(
                    me = me,
                    now = now.epochSecond,
                    startOfTomorrow = tomorrow.epochSecond,
                    tasks = ProjectFacts.tasks(tasks, assignable, me),
                    costs =
                        ProjectFacts.costs(costed.distinctBy { it.first.id }, read.every) { linked.bills[it.id].orEmpty() },
                    budget = ProjectEdits.budget(list),
                    linkStates = server?.links.orEmpty().map { it.state.raw },
                )
            val canEdit = !list.isSharedViewer
            val rules = ItemRulesUi(list.rules, engine.itemActor(list), enforced = list.isSharedRemotely)
            val canAdd = canEdit && (!list.isSharedRemotely || ItemRules.canAdd(rules.actor, rules.rules))
            val had = tasks.mapTo(HashSet()) { it.name.lowercase() }
            val offered = canAdd && Ids.wire(list.id) !in stored.suggestionsHidden
            return ProjectUi(
                list = list,
                tasks = tasks,
                people = assignable,
                summary = summary,
                links = rows,
                suggestions = if (offered) list.projectKind.suggestedTasks.filter { it.lowercase() !in had } else emptyList(),
                canEdit = canEdit,
                canAdd = canAdd,
                canEditLinks = canEdit && (!shared || (!linkState.unavailable && server?.canEdit != false)),
                linksUnavailable = shared && linkState.unavailable,
                rules = rules,
            )
        }

        private fun linkRows(
            project: ClearList,
            shared: Boolean,
            server: ProjectWire.Links?,
            lists: List<ClearList>,
            recipes: List<Recipe>,
        ): List<ProjectLinkRow> {
            fun deleted(
                id: UUID,
                role: ProjectRole,
            ) = ProjectLinkRow(id, role, "", "🗑️", missing = ProjectLinkRow.Missing.DELETED)

            fun kind(list: ClearList) = if (list.isItinerary) ProjectLinkRow.Kind.TRIP else ProjectLinkRow.Kind.LIST
            val remote =
                server?.links.orEmpty().map { link ->
                    when (link.state) {
                        ProjectWire.Link.State.PRIVATE -> ProjectLinkRow(link.id, link.role, null, "🔒")
                        ProjectWire.Link.State.GONE -> deleted(link.id, link.role)
                        ProjectWire.Link.State.OPEN ->
                            ProjectLinkRow(
                                link.id,
                                link.role,
                                link.name.orEmpty(),
                                link.emoji ?: "🔗",
                                when (link.kind) {
                                    "trip" -> ProjectLinkRow.Kind.TRIP
                                    "recipe" -> ProjectLinkRow.Kind.RECIPE
                                    "list" -> ProjectLinkRow.Kind.LIST
                                    else -> ProjectLinkRow.Kind.NONE
                                },
                                listId = link.targetId?.takeIf { id -> link.kind != "recipe" && lists.any { it.id == id } },
                                recipeId = link.targetId?.takeIf { id -> link.kind == "recipe" && recipes.any { it.id == id } },
                                missing = if (link.name == null) ProjectLinkRow.Missing.UNNAMED else ProjectLinkRow.Missing.NONE,
                            )
                    }
                }
            val local =
                project.projectLinks.map { link ->
                    when (link.kind) {
                        LocalProjectLink.Kind.LIST ->
                            lists.firstOrNull { it.id == link.target }?.let {
                                ProjectLinkRow(link.id, link.role, it.name, it.emoji, kind(it), shared, it.id)
                            }
                        LocalProjectLink.Kind.RECIPE ->
                            recipes.firstOrNull { it.id == link.target }?.let { recipe ->
                                ProjectLinkRow(
                                    link.id,
                                    link.role,
                                    recipe.name,
                                    "📖",
                                    ProjectLinkRow.Kind.RECIPE,
                                    shared,
                                    recipeId = recipe.id,
                                )
                            }
                    } ?: deleted(link.id, link.role)
                }
            return remote + local
        }

        private var subscribed = false

        /** The page appeared: the links kept on the device go up, the server's are read, and the project's channel opens. */
        public fun shown() {
            viewModelScope.launch {
                val project = current() ?: return@launch
                if (project.isSharedRemotely && project.shareRole != ShareRole.REVOKED && !subscribed) {
                    subscribed = true
                    engine.subscribe(project)
                }
                if (!links.isShared(project)) return@launch
                quietly { links.uploadPending(listId) }
                links.refresh(listId)
            }
        }

        public fun hidden() {
            if (subscribed) engine.unsubscribe(listId)
            subscribed = false
        }

        private val writable: ClearList? get() =
            state.value.page
                ?.takeIf { it.canEdit }
                ?.list

        public fun toggle(itemId: UUID) {
            val list = writable ?: return
            viewModelScope.launch {
                val item = repository.toggle(list, itemId) ?: return@launch
                if (ListAdd.recordsPurchases(list)) recorder.toggled(list, item)
            }
        }

        public fun assign(
            itemId: UUID,
            person: AssignablePerson?,
        ) {
            val list = writable ?: return
            viewModelScope.launch { repository.assign(list, itemId, person) }
        }

        /** "Someone Else": the person of that name, or a new household member, and the task is theirs. */
        public fun assignToSomeoneElse(
            itemId: UUID,
            name: String,
        ) {
            val page = state.value.page?.takeIf { it.canEdit } ?: return
            val added = ListAssignments.addPerson(name, page.people) ?: return
            viewModelScope.launch {
                added.newMember?.let { store.saveHouseholdMember(it.copy(createdAt = clock.instant())) }
                repository.assign(page.list, itemId, added.person)
            }
        }

        /** Adds a task. A suggested one takes no remembered amount. */
        public fun add(
            name: String,
            suggested: Boolean = false,
        ): Boolean {
            val page = state.value.page?.takeIf { it.canAdd } ?: return false
            if (name.isBlank()) return false
            viewModelScope.launch {
                val emoji = rememberedEmoji.remembered()
                val history = purchases.records(name)
                val smart = !suggested && settings[AppSetting.SMART_SUGGESTIONS]
                repository.addItems(page.list) { current, stored ->
                    listOfNotNull(ListAdd.newItem(name, current, stored, emoji, history, smart, null, null, null, clock.instant()))
                }
            }
            return true
        }

        public fun hideSuggestions() {
            remember(AppSetting.V2_PROJECT_SUGGESTIONS_HIDDEN)
        }

        public fun restore() {
            viewModelScope.launch { repository.editList(current() ?: return@launch) { ProjectEdits.restore(it, clock.instant()) } }
        }

        public fun notNow() {
            remember(AppSetting.V2_PROJECT_RESTORE_DISMISSED)
        }

        private suspend fun current(): ClearList? = lists.map(::project).first()

        private fun remember(setting: AppSetting<String>) {
            viewModelScope.launch { settings.set(setting, settings[setting] + Ids.wire(listId) + " ") }
        }

        public fun removeLink(linkId: UUID) {
            failure.value = null
            viewModelScope.launch {
                try {
                    links.remove(linkId, listId)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure.value = e.localizedMessage
                }
            }
        }

        private suspend fun quietly(work: suspend () -> Unit) {
            try {
                work()
            } catch (_: IOException) {
                // Offline: the next opening tries again.
            }
        }

        private companion object {
            const val SUBSCRIBED_MILLIS = 5_000L
        }
    }
