package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.LocalPageHex
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.PageAction
import com.mwbm.clearlist.core.designsystem.component.PageChevron
import com.mwbm.clearlist.core.designsystem.component.PageNote
import com.mwbm.clearlist.core.designsystem.component.PageRow
import com.mwbm.clearlist.core.designsystem.component.PageRows
import com.mwbm.clearlist.core.designsystem.component.PageScreen
import com.mwbm.clearlist.core.designsystem.component.PageSection
import com.mwbm.clearlist.core.designsystem.component.PageTitle
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.bodySize
import com.mwbm.clearlist.core.designsystem.component.isLargeText
import com.mwbm.clearlist.core.designsystem.component.pageColors
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.MealWeek
import com.mwbm.clearlist.core.featureslogic.RecipeHue
import com.mwbm.clearlist.core.model.ClearList
import java.time.temporal.ChronoUnit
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
    PageScreen(
        modifier.testTag("meal-plan-page"),
        bar = { PlanBar(ui.plan, actions) },
    ) {
        CompositionLocalProvider(LocalPageHex provides ui.plan.accentColorHex) {
            Week(ui, actions)
            PageRows(
                ui.days,
                hex = { day ->
                    ui.meals.firstOrNull { it.meal.meal.date == day && it.meal.meal.link != null }?.let { RecipeHue.hex(it.title) }
                },
            ) { day -> DayRow(day, ui, actions) }
            Shopping(ui, actions)
            KitchenSections(kitchen, onOpenRecipe)
        }
    }
}

@Composable
private fun PlanBar(
    plan: ClearList,
    actions: PlanActions,
) {
    val more = stringResource(R.string.project_more)
    val details = stringResource(R.string.plan_details)
    val edit = stringResource(R.string.project_edit)
    val share = stringResource(R.string.project_share)
    val asList = stringResource(R.string.project_open_list)
    var menu by remember { mutableStateOf(false) }
    RecipeBar("${plan.emoji} ${plan.name}", "meal-plan-page", actions.onBack) {
        StyleIconButton(
            "chevron.backward",
            stringResource(R.string.plan_previous),
            { actions.onWeek(-1) },
            Modifier.testTag("plan-previous"),
        )
        StyleIconButton("chevron.forward", stringResource(R.string.plan_next), { actions.onWeek(1) }, Modifier.testTag("plan-next"))
        Box {
            StyleIconButton("ellipsis", more, { menu = true }, Modifier.testTag("plan-more"))
            ContextMenu(
                menu,
                onDismiss = { menu = false },
                entries =
                    listOfNotNull(
                        MenuEntry(details, "checklist", tag = "plan-details", onClick = actions.onDetails),
                        MenuEntry(edit, "pencil", tag = "plan-edit", onClick = actions.onEdit).takeIf { !plan.isSharedViewer },
                        MenuEntry(share, "person.2", tag = "plan-share", onClick = actions.onShare),
                        MenuEntry(asList, "list.bullet", tag = "plan-open-list", onClick = actions.onOpenAsList),
                    ),
            )
        }
    }
}

/** "This Week" and its dates, the way back to it, and what went wrong. */
@Composable
private fun Week(
    ui: PlanUi,
    actions: PlanActions,
) {
    val first = dayText(ui.days.first(), "dMMM")
    val today = MealWeek.date(ui.today)
    // Today's place counted from the shown week's first day: 0..6 is this week.
    val since = MealWeek.date(ui.days.first())?.let { start -> today?.let { ChronoUnit.DAYS.between(start, it) } } ?: 0
    val away = Math.floorDiv(since, DAYS_A_WEEK)
    val title =
        when (away) {
            0L -> stringResource(R.string.plan_this_week)
            -1L -> stringResource(R.string.plan_next_week)
            1L -> stringResource(R.string.plan_last_week)
            else -> stringResource(R.string.plan_week_of, first)
        }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        CompositionLocalProvider(LocalPageHex provides null) {
            PageTitle(
                title,
                Modifier.testTag("plan-week"),
                detail = stringResource(R.string.plan_week_to, first, dayText(ui.days.last(), "dMMM")),
            )
        }
        if (away != 0L) {
            Box(
                Modifier.heightIn(min = 44.dp).clickable(role = Role.Button, onClick = actions.onThisWeek).testTag("plan-today"),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicText(stringResource(R.string.plan_back), style = appText(15f, pageColors().accent, FontWeight.SemiBold))
            }
        }
        ui.failure?.let { PageNote(it, warning = true) }
        ui.cookingProblem?.let { problem ->
            val words =
                when (problem) {
                    CookingProblem.NOTHING_TO_FOLLOW -> R.string.plan_cook_nothing
                    CookingProblem.LEFT_OUT -> R.string.plan_cook_left_out
                }
            PageNote(stringResource(words), Modifier.testTag("plan-cooking-problem"), warning = true)
        }
    }
}

