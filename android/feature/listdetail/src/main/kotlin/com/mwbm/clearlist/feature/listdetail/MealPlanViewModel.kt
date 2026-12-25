package com.mwbm.clearlist.feature.listdetail

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.MealPlanner
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.cooking.CookingLauncher
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.CookingDish
import com.mwbm.clearlist.core.featureslogic.CookingRequest
import com.mwbm.clearlist.core.featureslogic.ListAssignments
import com.mwbm.clearlist.core.featureslogic.ListMember
import com.mwbm.clearlist.core.featureslogic.MealShopping
import com.mwbm.clearlist.core.featureslogic.MealWeek
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.assigneeKey
import com.mwbm.clearlist.core.featureslogic.document
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.HouseholdMember
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ErrorText
import com.mwbm.clearlist.core.network.ProjectWire
import com.mwbm.clearlist.core.network.RecipeWire
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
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
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** A planned meal as the page shows it. */
@Immutable
internal data class PlanMeal(
    val meal: MealPlanner.Meal,
    val title: String,
    val source: MealPlanner.Source,
    val cook: AssignablePerson? = null,
    /** The author's choice for a recipe on this shared plan; null when the link isn't one of theirs on the server. */
    val share: RecipeWire.Share? = null,
    /** Its recipe has steps to follow, as far as this device knows: someone else's is read when it is opened. */
    val canCook: Boolean = false,
) {
    val id: UUID get() = meal.item.id
}

/** A week of a meal plan. */
@Immutable
internal data class PlanUi(
    val plan: ClearList,
    /** The seven days shown. */
    val days: List<String>,
    val today: String,
    /** The meals of those days, in order. */
    val meals: List<PlanMeal>,
    val people: List<AssignablePerson>,
    val shoppingLists: List<PlanList>,
    val canEdit: Boolean,
    val failure: String? = null,
    /** Today's uneaten meals that can be cooked, whichever week is shown. */
    val cookToday: List<PlanMeal> = emptyList(),
    /** Cooking is being opened. */
    val opening: Boolean = false,
    val cookingProblem: CookingProblem? = null,
    /** Every meal still in the plan, shown this week or not: an opened one that isn't here was removed. */
    val mealIds: Set<UUID> = emptySet(),
)

/** One of the plan's shopping lists, and how many things on it are still to buy. */
internal data class PlanList(
    val id: UUID,
    val name: String,
    val left: Int,
)

/** Why cooking didn't open with every meal asked for. */
internal enum class CookingProblem { NOTHING_TO_FOLLOW, LEFT_OUT }

