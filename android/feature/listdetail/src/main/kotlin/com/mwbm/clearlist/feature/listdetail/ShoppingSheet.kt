package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.MealPlanner
import com.mwbm.clearlist.core.data.MealShoppingList
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.canAddTo
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.appText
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
) {
    val chosen: Int get() = rows.count { it.ticked == true }
}

/**
 * What a week's meals, or one recipe, would change on a shopping list (iOS `ShoppingSheet`, ViewsShoppingSheet.swift). A
 * suggestion: nothing is written until the button is pressed, only ticked rows are done, the person's own items are left
 * as they are, and a removal starts unticked.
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
    ) : ViewModel() {
        private val scope: String = auth.account.value.lease.scope
        private val planner = MealPlanner(engine, repository)
        private val shopping = MealShoppingList(engine, repository, emoji)

        /** What the meals need, read once when the sheet opens. */
        private data class Needs(
            val of: ShoppingFor,
            val meals: List<MealShopping.Meal>,
            val names: Map<String, String>,
            val dietary: Map<String, List<RecipeDocument.DietaryNote>>,
            val leftOut: List<String> = emptyList(),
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
                val candidates = candidates(lists)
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
                ShoppingUi(
                    loaded = true,
                    planName = plan?.name,
                    lists = candidates,
                    target = target,
                    rows = proposal?.entries.orEmpty().map { row(it, choice.flipped, needs.takeIf { plan != null }) },
                    tooMany = proposal == null,
                    leftOut = needs.leftOut,
                    unscaled = proposal?.unscaled.orEmpty().mapNotNull { needs.names[it] },
                    dietary = dietary,
                    unknown = unknown,
                    working = choice.working,
                    failure = choice.failure,
                    done = choice.done,
                    fromRecipe = needs.of !is ShoppingFor.Week,
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(RECIPE_SUBSCRIBED_MILLIS), ShoppingUi())

        private fun candidates(lists: List<ClearList>): List<ClearList> =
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

        private fun linkFor(
            plan: ClearList?,
            server: ProjectWire.Links?,
            target: ClearList?,
        ): UUID? {
            if (plan == null || target == null) return null
            return MealPlanner.shoppingLink(plan, MealPlanner.Server(server), target.id)
        }

        private fun row(
            entry: MealShopping.Entry,
            flipped: Set<String>,
            names: Needs?,
        ): ShoppingRow {
            val meals =
                names
                    ?.let { needs ->
                        entry.meals
                            .mapNotNull { needs.names[it] }
                            .distinct()
                            .sorted()
                    }.orEmpty()
            val row = ShoppingRow(entry, null, meals)
            val kind = entry.kind
            if (kind == MealShopping.Kind.ON_LIST || kind == MealShopping.Kind.KEEP_EDITED) return row
            // Taking away, and adding back what someone removed, wait to be asked for.
            val starts = kind != MealShopping.Kind.REMOVE && !entry.removedBefore
            return row.copy(ticked = starts != (row.key in flipped))
        }

        /** Reads the meals' recipes; the list a plan already shops on is chosen. */
        internal fun start(of: ShoppingFor) {
            if (started) return
            started = true
            viewModelScope.launch {
                when (of) {
                    is ShoppingFor.OneRecipe ->
                        needs.value =
                            Needs(
                                of,
                                listOf(
                                    MealShopping.Meal(
                                        ONE,
                                        MealWeek.day(LocalDate.now(clock)),
                                        MealShopping.Slot.DINNER,
                                        of.document,
                                        of.servings,
                                    ),
                                ),
                                mapOf(ONE to of.name),
                                mapOf(ONE to of.document.dietary),
                            )

                    is ShoppingFor.Week -> readWeek(of)
                }
            }
        }

        private suspend fun readWeek(of: ShoppingFor.Week) {
            val plan = store.activeLists(scope).first().firstOrNull { it.id == of.planId } ?: return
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
            val lists = candidates(store.activeLists(scope).first())
            val chosen = MealPlanner.shoppingListIds(plan, server).firstOrNull { id -> lists.any { it.id == id } }
            choice.update { it.copy(targetId = chosen) }
            needs.value =
                Needs(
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
            val chosen = ui.target?.let { shown -> candidates(lists).firstOrNull { it.id == shown.id } }
            // The list that was shown can't be added to now: nothing is written anywhere else in its place.
            if (ui.target != null && chosen == null) return ProjectWire.message(ProjectWire.Refusal.ReadOnly)
            val plan = (needs.of as? ShoppingFor.Week)?.let { week -> lists.firstOrNull { it.id == week.planId } ?: return null }
            val list =
                chosen ?: repository.createList(
                    ClearList(name = newListName, emoji = "🛒", listType = ListType.GROCERY, accentColorHex = "#34C759"),
                )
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

/** "Update Shopping List…" for a week of a plan. */
@Composable
internal fun PlanShoppingSheet(
    planId: UUID,
    days: List<String>,
    onDismiss: () -> Unit,
) {
    val viewModel = hiltViewModel<ShoppingViewModel>(key = "shopping/$planId")
    LaunchedEffect(Unit) { viewModel.start(ShoppingFor.Week(planId, days)) }
    ShoppingSheet(viewModel, onDismiss)
}

/** "Add Ingredients to a List" from a recipe. */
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
    ShoppingSheet(viewModel, onDismiss)
}

@Composable
private fun ShoppingSheet(
    viewModel: ShoppingViewModel,
    onDismiss: () -> Unit,
) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val close = {
        viewModel.close()
        onDismiss()
    }
    LaunchedEffect(ui.done) { if (ui.done) close() }
    // What is probably at home is said beside a line, which stays ticked.
    val kitchen = hiltViewModel<KitchenViewModel>(key = "kitchen/shopping")
    val hints by kitchen.state.collectAsStateWithLifecycle()
    val names = ui.rows.map { it.entry.name }
    LaunchedEffect(names) { kitchen.atHome(names) }
    val pantry = hiltViewModel<PantryViewModel>(key = "pantry/shopping")
    val noted by pantry.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { pantry.load() }
    val have = remember(names, noted) { Pantry.have(names, noted, pantry.today) }
    val newName =
        ui.planName?.let { stringResource(R.string.shop_plan_list_name, it) } ?: stringResource(R.string.shop_default_name)
    RecipeSheet(
        stringResource(R.string.shop_title),
        "shopping-cancel",
        close,
        "shopping-sheet",
        bottom = { ShoppingButton(ui) { viewModel.apply(newName) } },
    ) {
        ShoppingContent(ui, newName, viewModel::target, viewModel::flip, hints.atHome, have, pantry.today)
    }
}

@Composable
internal fun ShoppingButton(
    ui: ShoppingUi,
    onApply: () -> Unit,
) {
    val count = ui.chosen
    val text = stringResource(if (ui.target == null) R.string.shop_make else R.string.shop_update, count)
    Box(Modifier.fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
        AccentButton(
            text,
            onApply,
            Modifier
                .widthIn(max = 720.dp)
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 10.dp)
                .testTag("shopping-apply"),
            enabled = count > 0 && !ui.working,
        )
    }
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
    atHome: Map<String, Kitchen.Hint> = emptyMap(),
    have: Map<String, Pantry.Entry> = emptyMap(),
    today: String = "",
) {
    val colors = ClearlistTheme.colors
    val secondary = appText(13f, colors.textSecondary)
    ui.failure?.let {
        BasicText(
            stringResource(R.string.shop_nothing_added, it),
            Modifier.testTag("shopping-failure"),
            style = appText(13f, WarningText.color()),
        )
    }
    val newChoice = stringResource(R.string.shop_new, newListName)
    RecipeCard {
        RecipeChoice(
            stringResource(R.string.shop_list),
            ui.target?.id,
            listOf<Pair<UUID?, String>>(null to newChoice) + ui.lists.map { it.id to it.name },
            onTarget,
            "shopping-list",
        )
    }
    sharedNotice(ui)?.let { BasicText(stringResource(it), Modifier.testTag("shopping-shared"), style = secondary) }
    BasicText(stringResource(R.string.shop_nothing_changes), style = secondary)
    when {
        !ui.loaded -> BasicText(stringResource(R.string.shop_working), style = secondary)
        ui.tooMany -> RecipeCard { BasicText(stringResource(R.string.shop_too_many), style = appText(15f, colors.text)) }
        else -> {
            ShoppingSectionRows(R.string.shop_add, ui, MealShopping.Kind.ADD, onFlip, atHome, have, today)
            ShoppingSectionRows(R.string.shop_change, ui, MealShopping.Kind.CHANGE, onFlip, have = have, today = today)
            ShoppingSectionRows(R.string.shop_no_longer, ui, MealShopping.Kind.REMOVE, onFlip)
            ShoppingSectionRows(R.string.shop_already, ui, MealShopping.Kind.ON_LIST, onFlip)
            ShoppingSectionRows(R.string.shop_yours, ui, MealShopping.Kind.KEEP_EDITED, onFlip)
            ShoppingNotes(ui)
        }
    }
}

