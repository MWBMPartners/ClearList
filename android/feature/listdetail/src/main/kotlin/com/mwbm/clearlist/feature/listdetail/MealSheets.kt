package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.MealPlanner
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.ClearlistDatePickerDialog
import com.mwbm.clearlist.core.designsystem.component.ColorMarker
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.LocalPageHex
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.PageAction
import com.mwbm.clearlist.core.designsystem.component.PageButton
import com.mwbm.clearlist.core.designsystem.component.PageCard
import com.mwbm.clearlist.core.designsystem.component.PageChevron
import com.mwbm.clearlist.core.designsystem.component.PageChips
import com.mwbm.clearlist.core.designsystem.component.PageField
import com.mwbm.clearlist.core.designsystem.component.PageNote
import com.mwbm.clearlist.core.designsystem.component.PageRow
import com.mwbm.clearlist.core.designsystem.component.PageRows
import com.mwbm.clearlist.core.designsystem.component.PageScreen
import com.mwbm.clearlist.core.designsystem.component.PageSection
import com.mwbm.clearlist.core.designsystem.component.PageStepper
import com.mwbm.clearlist.core.designsystem.component.PageTag
import com.mwbm.clearlist.core.designsystem.component.PageTick
import com.mwbm.clearlist.core.designsystem.component.PageTitle
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.bodySize
import com.mwbm.clearlist.core.designsystem.component.pageColors
import com.mwbm.clearlist.core.designsystem.component.rowHeight
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.MealWeek
import com.mwbm.clearlist.core.featureslogic.PlannedMeal
import com.mwbm.clearlist.core.featureslogic.RecipeHue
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
import java.time.LocalDate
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

/** A meal sheet's page: its bar over sections on the style's canvas. */
@Composable
internal fun MealSheetPage(
    title: String,
    cancelTag: String,
    onDismiss: () -> Unit,
    tag: String,
    confirm: SheetConfirm? = null,
    foot: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    PageScreen(
        Modifier.imePadding(),
        tag = tag,
        bar = { RecipeSheetBar(title, cancelTag, onDismiss, confirm) },
        foot = foot,
        content = content,
    )
}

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
    LaunchedEffect(ui.done) { if (ui.done) close() }
    ClearlistBottomSheet(onDismissRequest = close) {
        AddMealContent(ui, planId, close, viewModel::save, recipeId, servings, day, replacing)
    }
    if (ui.asking != null) ShareRecipeQuestion(viewModel::answer)
}

/** What [AddMealSheet] draws. A tap on a recipe is all it takes; [onSave] takes the meal and a new plan's name. */
@Composable
internal fun AddMealContent(
    ui: AddMealUi,
    planId: UUID?,
    onDismiss: () -> Unit,
    onSave: (MealChoice, String) -> Unit,
    recipeId: UUID? = null,
    servings: Int? = null,
    day: String? = null,
    replacing: UUID? = null,
) {
    var name by rememberSaveable { mutableStateOf("") }
    var search by rememberSaveable { mutableStateOf("") }
    var pickedPlan by rememberSaveable { mutableStateOf(planId?.toString()) }
    var date by rememberSaveable { mutableStateOf(day ?: MealWeek.day(LocalDate.now())) }
    var slot by rememberSaveable { mutableStateOf(MealShopping.Slot.DINNER) }
    var count by rememberSaveable { mutableStateOf(servings) }
    LaunchedEffect(ui.loaded) {
        if (ui.loaded && pickedPlan == null) {
            pickedPlan =
                ui.plans
                    .firstOrNull()
                    ?.id
                    ?.toString()
        }
    }
    val newPlanName = stringResource(R.string.recipes_new_plan_name)
    val ready = ui.loaded && !ui.working
    val save = { recipe: UUID? ->
        if (ready) {
            onSave(MealChoice(pickedPlan?.let(UUID::fromString), recipe, name, MealEdit(date, slot, count), replacing), newPlanName)
        }
    }
    val recipe = ui.recipes.firstOrNull { it.id == recipeId }
    val addToPlan = stringResource(R.string.meal_add_to_plan)
    val planAndDay: @Composable () -> Unit = {
        if (planId == null && ui.plans.size > 1) {
            MealPicker(
                stringResource(R.string.meal_plan_label),
                pickedPlan,
                ui.plans.map { it.id.toString() to it.name },
                { pickedPlan = it },
                "meal-plan-picker",
            )
        }
        MealDayField(date, { date = it })
    }
    MealSheetPage(
        stringResource(if (replacing == null) R.string.plan_add_meal else R.string.meal_replace_title),
        "meal-add-cancel",
        onDismiss,
        "meal-add-sheet",
        foot =
            recipeId?.let { id ->
                { PageButton(addToPlan, { save(id) }, Modifier.testTag("meal-add-save"), primary = true, enabled = ready) }
            },
    ) {
        CompositionLocalProvider(LocalPageHex provides recipe?.let { RecipeHue.hex(it.name) }) {
            ui.failure?.let { PageNote(it, Modifier.testTag("meal-add-failure"), warning = true) }
            if (recipeId != null) {
                if (recipe != null) PageTitle(recipe.name)
                PageCard {
                    planAndDay()
                    MealServingsField(count, { count = it })
                }
                MealSlotChips(slot, { slot = it })
            } else {
                if (replacing == null) {
                    if (day != null) PageTitle(mealDayTitle(day)) else PageCard { planAndDay() }
                    MealSlotChips(slot, { slot = it })
                }
                YourRecipes(ui.recipes, search, { search = it }) { save(it) }
                SomethingElse(name, { name = it }, replacing != null, ready) { save(null) }
            }
        }
    }
}