/** A week's meal plan (iOS `MealPlanPage` and `MealSheet`, ViewsMealPlanPage.swift and ViewsMealSheets.swift). */
@HiltViewModel(assistedFactory = MealPlanViewModel.Factory::class)
public class MealPlanViewModel
    @AssistedInject
    constructor(
        @Assisted private val planId: UUID,
        private val store: ListStore,
        repository: ListRepository,
        private val engine: SharedListSyncEngine,
        private val auth: AuthClient,
        private val clock: Clock,
        private val cooking: CookingLauncher,
        private val deviceZone: DeviceZone,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(planId: UUID): MealPlanViewModel
        }

        private val scope: String = auth.account.value.lease.scope
        private val planner = MealPlanner(engine, repository)
        private val links = engine.projectLinks

        private val anchor = MutableStateFlow(today())
        private val failure = MutableStateFlow<String?>(null)
        private val opening = MutableStateFlow(Opening())

        private data class Opening(
            val busy: Boolean = false,
            val problem: CookingProblem? = null,
        )

        private fun today(): LocalDate = LocalDate.now(clock.withZone(deviceZone.current()))

        private data class Server(
            val links: Map<UUID, ProjectWire.Links>,
            val recipes: Map<UUID, List<RecipeWire.Linked>>,
            val mine: List<Recipe>,
        )

        private data class People(
            val household: List<HouseholdMember>,
            val members: List<ListMember>,
        )

        private data class Shown(
            val anchor: LocalDate,
            val failure: String?,
        )

        /** The plan was deleted or is no longer shared with this person (iOS "Plan Not Available"). */
        internal val gone: StateFlow<Boolean> =
            combine(store.activeLists(scope), store.archivedLists(scope)) { active, archived ->
                (active + archived).none { it.id == planId }
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(RECIPE_SUBSCRIBED_MILLIS), false)

        internal val state: StateFlow<PlanUi?> =
            combine(
                combine(store.activeLists(scope), store.visibleItems(scope), ::Pair),
                combine(links.links, links.recipes.linked, store.recipes(scope), ::Server),
                combine(store.householdMembers(), engine.members) { household, members ->
                    People(household, members[planId].orEmpty().map { ListMember(it.userId, it.role, it.displayName) })
                },
                combine(anchor, failure, ::Shown),
                opening,
            ) { (lists, items), server, people, shown, opened ->
                val plan = lists.firstOrNull { it.id == planId } ?: return@combine null
                val all = items[plan.key].orEmpty()
                val known = MealPlanner.Server(server.links[planId], server.recipes[planId].orEmpty())
                val recipes = server.mine.associateBy { it.id }
                val days = MealWeek.days(shown.anchor, WeekFields.of(Locale.getDefault()).firstDayOfWeek)
                val assignable =
                    ListAssignments.people(
                        plan,
                        all,
                        people.members.takeIf { plan.isSharedRemotely }.orEmpty(),
                        people.household,
                        auth.currentUserId?.lowercase(),
                        engine.myName,
                    )
                val today = MealWeek.day(today())
                val planned =
                    MealPlanner
                        .meals(all)
                        .filter { it.meal.date in days || it.meal.date == today }
                        .map { meal ->
                            val source = MealPlanner.source(plan, meal.meal, known, recipes)
                            val cook = meal.item.assigneeKey?.let { key -> assignable.firstOrNull { it.id == key } }
                            val share =
                                known.recipes
                                    .firstOrNull { it.mine && it.linkId.toString() == meal.meal.link }
                                    ?.share
                                    ?.takeIf { links.isShared(plan) }
                            PlanMeal(meal, MealPlanner.title(meal, source), source, cook, share, canCook(source))
                        }
                val shopping = MealPlanner.shoppingListIds(plan, known)
                PlanUi(
                    plan = plan,
                    days = days,
                    today = today,
                    meals = planned.filter { it.meal.meal.date in days },
                    people = assignable,
                    shoppingLists =
                        shopping.mapNotNull { id ->
                            lists.firstOrNull { it.id == id && !it.isArchived }?.let { list ->
                                PlanList(list.id, list.name, items[list.key].orEmpty().count { !it.isChecked })
                            }
                        },
                    canEdit = planner.canEdit(plan),
                    failure = shown.failure,
                    cookToday = planned.filter { it.meal.meal.date == today && !it.meal.item.isChecked && it.canCook },
                    opening = opened.busy,
                    cookingProblem = opened.problem,
                    mealIds = MealPlanner.meals(all).mapTo(mutableSetOf()) { it.item.id },
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(RECIPE_SUBSCRIBED_MILLIS), null)

        private fun canCook(source: MealPlanner.Source): Boolean =
            when (source) {
                is MealPlanner.Source.Mine -> {
                    source.recipe.document
                        ?.steps
                        ?.isNotEmpty() == true
                }

                is MealPlanner.Source.Shared -> {
                    true
                }

                MealPlanner.Source.None, MealPlanner.Source.Unavailable -> {
                    false
                }
            }

        /** Today's meals at [slot], to be ready together. */
        internal fun cookToday(slot: MealShopping.Slot) {
            cook(
                state.value
                    ?.cookToday
                    .orEmpty()
                    .filter { it.meal.meal.slot == slot },
            )
        }

        internal fun cookMeal(itemId: UUID) {
            cook(listOfNotNull(meal(itemId)?.takeIf { it.canCook }))
        }

        /** Opens cooking with these meals (iOS `MealPlanPage.cook`). A shared plan is cooked together. */
        private fun cook(meals: List<PlanMeal>) {
            val plan = plan ?: return
            if (meals.isEmpty() || opening.value.busy) return
            opening.value = Opening(busy = true)
            viewModelScope.launch {
                val dishes =
                    meals.mapNotNull { meal ->
                        document(meal.source)
                            ?.takeIf { it.steps.isNotEmpty() }
                            ?.let { CookingDish(it, meal.meal.meal.servings) }
                    }
                opening.value =
                    Opening(
                        problem =
                            when {
                                dishes.isEmpty() -> CookingProblem.NOTHING_TO_FOLLOW
                                dishes.size < meals.size -> CookingProblem.LEFT_OUT
                                else -> null
                            },
                    )
                if (dishes.isNotEmpty()) cooking.open(CookingRequest(dishes, planId = plan.id))
            }
        }

        private suspend fun document(source: MealPlanner.Source): RecipeDocument? =
            when (source) {
                is MealPlanner.Source.Mine -> {
                    source.recipe.document
                }

                is MealPlanner.Source.Shared -> {
                    try {
                        links.recipes
                            .read(source.recipeId)
                            .document
                            ?.let(RecipeDocument::decode)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }

                MealPlanner.Source.None, MealPlanner.Source.Unavailable -> {
                    null
                }
            }

        /** The page appeared: what the plan's members may open is read. */
        internal fun shown() {
            viewModelScope.launch { links.recipes.refresh(planId) }
        }

        internal fun moveWeek(weeks: Long) {
            anchor.update { it.plusWeeks(weeks) }
        }

        internal fun thisWeek() {
            anchor.value = today()
        }

        private val plan: ClearList? get() = state.value?.plan

        private fun meal(itemId: UUID): PlanMeal? = state.value?.meals?.firstOrNull { it.id == itemId }

        internal fun moveDay(
            itemId: UUID,
            days: Long,
        ) {
            val plan = plan ?: return
            val meal = meal(itemId)?.meal?.meal ?: return
            val date = MealWeek.date(meal.date) ?: return
            viewModelScope.launch { planner.change(plan, itemId, meal.changed(date = MealWeek.day(date.plusDays(days)))) }
        }

        internal fun remove(itemId: UUID) {
            val plan = plan ?: return
            viewModelScope.launch { planner.remove(plan, itemId) }
        }

        /** The meal sheet's Save: its day, time, servings and who cooks. */
        internal fun save(
            itemId: UUID,
            edit: MealEdit,
        ) {
            val plan = plan ?: return
            val meal = meal(itemId) ?: return
            val changed = meal.meal.meal.changed(date = edit.date, slot = edit.slot, servings = edit.servings)
            val cook = state.value?.people?.firstOrNull { it.id == edit.cook }
            viewModelScope.launch {
                planner.change(plan, itemId, changed)
                if (edit.cook != meal.cook?.id) planner.assign(plan, itemId, cook)
            }
        }

        internal fun repeat(
            itemId: UUID,
            days: List<String>,
        ) {
            val plan = plan ?: return
            val meal = meal(itemId)?.meal ?: return
            viewModelScope.launch { planner.repeat(plan, meal, days.sorted()) }
        }

        internal fun share(
            itemId: UUID,
            share: RecipeWire.Share,
        ) {
            val plan = plan ?: return
            val meal = meal(itemId) ?: return
            val recipe = (meal.source as? MealPlanner.Source.Mine)?.recipe ?: return
            val link =
                meal.meal.meal.link
                    ?.let(UUID::fromString) ?: return
            failure.value = null
            viewModelScope.launch {
                try {
                    // Every week's meals of this recipe are renamed, not only the ones shown.
                    val meals = MealPlanner.meals(store.visibleItems(scope).first()[plan.key].orEmpty())
                    planner.share(plan, meals, share, recipe.name, link)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure.value = ErrorText.message(e)
                }
            }
        }
    }
