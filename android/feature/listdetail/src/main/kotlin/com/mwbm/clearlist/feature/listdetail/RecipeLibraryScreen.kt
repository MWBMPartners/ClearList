package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.ProjectEdits
import com.mwbm.clearlist.core.featureslogic.RecipeReading
import com.mwbm.clearlist.core.featureslogic.RecipeSearch
import com.mwbm.clearlist.core.featureslogic.ingredientLines
import com.mwbm.clearlist.core.featureslogic.tags
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ProjectType
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.network.AuthClient
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.util.UUID
import javax.inject.Inject

/** What the library shows: the meal plans, and every recipe on the device. */
@Immutable
internal data class LibraryUi(
    val plans: List<ClearList>,
    val recipes: List<Recipe>,
)

/** ClearList V2's recipe library (BRIEF §2.7; iOS `RecipeLibraryView`, ViewsRecipeLibrary.swift). */
@HiltViewModel
public class RecipeLibraryViewModel
    @Inject
    constructor(
        store: ListStore,
        private val repository: ListRepository,
        private val auth: AuthClient,
        private val clock: Clock,
    ) : ViewModel() {
        private val scope: String = auth.account.value.lease.scope

        internal val state: StateFlow<LibraryUi?> =
            combine(store.activeLists(scope), store.recipes(scope)) { lists, recipes ->
                LibraryUi(mealPlans(lists, scope), recipes)
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(RECIPE_SUBSCRIBED_MILLIS), null)

        private var making = false

        /** "Plan This Week's Meals": a new meal plan, once however often it is tapped. */
        internal fun newPlan(
            name: String,
            onMade: (UUID) -> Unit,
        ) {
            if (making) return
            making = true
            viewModelScope.launch {
                val made = repository.createList(newMealPlan(name, auth, clock))
                onMade(made.id)
                making = false
            }
        }
    }

internal const val RECIPE_SUBSCRIBED_MILLIS = 5_000L

/** The meal plans [scope] can see, in Home's order. */
internal fun mealPlans(
    lists: List<ClearList>,
    scope: String,
): List<ClearList> =
    ListDetail.inHomeOrder(
        lists.filter {
            it.isProject && it.projectKind == ProjectType.MEAL_PLAN && !it.isArchived && !it.isTemplate && it.isVisible(scope)
        },
    )

internal fun newMealPlan(
    name: String,
    auth: AuthClient,
    clock: Clock,
): ClearList {
    val backup = if (auth.isAuthenticated) auth.accountLease.scope else ClearList.UNASSIGNED_SCOPE
    return ProjectEdits.create(name, ProjectType.MEAL_PLAN, date = null, budget = null, backupScope = backup, now = clock.instant())
}

/** The library. [onOpenInbox] null while smart filing is off. */
@Composable
public fun RecipeLibraryScreen(
    onBack: () -> Unit,
    onOpenRecipe: (UUID) -> Unit,
    onOpenPlan: (UUID) -> Unit,
    onOpenInbox: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val viewModel = hiltViewModel<RecipeLibraryViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    var writing by rememberSaveable { mutableStateOf(false) }
    var way by rememberSaveable { mutableStateOf<RecipeWay?>(null) }
    var home by rememberSaveable { mutableStateOf(false) }
    val planName = stringResource(R.string.recipes_new_plan_name)
    if (home) {
        PantryScreen({ home = false }, modifier)
        return
    }
    RecipeLibraryContent(
        state ?: return,
        onBack = onBack,
        onOpenRecipe = onOpenRecipe,
        onOpenPlan = onOpenPlan,
        onNewPlan = { viewModel.newPlan(planName, onOpenPlan) },
        onWrite = { writing = true },
        onImport = { way = it },
        onOpenInbox = onOpenInbox,
        onHome = { home = true },
        modifier = modifier,
    )
    if (writing) {
        NewRecipeSheet(onDismiss = { writing = false }) {
            writing = false
            onOpenRecipe(it)
        }
    }
    way?.let { chosen ->
        RecipeImportSheets(chosen, onDismiss = { way = null }) {
            way = null
            onOpenRecipe(it)
        }
    }
}

