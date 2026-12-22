package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.MealPlanner
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.ask.AskReview
import com.mwbm.clearlist.core.featureslogic.AskText
import com.mwbm.clearlist.core.featureslogic.AskWord
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.MealWeek
import com.mwbm.clearlist.core.featureslogic.PlannedMeal
import com.mwbm.clearlist.core.featureslogic.RecipeForm
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ErrorText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import javax.inject.Inject
import kotlin.coroutines.cancellation.CancellationException

// What an Ask ClearList card opens (ClearList V2 G5; iOS ViewsAskReview.swift): the recipe editor, a meal to check, or
// Review Project. Nothing is saved until Save.

/** [onSaved] with the words for the card and the list to open, if there is one. */
@Composable
public fun AskReviewSheet(
    review: AskReview,
    onSaved: (AskText, UUID?) -> Unit,
    onDismiss: () -> Unit,
) {
    when (val kind = review.kind) {
        is AskReview.Kind.Recipe -> {
            val viewModel = hiltViewModel<RecipeEditorViewModel>(key = "recipe-editor/ask-${review.key}")
            val editor by viewModel.state.collectAsStateWithLifecycle()
            var title by remember { mutableStateOf(kind.document.title) }
            editor?.let { title = it.form.title.trim() }
            LaunchedEffect(review.key) {
                viewModel.start(
                    kind.document,
                    RecipeForm.of(kind.document, emptyList(), "Suggested by Ask ClearList. Check it before cooking."),
                )
            }
            RecipeEditorSheet(viewModel, onDismiss) { onSaved(AskText.of(AskWord.SAVED_RECIPE, title), null) }
        }

        is AskReview.Kind.Meal -> MealReviewSheet(review.key, kind, onSaved, onDismiss)

        is AskReview.Kind.Dinner ->
            DinnerReviewSheet(
                sheetKey = review.key,
                projectId = kind.projectId,
                suggestion = kind.draft,
                onSaved = { project -> onSaved(AskText.of(AskWord.SAVED, project.name), project.id) },
                onDismiss = onDismiss,
            )
    }
}

internal data class MealReviewUi(
    val loaded: Boolean = false,
    val plans: List<ClearList> = emptyList(),
    val recipe: Recipe? = null,
    val working: Boolean = false,
    val failure: String? = null,
)