@Composable
private fun ShoppingSectionRows(
    title: Int,
    ui: ShoppingUi,
    kind: MealShopping.Kind,
    onFlip: (String) -> Unit,
    atHome: Map<String, Kitchen.Hint> = emptyMap(),
    have: Map<String, Pantry.Entry> = emptyMap(),
    today: String = "",
) {
    val rows = ui.rows.filter { it.entry.kind == kind }
    if (rows.isEmpty()) return
    StyleSectionTitle(stringResource(title), Modifier.padding(top = 8.dp))
    for (row in rows) {
        RecipeTick(
            row.entry.name,
            shoppingDetail(row, atHome[Kitchen.key(row.entry.name)], have[Kitchen.key(row.entry.name)], today),
            row.ticked == true,
            { onFlip(row.key) }.takeIf { row.ticked != null },
            Modifier.testTag("shopping-row-${row.entry.name}"),
        )
    }
}

/** "200 g → 400 g · for Soup". */
@Composable
private fun shoppingDetail(
    row: ShoppingRow,
    hint: Kitchen.Hint?,
    noted: Pantry.Entry?,
    today: String,
): String {
    val entry = row.entry
    val parts = mutableListOf<String>()
    val needed = RecipeLineText.amount(entry.amount, entry.unit, entry.pack)
    val was = RecipeLineText.amount(entry.was, entry.wasUnit)
    when (entry.kind) {
        MealShopping.Kind.ADD, MealShopping.Kind.ON_LIST -> needed?.let { parts += it }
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
    if (noted != null) {
        parts += pantryMayHave(noted, today)
    } else if (hint != null) {
        val words = if (hint.kind == Kitchen.Hint.Kind.RECENT) R.string.kitchen_bought else R.string.kitchen_staple
        parts += stringResource(words, Kitchen.ago(hint.days))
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
    StyleSectionTitle(stringResource(R.string.shop_good), Modifier.padding(top = 8.dp))
    RecipeCard(Modifier.testTag("shopping-notes")) {
        for (note in notes) BasicText(note, style = appText(13f, ClearlistTheme.colors.textSecondary))
    }
}
