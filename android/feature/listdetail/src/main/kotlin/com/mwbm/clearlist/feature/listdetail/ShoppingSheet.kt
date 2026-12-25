package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.KitchenSource
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.MealPlanner
import com.mwbm.clearlist.core.data.MealShoppingList
import com.mwbm.clearlist.core.data.PantryStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.canAddTo
import com.mwbm.clearlist.core.designsystem.component.PageButton
import com.mwbm.clearlist.core.designsystem.component.PageCard
import com.mwbm.clearlist.core.designsystem.component.PageField
import com.mwbm.clearlist.core.designsystem.component.PageNote
import com.mwbm.clearlist.core.designsystem.component.PageRow
import com.mwbm.clearlist.core.designsystem.component.PageSection
import com.mwbm.clearlist.core.designsystem.component.PageTag
import com.mwbm.clearlist.core.designsystem.component.PageTick
import com.mwbm.clearlist.core.designsystem.component.pageColors
import com.mwbm.clearlist.core.featureslogic.AtHome
import com.mwbm.clearlist.core.featureslogic.Kitchen
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.MealWeek
import com.mwbm.clearlist.core.featureslogic.Pantry
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.RecipeLineText
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ErrorText
import com.mwbm.clearlist.core.network.ProjectWire
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/** What the suggestion is for: a week of a plan, or one recipe. */
internal sealed interface ShoppingFor {
    data class Week(
        val planId: UUID,
        val days: List<String>,
    ) : ShoppingFor

    data class OneRecipe(
        val document: RecipeDocument,
        val name: String,
        val servings: Int?,
    ) : ShoppingFor
}

/** One line of the suggestion. [ticked] is null where there is nothing to choose. */
internal data class ShoppingRow(
    val entry: MealShopping.Entry,
    val ticked: Boolean?,
    /** The names of the meals that need it, on a plan. */
    val meals: List<String> = emptyList(),
    /** They likely have enough of it: it waits under Check First until they tap it. */
    val checkFirst: Boolean = false,
    /** What they noted at home about it, and what their habits say. */
    val noted: Pantry.Entry? = null,
    val thing: AtHome.Thing? = null,
    /** When it was last bought. */
    val hint: Kitchen.Hint? = null,
) {
    val key: String get() = "${entry.kind.id}|${entry.itemId.orEmpty()}|${entry.key}"
}

internal data class ShoppingUi(
    /** False while the meals' recipes are being read. */
    val loaded: Boolean = false,
    val planName: String? = null,
    val lists: List<ClearList> = emptyList(),
    /** Null: a new list, made only when the button is pressed. */
    val target: ClearList? = null,
    val rows: List<ShoppingRow> = emptyList(),
    val tooMany: Boolean = false,
    /** Meals with no recipe this person can open. */
    val leftOut: List<String> = emptyList(),
    /** Meals used as written. */
    val unscaled: List<String> = emptyList(),
    /** What the source or author said, as "name: note". */
    val dietary: List<String> = emptyList(),
    /** Recipes with no dietary information at all. */
    val unknown: List<String> = emptyList(),
    val working: Boolean = false,
    val failure: String? = null,
    val done: Boolean = false,
    /** Shopping for one recipe: its name goes on the items. A plan's shopping sends none. */
    val fromRecipe: Boolean = false,
    /** yyyy-MM-dd, for what was noted. */
    val today: String = "",
) {
    val chosen: Int get() = rows.count { it.ticked == true }
}

/**
 * What a week's meals, or one recipe, would change on a shopping list (iOS `ShoppingSheet`, ViewsShoppingSheet.swift). A
 * suggestion: nothing is written until the button is pressed, only ticked rows are done, the person's own items are left
 * as they are, and a removal starts unticked. What they likely have is apart, and is added only once they tap it.
 */