/** Puts a suggested meal on a meal plan, made if the person asks for a new one. */
@HiltViewModel
public class MealReviewViewModel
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
        private val recipeId = MutableStateFlow<UUID?>(null)
        private val progress = MutableStateFlow(false to null as String?)

        internal val state: StateFlow<MealReviewUi> =
            combine(store.activeLists(scope), store.recipes(scope), recipeId, progress) { lists, recipes, id, progress ->
                MealReviewUi(
                    loaded = true,
                    plans = mealPlans(lists, scope).filter { !it.isSharedViewer },
                    recipe = recipes.firstOrNull { it.id == id },
                    working = progress.first,
                    failure = progress.second,
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(RECIPE_SUBSCRIBED_MILLIS), MealReviewUi())

        internal fun show(recipe: UUID?) {
            recipeId.value = recipe
        }

        /** [planId] null makes a plan named [newPlanName], taken away again if the meal can't be added. */
        internal fun save(
            planId: UUID?,
            recipe: Recipe?,
            title: String,
            day: String,
            slot: MealShopping.Slot,
            newPlanName: String,
            refused: String,
            onSaved: (ClearList) -> Unit,
        ) {
            if (progress.value.first) return
            progress.value = true to null
            viewModelScope.launch {
                var made: ClearList? = null
                try {
                    val lists = store.activeLists(scope).first()
                    val plan =
                        lists.firstOrNull { it.id == planId }
                            ?: repository.createList(newMealPlan(newPlanName, auth, clock)).also { made = it }
                    val added =
                        if (recipe != null) {
                            planner.planRecipe(plan, recipe, day, slot, null)
                            true
                        } else {
                            planner.add(plan, PlannedMeal(day, slot, null), title) != null
                        }
                    if (added) {
                        progress.value = false to null
                        onSaved(plan)
                    } else {
                        made?.let { repository.deleteList(it) }
                        progress.value = false to refused
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    made?.let { repository.deleteList(it) }
                    progress.value = false to ErrorText.message(e)
                }
            }
        }
    }

@Composable
private fun MealReviewSheet(
    key: String,
    meal: AskReview.Kind.Meal,
    onSaved: (AskText, UUID?) -> Unit,
    onDismiss: () -> Unit,
) {
    val viewModel = hiltViewModel<MealReviewViewModel>(key = "meal-review/$key")
    val ui by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(key) { viewModel.show(meal.recipeId) }
    var picked by rememberSaveable(key) { mutableStateOf<String?>(null) }
    var chose by rememberSaveable(key) { mutableStateOf(false) }
    var title by rememberSaveable(key) { mutableStateOf(meal.title) }
    var day by rememberSaveable(key) { mutableStateOf(meal.day) }
    var slot by rememberSaveable(key) { mutableStateOf(meal.slot) }
    var usesRecipe by rememberSaveable(key) { mutableStateOf(true) }
    val planId = if (chose) ui.plans.firstOrNull { it.id.toString() == picked }?.id else ui.plans.firstOrNull()?.id
    val recipe = ui.recipe.takeIf { usesRecipe }
    val newName = stringResource(R.string.meal_review_plan_name)
    val refused = stringResource(R.string.meal_review_refused)
    RecipeSheet(
        stringResource(R.string.meal_review),
        cancelTag = "meal-review-cancel",
        onDismiss = onDismiss,
        tag = "meal-review",
        confirm =
            SheetConfirm(
                stringResource(R.string.dinner_save),
                "meal-review-save",
                enabled = ui.loaded && !ui.working && (recipe != null || title.isNotBlank()),
            ) {
                viewModel.save(planId, recipe, title, day, slot, newName, refused) { plan ->
                    onSaved(AskText.of(AskWord.ADDED_TO, plan.name), plan.id)
                }
            },
    ) {
        ui.failure?.let { WarningLine(it, "meal-review-problem") }
        RecipeCard {
            val new = stringResource(R.string.meal_review_new_plan)
            RecipeChoice<String?>(
                stringResource(R.string.meal_review_plan),
                planId?.toString(),
                ui.plans.map { it.id.toString() as String? to it.name } + (null to new),
                {
                    picked = it
                    chose = true
                },
                "meal-review-plan",
            )
            if (recipe != null) {
                BasicText(
                    stringResource(R.string.meal_review_recipe, recipe.name),
                    style = recipeSecondary(),
                )
                RecipeLink(stringResource(R.string.meal_review_not_recipe), { usesRecipe = false })
            } else {
                RecipeField(stringResource(R.string.meal_review_meal), title, { title = it }, "meal-review-title")
            }
            var picking by remember { mutableStateOf(false) }
            RecipeChoiceRow(stringResource(R.string.meal_review_day), mealDayTitle(day), "meal-review-day", true) { picking = true }
            if (picking) DayDialog(day, { day = it }) { picking = false }
            RecipeChoice(
                stringResource(R.string.meal_review_slot),
                slot,
                MealShopping.Slot.entries.map { it to slotTitle(it) },
                { slot = it },
                "meal-review-slot",
            )
        }
    }
}

/** The calendar, on a "yyyy-MM-dd" day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DayDialog(
    day: String,
    onDay: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val start = (MealWeek.date(day) ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    val state = rememberDatePickerState(initialSelectedDateMillis = start)
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton({
                state.selectedDateMillis?.let { onDay(MealWeek.day(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate())) }
                onDismiss()
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.recipe_cancel)) } },
    ) {
        DatePicker(state)
    }
}
