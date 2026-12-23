package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.MealShopping
import java.util.UUID

/** What the plan page's buttons do. */
internal class PlanActions(
    val onBack: () -> Unit,
    val onDetails: () -> Unit,
    val onEdit: () -> Unit,
    val onShare: () -> Unit,
    val onOpenAsList: () -> Unit,
    val onWeek: (Long) -> Unit,
    val onThisWeek: () -> Unit,
    val onAdd: (String) -> Unit,
    val onOpenMeal: (UUID) -> Unit,
    val onMoveDay: (UUID, Long) -> Unit,
    val onRemove: (UUID) -> Unit,
    val onOpenList: (UUID) -> Unit,
    val onShopping: () -> Unit,
    val onCookToday: (MealShopping.Slot) -> Unit = {},
    val onCookMeal: (UUID) -> Unit = {},
)

/**
 * A meal plan's page, with its sheets. [onDetails], [onEdit], [onShare] and [onOpenAsList] are the project's own, and
 * [onOpenRecipe] takes a recipe's id, the plan's name for it when it is someone else's, and the meal's servings.
 */
@Composable
internal fun MealPlanDestination(
    planId: UUID,
    onBack: () -> Unit,
    onDetails: () -> Unit,
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onOpenAsList: () -> Unit,
    onOpenList: (UUID) -> Unit,
    onOpenRecipe: (UUID, String?, Int?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = hiltViewModel<MealPlanViewModel, MealPlanViewModel.Factory>(key = "meal-plan/$planId") { it.create(planId) }
    val adder = hiltViewModel<AddMealViewModel>(key = "add-meal/$planId")
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.shown() }
    val kitchen = hiltViewModel<KitchenViewModel>(key = "kitchen/plan/$planId")
    val hints by kitchen.state.collectAsStateWithLifecycle()
    var addingOn by rememberSaveable { mutableStateOf<String?>(null) }
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    var replacing by rememberSaveable { mutableStateOf<String?>(null) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var shopping by rememberSaveable { mutableStateOf(false) }
    val gone by viewModel.gone.collectAsStateWithLifecycle()
    if (gone) {
        PlanGone(onBack, modifier)
        return
    }
    val ui = state ?: return
    LaunchedEffect(ui.meals.map { listOf(it.id, it.meal.meal.link, it.meal.item.isChecked) }) { kitchen.week(ui.meals) }
    MealPlanContent(
        ui,
        PlanActions(
            onBack = onBack,
            onDetails = onDetails,
            onEdit = onEdit,
            onShare = onShare,
            onOpenAsList = onOpenAsList,
            onWeek = viewModel::moveWeek,
            onThisWeek = viewModel::thisWeek,
            onAdd = { addingOn = it },
            onOpenMeal = { opened = it.toString() },
            onMoveDay = viewModel::moveDay,
            onRemove = { removing = it.toString() },
            onOpenList = onOpenList,
            onShopping = { shopping = true },
            onCookToday = viewModel::cookToday,
            onCookMeal = viewModel::cookMeal,
        ),
        modifier,
        hints,
        { onOpenRecipe(it, null, null) },
    )
    addingOn?.let { day ->
        AddMealSheet(adder, planId = planId, day = day, onDismiss = { addingOn = null })
    }
    val meal = opened?.let { id -> ui.meals.firstOrNull { it.id.toString() == id } }
    if (meal != null) {
        MealSheet(
            ui,
            meal,
            onDismiss = { opened = null },
            onSave = { viewModel.save(meal.id, it) },
            onShare = { viewModel.share(meal.id, it) },
            onOpenRecipe = { id, name, servings ->
                opened = null
                onOpenRecipe(id, name, servings)
            },
            onReplace = { replacing = meal.id.toString() },
            onRepeat = { viewModel.repeat(meal.id, it) },
            onRemove = {
                opened = null
                viewModel.remove(meal.id)
            },
        )
    }
    if (meal == null && opened?.let { UUID.fromString(it) !in ui.mealIds } == true) {
        MealGoneSheet { opened = null }
    }
    replacing?.let { id ->
        AddMealSheet(adder, planId = planId, replacing = UUID.fromString(id), onDismiss = { replacing = null })
    }
    removing?.let { id ->
        RemoveMealAlert(onDismiss = { removing = null }) {
            viewModel.remove(UUID.fromString(id))
            removing = null
        }
    }
    if (shopping) PlanShoppingSheet(planId, ui.days, onDismiss = { shopping = false })
}

/** The open plan has been deleted or unshared (iOS `ContentUnavailableView`, ViewsRecipeLibrary.swift). */
@Composable
internal fun PlanGone(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    RecipeScaffold("", "meal-plan-gone", onBack, modifier) {
        item { RecipeNotice(stringResource(R.string.plan_gone_title), stringResource(R.string.plan_gone_body)) }
    }
}

/** The open meal has been removed (iOS `MealSheet`'s "Meal Not Available"). */
@Composable
internal fun MealGoneSheet(onDismiss: () -> Unit) {
    ClearlistBottomSheet(onDismissRequest = onDismiss) { MealGoneContent(onDismiss) }
}

@Composable
internal fun MealGoneContent(onDismiss: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp).testTag("meal-gone"), horizontalAlignment = Alignment.CenterHorizontally) {
        RecipeNotice(stringResource(R.string.meal_gone_title), stringResource(R.string.meal_gone))
        val close = stringResource(R.string.meal_close)
        StyleIconButton("xmark", close, onDismiss, Modifier.testTag("meal-gone-close"))
    }
}