@HiltViewModel
public class ShoppingViewModel
    @Inject
    constructor(
        private val store: ListStore,
        private val repository: ListRepository,
        private val engine: SharedListSyncEngine,
        private val auth: AuthClient,
        emoji: RememberedEmoji,
        private val clock: Clock,
        private val kitchen: KitchenSource,
        prefs: PreferenceStore,
    ) : ViewModel() {
        private val scope: String = auth.account.value.lease.scope
        private val planner = MealPlanner(engine, repository)
        private val shopping = MealShoppingList(engine, repository, emoji)
        private val pantry = PantryStore(prefs, scope)

        /** What the meals need, read once when the sheet opens. */
        private data class Needs(
            val of: ShoppingFor,
            val meals: List<MealShopping.Meal>,
            val names: Map<String, String>,
            val dietary: Map<String, List<RecipeDocument.DietaryNote>>,
            val leftOut: List<String> = emptyList(),
            val home: AtHome.Page = AtHome.Page(),
            val hints: Map<String, Kitchen.Hint> = emptyMap(),
        )

        private data class Choice(
            val targetId: UUID? = null,
            /** Rows ticked differently from how they start. */
            val flipped: Set<String> = emptySet(),
            val working: Boolean = false,
            val failure: String? = null,
            val done: Boolean = false,
        )

        private val needs = MutableStateFlow<Needs?>(null)
        private val choice = MutableStateFlow(Choice())
        private var started = false

        internal val state: StateFlow<ShoppingUi> =
            combine(needs, choice, store.activeLists(scope), store.visibleItems(scope), engine.projectLinks.links) {
                needs,
                choice,
                lists,
                items,
                links,
                ->
                if (needs == null) return@combine ShoppingUi(failure = choice.failure)
                val plan = (needs.of as? ShoppingFor.Week)?.let { week -> lists.firstOrNull { it.id == week.planId } }
                val candidates = shoppingLists(lists, scope, engine)
                val target = candidates.firstOrNull { it.id == choice.targetId }
                val link = linkFor(plan, links[plan?.id], target)
                val proposal = MealShoppingList.proposal(needs.meals, target?.let { items[it.key] }.orEmpty(), link)
                val unknown = mutableListOf<String>()
                val dietary = mutableListOf<String>()
                for (meal in needs.meals) {
                    val name = needs.names[meal.id].orEmpty()
                    val stated = needs.dietary[meal.id].orEmpty()
                    if (stated.isEmpty()) {
                        if (name !in unknown) unknown += name
                    }
                    for (note in stated) {
                        val line = "$name: ${note.text}"
                        if (line !in dietary) dietary += line
                    }
                }
                val entries = proposal?.entries.orEmpty()
                val today = MealWeek.day(LocalDate.now(clock))
                val names = entries.map { it.name }
                val enough = AtHome.enough(names, needs.home, today)
                val noted = Pantry.have(names, needs.home.noted, today)
                val things = needs.home.enough.associateBy { it.id }
                ShoppingUi(
                    loaded = true,
                    planName = plan?.name,
                    lists = candidates,
                    target = target,
                    rows =
                        entries.map { entry ->
                            val key = Kitchen.key(entry.name)
                            row(
                                ShoppingRow(
                                    entry,
                                    null,
                                    checkFirst = entry.kind == MealShopping.Kind.ADD && key in enough,
                                    noted = noted[key],
                                    thing = things[key],
                                    hint = needs.hints[key],
                                ),
                                choice.flipped,
                                needs.takeIf { plan != null },
                            )
                        },
                    tooMany = proposal == null,
                    leftOut = needs.leftOut,
                    unscaled = proposal?.unscaled.orEmpty().mapNotNull { needs.names[it] },
                    dietary = dietary,
                    unknown = unknown,
                    working = choice.working,
                    failure = choice.failure,
                    done = choice.done,
                    fromRecipe = needs.of !is ShoppingFor.Week,
                    today = today,
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(RECIPE_SUBSCRIBED_MILLIS), ShoppingUi())

        private fun linkFor(
            plan: ClearList?,
            server: ProjectWire.Links?,
            target: ClearList?,
        ): UUID? {
            if (plan == null || target == null) return null
            return MealPlanner.shoppingLink(plan, MealPlanner.Server(server), target.id)
        }

        private fun row(
            row: ShoppingRow,
            flipped: Set<String>,
            names: Needs?,
        ): ShoppingRow {
            val entry = row.entry
            val meals =
                names
                    ?.let { needs ->
                        entry.meals
                            .mapNotNull { needs.names[it] }
                            .distinct()
                            .sorted()
                    }.orEmpty()
            val shown = row.copy(meals = meals)
            val kind = entry.kind
            if (kind == MealShopping.Kind.ON_LIST || kind == MealShopping.Kind.KEEP_EDITED) return shown
            // Taking away, adding back what someone removed, and buying what is likely at home wait to be asked for.
            val starts = kind != MealShopping.Kind.REMOVE && !entry.removedBefore && !row.checkFirst
            return shown.copy(ticked = starts != (row.key in flipped))
        }

        /** Reads the meals' recipes; the list a plan already shops on is chosen. */
        internal fun start(of: ShoppingFor) {
            if (started) return
            started = true
            viewModelScope.launch {
                val read =
                    when (of) {
                        is ShoppingFor.OneRecipe -> oneRecipe(of)
                        is ShoppingFor.Week -> readWeek(of) ?: return@launch
                    }
                val names = read.meals.flatMap { meal -> meal.document.ingredients.map { it.name } }
                needs.value = read.copy(home = kitchen.home(pantry.entries()), hints = kitchen.facts().atHome(names))
            }
        }

        private suspend fun oneRecipe(of: ShoppingFor.OneRecipe): Needs {
            val lists = shoppingLists(store.activeLists(scope).first(), scope, engine)
            choice.update { it.copy(targetId = lists.firstOrNull { list -> list.listType == ListType.GROCERY }?.id) }
            val meal =
                MealShopping.Meal(ONE, MealWeek.day(LocalDate.now(clock)), MealShopping.Slot.DINNER, of.document, of.servings)
            return Needs(of, listOf(meal), mapOf(ONE to of.name), mapOf(ONE to of.document.dietary))
        }

        private suspend fun readWeek(of: ShoppingFor.Week): Needs? {
            val plan = store.activeLists(scope).first().firstOrNull { it.id == of.planId } ?: return null
            engine.projectLinks.refresh(plan.id)
            engine.projectLinks.recipes.refresh(plan.id)
            val server =
                MealPlanner.Server(
                    engine.projectLinks.links.value[plan.id],
                    engine.projectLinks.recipes.linked.value[plan.id]
                        .orEmpty(),
                )
            val recipes = store.recipes(scope).first().associateBy { it.id }
            val items = store.visibleItems(scope).first()[plan.key].orEmpty()
            // Meals not yet eaten in the week shown.
            val week =
                MealPlanner
                    .meals(items)
                    .filter { it.meal.date in of.days && !it.item.isChecked }
                    .map { it to MealPlanner.source(plan, it.meal, server, recipes) }
            val titles = week.associate { (meal, source) -> meal.item.id to MealPlanner.title(meal, source) }
            val found = planner.recipesFor(week)
            val lists = shoppingLists(store.activeLists(scope).first(), scope, engine)
            val chosen = MealPlanner.shoppingListIds(plan, server).firstOrNull { id -> lists.any { it.id == id } }
            choice.update { it.copy(targetId = chosen) }
            return Needs(
                of,
                found.meals,
                titles.mapKeys { it.key.toString() },
                found.notes.mapKeys { it.key.toString() },
                found.left.mapNotNull { titles[it.item.id] },
            )
        }

        internal fun target(listId: UUID?) {
            choice.update { it.copy(targetId = listId, flipped = emptySet()) }
        }

        internal fun flip(key: String) {
            choice.update { it.copy(flipped = if (key in it.flipped) it.flipped - key else it.flipped + key) }
        }

        internal fun close() {
            started = false
            needs.value = null
            choice.value = Choice()
        }

        /** Does what was ticked, once. [newListName] names the list made when none was chosen. */
        internal fun apply(newListName: String) {
            val ui = state.value
            val needs = needs.value ?: return
            if (choice.value.working || ui.chosen == 0) return
            choice.update { it.copy(working = true, failure = null) }
            viewModelScope.launch {
                try {
                    val failure = write(ui, needs, newListName)
                    choice.update { it.copy(failure = failure, done = failure == null) }
                } finally {
                    choice.update { it.copy(working = false) }
                }
            }
        }

        /** The failure's words, or null when it was done. */
        private suspend fun write(
            ui: ShoppingUi,
            needs: Needs,
            newListName: String,
        ): String? {
            val lists = store.activeLists(scope).first()
            val chosen = ui.target?.let { shown -> shoppingLists(lists, scope, engine).firstOrNull { it.id == shown.id } }
            // The list that was shown can't be added to now: nothing is written anywhere else in its place.
            if (ui.target != null && chosen == null) return ProjectWire.message(ProjectWire.Refusal.ReadOnly)
            val plan = (needs.of as? ShoppingFor.Week)?.let { week -> lists.firstOrNull { it.id == week.planId } ?: return null }
            val list = chosen ?: repository.createList(newGroceryList(newListName))
            val linkId =
                if (plan == null) {
                    null
                } else {
                    try {
                        engine.projectLinks.linkShoppingList(list.id, plan.id)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (chosen == null) repository.deleteList(list)
                        return ErrorText.message(e)
                    }
                }
            // Only what was shown and ticked, and is still what would be done: nothing is added twice.
            val now = MealShoppingList.proposal(needs.meals, store.items(list.key), linkId)?.entries.orEmpty()
            val ticked =
                ui.rows
                    .filter { it.ticked == true }
                    .map { it.entry }
                    .filter { it in now }
            shopping.apply(ticked, list, linkId, (needs.of as? ShoppingFor.OneRecipe)?.name)
            return null
        }

        private companion object {
            const val ONE = "recipe"
        }
    }

/** The lists shopping can go on, in home order (iOS `ClearList.forShopping`). */
internal fun shoppingLists(
    lists: List<ClearList>,
    scope: String,
    engine: SharedListSyncEngine,
): List<ClearList> =
    ListDetail.inHomeOrder(
        lists.filter {
            it.isEverydayList &&
                !it.isGroup &&
                !it.isTemplate &&
                !it.isProject &&
                !it.isItinerary &&
                it.isVisible(scope) &&
                engine.canAddTo(it)
        },
    )

internal fun newGroceryList(name: String): ClearList =
    ClearList(name = name, emoji = "🛒", listType = ListType.GROCERY, accentColorHex = "#34C759")

/** "Shopping List" for a week of a plan. */
@Composable
internal fun PlanShoppingSheet(
    planId: UUID,
    days: List<String>,
    onDismiss: () -> Unit,
) {
    val viewModel = hiltViewModel<ShoppingViewModel>(key = "shopping/$planId")
    LaunchedEffect(Unit) { viewModel.start(ShoppingFor.Week(planId, days)) }
    ShoppingSheet(viewModel, stringResource(R.string.shop_title), onDismiss)
}

/** "Add to Grocery List" from a recipe. */
@Composable
internal fun RecipeShoppingSheet(
    recipeId: UUID,
    document: RecipeDocument,
    name: String,
    servings: Int?,
    onDismiss: () -> Unit,
) {
    val viewModel = hiltViewModel<ShoppingViewModel>(key = "shopping/recipe/$recipeId")
    LaunchedEffect(Unit) { viewModel.start(ShoppingFor.OneRecipe(document, name, servings)) }
    ShoppingSheet(viewModel, stringResource(R.string.recipe_add_ingredients), onDismiss)
}

@Composable
private fun ShoppingSheet(
    viewModel: ShoppingViewModel,
    title: String,
    onDismiss: () -> Unit,
) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val close = {
        viewModel.close()
        onDismiss()
    }
    LaunchedEffect(ui.done) { if (ui.done) close() }
    val newName = newListName(ui)
    RecipePageSheet(
        title,
        "shopping-cancel",
        close,
        "shopping-sheet",
        foot = { ShoppingButton(ui, newName) { viewModel.apply(newName) } },
    ) {
        ShoppingContent(ui, newName, viewModel::target, viewModel::flip)
    }
}

