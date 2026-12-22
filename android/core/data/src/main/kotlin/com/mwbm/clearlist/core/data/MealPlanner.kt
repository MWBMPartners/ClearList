package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.common.ServerBounds
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.EmojiMemory
import com.mwbm.clearlist.core.featureslogic.ItemRules
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.MealQuantity
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.MealShoppingRecord
import com.mwbm.clearlist.core.featureslogic.PlannedMeal
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.RecipeMath
import com.mwbm.clearlist.core.featureslogic.assigned
import com.mwbm.clearlist.core.featureslogic.document
import com.mwbm.clearlist.core.featureslogic.meal
import com.mwbm.clearlist.core.featureslogic.mealShopping
import com.mwbm.clearlist.core.featureslogic.withMeal
import com.mwbm.clearlist.core.featureslogic.withMealShopping
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.LocalProjectLink
import com.mwbm.clearlist.core.model.ProjectRole
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.network.ProjectError
import com.mwbm.clearlist.core.network.ProjectWire
import com.mwbm.clearlist.core.network.RecipeWire
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/*
 * A week's plan (ClearList V2 A6): the plan is a project of type meal_plan, a planned meal is one of its items, and its
 * recipe is one of the project's links. Everything here is the list's ordinary editing, so it syncs, merges and works
 * offline as any item does. The shopping list is `MealShopping`'s proposal, applied only for what the person ticked. A port
 * of iOS `MealPlanner` and `MealShoppingList` (ServicesMealPlanner.swift). Words are OWNER REVIEW.
 */

/** Whether this person may add items to [list] (iOS `engine.canAdd(to:)`). */
public fun SharedListSyncEngine.canAddTo(list: ClearList): Boolean =
    !list.isSharedViewer && (!list.isSharedRemotely || ItemRules.canAdd(itemActor(list), list.rules))

