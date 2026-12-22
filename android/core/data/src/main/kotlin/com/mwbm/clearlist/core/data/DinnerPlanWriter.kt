package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.LocalizedError
import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.DinnerDraft
import com.mwbm.clearlist.core.featureslogic.DinnerPlan
import com.mwbm.clearlist.core.featureslogic.EmojiMemory
import com.mwbm.clearlist.core.featureslogic.ItemRules
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.ProjectBudget
import com.mwbm.clearlist.core.featureslogic.ProjectEdits
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TypedAmount
import com.mwbm.clearlist.core.featureslogic.assigned
import com.mwbm.clearlist.core.featureslogic.assigneeKey
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ItemUnit
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.LocalProjectLink
import com.mwbm.clearlist.core.model.ProjectLayout
import com.mwbm.clearlist.core.model.ProjectRole
import com.mwbm.clearlist.core.model.ProjectType
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ProjectWire
import com.mwbm.clearlist.core.sync.fitServerBounds
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** Why a dinner party wasn't saved, in the words to show. */
public class DinnerSaveError(
    message: String,
) : Exception(message),
    LocalizedError

/**
 * Reads a dinner party into the review sheet and saves it (ClearList V2 G5; iOS ServicesDinnerPlanWriter.swift). Dishes and
 * preparation are the project's own items (🍽️ marks a dish), shopping is a linked list, the budget and date are the project's.
 *
 * Saved together or not at all: the one step that needs the server (linking a new shopping list to a shared project) goes
 * first, while there is nothing to take back but an empty list; everything else is one transaction. Nothing is removed here.
 * Words are OWNER REVIEW.
 */