/** What the list made for this would be called. */
@Composable
private fun newListName(ui: ShoppingUi): String =
    ui.planName?.let { stringResource(R.string.shop_plan_list_name, it) } ?: stringResource(R.string.shop_default_name)

/** "Add 3 to Groceries". */
@Composable
internal fun ShoppingButton(
    ui: ShoppingUi,
    newListName: String,
    onApply: () -> Unit,
) {
    val count = ui.chosen
    val name = ui.target?.name ?: newListName
    val onlyAdds = ui.rows.all { it.ticked != true || it.entry.kind == MealShopping.Kind.ADD }
    val text =
        when {
            count == 0 -> stringResource(R.string.shop_add_to, name)
            onlyAdds -> stringResource(R.string.shop_add_count, count, name)
            else -> stringResource(R.string.shop_update_count, name, count)
        }
    PageButton(text, onApply, Modifier.testTag("shopping-apply"), primary = true, enabled = count > 0 && !ui.working)
}

/** What a shared list's other people will see; nothing for a list of one's own. */
internal fun sharedNotice(ui: ShoppingUi): Int? =
    when {
        ui.target?.isSharedRemotely != true -> null
        ui.fromRecipe -> R.string.shop_others_see_recipe
        else -> R.string.shop_others_see
    }

@Composable
internal fun ShoppingContent(
    ui: ShoppingUi,
    newListName: String,
    onTarget: (UUID?) -> Unit,
    onFlip: (String) -> Unit,
) {
    ui.failure?.let {
        PageNote(stringResource(R.string.shop_nothing_added, it), Modifier.testTag("shopping-failure"), warning = true)
    }
    val label = stringResource(R.string.shop_list)
    PageCard {
        PageField(label) {
            RecipePicker(
                label,
                ui.target?.id,
                listOf<Pair<UUID?, String>>(null to stringResource(R.string.shop_new, newListName)) + ui.lists.map { it.id to it.name },
                onTarget,
                "shopping-list",
            )
        }
    }
    sharedNotice(ui)?.let { PageNote(stringResource(it), Modifier.testTag("shopping-shared")) }
    when {
        !ui.loaded -> {
            val working = stringResource(R.string.shop_working)
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(
                    Modifier.semantics { contentDescription = working },
                    color = pageColors().accent,
                )
            }
        }
        ui.tooMany -> PageNote(stringResource(R.string.shop_too_many))
        else -> {
            fun of(kind: MealShopping.Kind) = ui.rows.filter { it.entry.kind == kind }
            val (checkFirst, toBuy) = of(MealShopping.Kind.ADD).partition { it.checkFirst }
            ShoppingSection(R.string.shop_to_buy, toBuy, ui.today, onFlip)
            ShoppingSection(R.string.shop_check_first, checkFirst, ui.today, onFlip, R.string.shop_check_first_note)
            ShoppingSection(R.string.shop_change, of(MealShopping.Kind.CHANGE), ui.today, onFlip)
            ShoppingSection(R.string.shop_no_longer, of(MealShopping.Kind.REMOVE), ui.today, onFlip)
            ShoppingSection(R.string.shop_already, of(MealShopping.Kind.ON_LIST), ui.today, onFlip)
            ShoppingSection(R.string.shop_yours, of(MealShopping.Kind.KEEP_EDITED), ui.today, onFlip)
            ShoppingNotes(ui)
        }
    }
}