public class MealPlanner(
    private val engine: SharedListSyncEngine,
    private val repository: ListRepository,
) {
    public data class Meal(
        public val item: ListItem,
        public val meal: PlannedMeal,
    )

    public sealed interface Source {
        /** A meal with no recipe: its name says it. */
        public data object None : Source

        public data class Mine(
            val recipe: Recipe,
        ) : Source

        /** Someone else's (or one not on this device yet), shared on this plan. */
        public data class Shared(
            val recipeId: UUID,
            val name: String,
        ) : Source

        /** The link is private to someone else, or gone. Which isn't said. */
        public data object Unavailable : Source
    }

    /** What this device knows of the server's links of one plan. */
    public data class Server(
        val links: ProjectWire.Links? = null,
        val recipes: List<RecipeWire.Linked> = emptyList(),
    )

    public fun canEdit(plan: ClearList): Boolean = engine.canAddTo(plan)

    /** Null when the plan is full, can't be edited, or the value is out of bounds. */
    public suspend fun add(
        plan: ClearList,
        meal: PlannedMeal,
        name: String,
        assignee: AssignablePerson? = null,
    ): ListItem? {
        val kept = ServerBounds.text(SwiftText.trimmed(name), ServerBounds.NAME_LENGTH)
        if (!canEdit(plan) || kept.isEmpty()) return null
        var item = ListItem(name = kept, emoji = "🍽️").withMeal(meal) ?: return null
        if (assignee != null) item = item.assigned(assignee)
        return repository.addItems(plan) { _, items -> listOf(item.copy(sortOrder = ListDetail.nextSortOrder(items))) }.firstOrNull()
    }

    public suspend fun change(
        plan: ClearList,
        itemId: UUID,
        meal: PlannedMeal,
        name: String? = null,
    ) {
        if (!canEdit(plan)) return
        repository.editItem(plan, itemId) { item ->
            val changed = item.withMeal(meal) ?: return@editItem item
            if (name.isNullOrEmpty()) changed else changed.copy(name = ServerBounds.text(name, ServerBounds.NAME_LENGTH))
        }
    }

    public suspend fun assign(
        plan: ClearList,
        itemId: UUID,
        person: AssignablePerson?,
    ) {
        if (canEdit(plan)) repository.assign(plan, itemId, person)
    }

    public suspend fun remove(
        plan: ClearList,
        itemId: UUID,
    ) {
        if (canEdit(plan)) repository.deleteItem(plan, itemId)
    }

    /** The same meal on other days, at the same time of day. */
    public suspend fun repeat(
        plan: ClearList,
        meal: Meal,
        days: List<String>,
    ) {
        for (day in days) add(plan, meal.meal.changed(date = day), meal.item.name)
    }

    /**
     * Plans a recipe of the person's own. [Planned.asks]: whether to ask what members may read (a shared plan where
     * nothing has been chosen yet; until they do, others see "Private recipe"). Throws [ProjectError],
     * [com.mwbm.clearlist.core.network.RecipeSharingError], or an [java.io.IOException] offline.
     */
    public suspend fun planRecipe(
        plan: ClearList,
        recipe: Recipe,
        date: String,
        slot: MealShopping.Slot,
        servings: Int?,
        assignee: AssignablePerson? = null,
    ): Planned {
        val link = engine.projectLinks.linkRecipe(recipe.id, plan.id)
        val listed =
            engine.projectLinks.recipes.linked.value[plan.id]
                ?.firstOrNull { it.linkId == link }
        // On the server: a shared plan whose link isn't the device's own.
        val onServer =
            engine.projectLinks.isShared(plan) &&
                (
                    listed != null ||
                        engine.projectLinks.links.value[plan.id]
                            ?.links
                            ?.any { it.id == link } == true
                )
        val private = onServer && (listed?.share ?: RecipeWire.Share.NONE) == RecipeWire.Share.NONE
        val meal = PlannedMeal(date, slot, servings, link.toString())
        val item =
            add(plan, meal, if (private) PRIVATE_NAME else recipe.name, assignee)
                ?: throw ProjectError(ProjectWire.Refusal.InvalidRequest)
        return Planned(item, link, private)
    }

    public data class Planned(
        val item: ListItem,
        val linkId: UUID,
        val asks: Boolean,
    )

    /**
     * Shares (or takes back) the recipe, and names the plan's meals of it to match: the recipe's title when members may read
     * it, "Private recipe" when not. A name the person wrote themselves stays.
     */
    public suspend fun share(
        plan: ClearList,
        meals: List<Meal>,
        share: RecipeWire.Share,
        recipeName: String,
        linkId: UUID,
    ) {
        engine.projectLinks.recipes.share(share, plan.id, linkId)
        val (from, to) = if (share == RecipeWire.Share.NONE) recipeName to PRIVATE_NAME else PRIVATE_NAME to recipeName
        for (meal in meals) {
            if (meal.meal.link == linkId.toString() && meal.item.name == from) {
                repository.editItem(plan, meal.item.id) { it.copy(name = to) }
            }
        }
    }

    /**
     * The meals' recipes, for `MealShopping`; the recipes' dietary notes by meal; the meals left out, since there's no recipe
     * to read.
     */
    public suspend fun recipesFor(meals: List<Pair<Meal, Source>>): Recipes {
        val found = mutableListOf<MealShopping.Meal>()
        val notes = HashMap<UUID, List<RecipeDocument.DietaryNote>>()
        val left = mutableListOf<Meal>()
        for ((meal, source) in meals) {
            val document =
                when (source) {
                    is Source.Mine -> source.recipe.document
                    is Source.Shared -> readShared(source.recipeId)
                    Source.None, Source.Unavailable -> null
                }
            if (document == null || document.ingredients.isEmpty()) {
                left += meal
                continue
            }
            found +=
                MealShopping.Meal(meal.item.id.toString(), meal.meal.date, meal.meal.slot, document, meal.meal.servings)
            notes[meal.item.id] = document.dietary
        }
        return Recipes(found, notes, left)
    }

    public data class Recipes(
        val meals: List<MealShopping.Meal>,
        val notes: Map<UUID, List<RecipeDocument.DietaryNote>>,
        val left: List<Meal>,
    )

    /** Someone else's recipe as they last saved it, held in memory only. Null when it can't be read. */
    public suspend fun readShared(recipeId: UUID): RecipeDocument? =
        try {
            engine.projectLinks.recipes
                .read(recipeId)
                .document
                ?.let(RecipeDocument::decode)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    public companion object {
        /** What others on a shared plan read for a meal whose recipe isn't shared with them. */
        public const val PRIVATE_NAME: String = "Private recipe"

        /** The planned meals, by day, then the order of the day, then the order they were added. */
        public fun meals(items: List<ListItem>): List<Meal> =
            ListDetail
                .uniqueById(items)
                .filter { !it.isCrossedOut }
                .mapNotNull { item -> item.meal?.let { Meal(item, it) } }
                .sortedWith(compareBy({ it.meal.date }, { it.meal.slot.ordinal }, { it.item.sortOrder }))

        public fun source(
            plan: ClearList,
            meal: PlannedMeal,
            server: Server,
            recipes: Map<UUID, Recipe>,
        ): Source {
            val text = meal.link ?: return Source.None
            val id = runCatching { UUID.fromString(text) }.getOrNull() ?: return Source.None
            val local = plan.projectLinks.firstOrNull { it.id == id && it.kind == LocalProjectLink.Kind.RECIPE }
            if (local != null) return recipes[local.target]?.let(Source::Mine) ?: Source.Unavailable
            val listed = server.recipes.firstOrNull { it.linkId == id }
            val link =
                server.links?.links?.firstOrNull { it.id == id && it.state == ProjectWire.Link.State.OPEN && it.kind == "recipe" }
            val target = listed?.recipeId ?: link?.targetId ?: return Source.Unavailable
            recipes[target]?.let { return Source.Mine(it) }
            return Source.Shared(target, listed?.name ?: link?.name ?: "Recipe")
        }

        /** What the plan shows for a meal: the recipe's own name to whoever can open it, else what the item says. */
        public fun title(
            meal: Meal,
            source: Source,
        ): String {
            if (meal.item.name != PRIVATE_NAME) return meal.item.name
            return when (source) {
                is Source.Mine -> source.recipe.name
                is Source.Shared -> source.name
                Source.None, Source.Unavailable -> meal.item.name
            }
        }

        /** The ids of the shopping lists this plan links to. */
        public fun shoppingListIds(
            plan: ClearList,
            server: Server,
        ): List<UUID> =
            (
                plan.projectLinks
                    .filter { it.role == ProjectRole.SHOPPING && it.kind == LocalProjectLink.Kind.LIST }
                    .map { it.target } +
                    server.links
                        ?.links
                        .orEmpty()
                        .filter { it.role == ProjectRole.SHOPPING && it.state == ProjectWire.Link.State.OPEN }
                        .mapNotNull { it.targetId }
            ).distinct()

        /** The plan's link to the list, if it has one: items it added before carry it. */
        public fun shoppingLink(
            plan: ClearList,
            server: Server,
            listId: UUID,
        ): UUID? =
            plan.projectLinks.firstOrNull { it.target == listId }?.id
                ?: server.links
                    ?.links
                    ?.firstOrNull { it.targetId == listId && it.role == ProjectRole.SHOPPING }
                    ?.id
    }
}

/**
 * `MealShopping` against a real list. A plan passes its link to the list, so what it adds can be told from the person's own
 * later; a single recipe added by hand passes none, and what it adds is simply theirs.
 */
public class MealShoppingList(
    private val engine: SharedListSyncEngine,
    private val repository: ListRepository,
    private val emoji: RememberedEmoji,
) {
    /** Does what the person ticked, and nothing else. */
    public suspend fun apply(
        entries: List<MealShopping.Entry>,
        list: ClearList,
        linkId: UUID?,
        recipeName: String? = null,
    ) {
        if (list.isSharedViewer) return
        val additions = entries.filter { it.kind == MealShopping.Kind.ADD }
        if (additions.isNotEmpty() && engine.canAddTo(list)) {
            val remembered = emoji.remembered()
            repository.addItems(list) { _, items ->
                var order = ListDetail.nextSortOrder(items)
                additions.map { entry ->
                    val given = MealQuantity.item(entry.amount, entry.unit, entry.pack)
                    val name = ServerBounds.text(entry.name, ServerBounds.NAME_LENGTH)
                    val (icon, category) = EmojiMemory.listItemStyle(name, remembered)
                    val item =
                        ListItem(
                            name = name,
                            emoji = icon,
                            quantity = given.quantity,
                            unit = given.unit,
                            category = category,
                            recipeSource = recipeName,
                            sortOrder = order++,
                        )
                    // The record holds the name the item was given.
                    record(entry, linkId)?.let { item.withMealShopping(it.changed(name = name)) } ?: item
                }
            }
        }
        for (entry in entries) {
            val itemId = entry.itemId?.let { runCatching { UUID.fromString(it) }.getOrNull() } ?: continue
            when (entry.kind) {
                MealShopping.Kind.CHANGE -> {
                    val given = MealQuantity.item(entry.amount, entry.unit, entry.pack)
                    repository.editItem(list, itemId) { item ->
                        val changed = item.copy(quantity = given.quantity, unit = given.unit)
                        record(entry, linkId)?.let { changed.withMealShopping(it.changed(name = item.name)) } ?: changed
                    }
                }

                MealShopping.Kind.REMOVE -> repository.deleteItem(list, itemId)

                MealShopping.Kind.ADD, MealShopping.Kind.ON_LIST, MealShopping.Kind.KEEP_EDITED -> Unit
            }
        }
    }

    private fun record(
        entry: MealShopping.Entry,
        linkId: UUID?,
    ): MealShoppingRecord? = linkId?.let { MealShoppingRecord(entry.key, entry.name, entry.amount, entry.unit, entry.pack, it.toString()) }

    public companion object {
        /** What could change on a list holding [items] for these meals. Null for more than [MealShopping.MAX_MEALS]. */
        public fun proposal(
            meals: List<MealShopping.Meal>,
            items: List<ListItem>,
            linkId: UUID?,
        ): MealShopping.Result? {
            val shown = mutableListOf<MealShopping.Item>()
            val added = mutableListOf<MealShopping.Added>()
            for (item in ListDetail.uniqueById(items)) {
                val id = item.id.toString()
                val record = item.mealShopping?.takeIf { it.link == linkId?.toString() }
                record?.let { added += it.added(id) }
                shown +=
                    MealQuantity.shopping(
                        id,
                        item.name,
                        item.quantity,
                        item.unit,
                        item.isChecked || item.isCrossedOut,
                        record,
                    )
            }
            return MealShopping.propose(meals, shown, added, RecipeMath.Convention.UK)
        }
    }
}