@Composable
internal fun RecipeLibraryContent(
    ui: LibraryUi,
    onBack: () -> Unit,
    onOpenRecipe: (UUID) -> Unit,
    onOpenPlan: (UUID) -> Unit,
    onNewPlan: () -> Unit,
    onWrite: () -> Unit,
    onImport: (RecipeWay) -> Unit,
    onOpenInbox: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onHome: () -> Unit = {},
) {
    var search by rememberSaveable { mutableStateOf("") }
    var favouritesOnly by rememberSaveable { mutableStateOf(false) }
    val shown =
        remember(ui.recipes, search, favouritesOnly) {
            ui.recipes.filter {
                (!favouritesOnly || it.isFavourite) &&
                    (search.isEmpty() || RecipeSearch.matches(search, it.name, it.ingredientLines, it.tags))
            }
        }
    val add = stringResource(R.string.recipes_add)
    val byHand = stringResource(R.string.recipes_add_hand)
    val link = stringResource(R.string.recipes_way_link)
    val text = stringResource(R.string.recipes_way_text)
    val photo = stringResource(R.string.recipes_way_photo)
    val inbox = stringResource(R.string.recipes_add_inbox)
    val searchLabel = stringResource(R.string.recipes_search)
    val favourite = stringResource(R.string.recipes_favourite)
    var menu by remember { mutableStateOf(false) }
    RecipeScaffold(
        stringResource(R.string.recipes_title),
        "recipe-library",
        onBack,
        modifier,
        actions = {
            Box {
                StyleIconButton("plus", add, { menu = true }, Modifier.testTag("recipes-add"))
                ContextMenu(
                    menu,
                    onDismiss = { menu = false },
                    entries =
                        listOfNotNull(
                            MenuEntry(byHand, "pencil", tag = "recipes-add-hand", onClick = onWrite),
                            MenuEntry(link, "link", tag = "recipes-add-link") { onImport(RecipeWay.LINK) },
                            MenuEntry(text, "doc.on.clipboard", tag = "recipes-add-text") { onImport(RecipeWay.TEXT) },
                            MenuEntry(photo, "photo", tag = "recipes-add-photo") { onImport(RecipeWay.PHOTO) },
                            onOpenInbox?.let { MenuEntry(inbox, "tray", tag = "recipes-add-inbox", onClick = it) },
                        ),
                )
            }
        },
    ) {
        item(key = "search") {
            RecipeCard { RecipeField(searchLabel, search, { search = it }, "recipes-search") }
        }
        if (search.isEmpty()) {
            item(key = "plans-title") { StyleSectionTitle(stringResource(R.string.recipes_meal_plans), Modifier.padding(top = 8.dp)) }
            items(ui.plans, key = { "plan-${it.id}" }) { plan ->
                RecipeRow(plan.name, null, { onOpenPlan(plan.id) }, Modifier.testTag("recipes-plan-${plan.name}"), symbol = "calendar")
            }
            if (ui.plans.isEmpty()) {
                item(key = "new-plan") {
                    RecipeAction(
                        stringResource(R.string.recipes_new_plan),
                        "calendar.badge.plus",
                        onNewPlan,
                        Modifier.testTag("recipes-new-plan"),
                    )
                }
            }
            item(key = "home") {
                RecipeRow(
                    stringResource(R.string.recipes_pantry),
                    null,
                    onHome,
                    Modifier.padding(top = 8.dp).testTag("recipes-pantry"),
                    symbol = "house",
                )
            }
        }
        item(key = "recipes-title") { StyleSectionTitle(stringResource(R.string.recipes_title), Modifier.padding(top = 8.dp)) }
        item(key = "favourites") {
            RecipeTick(
                stringResource(R.string.recipes_favourites),
                null,
                favouritesOnly,
                { favouritesOnly = !favouritesOnly },
                Modifier.testTag("recipes-favourites"),
            )
        }
        if (ui.recipes.isEmpty()) {
            item(key = "none") {
                RecipeNotice(stringResource(R.string.recipes_none_title), stringResource(R.string.recipes_none_body))
            }
        } else if (shown.isEmpty()) {
            item(key = "no-match") {
                val none = if (favouritesOnly && search.isEmpty()) R.string.recipes_no_favourites else R.string.recipes_no_match
                RecipeCard {
                    androidx.compose.foundation.text
                        .BasicText(stringResource(none), style = recipeSecondary())
                }
            }
        }
        items(shown, key = { "recipe-${it.id}" }) { recipe ->
            val detail = (recipe.tags + listOfNotNull(recipe.sourceUrl?.let(RecipeReading::host))).joinToString(" · ")
            RecipeRow(recipe.name, detail, { onOpenRecipe(recipe.id) }, Modifier.testTag("recipe-row-${recipe.name}")) {
                if (recipe.isFavourite) {
                    Box(Modifier.padding(end = 14.dp).semanticsLabel(favourite)) {
                        Symbol("heart.fill", 17f, com.mwbm.clearlist.core.designsystem.ClearlistTheme.colors.accent)
                    }
                }
            }
        }
    }
}