@Composable
internal fun MealPlanContent(
    ui: PlanUi,
    actions: PlanActions,
    modifier: Modifier = Modifier,
    kitchen: KitchenUi = KitchenUi(),
    onOpenRecipe: (UUID) -> Unit = {},
) {
    val colors = ClearlistTheme.colors
    val more = stringResource(R.string.project_more)
    val details = stringResource(R.string.plan_details)
    val edit = stringResource(R.string.project_edit)
    val share = stringResource(R.string.project_share)
    val asList = stringResource(R.string.project_open_list)
    var menu by remember { mutableStateOf(false) }
    val weekTitle =
        stringResource(R.string.plan_week_to, dayText(ui.days.first(), "dMMM"), dayText(ui.days.last(), "dMMM"))
    RecipeScaffold(
        "${ui.plan.emoji} ${ui.plan.name}",
        "meal-plan-page",
        actions.onBack,
        modifier,
        actions = {
            Box {
                StyleIconButton("ellipsis.circle", more, { menu = true }, Modifier.testTag("plan-more"))
                ContextMenu(
                    menu,
                    onDismiss = { menu = false },
                    entries =
                        listOfNotNull(
                            MenuEntry(details, "checklist", tag = "plan-details", onClick = actions.onDetails),
                            MenuEntry(edit, "pencil", tag = "plan-edit", onClick = actions.onEdit).takeIf { !ui.plan.isSharedViewer },
                            MenuEntry(share, "person.2", tag = "plan-share", onClick = actions.onShare),
                            MenuEntry(asList, "list.bullet", tag = "plan-open-list", onClick = actions.onOpenAsList),
                        ),
                )
            }
        },
    ) {
        ui.failure?.let { item(key = "failure") { BasicText(it, style = appText(13f, WarningText.color())) } }
        item(key = "week") {
            RecipeCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    StyleIconButton(
                        "chevron.backward",
                        stringResource(R.string.plan_previous),
                        { actions.onWeek(-1) },
                        Modifier.testTag("plan-previous"),
                    )
                    BasicText(
                        weekTitle,
                        Modifier.weight(1f).semantics { heading() }.testTag("plan-week"),
                        style = appText(17f, colors.text, FontWeight.SemiBold).copy(textAlign = TextAlign.Center),
                    )
                    StyleIconButton(
                        "chevron.forward",
                        stringResource(R.string.plan_next),
                        { actions.onWeek(1) },
                        Modifier.testTag("plan-next"),
                    )
                }
                if (ui.today !in ui.days) {
                    RecipeLink(stringResource(R.string.plan_this_week), actions.onThisWeek, Modifier.testTag("plan-today"))
                }
            }
        }
        // A button for each time of day with something to cook today: its dishes are cooked to be ready together.
        for (slot in MealShopping.Slot.entries.filter { slot -> ui.cookToday.any { it.meal.meal.slot == slot } }) {
            item(key = "cook-${slot.id}") {
                RecipeAction(
                    if (slot == MealShopping.Slot.OTHER) {
                        stringResource(R.string.plan_cook_meal)
                    } else {
                        stringResource(R.string.plan_cook_slot, slotTitle(slot))
                    },
                    "frying.pan",
                    { actions.onCookToday(slot) },
                    Modifier.testTag("plan-cook-${slot.id}"),
                    enabled = !ui.opening,
                )
            }
        }
        ui.cookingProblem?.let { problem ->
            item(key = "cooking-problem") {
                BasicText(
                    stringResource(
                        when (problem) {
                            CookingProblem.NOTHING_TO_FOLLOW -> R.string.plan_cook_nothing
                            CookingProblem.LEFT_OUT -> R.string.plan_cook_left_out
                        },
                    ),
                    Modifier.testTag("plan-cooking-problem"),
                    style = appText(13f, WarningText.color()),
                )
            }
        }
        for (day in ui.days) {
            val meals = ui.meals.filter { it.meal.meal.date == day }
            item(key = "day-$day") {
                // One title: a header's detail text grows far past its title at large text sizes.
                val title = mealDayTitle(day)
                StyleSectionTitle(
                    if (day == ui.today) stringResource(R.string.plan_today, title) else title,
                    Modifier.padding(top = 8.dp),
                )
            }
            items(meals, key = { "meal-${it.id}" }) { meal -> MealRow(meal, ui.canEdit, actions) }
            if (ui.canEdit) {
                item(key = "add-$day") {
                    val spoken = stringResource(R.string.plan_add_on, mealDayTitle(day))
                    RecipeLink(
                        stringResource(R.string.plan_add_meal),
                        { actions.onAdd(day) },
                        Modifier.semanticsLabel(spoken).testTag("plan-add-$day"),
                    )
                }
            } else if (meals.isEmpty()) {
                item(key = "none-$day") {
                    BasicText(
                        stringResource(R.string.plan_nothing),
                        Modifier.heightIn(min = 32.dp),
                        style = recipeSecondary(),
                    )
                }
            }
        }
        item(key = "shopping-title") { StyleSectionTitle(stringResource(R.string.plan_shopping), Modifier.padding(top = 8.dp)) }
        items(ui.shoppingLists, key = { "list-${it.id}" }) { list ->
            RecipeRow(
                list.name,
                null,
                { actions.onOpenList(list.id) },
                Modifier.testTag("plan-shopping-list-${list.name}"),
                symbol = "cart",
            )
        }
        if (!ui.plan.isSharedViewer) {
            item(key = "shopping") {
                RecipeAction(
                    stringResource(if (ui.shoppingLists.isEmpty()) R.string.plan_make_list else R.string.plan_update_list),
                    "cart.badge.plus",
                    actions.onShopping,
                    Modifier.testTag("plan-shopping"),
                    enabled = ui.meals.any { it.meal.meal.link != null && !it.meal.item.isChecked },
                )
            }
        }
        if (ui.meals.all { it.meal.meal.link == null }) {
            item(key = "shopping-hint") { BasicText(stringResource(R.string.plan_shopping_hint), style = recipeSecondary()) }
        }
        kitchenSections(kitchen, onOpenRecipe)
    }
}

