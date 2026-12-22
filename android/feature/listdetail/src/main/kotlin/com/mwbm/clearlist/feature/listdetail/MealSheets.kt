package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.MealPlanner
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.MealWeek
import com.mwbm.clearlist.core.featureslogic.PlannedMeal
import com.mwbm.clearlist.core.featureslogic.RecipeMath
import com.mwbm.clearlist.core.featureslogic.RecipeSearch
import com.mwbm.clearlist.core.featureslogic.ingredientLines
import com.mwbm.clearlist.core.featureslogic.meal
import com.mwbm.clearlist.core.featureslogic.tags
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ErrorText
import com.mwbm.clearlist.core.network.ProjectError
import com.mwbm.clearlist.core.network.ProjectWire
import com.mwbm.clearlist.core.network.RecipeWire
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
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

/** What a meal sheet's fields hold. */
internal data class MealEdit(
    val date: String,
    val slot: MealShopping.Slot,
    /** Null: as the recipe is written. */
    val servings: Int?,
    val cook: String? = null,
)

/** What adding (or replacing) a meal asks for. */
internal data class MealChoice(
    /** Null: the first meal plan, made now if there is none. */
    val planId: UUID?,
    /** The recipe picked, or null for a meal by name. */
    val recipeId: UUID?,
    val name: String,
    val edit: MealEdit,
    /** The meal whose recipe or name is changed; its day, time, servings and cook stay. */
    val replacing: UUID? = null,
)

/** A recipe just planned on a shared plan, waiting for its author to say what members may read. */
internal data class ShareAsk(
    val planId: UUID,
    val linkId: UUID,
    val recipeName: String,
)

@Immutable
internal data class AddMealUi(
    /** The meal plans this person can add to. */
    val plans: List<ClearList> = emptyList(),
    val recipes: List<Recipe> = emptyList(),
    val loaded: Boolean = false,
    val working: Boolean = false,
    val failure: String? = null,
    val asking: ShareAsk? = null,
    val done: Boolean = false,
)