@Composable
private fun YourRecipes(
    recipes: List<Recipe>,
    search: String,
    onSearch: (String) -> Unit,
    onPick: (UUID) -> Unit,
) {
    if (recipes.isEmpty()) return
    val tokens = ClearlistTheme.tokens
    // Favourites first.
    val shown =
        recipes
            .filter { search.isEmpty() || RecipeSearch.matches(search, it.name, it.ingredientLines, it.tags) }
            .sortedByDescending { it.isFavourite }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        StyleSectionTitle(stringResource(R.string.meal_your_recipes), hasRule = false)
        if (recipes.size > SEARCH_FROM) {
            val words = stringResource(R.string.meal_search)
            PageCard { MealTextField(search, onSearch, words, words, "meal-search") }
        }
        if (shown.isEmpty()) PageNote(stringResource(R.string.meal_nothing_matches))
        val favourite = stringResource(R.string.meal_favourite)
        PageRows(shown, hex = { RecipeHue.hex(it.name) }) { recipe ->
            PageRow(
                recipe.name,
                Modifier
                    .clickable(role = Role.Button) { onPick(recipe.id) }
                    .semantics(mergeDescendants = true) {}
                    .testTag("meal-pick-${recipe.name}"),
                detail = recipe.tags.joinToString(" · ").ifEmpty { null },
                leading =
                    if (tokens.style == ClearlistStyle.LEDGER) {
                        null
                    } else {
                        { ColorMarker(RecipeHue.hex(recipe.name), "fork.knife", size = 32.dp) }
                    },
                trailing =
                    if (recipe.isFavourite) {
                        {
                            Box(Modifier.semantics { contentDescription = favourite }) {
                                Symbol("heart.fill", 13f, tokens.colors.accent)
                            }
                        }
                    } else {
                        null
                    },
            )
        }
    }
}

private const val SEARCH_FROM = 6

/** A meal by its name: "Leftovers". */
@Composable
private fun SomethingElse(
    name: String,
    onName: (String) -> Unit,
    replacing: Boolean,
    ready: Boolean,
    onSave: () -> Unit,
) {
    val canSave = ready && name.isNotBlank()
    PageSection(stringResource(R.string.meal_something_else)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = ClearlistTheme.tokens.rowHeight),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MealTextField(
                name,
                onName,
                stringResource(R.string.meal_name_hint),
                stringResource(R.string.meal_name),
                "meal-name",
                Modifier.weight(1f),
                onDone = { if (canSave) onSave() },
            )
            Box(
                Modifier
                    .heightIn(min = 44.dp)
                    .alpha(if (name.isBlank()) 0.4f else 1f)
                    .clickable(enabled = canSave, role = Role.Button, onClick = onSave)
                    .testTag("meal-name-save"),
                contentAlignment = Alignment.Center,
            ) {
                PageTag(stringResource(if (replacing) R.string.meal_replace_button else R.string.meal_add))
            }
        }
    }
}

/** A field on a card with its words shown until something is typed. */
@Composable
private fun MealTextField(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    label: String,
    tag: String,
    modifier: Modifier = Modifier,
    onDone: (() -> Unit)? = null,
) {
    val tokens = ClearlistTheme.tokens
    Box(modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
        if (value.isEmpty()) {
            BasicText(placeholder, Modifier.clearAndSetSemantics {}, style = appText(tokens.bodySize, tokens.colors.textTertiary))
        }
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = appText(tokens.bodySize, tokens.colors.text),
            cursorBrush = SolidColor(tokens.colors.accent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
            modifier = Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = label },
        )
    }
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