public class DinnerPlanWriter(
    private val store: ListStore,
    private val engine: SharedListSyncEngine,
    private val auth: AuthClient,
    private val remembered: RememberedEmoji,
    private val clock: Clock,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** [ListRepository.editItem], for the price of a linked row. */
    private val price: suspend (ClearList, UUID, (ListItem) -> ListItem) -> Any? = { _, _, _ -> null },
    /** The last step inside the transaction: tests stand in a save that fails. */
    private val commit: suspend () -> Unit = {},
) {
    public class Saved(
        public val project: ClearList,
        /** What the person should know: what others see. */
        public val notice: String? = null,
    )

    private val links: ProjectLinkStore get() = engine.projectLinks

    private fun now(): Instant = clock.instant()

    private suspend fun items(list: ClearList): List<ListItem> =
        store
            .items(list.key)
            .distinctBy { it.id }
            .sortedBy { it.sortOrder }
            .filter { !it.isCrossedOut }

    private suspend fun stored(id: UUID): ClearList? = store.copies(id).firstOrNull { it.isVisible(auth.accountScope) }

    /** The project's shopping list: the first linked one this person can open and change. */
    public suspend fun shoppingList(project: ClearList): ClearList? {
        val kept =
            project.projectLinks
                .filter { it.role == ProjectRole.SHOPPING && it.kind == LocalProjectLink.Kind.LIST }
                .map { it.target }
        val shared =
            links.links.value[project.id]
                ?.links
                .orEmpty()
                .filter { it.role == ProjectRole.SHOPPING && it.state == ProjectWire.Link.State.OPEN }
                .mapNotNull { it.targetId }
        for (id in kept + shared) {
            val list = stored(id) ?: continue
            if (!list.isArchived && !list.isSharedViewer) return list
        }
        return null
    }

    // Reading

    /** What the sheet opens on: an empty dinner, or [project] as it is now. [currency] is the person's own. */
    public suspend fun draft(
        project: ClearList?,
        currency: String,
    ): DinnerDraft {
        if (project == null) return DinnerDraft(currency)
        val used = project.projectBudgetCurrency?.takeIf { project.projectBudgetMinor != null } ?: currency
        val at = project.eventDate?.atZone(zone())
        val day = at?.toLocalDate()
        val dishes = mutableListOf<DinnerDraft.Dish>()
        val jobs = mutableListOf<DinnerDraft.Job>()
        for (item in items(project)) {
            val id = item.id.toString().lowercase()
            if (item.emoji == DISH_EMOJI) {
                dishes += DinnerDraft.Dish(id, item.name, saved = true, who = item.assigneeKey)
                continue
            }
            var job = DinnerDraft.Job(id, item.name, saved = true, who = item.assigneeKey)
            val due = item.dueDate?.atZone(zone())
            if (due != null && day != null) {
                val before = ChronoUnit.DAYS.between(due.toLocalDate(), day)
                if (before in 0..DinnerPlan.MAX_DAYS_BEFORE) {
                    job = job.copy(daysBefore = before.toInt(), time = clockText(due.hour, due.minute))
                }
            }
            jobs += job
        }
        val shopping =
            shoppingList(project)?.let { list ->
                items(list).filter { !it.isChecked }.map {
                    DinnerDraft.Buy(
                        it.id.toString().lowercase(),
                        it.name,
                        saved = true,
                        priceMinor = it.costMinor.takeIf { _ -> it.currency == used },
                    )
                }
            }
        return DinnerDraft(
            currency = used,
            title = project.name,
            day = day?.toString(),
            time = at?.let { clockText(it.hour, it.minute) },
            budgetMinor = project.projectBudgetMinor,
            dishes = dishes,
            shopping = shopping.orEmpty(),
            jobs = jobs,
        )
    }

    private fun clockText(
        hour: Int,
        minute: Int,
    ): String = String.format(Locale.ROOT, "%02d:%02d", hour, minute)

    private fun instant(
        day: String,
        time: String,
        daysBefore: Int = 0,
    ): Instant? {
        val parts = time.split(':').mapNotNull { it.toIntOrNull() }
        if (parts.size != 2) return null
        val moved = runCatching { LocalDate.parse(day).minusDays(daysBefore.toLong()) }.getOrNull() ?: return null
        return TripTime.instant(moved.toString(), parts[0] * 60 + parts[1], zone())
    }

    // Saving

    /** [original] is what [draft] read when the sheet opened; [project] null makes a new dinner party. */
    public suspend fun save(
        draft: DinnerDraft,
        original: DinnerDraft,
        project: ClearList?,
        people: List<AssignablePerson>,
    ): Saved {
        if (DinnerPlan.problems(draft).isNotEmpty()) throw DinnerSaveError(NOTHING_SAVED)
        val changes = DinnerPlan.changes(original, draft)
        var current = project?.let { stored(it.id) ?: refuse(GONE) }
        var existing = current?.let { shoppingList(it) }
        check(changes, current, existing)

        var made: ClearList? = null
        var linked: UUID? = null
        val shared = current
        if (shared != null && links.isShared(shared) && changes.shopping.isNotEmpty() && existing == null) {
            val list = newShoppingList(draft)
            store.insertList(list)
            try {
                linked = links.add(list.id, ProjectRole.SHOPPING, shared.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                discard(list)
                val why = e.message?.takeIf { e is LocalizedError } ?: ProjectWire.message(ProjectWire.Refusal.Other(0))
                throw DinnerSaveError("$NOTHING_SAVED $why")
            }
            existing = list
            made = list
        }

        try {
            // The writes and the calls reporting them are one turn of the engine's, so no pull lands between them.
            val saved =
                engine.localEdit {
                    val written =
                        store.transaction {
                            // It may have changed while the server was asked.
                            current = current?.let { stored(it.id) ?: refuse(GONE) }
                            existing = existing?.let { stored(it.id) ?: refuse("You can't add to ${it.name}.") }
                            check(changes, current, existing)
                            apply(draft, changes, current, existing, people).also { commit() }
                        }
                    written.report()
                    written
                }
            for ((row, owner) in saved.linkedPrices) price(owner, row.id) { it.withPricesOf(row) }
            val notes =
                buildList {
                    if (links.isShared(saved.project)) {
                        add("Others on this project see these changes as they sync, and they can't be taken back from here.")
                        if (made != null) add("The new shopping list is only yours until you share it.")
                    }
                }
            return Saved(saved.project, notes.takeIf { it.isNotEmpty() }?.joinToString(" "))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            var message = (e as? DinnerSaveError)?.message ?: NOTHING_SAVED
            val list = made
            if (list != null && project != null) {
                val unlinked = linked?.let { runCatching { links.remove(it, project.id) }.isSuccess } == true
                if (unlinked) {
                    discard(list)
                } else {
                    message = "The dinner party wasn't saved. An empty shopping list, ${list.name}, stays linked to the project."
                }
            }
            throw DinnerSaveError(message)
        }
    }

    private suspend fun discard(list: ClearList) {
        // Its backup row, if the upload got that far.
        if (auth.isAuthenticated) runCatching { engine.backend.softDeleteList(list.id) }
        store.edit(list.key) { deleteList() }
    }

    private fun refuse(why: String): Nothing = throw DinnerSaveError("$NOTHING_SAVED $why")

    private fun mayAdd(list: ClearList): Boolean =
        !list.isSharedViewer && (!list.isSharedRemotely || ItemRules.canAdd(engine.itemActor(list), list.rules))

    private fun check(
        changes: DinnerPlan.Changes,
        project: ClearList?,
        list: ClearList?,
    ) {
        if (project != null) {
            if (project.isSharedViewer) refuse("You can only view this project.")
            val adds = changes.dishes.isNotEmpty() || changes.jobs.isNotEmpty()
            if (adds && !mayAdd(project)) refuse("This project's rules don't let you add to it.")
            val made = if (list == null && changes.shopping.isNotEmpty()) 1 else 0
            val added = changes.dishes.count { it.recipeId != null } + made
            if (project.projectLinks.size + added > ProjectLayout.MAX_LINKS) {
                refuse(ProjectWire.message(ProjectWire.Refusal.TooMany))
            }
        }
        if (list != null && changes.shopping.isNotEmpty() && !mayAdd(list)) refuse("You can't add to ${list.name}.")
    }

    private fun name(text: String): String = ServerBounds.text(text.trim(), ServerBounds.NAME_LENGTH)

    private suspend fun newShoppingList(draft: DinnerDraft): ClearList =
        ClearList(
            name = name("Shopping for ${draft.title.trim()}"),
            listType = ListType.GROCERY,
            backupAccountScope = backupScope(),
            createdAt = now(),
            updatedAt = now(),
        )

    private fun backupScope(): String = if (auth.isAuthenticated) auth.accountScope else ClearList.UNASSIGNED_SCOPE

    /** What [apply] wrote, and what the engine is told once it is saved. */
    private inner class Written(
        val project: ClearList,
        val added: List<Pair<ListItem, ClearList>>,
        val assigned: List<Pair<ListItem, ClearList>>,
        val changed: List<Pair<ListItem, ClearList>>,
        val lists: List<ClearList>,
        /** New prices of linked rows, for their items. */
        val linkedPrices: List<Pair<ListItem, ClearList>>,
    ) {
        fun report() {
            for ((item, list) in added) engine.itemAdded(item, list)
            for ((item, list) in assigned) engine.itemAssigned(item, list)
            for ((item, list) in changed) if (list.isSharedRemotely) engine.pushItem(item, list)
            for (list in lists) engine.listEdited(list)
        }
    }

    private suspend fun apply(
        draft: DinnerDraft,
        changes: DinnerPlan.Changes,
        project: ClearList?,
        existing: ClearList?,
        people: List<AssignablePerson>,
    ): Written {
        val date = draft.day?.let { instant(it, draft.time ?: "12:00") }
        val budget = draft.budgetMinor?.let { ProjectBudget(it, draft.currency) }
        val added = mutableListOf<Pair<ListItem, ClearList>>()
        val assigned = mutableListOf<Pair<ListItem, ClearList>>()
        val changed = mutableListOf<Pair<ListItem, ClearList>>()
        val touched = LinkedHashSet<UUID>()
        val now = now()

        var target =
            project
                ?: ProjectEdits.create(name(draft.title), ProjectType.DINNER_PARTY, date, budget, backupScope(), now)
        if (project != null && (changes.title || changes.date || changes.budget)) {
            target =
                target.copy(
                    name = if (changes.title) name(draft.title) else target.name,
                    eventDate = if (changes.date) date else target.eventDate,
                    projectBudgetMinor = if (changes.budget) budget?.minor else target.projectBudgetMinor,
                    projectBudgetCurrency = if (changes.budget) budget?.currency else target.projectBudgetCurrency,
                    updatedAt = now,
                )
            touched += target.id
        }
        var list = existing
        val newList = list == null && changes.shopping.isNotEmpty()
        if (newList) list = newShoppingList(draft)

        // Links kept on the device. A link to the person's own recipe stays here until the project page sends it.
        var kept = target.projectLinks
        for (dish in changes.dishes) {
            val recipe = dish.recipeId?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: continue
            if (kept.none { it.target == recipe }) {
                kept = kept + LocalProjectLink(role = ProjectRole.MENU, kind = LocalProjectLink.Kind.RECIPE, target = recipe)
            }
        }
        if (newList) {
            val id = checkNotNull(list).id
            kept = kept + LocalProjectLink(role = ProjectRole.SHOPPING, kind = LocalProjectLink.Kind.LIST, target = id)
        }
        if (kept != target.projectLinks) target = target.copy(projectLinks = kept, updatedAt = now)

        val held = project?.let { items(it) }.orEmpty()
        val bought = existing?.let { items(it) }.orEmpty()
        var order = ListDetail.nextSortOrder(project?.let { store.items(it.key) }.orEmpty())
        val tasks = mutableListOf<ListItem>()

        fun item(
            text: String,
            emoji: String,
            position: Int,
            quantity: Double = 1.0,
            unit: String = ItemUnit.EACH.raw,
            category: AisleCategory = AisleCategory.OTHER,
        ) = ListItem(
            name = name(text),
            emoji = emoji,
            quantity = quantity,
            unit = unit,
            category = category,
            sortOrder = position,
            createdAt = now,
        )

        fun give(
            who: String?,
            item: ListItem,
            list: ClearList,
        ): ListItem {
            val person = people.firstOrNull { it.id == who } ?: return item
            return item.assigned(person).also { assigned += it to list }
        }

        for (dish in changes.dishes) {
            val new = give(dish.who, item(dish.name, DISH_EMOJI, order++), target)
            tasks += new
        }
        for (job in changes.jobs) {
            val due = draft.day?.let { day -> job.time?.let { instant(day, it, job.daysBefore) } }
            tasks += give(job.who, item(job.name, JOB_EMOJI, order++).copy(dueDate = due), target)
        }

        val buys = mutableListOf<ListItem>()
        if (list != null) {
            val emoji = remembered.remembered()
            var position = ListDetail.nextSortOrder(existing?.let { store.items(it.key) }.orEmpty())
            for (line in changes.shopping) {
                val typed = TypedAmount.parse(line.name.trim())
                val words = typed?.name ?: line.name
                val (icon, category) = EmojiMemory.listItemStyle(words, emoji)
                buys +=
                    item(
                        words,
                        icon,
                        position++,
                        quantity = typed?.let { ServerBounds.quantity(it.quantity) } ?: 1.0,
                        unit = typed?.unit ?: ItemUnit.EACH.raw,
                        category = category,
                    ).copy(costMinor = line.priceMinor, currency = line.priceMinor?.let { draft.currency })
            }
        }

        val dishes = draft.dishes.mapTo(HashSet()) { it.id }
        val edited = mutableListOf<Pair<ListItem, ClearList>>()
        val linkedPrices = mutableListOf<Pair<ListItem, ClearList>>()
        for (edit in changes.edits) {
            val owner = if (draft.shopping.any { it.id == edit.id }) list else target
            val source = if (owner?.id == target.id) held else bought
            val found = source.firstOrNull { it.id.toString().lowercase() == edit.id }
            if (owner == null || found == null) throw DinnerSaveError(NOTHING_SAVED)
            var item: ListItem = found
            edit.name?.let { item = item.copy(name = name(it)) }
            if (edit.setsDue) {
                val due = edit.due?.let { due -> draft.day?.let { instant(it, due.time, due.daysBefore) } }
                item = item.copy(dueDate = due)
            }
            if (edit.setsPrice) {
                val priced = item.copy(costMinor = edit.priceMinor, currency = edit.priceMinor?.let { draft.currency })
                if (item.sameItemId != null && !owner.isSharedRemotely) linkedPrices += priced to owner else item = priced
            }
            // A renamed dish keeps its mark.
            if (edit.id in dishes) item = item.copy(emoji = DISH_EMOJI)
            if (edit.setsWho) {
                item = item.assigned(people.firstOrNull { it.id == edit.who })
                assigned += item to owner
            } else {
                changed += item to owner
            }
            edited += item to owner
            touched += owner.id
        }

        for (new in tasks) added += new to target
        list?.let { to -> for (new in buys) added += new to to }
        if (tasks.isNotEmpty()) {
            target = target.copy(updatedAt = now)
            touched += target.id
        }
        if (buys.isNotEmpty()) {
            list = list?.copy(updatedAt = now)
            list?.let { touched += it.id }
        }

        if (project == null) store.insertList(target)
        if (newList) store.insertList(checkNotNull(list))
        for (copy in listOfNotNull(target, list)) {
            val mine = (tasks.takeIf { copy.id == target.id } ?: buys) + edited.filter { it.second.id == copy.id }.map { it.first }
            val sent = copy.isSharedRemotely && !copy.isSharedViewer
            if (mine.isEmpty() && copy.id !in touched && !(copy.id == target.id && kept != project?.projectLinks)) continue
            store.edit(copy.key) {
                for (new in mine) saveItem(if (sent) new.fitServerBounds() else new)
                saveList(if (sent) copy.fitServerBounds() else copy)
            } ?: refuse(GONE)
        }
        return Written(
            target,
            added,
            assigned,
            changed,
            listOfNotNull(target.takeIf { it.id in touched }, list?.takeIf { it.id in touched }),
            linkedPrices,
        )
    }

    public companion object {
        public const val DISH_EMOJI: String = "🍽️"
        public const val JOB_EMOJI: String = "⏲️"
        private const val NOTHING_SAVED = "Nothing was saved."
        private const val GONE = "This project isn't there any more."
    }
}