private const val DAYS_A_WEEK = 7L

/** A day's date, its meals (each with "Cook" when today's) and the way to add one. */
@Composable
private fun DayRow(
    day: String,
    ui: PlanUi,
    actions: PlanActions,
) {
    val tokens = ClearlistTheme.tokens
    val meals = ui.meals.filter { it.meal.meal.date == day }
    val height = if (tokens.style == ClearlistStyle.COMPACT) 48.dp else 62.dp
    val pad = Modifier.fillMaxWidth().heightIn(min = height).padding(vertical = 6.dp)
    val mealsColumn: @Composable (Modifier) -> Unit = { column ->
        Column(column) {
            if (meals.isEmpty()) {
                Box(Modifier.heightIn(min = 44.dp), contentAlignment = Alignment.CenterStart) {
                    BasicText(stringResource(R.string.plan_nothing), style = appText(tokens.bodySize, tokens.colors.textSecondary))
                }
            }
            for (meal in meals) {
                // The meal and "Cook" side by side while they fit.
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    MealRow(meal, ui.canEdit, actions)
                    val slot = meal.meal.meal.slot
                    if (day == ui.today && ui.cookToday.firstOrNull { it.meal.meal.slot == slot }?.id == meal.id) {
                        CookButton(slot, !ui.opening) { actions.onCookToday(slot) }
                    }
                }
            }
        }
    }
    if (isLargeText()) {
        Column(pad, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            DayDate(day, day == ui.today)
            mealsColumn(Modifier.fillMaxWidth())
            if (ui.canEdit) AddButton(day, meals.isEmpty(), actions)
        }
    } else {
        Row(pad, horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            DayDate(day, day == ui.today)
            mealsColumn(Modifier.weight(1f))
            if (ui.canEdit) AddButton(day, meals.isEmpty(), actions)
        }
    }
}

/** "Fri" over "25"; today in the accent. */
@Composable
private fun DayDate(
    day: String,
    isToday: Boolean,
) {
    val tokens = ClearlistTheme.tokens
    val ledger = tokens.style == ClearlistStyle.LEDGER
    val ink = if (isToday) pageColors(LocalPageHex.current).accent else tokens.colors.textSecondary
    val (size, weight) =
        when (tokens.style) {
            ClearlistStyle.LEDGER -> 28f to FontWeight.Light
            ClearlistStyle.COMPACT -> 15f to FontWeight.Bold
            else -> 20f to FontWeight.Bold
        }
    val title = mealDayTitle(day)
    val spoken = if (isToday) stringResource(R.string.plan_today, title) else title
    Column(
        Modifier.widthIn(min = 38.dp).clearAndSetSemantics {
            contentDescription = spoken
            heading()
        },
        horizontalAlignment = if (ledger) Alignment.Start else Alignment.CenterHorizontally,
    ) {
        BasicText(dayText(day, "EEE"), style = appText(12f, ink, FontWeight.SemiBold))
        BasicText(dayText(day, "d"), style = AppFont.appNumber(size, weight).copy(color = ink))
    }
}

@Composable
private fun CookButton(
    slot: MealShopping.Slot,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val shape = RoundedCornerShape(tokens.metrics.fieldRadius)
    val spoken =
        if (slot == MealShopping.Slot.OTHER) {
            stringResource(R.string.plan_cook_today_meal)
        } else {
            stringResource(R.string.plan_cook_today_slot, slotTitle(slot).lowercase())
        }
    Box(
        Modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .background(tokens.colors.cta, shape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = spoken }
            .testTag("plan-cook-${slot.id}")
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            stringResource(R.string.plan_cook),
            Modifier.clearAndSetSemantics {},
            style = appText(15f, tokens.colors.onCta, FontWeight.SemiBold),
        )
    }
}