/** Breakfast, lunch, dinner, snack or other. */
@Composable
private fun MealSlotChips(
    slot: MealShopping.Slot,
    onSlot: (MealShopping.Slot) -> Unit,
    enabled: Boolean = true,
) {
    PageChips(
        MealShopping.Slot.entries,
        title = { slotTitle(it) },
        chosen = slot,
        onChoose = onSlot,
        modifier = Modifier.testTag("meal-slot"),
        tag = { "meal-slot-${it.id}" },
        enabled = enabled,
    )
}

/** "Day" and its date, which opens the picker. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MealDayField(
    date: String,
    onDate: (String) -> Unit,
    enabled: Boolean = true,
) {
    var picking by remember { mutableStateOf(false) }
    val title = stringResource(R.string.meal_day)
    val spoken = "$title, ${mealDayTitle(date)}"
    val tokens = ClearlistTheme.tokens
    PageField(title) {
        Box(
            Modifier
                .heightIn(min = 44.dp)
                .clickable(enabled = enabled, role = Role.Button) { picking = true }
                .semantics { contentDescription = spoken }
                .testTag("meal-day"),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                dayText(date, "dMMMy"),
                Modifier
                    .background(tokens.colors.textTertiary.copy(alpha = 0.12f), RoundedCornerShape(tokens.metrics.fieldRadius))
                    .padding(horizontal = 12.dp, vertical = 7.dp)
                    .clearAndSetSemantics {},
                style = appText(tokens.bodySize, if (enabled) tokens.colors.text else tokens.colors.textTertiary),
            )
        }
    }
    if (picking) {
        ClearlistDatePickerDialog(MealWeek.date(date) ?: LocalDate.now(), stringResource(R.string.recipe_cancel), { picking = false }, {
            it?.let { day -> onDate(MealWeek.day(day)) }
            picking = false
        })
    }
}

/** Servings on a meal: none means as the recipe is written. */
@Composable
private fun MealServingsField(
    servings: Int?,
    onServings: (Int?) -> Unit,
    enabled: Boolean = true,
) {
    PageField(stringResource(R.string.meal_servings)) {
        PageStepper(
            servings?.let { stringResource(R.string.meal_serves, it) } ?: stringResource(R.string.meal_as_written),
            "meal-servings",
            value = servings ?: 0,
            range = if (enabled) 0..RecipeMath.MAX_SERVINGS.toInt() else IntRange.EMPTY,
            onValue = { onServings(it.takeIf { count -> count > 0 }) },
        )
    }
}