@Composable
private fun ShoppingSection(
    title: Int,
    rows: List<ShoppingRow>,
    today: String,
    onFlip: (String) -> Unit,
    note: Int? = null,
) {
    if (rows.isEmpty()) return
    PageSection(stringResource(title), note = note?.let { stringResource(it) }) {
        for (row in rows) ShoppingLine(row, today, onFlip)
    }
}

@Composable
private fun ShoppingLine(
    row: ShoppingRow,
    today: String,
    onFlip: (String) -> Unit,
) {
    val entry = row.entry
    val named = entry.kind == MealShopping.Kind.ADD || entry.kind == MealShopping.Kind.ON_LIST
    val needed = if (named) RecipeLineText.amount(entry.amount, entry.unit, entry.pack) else null
    val ticked = row.ticked
    // By words as well as grey: "Add" says a tap is needed.
    val waits = row.checkFirst && ticked == false
    val tap = if (ticked == null) Modifier else Modifier.toggleable(ticked, role = Role.Checkbox) { onFlip(row.key) }
    PageRow(
        listOfNotNull(needed, entry.name).joinToString(" "),
        tap.semantics(mergeDescendants = true) {}.testTag("shopping-row-${entry.name}"),
        detail = shoppingDetail(row, today).ifEmpty { null },
        quiet = waits,
        leading = ticked?.let { on -> { PageTick(on) } },
        trailing = if (waits) ({ PageTag(stringResource(R.string.pantry_buy)) }) else null,
    )
}