@Composable
private fun AddButton(
    day: String,
    empty: Boolean,
    actions: PlanActions,
) {
    val spoken = stringResource(R.string.plan_add_on, mealDayTitle(day))
    Box(
        Modifier
            .size(44.dp)
            .clickable(role = Role.Button) { actions.onAdd(day) }
            .semantics { contentDescription = spoken }
            .testTag("plan-add-$day"),
        contentAlignment = Alignment.Center,
    ) {
        Symbol("plus", 18f, if (empty) pageColors().accent else ClearlistTheme.colors.textTertiary)
    }
}

/** A meal: a tap opens it, and a long press offers what else can be done with it. */
@Composable
private fun MealRow(
    meal: PlanMeal,
    canEdit: Boolean,
    actions: PlanActions,
) {
    val planned = meal.meal.meal
    val servings = planned.servings?.let { stringResource(R.string.plan_serves, it) }
    val cook =
        meal.cook?.let {
            if (it.isMe) stringResource(R.string.plan_you_cook) else stringResource(R.string.plan_cooks, it.displayName)
        }
    val eaten = stringResource(R.string.plan_eaten).takeIf { meal.meal.item.isChecked }
    val detail = listOfNotNull(slotTitle(planned.slot), servings, cook, eaten).joinToString(", ")
    val start = stringResource(R.string.recipe_start_cooking)
    val earlier = stringResource(R.string.plan_earlier)
    val later = stringResource(R.string.plan_later)
    val remove = stringResource(R.string.plan_remove_menu)
    var menu by remember { mutableStateOf(false) }
    val entries =
        listOfNotNull(MenuEntry(start, "frying.pan") { actions.onCookMeal(meal.id) }.takeIf { meal.canCook }) +
            if (canEdit) {
                listOf(
                    MenuEntry(earlier, "arrow.up") { actions.onMoveDay(meal.id, -1) },
                    MenuEntry(later, "arrow.down") { actions.onMoveDay(meal.id, 1) },
                    MenuEntry(remove, "trash", destructive = true) { actions.onRemove(meal.id) },
                )
            } else {
                emptyList()
            }
    // As wide as its words, so "Cook" can stand beside it.
    Box(Modifier.width(IntrinsicSize.Max).padding(end = 8.dp)) {
        CompositionLocalProvider(LocalPageHex provides planned.link?.let { RecipeHue.hex(meal.title) }) {
            PageRow(
                meal.title,
                Modifier
                    .combinedClickable(
                        role = Role.Button,
                        onLongClickLabel = stringResource(R.string.project_more),
                        onLongClick = { menu = true }.takeIf { entries.isNotEmpty() },
                    ) { actions.onOpenMeal(meal.id) }
                    .testTag("plan-meal-${meal.title}"),
                detail = detail,
                quiet = meal.meal.item.isChecked,
            )
        }
        ContextMenu(menu, onDismiss = { menu = false }, entries = entries)
    }
}

@Composable
private fun Shopping(
    ui: PlanUi,
    actions: PlanActions,
) {
    if (ui.shoppingLists.isEmpty() && ui.plan.isSharedViewer) return
    val tokens = ClearlistTheme.tokens
    val hasRecipes = ui.meals.any { it.meal.meal.link != null }
    PageSection(
        stringResource(R.string.plan_shopping),
        note = stringResource(R.string.plan_shopping_hint).takeIf { !hasRecipes },
    ) {
        for (list in ui.shoppingLists) {
            PageRow(
                list.name,
                Modifier
                    .clickable(role = Role.Button) { actions.onOpenList(list.id) }
                    .semantics(mergeDescendants = true) {}
                    .testTag("plan-shopping-list-${list.name}"),
                detail =
                    if (list.left == 0) {
                        stringResource(R.string.plan_nothing_left)
                    } else {
                        pluralStringResource(R.plurals.plan_to_buy, list.left, list.left)
                    },
                leading = { Symbol("cart", tokens.bodySize, pageColors().accent) },
            ) { PageChevron() }
        }
        if (!ui.plan.isSharedViewer) {
            PageAction(
                stringResource(if (ui.shoppingLists.isEmpty()) R.string.plan_make_list else R.string.plan_update_list),
                "cart.badge.plus",
                actions.onShopping,
                Modifier.testTag("plan-shopping"),
                enabled = ui.meals.any { it.meal.meal.link != null && !it.meal.item.isChecked },
            )
        }
    }
}