/** Add Meal and Replace Meal (iOS `AddMealSheet`, ViewsMealSheets.swift). */
@HiltViewModel
public class AddMealViewModel
    @Inject
    constructor(
        private val store: ListStore,
        private val repository: ListRepository,
        engine: SharedListSyncEngine,
        private val auth: AuthClient,
        private val clock: Clock,
    ) : ViewModel() {
        private val scope: String = auth.account.value.lease.scope
        private val planner = MealPlanner(engine, repository)
        private val links = engine.projectLinks

        private data class Progress(
            val working: Boolean = false,
            val failure: String? = null,
            val asking: ShareAsk? = null,
            val done: Boolean = false,
        )

        private val progress = MutableStateFlow(Progress())

        internal val state: StateFlow<AddMealUi> =
            combine(store.activeLists(scope), store.recipes(scope), progress) { lists, recipes, progress ->
                AddMealUi(
                    plans = mealPlans(lists, scope).filter { !it.isSharedViewer },
                    recipes = recipes,
                    loaded = true,
                    working = progress.working,
                    failure = progress.failure,
                    asking = progress.asking,
                    done = progress.done,
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(RECIPE_SUBSCRIBED_MILLIS), AddMealUi())

        internal fun reset() {
            progress.value = Progress()
        }

        /** Adds or replaces the meal, once. [newPlanName] names the plan made when there is none. */
        internal fun save(
            choice: MealChoice,
            newPlanName: String,
        ) {
            if (progress.value.working || progress.value.done || progress.value.asking != null) return
            progress.value = Progress(working = true)
            viewModelScope.launch {
                try {
                    val asking = write(choice, newPlanName)
                    progress.value = Progress(asking = asking, done = asking == null)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    progress.value = Progress(failure = ErrorText.message(e))
                }
            }
        }

        private suspend fun write(
            choice: MealChoice,
            newPlanName: String,
        ): ShareAsk? {
            val lists = store.activeLists(scope).first()
            val plan =
                if (choice.planId == null) {
                    mealPlans(lists, scope).firstOrNull { !it.isSharedViewer }
                        ?: repository.createList(newMealPlan(newPlanName, auth, clock))
                } else {
                    lists.firstOrNull { it.id == choice.planId } ?: refused()
                }
            val recipe = choice.recipeId?.let { id -> store.recipes(scope).first().firstOrNull { it.id == id } }
            if (choice.replacing != null) {
                replace(plan, choice.replacing, recipe, choice.name)
                return null
            }
            val edit = choice.edit
            if (recipe != null) {
                val made = planner.planRecipe(plan, recipe, edit.date, edit.slot, edit.servings)
                return ShareAsk(plan.id, made.linkId, recipe.name).takeIf { made.asks }
            }
            planner.add(plan, PlannedMeal(edit.date, edit.slot, edit.servings), choice.name) ?: refused()
            return null
        }

        private fun refused(): Nothing = throw ProjectError(ProjectWire.Refusal.ReadOnly)

        private suspend fun replace(
            plan: ClearList,
            itemId: UUID,
            recipe: Recipe?,
            name: String,
        ) {
            val item = store.items(plan.key).firstOrNull { it.id == itemId } ?: return
            val meal = item.meal ?: return
            if (recipe == null) {
                planner.change(plan, itemId, meal.changed(link = null), name.trim())
                return
            }
            val link = links.linkRecipe(recipe.id, plan.id)
            val listed =
                links.recipes.linked.value[plan.id]
                    ?.firstOrNull { it.linkId == link }
            val onServer =
                links.isShared(plan) &&
                    (
                        listed != null ||
                            links.links.value[plan.id]
                                ?.links
                                ?.any { it.id == link } == true
                    )
            val private = onServer && (listed?.share ?: RecipeWire.Share.NONE) == RecipeWire.Share.NONE
            planner.change(
                plan,
                itemId,
                meal.changed(link = link.toString()),
                if (private) MealPlanner.PRIVATE_NAME else recipe.name,
            )
        }

        /** The answer to "What can people on this plan see?". A failure leaves it private, which the meal offers again. */
        internal fun answer(share: RecipeWire.Share) {
            val asking = progress.value.asking ?: return
            progress.update { it.copy(asking = null, working = true) }
            viewModelScope.launch {
                try {
                    if (share != RecipeWire.Share.NONE) {
                        val plan = store.activeLists(scope).first().firstOrNull { it.id == asking.planId }
                        if (plan != null) {
                            val meals = MealPlanner.meals(store.items(plan.key))
                            planner.share(plan, meals, share, asking.recipeName, asking.linkId)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
                progress.value = Progress(done = true)
            }
        }
    }

/** What a shared plan's members may read of a recipe just planned. Keeping it private needs no choice. */
@Composable
internal fun ShareRecipeQuestion(onChoose: (RecipeWire.Share) -> Unit) {
    AlertDialog(
        onDismissRequest = { onChoose(RecipeWire.Share.NONE) },
        title = { Text(stringResource(R.string.share_question)) },
        text = {
            androidx.compose.foundation.layout.Column {
                Text(stringResource(R.string.share_footer))
                RecipeLink(stringResource(R.string.share_keep), { onChoose(RecipeWire.Share.NONE) }, Modifier.testTag("share-keep"))
                RecipeLink(stringResource(R.string.share_recipe), { onChoose(RecipeWire.Share.RECIPE) }, Modifier.testTag("share-recipe"))
                RecipeLink(
                    stringResource(R.string.share_dietary),
                    { onChoose(RecipeWire.Share.WITH_DIETARY) },
                    Modifier.testTag("share-dietary"),
                )
            }
        },
        confirmButton = {},
    )
}

/** "Add to Meal Plan", from a recipe's page. */
@Composable
internal fun AddRecipeToPlanSheet(
    recipeId: UUID,
    servings: Int?,
    onDismiss: () -> Unit,
) {
    val viewModel = hiltViewModel<AddMealViewModel>(key = "add-meal/recipe/$recipeId")
    AddMealSheet(viewModel, planId = null, recipeId = recipeId, servings = servings, onDismiss = onDismiss)
}

private enum class MealFrom { RECIPES, FAVOURITES, NAME }

/** Adding a meal to [planId] (null asks which plan), or replacing what [replacing] holds. */
@Composable
internal fun AddMealSheet(
    viewModel: AddMealViewModel,
    planId: UUID?,
    onDismiss: () -> Unit,
    recipeId: UUID? = null,
    servings: Int? = null,
    day: String? = null,
    replacing: UUID? = null,
) {
    val ui by viewModel.state.collectAsStateWithLifecycle()
    val close = {
        viewModel.reset()
        onDismiss()
    }
    LaunchedEffect(Unit) { viewModel.reset() }
    var from by rememberSaveable { mutableStateOf(MealFrom.RECIPES) }
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    var name by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf("") }
    var pickedPlan by rememberSaveable { mutableStateOf(planId?.toString()) }
    var date by rememberSaveable { mutableStateOf(day ?: MealWeek.day(LocalDate.now())) }
    var slot by rememberSaveable { mutableStateOf(MealShopping.Slot.DINNER) }
    var count by rememberSaveable { mutableStateOf(servings) }
    LaunchedEffect(ui.done) { if (ui.done) close() }
    LaunchedEffect(ui.loaded) {
        if (ui.loaded && recipeId == null && ui.recipes.isEmpty()) from = MealFrom.NAME
        if (ui.loaded && pickedPlan == null) {
            pickedPlan =
                ui.plans
                    .firstOrNull()
                    ?.id
                    ?.toString()
        }
    }
    val picked = recipeId ?: chosen?.takeIf { from != MealFrom.NAME }?.let(UUID::fromString)
    val canSave = !ui.working && ui.loaded && (if (from == MealFrom.NAME && recipeId == null) name.isNotBlank() else picked != null)
    val newPlanName = stringResource(R.string.recipes_new_plan_name)
    RecipeSheet(
        stringResource(if (replacing == null) R.string.plan_add_meal else R.string.meal_replace_title),
        "meal-add-cancel",
        close,
        "meal-add-sheet",
        confirm =
            SheetConfirm(
                stringResource(if (replacing == null) R.string.meal_add else R.string.meal_replace_button),
                "meal-add-save",
                canSave,
            ) {
                viewModel.save(
                    MealChoice(
                        pickedPlan?.let(UUID::fromString),
                        picked,
                        name,
                        MealEdit(date, slot, count),
                        replacing,
                    ),
                    newPlanName,
                )
            },
    ) {
        ui.failure?.let { BasicText(it, Modifier.testTag("meal-add-failure"), style = appText(13f, WarningText.color())) }
        if (recipeId == null) {
            RecipeCard {
                RecipeChoice(
                    stringResource(R.string.meal_add_from),
                    from,
                    listOf(
                        MealFrom.RECIPES to stringResource(R.string.meal_from_recipes),
                        MealFrom.FAVOURITES to stringResource(R.string.meal_from_favourites),
                        MealFrom.NAME to stringResource(R.string.meal_from_name),
                    ),
                    { from = it },
                    "meal-source",
                )
                if (from == MealFrom.NAME) {
                    RecipeField(stringResource(R.string.meal_name), name, { name = it }, "meal-name")
                } else {
                    RecipeField(stringResource(R.string.meal_search), search, { search = it }, "meal-search")
                }
            }
            if (from != MealFrom.NAME) {
                val shown =
                    ui.recipes.filter {
                        (from != MealFrom.FAVOURITES || it.isFavourite) &&
                            (search.isEmpty() || RecipeSearch.matches(search, it.name, it.ingredientLines, it.tags))
                    }
                if (shown.isEmpty()) {
                    val none =
                        if (from == MealFrom.FAVOURITES) R.string.recipes_no_favourites else R.string.meal_no_recipes
                    BasicText(stringResource(none), style = recipeSecondary())
                }
                for (recipe in shown) {
                    RecipeTick(
                        recipe.name,
                        null,
                        chosen == recipe.id.toString(),
                        { chosen = recipe.id.toString() },
                        Modifier.testTag("meal-pick-${recipe.name}"),
                        radio = true,
                    )
                }
            }
        }
        if (replacing == null) {
            RecipeCard {
                if (planId == null) {
                    val none = stringResource(R.string.meal_new_plan)
                    RecipeChoice(
                        stringResource(R.string.meal_plan_label),
                        pickedPlan,
                        if (ui.plans.isEmpty()) {
                            listOf<Pair<String?, String>>(
                                null to none,
                            )
                        } else {
                            ui.plans.map { it.id.toString() to it.name }
                        },
                        { pickedPlan = it },
                        "meal-plan-picker",
                    )
                }
                MealWhenFields(date, { date = it }, slot, { slot = it }, count, { count = it })
            }
        }
    }
    if (ui.asking != null) ShareRecipeQuestion(viewModel::answer)
}

@Composable
internal fun slotTitle(slot: MealShopping.Slot): String =
    stringResource(
        when (slot) {
            MealShopping.Slot.BREAKFAST -> R.string.meal_breakfast
            MealShopping.Slot.LUNCH -> R.string.meal_lunch
            MealShopping.Slot.DINNER -> R.string.meal_dinner
            MealShopping.Slot.SNACK -> R.string.meal_snack
            MealShopping.Slot.OTHER -> R.string.meal_other
        },
    )

/** Day, time of day and servings. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MealWhenFields(
    date: String,
    onDate: (String) -> Unit,
    slot: MealShopping.Slot,
    onSlot: (MealShopping.Slot) -> Unit,
    servings: Int?,
    onServings: (Int?) -> Unit,
    enabled: Boolean = true,
) {
    var picking by remember { mutableStateOf(false) }
    val dayLabel = stringResource(R.string.meal_day)
    RecipeChoiceRow(dayLabel, mealDayTitle(date), "meal-day", enabled) { picking = true }
    val slots = MealShopping.Slot.entries.map { it to slotTitle(it) }
    RecipeChoice(stringResource(R.string.meal_meal), slot, slots, onSlot, "meal-slot", enabled = enabled)
    val title =
        servings?.let { stringResource(R.string.recipe_servings, it) } ?: stringResource(R.string.meal_servings_written)
    RecipeStepper(
        title,
        onLess = { onServings(servings?.let { (it - 1).takeIf { n -> n > 0 } }) }.takeIf { enabled && servings != null },
        onMore = { onServings((servings ?: 0) + 1) }.takeIf { enabled && (servings ?: 0) < RecipeMath.MAX_SERVINGS },
        modifier = Modifier.testTag("meal-servings"),
    )
    if (picking) {
        val start = (MealWeek.date(date) ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val state = rememberDatePickerState(initialSelectedDateMillis = start)
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton({
                    state.selectedDateMillis?.let { onDate(MealWeek.day(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate())) }
                    picking = false
                }) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = { TextButton({ picking = false }) { Text(stringResource(R.string.recipe_cancel)) } },
        ) {
            DatePicker(state)
        }
    }
}

/** One meal's details. [days] is the week the page shows, for repeating. */
@Composable
internal fun MealSheet(
    ui: PlanUi,
    meal: PlanMeal,
    onDismiss: () -> Unit,
    onSave: (MealEdit) -> Unit,
    onShare: (RecipeWire.Share) -> Unit,
    onOpenRecipe: (UUID, String?, Int?) -> Unit,
    onReplace: () -> Unit,
    onRepeat: (List<String>) -> Unit,
    onRemove: () -> Unit,
) {
    val planned = meal.meal.meal
    var date by rememberSaveable(meal.id.toString()) { mutableStateOf(planned.date) }
    var slot by rememberSaveable(meal.id.toString()) { mutableStateOf(planned.slot) }
    var servings by rememberSaveable(meal.id.toString()) { mutableStateOf(planned.servings) }
    var cook by rememberSaveable(meal.id.toString()) { mutableStateOf(meal.cook?.id) }
    var repeating by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf(false) }
    val save =
        SheetConfirm(stringResource(R.string.editor_save), "meal-save") {
            onSave(MealEdit(date, slot, servings, cook))
            onDismiss()
        }
    RecipeSheet(
        stringResource(R.string.meal_meal),
        "meal-cancel",
        onDismiss,
        "meal-sheet",
        confirm = save.takeIf { ui.canEdit },
    ) {
        ui.failure?.let { BasicText(it, style = appText(13f, WarningText.color())) }
        RecipeCard {
            BasicText(
                meal.title,
                Modifier.semantics { heading() },
                style = appText(20f, ClearlistTheme.colors.text, FontWeight.SemiBold),
            )
            val open = stringResource(R.string.meal_open_recipe)
            when (val source = meal.source) {
                MealPlanner.Source.None -> Unit
                MealPlanner.Source.Unavailable ->
                    BasicText(stringResource(R.string.meal_private_gone), style = recipeSecondary())
                is MealPlanner.Source.Mine ->
                    RecipeLink(open, { onOpenRecipe(source.recipe.id, null, planned.servings) }, Modifier.testTag("meal-open-recipe"))
                is MealPlanner.Source.Shared ->
                    RecipeLink(
                        open,
                        { onOpenRecipe(source.recipeId, source.name, planned.servings) },
                        Modifier.testTag("meal-open-recipe"),
                    )
            }
            val share = meal.share
            if (share != null && meal.source is MealPlanner.Source.Mine) {
                RecipeChoice(
                    stringResource(R.string.meal_others),
                    share,
                    RecipeWire.Share.entries.map { it to it.title },
                    onShare,
                    "meal-share",
                )
            }
        }
        RecipeCard {
            MealWhenFields(date, { date = it }, slot, { slot = it }, servings, { servings = it }, enabled = ui.canEdit)
            if (ui.people.isNotEmpty()) {
                val nobody = stringResource(R.string.meal_nobody)
                RecipeChoice(
                    stringResource(R.string.meal_who),
                    cook,
                    listOf<Pair<String?, String>>(null to nobody) + ui.people.map { it.id to it.displayName },
                    { cook = it },
                    "meal-cook",
                    enabled = ui.canEdit,
                )
            }
        }
        if (ui.canEdit) {
            RecipeAction(stringResource(R.string.meal_replace), "arrow.triangle.2.circlepath", onReplace, Modifier.testTag("meal-replace"))
            RecipeAction(stringResource(R.string.meal_repeat), "repeat", { repeating = true }, Modifier.testTag("meal-repeat"))
            RecipeAction(stringResource(R.string.meal_remove), "trash", { removing = true }, Modifier.testTag("meal-remove"))
        }
    }
    if (repeating) {
        RepeatMealSheet(ui.days, planned.date, onDismiss = { repeating = false }) {
            repeating = false
            onRepeat(it)
        }
    }
    if (removing) {
        RemoveMealAlert(onDismiss = { removing = false }) {
            removing = false
            onRemove()
            onDismiss()
        }
    }
}

@Composable
internal fun RemoveMealAlert(
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.plan_remove_title)) },
        confirmButton = {
            TextButton(onConfirm, Modifier.testTag("meal-remove-confirm")) {
                Text(stringResource(R.string.plan_remove_confirm), color = ClearlistTheme.tokens.system.red)
            }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.recipe_cancel)) } },
    )
}

/** This week and the next, less the meal's own day. */
@Composable
private fun RepeatMealSheet(
    days: List<String>,
    own: String,
    onDismiss: () -> Unit,
    onAdd: (List<String>) -> Unit,
) {
    val choices = (days + days.mapNotNull { day -> MealWeek.date(day)?.plusWeeks(1)?.let(MealWeek::day) }).filter { it != own }
    var chosen by rememberSaveable { mutableStateOf(emptyList<String>()) }
    RecipeSheet(
        stringResource(R.string.meal_repeat_title),
        "meal-repeat-cancel",
        onDismiss,
        "meal-repeat-sheet",
        confirm = SheetConfirm(stringResource(R.string.meal_add), "meal-repeat-save", chosen.isNotEmpty()) { onAdd(chosen) },
    ) {
        for (day in choices) {
            RecipeTick(
                mealDayTitle(day),
                null,
                day in chosen,
                { chosen = if (day in chosen) chosen - day else chosen + day },
                Modifier.testTag("meal-repeat-$day"),
            )
        }
    }
}