/** "200 g → 400 g · for Soup". */
@Composable
private fun shoppingDetail(
    row: ShoppingRow,
    today: String,
): String {
    val entry = row.entry
    val parts = mutableListOf<String>()
    val needed = RecipeLineText.amount(entry.amount, entry.unit, entry.pack)
    val was = RecipeLineText.amount(entry.was, entry.wasUnit)
    when (entry.kind) {
        MealShopping.Kind.ADD, MealShopping.Kind.ON_LIST -> Unit // Said with the name.
        MealShopping.Kind.CHANGE -> {
            val none = stringResource(R.string.shop_no_amount)
            parts += "${was ?: none} → ${needed ?: none}"
        }
        MealShopping.Kind.KEEP_EDITED ->
            parts += stringResource(R.string.shop_needs, needed ?: stringResource(R.string.shop_some))
        MealShopping.Kind.REMOVE -> parts += stringResource(R.string.shop_no_meal)
    }
    if (entry.optional) parts += stringResource(R.string.shop_optional)
    if (entry.approximate) parts += stringResource(R.string.shop_assumed)
    if (entry.removedBefore) parts += stringResource(R.string.shop_removed_before)
    // What they noted themselves says more than what was once bought.
    val noted = row.noted
    val thing = row.thing
    val hint = row.hint
    val changes = entry.kind == MealShopping.Kind.ADD || entry.kind == MealShopping.Kind.CHANGE
    when {
        row.checkFirst && noted != null -> parts += pantryDetail(noted, today)
        row.checkFirst && thing != null -> parts += thingText(thing)
        changes && noted != null -> parts += pantryMayHave(noted, today)
        entry.kind == MealShopping.Kind.ADD && hint != null -> {
            val words = if (hint.kind == Kitchen.Hint.Kind.RECENT) R.string.kitchen_bought else R.string.kitchen_staple
            parts += stringResource(words, Kitchen.ago(hint.days))
        }
    }
    if (row.meals.isNotEmpty()) parts += stringResource(R.string.shop_for, row.meals.joinToString(", "))
    return parts.joinToString(" · ")
}

/** What the lines don't say: meals left out, amounts used as written, and what's known about diet. */
@Composable
private fun ShoppingNotes(ui: ShoppingUi) {
    val notes = mutableListOf<String>()
    if (ui.leftOut.isNotEmpty()) notes += stringResource(R.string.shop_left_out, ui.leftOut.joinToString(", "))
    if (ui.unscaled.isNotEmpty()) notes += stringResource(R.string.shop_unscaled, ui.unscaled.joinToString(", "))
    notes += ui.dietary
    if (ui.unknown.isNotEmpty()) notes += stringResource(R.string.shop_unknown, ui.unknown.joinToString(", "))
    if (notes.isEmpty()) return
    Column(Modifier.testTag("shopping-notes"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (note in notes) PageNote(note)
    }
}