/** A name and the choice made for it, which opens the others. */
@Composable
private fun <T> MealPicker(
    title: String,
    selected: T,
    options: List<Pair<T, String>>,
    onPick: (T) -> Unit,
    tag: String,
    enabled: Boolean = true,
) {
    var open by remember { mutableStateOf(false) }
    val value = options.firstOrNull { it.first == selected }?.second.orEmpty()
    val colors = ClearlistTheme.colors
    val ink = if (enabled) pageColors().accent else colors.textTertiary
    PageField(title) {
        Box {
            Row(
                Modifier
                    .heightIn(min = 44.dp)
                    .clickable(enabled = enabled, role = Role.DropdownList) { open = true }
                    .semantics(mergeDescendants = true) { contentDescription = "$title, $value" }
                    .testTag(tag),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(value, Modifier.clearAndSetSemantics {}, style = appText(ClearlistTheme.tokens.bodySize, ink))
                Symbol("chevron.up.chevron.down", 12f, ink)
            }
            ContextMenu(
                open,
                onDismiss = { open = false },
                entries = options.map { (option, name) -> MenuEntry(name, null, checked = option == selected) { onPick(option) } },
            )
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
    var repeating by rememberSaveable { mutableStateOf(false) }
    var removing by rememberSaveable { mutableStateOf(false) }
    ClearlistBottomSheet(onDismissRequest = onDismiss) {
        MealContent(ui, meal, onDismiss, onSave, onShare, onOpenRecipe, onReplace, { repeating = true }, { removing = true })
    }
    if (repeating) {
        ClearlistBottomSheet(onDismissRequest = { repeating = false }) {
            RepeatMealContent(ui.days, meal.meal.meal.date, onDismiss = { repeating = false }) {
                repeating = false
                onRepeat(it)
            }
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

/** What [MealSheet] draws. */
@Composable
internal fun MealContent(
    ui: PlanUi,
    meal: PlanMeal,
    onDismiss: () -> Unit,
    onSave: (MealEdit) -> Unit,
    onShare: (RecipeWire.Share) -> Unit,
    onOpenRecipe: (UUID, String?, Int?) -> Unit,
    onReplace: () -> Unit,
    onRepeat: () -> Unit,
    onRemove: () -> Unit,
) {
    val planned = meal.meal.meal
    var date by rememberSaveable(meal.id.toString()) { mutableStateOf(planned.date) }
    var slot by rememberSaveable(meal.id.toString()) { mutableStateOf(planned.slot) }
    var servings by rememberSaveable(meal.id.toString()) { mutableStateOf(planned.servings) }
    var cook by rememberSaveable(meal.id.toString()) { mutableStateOf(meal.cook?.id) }
    val save =
        SheetConfirm(stringResource(R.string.editor_save), "meal-save") {
            onSave(MealEdit(date, slot, servings, cook))
            onDismiss()
        }
    MealSheetPage(
        stringResource(R.string.meal_meal),
        "meal-cancel",
        onDismiss,
        "meal-sheet",
        confirm = save.takeIf { ui.canEdit },
    ) {
        CompositionLocalProvider(LocalPageHex provides planned.link?.let { RecipeHue.hex(meal.title) }) {
            ui.failure?.let { PageNote(it, warning = true) }
            PageTitle(meal.title)
            MealRecipe(meal, onShare, onOpenRecipe)
            MealSlotChips(slot, { slot = it }, ui.canEdit)
            PageCard {
                MealDayField(date, { date = it }, ui.canEdit)
                MealServingsField(servings, { servings = it }, ui.canEdit)
                if (ui.people.isNotEmpty()) {
                    val nobody = stringResource(R.string.meal_nobody)
                    MealPicker(
                        stringResource(R.string.meal_who),
                        cook,
                        listOf<Pair<String?, String>>(null to nobody) + ui.people.map { it.id to it.displayName },
                        { cook = it },
                        "meal-cook",
                        ui.canEdit,
                    )
                }
            }
            if (ui.canEdit) {
                PageCard {
                    PageAction(
                        stringResource(R.string.meal_replace_button),
                        "arrow.triangle.2.circlepath",
                        onReplace,
                        Modifier.testTag("meal-replace"),
                    )
                    PageAction(stringResource(R.string.meal_repeat), "repeat", onRepeat, Modifier.testTag("meal-repeat"))
                    PageAction(
                        stringResource(R.string.meal_remove),
                        "trash",
                        onRemove,
                        Modifier.testTag("meal-remove"),
                        destructive = true,
                    )
                }
            }
        }
    }
}

/** The way to the meal's recipe, and what others on the plan can see of one's own. */
@Composable
private fun MealRecipe(
    meal: PlanMeal,
    onShare: (RecipeWire.Share) -> Unit,
    onOpenRecipe: (UUID, String?, Int?) -> Unit,
) {
    val servings = meal.meal.meal.servings
    val open: () -> Unit =
        when (val source = meal.source) {
            MealPlanner.Source.None -> return
            MealPlanner.Source.Unavailable -> {
                PageNote(stringResource(R.string.meal_private_gone))
                return
            }
            is MealPlanner.Source.Mine -> ({ onOpenRecipe(source.recipe.id, null, servings) })
            is MealPlanner.Source.Shared -> ({ onOpenRecipe(source.recipeId, source.name, servings) })
        }
    PageCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PageAction(
                stringResource(R.string.meal_open_recipe),
                "book",
                open,
                Modifier.weight(1f).testTag("meal-open-recipe"),
            )
            PageChevron()
        }
        val share = meal.share
        if (share != null && meal.source is MealPlanner.Source.Mine) {
            MealPicker(
                stringResource(R.string.meal_others),
                share,
                RecipeWire.Share.entries.map { it to it.title },
                onShare,
                "meal-share",
            )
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
internal fun RepeatMealContent(
    days: List<String>,
    own: String,
    onDismiss: () -> Unit,
    onAdd: (List<String>) -> Unit,
) {
    val choices = (days + days.mapNotNull { day -> MealWeek.date(day)?.plusWeeks(1)?.let(MealWeek::day) }).filter { it != own }
    var chosen by rememberSaveable { mutableStateOf(emptyList<String>()) }
    MealSheetPage(
        stringResource(R.string.meal_repeat_title),
        "meal-repeat-cancel",
        onDismiss,
        "meal-repeat-sheet",
        confirm = SheetConfirm(stringResource(R.string.meal_add), "meal-repeat-save", chosen.isNotEmpty()) { onAdd(chosen) },
    ) {
        PageCard {
            for (day in choices) {
                val on = day in chosen
                PageRow(
                    mealDayTitle(day),
                    Modifier
                        .toggleable(on, role = Role.Checkbox) { chosen = if (on) chosen - day else chosen + day }
                        .testTag("meal-repeat-$day"),
                    leading = { PageTick(on) },
                )
            }
        }
    }
}
