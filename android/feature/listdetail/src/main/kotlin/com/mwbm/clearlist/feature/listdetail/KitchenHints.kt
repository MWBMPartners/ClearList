package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.clickable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.data.KitchenSource
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.MealPlanner
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.designsystem.component.PageChevron
import com.mwbm.clearlist.core.designsystem.component.PageNote
import com.mwbm.clearlist.core.designsystem.component.PageRow
import com.mwbm.clearlist.core.designsystem.component.PageSection
import com.mwbm.clearlist.core.featureslogic.Kitchen
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.network.AuthClient
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

// The price estimate, "use up what you bought" and "probably at home" (ClearList V2 Phase 6; iOS ViewsKitchenHints.swift). All
// are hints: they show nothing without something to show, and change nothing. Words are OWNER REVIEW.

@Immutable
internal data class KitchenUi(
    val estimate: Kitchen.Estimate? = null,
    val reuse: List<Kitchen.Reuse> = emptyList(),
    /** By ingredient key. */
    val atHome: Map<String, Kitchen.Hint> = emptyMap(),
)

/** Works out the hints for a recipe's page, a week's plan and the shopping sheet. */
@HiltViewModel
public class KitchenViewModel
    @Inject
    constructor(
        private val source: KitchenSource,
        private val auth: AuthClient,
        engine: SharedListSyncEngine,
        repository: ListRepository,
    ) : ViewModel() {
        private val planner = MealPlanner(engine, repository)
        private val current = MutableStateFlow(KitchenUi())
        internal val state: StateFlow<KitchenUi> = current.asStateFlow()

        private val scope: String get() = auth.account.value.lease.scope

        /** One recipe's page; [recipeId] is left out of what would use up the same things. */
        internal fun recipe(
            document: RecipeDocument,
            recipeId: UUID,
        ) {
            viewModelScope.launch {
                val facts = source.facts()
                val candidates = source.savedDishes(scope, source.plannedRecipes(scope))
                current.update { ui ->
                    ui.copy(
                        estimate = facts.estimate(document.ingredients.filter { !it.optional }.map { it.name }),
                        reuse = facts.reuse(document.ingredients.map { it.name }, candidates, setOf(recipeId.toString())),
                    )
                }
            }
        }

        /** A week's estimate and what else would use up what was bought. Eaten meals cost nothing more. */
        internal fun week(meals: List<PlanMeal>) {
            viewModelScope.launch {
                val found = planner.recipesFor(meals.filter { !it.meal.item.isChecked }.map { it.meal to it.source }).meals
                val facts = source.facts()
                val planned = meals.mapNotNullTo(HashSet()) { (it.source as? MealPlanner.Source.Mine)?.recipe?.id }
                val candidates = source.savedDishes(scope, planned)
                val ingredients = found.flatMap { it.document.ingredients }
                current.update { ui ->
                    ui.copy(
                        estimate = facts.estimate(ingredients.filter { !it.optional }.map { it.name }),
                        reuse = facts.reuse(ingredients.map { it.name }, candidates, planned.mapTo(HashSet()) { it.toString() }),
                    )
                }
            }
        }

        /** What is probably at home of the shopping sheet's lines. */
        internal fun atHome(names: List<String>) {
            viewModelScope.launch {
                val facts = source.facts()
                current.update { it.copy(atHome = facts.atHome(names)) }
            }
        }
    }

/** "Use up what you bought" and the price estimate, at the foot of a recipe or a week. */
@Composable
internal fun KitchenSections(
    ui: KitchenUi,
    onOpen: (UUID) -> Unit,
) {
    if (ui.reuse.isNotEmpty()) {
        PageSection(stringResource(R.string.kitchen_use_up)) {
            for (found in ui.reuse) {
                PageRow(
                    if (found.planned) stringResource(R.string.kitchen_on_plan, found.name) else found.name,
                    Modifier
                        .clickable(role = Role.Button) { onOpen(UUID.fromString(found.id)) }
                        .semantics(mergeDescendants = true) {}
                        .testTag("kitchen-reuse-${found.name}"),
                    detail = stringResource(R.string.kitchen_uses, Kitchen.andList(found.shared), Kitchen.ago(found.days)),
                ) { PageChevron() }
            }
        }
    }
    val estimate = ui.estimate ?: return
    val amount = MinorUnits.text(estimate.minor, estimate.currency, LocalLocale.current.platformLocale)
    val about = stringResource(R.string.kitchen_about, amount)
    val detail = stringResource(R.string.kitchen_estimate_detail, estimate.priced, estimate.of, Kitchen.age(estimate.oldestDays))
    PageNote("$about. $detail", Modifier.testTag("kitchen-estimate"))
}