@Composable
private fun MealRow(
    meal: PlanMeal,
    canEdit: Boolean,
    actions: PlanActions,
) {
    val planned = meal.meal.meal
    val servings = planned.servings?.let { pluralStringResource(R.plurals.plan_servings, it, it) }
    val cook =
        meal.cook?.let {
            if (it.isMe) stringResource(R.string.plan_you_cook) else stringResource(R.string.plan_cooks, it.displayName)
        }
    val eaten = stringResource(R.string.plan_eaten).takeIf { meal.meal.item.isChecked }
    val detail = listOfNotNull(slotTitle(planned.slot), servings, cook, eaten).joinToString(" · ")
    val start = stringResource(R.string.recipe_start_cooking)
    val change = stringResource(R.string.plan_change)
    val earlier = stringResource(R.string.plan_earlier)
    val later = stringResource(R.string.plan_later)
    val remove = stringResource(R.string.plan_remove_menu)
    var menu by remember { mutableStateOf(false) }
    RecipeRow(meal.title, detail, { actions.onOpenMeal(meal.id) }, Modifier.testTag("plan-meal-${meal.title}")) {
        if (canEdit) {
            Box {
                StyleIconButton(
                    "ellipsis",
                    stringResource(R.string.plan_more_for, meal.title),
                    { menu = true },
                    Modifier.testTag("plan-meal-menu-${meal.title}"),
                )
                ContextMenu(
                    menu,
                    onDismiss = { menu = false },
                    entries =
                        listOfNotNull(
                            MenuEntry(start, "frying.pan") { actions.onCookMeal(meal.id) }.takeIf { meal.canCook },
                            MenuEntry(change, "pencil") { actions.onOpenMeal(meal.id) },
                            MenuEntry(earlier, "arrow.up") { actions.onMoveDay(meal.id, -1) },
                            MenuEntry(later, "arrow.down") { actions.onMoveDay(meal.id, 1) },
                            MenuEntry(remove, "trash", destructive = true) { actions.onRemove(meal.id) },
                        ),
                )
            }
        }
    }
}
