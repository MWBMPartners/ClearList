package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.KitchenSource
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.MealPlanner
import com.mwbm.clearlist.core.data.PantryStore
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ColorMarker
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.PageAction
import com.mwbm.clearlist.core.designsystem.component.PageChips
import com.mwbm.clearlist.core.designsystem.component.PageNote
import com.mwbm.clearlist.core.designsystem.component.PageRow
import com.mwbm.clearlist.core.designsystem.component.PageRows
import com.mwbm.clearlist.core.designsystem.component.PageScreen
import com.mwbm.clearlist.core.designsystem.component.PageSection
import com.mwbm.clearlist.core.designsystem.component.PageTile
import com.mwbm.clearlist.core.designsystem.component.PageTitle
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.pageColors
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.AtHome
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.MealWeek
import com.mwbm.clearlist.core.featureslogic.ProjectEdits
import com.mwbm.clearlist.core.featureslogic.RecipeHue
import com.mwbm.clearlist.core.featureslogic.RecipeLineText
import com.mwbm.clearlist.core.featureslogic.RecipeReading
import com.mwbm.clearlist.core.featureslogic.RecipeSearch
import com.mwbm.clearlist.core.featureslogic.document
import com.mwbm.clearlist.core.featureslogic.ingredientLines
import com.mwbm.clearlist.core.featureslogic.tags
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ProjectType
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import java.time.temporal.WeekFields
import java.util.Locale
import java.util.UUID
import javax.inject.Inject

/** What the library shows: every recipe on the device, the meal plans and what is probably at home. */
@Immutable
internal data class LibraryUi(
    val plans: List<ClearList>,
    val recipes: List<Recipe>,
    /** This week's meals on each plan. */
    val meals: Map<UUID, Int> = emptyMap(),
    /** What each recipe takes, as far as it says. */
    val times: Map<UUID, String> = emptyMap(),
    /** Each recipe's ingredients there are to buy; empty until the estimate is ready. */
    val toBuy: Map<UUID, Int> = emptyMap(),
    val home: AtHome.Page = AtHome.Page(),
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
        private val kitchen: KitchenSource,
        private val prefs: PreferenceStore,
    ) : ViewModel() {
        private val scope: String = auth.account.value.lease.scope
        private val home = MutableStateFlow(AtHome.Page())

        internal val state: StateFlow<LibraryUi?> =
            combine(store.activeLists(scope), store.recipes(scope), store.visibleItems(scope), home) { lists, recipes, items, home ->
                val plans = mealPlans(lists, scope)
                val today = LocalDate.now(clock)
                val week = MealWeek.days(today, WeekFields.of(Locale.getDefault()).firstDayOfWeek).toSet()
                val documents = recipes.mapNotNull { recipe -> recipe.document?.let { recipe.id to it } }
                LibraryUi(
                    plans,
                    recipes,
                    meals =
                        plans.associate { plan ->
                            plan.id to MealPlanner.meals(items[plan.key].orEmpty()).count { it.meal.date in week }
                        },
                    times = documents.mapNotNull { (id, it) -> RecipeLineText.time(it)?.let { time -> id to time } }.toMap(),
                    toBuy =
                        documents
                            .mapNotNull { (id, document) ->
                                val needed = document.ingredients.filter { !it.optional }.map { it.name }
                                AtHome.toBuy(needed, home, MealWeek.day(today))?.let { id to it }
                            }.toMap(),
                    home = home,
                )
            }.flowOn(Dispatchers.Default)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(RECIPE_SUBSCRIBED_MILLIS), null)

        /** Read again each time the page is shown: something may have been bought or noted since. */
        internal fun load() {
            viewModelScope.launch { home.value = kitchen.home(PantryStore(prefs, scope).entries()) }
        }

        private var making = false

        /** "Meal Plan": a new one, once however often it is tapped. */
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
    LaunchedEffect(Unit) { viewModel.load() }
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

private enum class Show(
    val tag: String,
    val title: Int,
) {
    ALL("recipes-all", R.string.recipes_all),
    FAVOURITES("recipes-favourites", R.string.recipes_favourites),
    READY("recipes-ready", R.string.recipes_ready),
}

/** One way of adding a recipe. */
private data class Way(
    val tag: String,
    val title: String,
    val symbol: String,
    val open: () -> Unit,
)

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
    var chosen by rememberSaveable { mutableStateOf(Show.ALL) }
    val show = if (chosen == Show.READY && !ui.home.isReady) Show.ALL else chosen
    val shown =
        remember(ui.recipes, ui.toBuy, search, show) {
            ui.recipes.filter {
                (show != Show.FAVOURITES || it.isFavourite) &&
                    (show != Show.READY || ui.toBuy[it.id] == 0) &&
                    (search.isEmpty() || RecipeSearch.matches(search, it.name, it.ingredientLines, it.tags))
            }
        }
    val ways =
        listOfNotNull(
            Way("recipes-add-hand", stringResource(R.string.recipes_add_hand), "pencil", onWrite),
            Way("recipes-add-link", stringResource(R.string.recipes_way_link), "link") { onImport(RecipeWay.LINK) },
            Way("recipes-add-text", stringResource(R.string.recipes_way_text), "doc.on.clipboard") { onImport(RecipeWay.TEXT) },
            Way("recipes-add-photo", stringResource(R.string.recipes_way_photo), "photo.on.rectangle.angled") { onImport(RecipeWay.PHOTO) },
            onOpenInbox?.let { Way("recipes-add-inbox", stringResource(R.string.recipes_add_inbox), "tray", it) },
        )
    val add = stringResource(R.string.recipes_add)
    val searchLabel = stringResource(R.string.recipes_search)
    var menu by remember { mutableStateOf(false) }
    PageScreen(
        modifier.imePadding(),
        "recipe-library",
        bar = {
            RecipeBar(null, "recipe-library", onBack) {
                Box {
                    StyleIconButton("plus", add, { menu = true }, Modifier.testTag("recipes-add"))
                    ContextMenu(
                        menu,
                        onDismiss = { menu = false },
                        entries = ways.map { MenuEntry(it.title, it.symbol, tag = it.tag, onClick = it.open) },
                    )
                }
            }
        },
        foot = {
            Row(
                Modifier
                    .fillMaxWidth()
                    // Rimmed: a grey fill alone is lost on a grey page.
                    .background(ClearlistTheme.colors.surface, CircleShape)
                    .border(1.dp, ClearlistTheme.colors.separator, CircleShape)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Symbol("magnifyingglass", 17f, ClearlistTheme.colors.textSecondary)
                RecipeInput(search, { search = it }, searchLabel, "recipes-search", Modifier.weight(1f))
            }
        },
    ) {
        val tokens = ClearlistTheme.tokens
        if (search.isEmpty()) {
            PageTitle(stringResource(R.string.recipes_title))
            if (tokens.style == ClearlistStyle.LEDGER && ui.recipes.isNotEmpty()) RecipeCount(ui)
        }
        if (ui.recipes.isEmpty()) {
            PageSection(stringResource(R.string.recipes_first)) {
                for (way in ways) PageAction(way.title, way.symbol, way.open)
            }
        } else {
            val titles = Show.entries.associateWith { stringResource(it.title) }
            PageChips(
                Show.entries.filter { it != Show.READY || ui.home.isReady },
                title = { titles.getValue(it) },
                chosen = show,
                onChoose = { chosen = it },
                tag = { it.tag },
            )
            if (shown.isEmpty()) {
                PageNote(
                    stringResource(
                        when {
                            search.isNotEmpty() -> R.string.recipes_no_match
                            show == Show.FAVOURITES -> R.string.recipes_no_favourites
                            else -> R.string.recipes_none_ready
                        },
                    ),
                )
            } else {
                PageRows(shown, hex = { RecipeHue.hex(it.name) }, plain = true) { recipe ->
                    RecipeLibraryRow(recipe, ui.toBuy[recipe.id], ui.times[recipe.id]) { onOpenRecipe(recipe.id) }
                }
            }
        }
        if (search.isEmpty()) RecipeTiles(ui, onOpenPlan, onNewPlan, onHome)
    }
}

/** Ledger opens with its big figure. */
@Composable
private fun RecipeCount(ui: LibraryUi) {
    val colors = ClearlistTheme.colors
    val count = ui.recipes.size
    val ready = ui.recipes.count { ui.toBuy[it.id] == 0 }
    val words = pluralStringResource(R.plurals.recipes_count, count)
    Row(
        Modifier.semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        BasicText("$count", style = AppFont.appNumber(64f, FontWeight.Light).copy(color = colors.text))
        BasicText(
            if (ready > 0) stringResource(R.string.recipes_count_ready, words, ready) else words,
            style = appText(16f, colors.textSecondary),
        )
    }
}

@Composable
private fun RecipeLibraryRow(
    recipe: Recipe,
    toBuy: Int?,
    time: String?,
    onClick: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val hex = RecipeHue.hex(recipe.name)
    val words = (recipe.tags + listOfNotNull(recipe.sourceUrl?.let(RecipeReading::host))).joinToString(" · ")
    val favourite = stringResource(R.string.recipes_favourite)
    PageRow(
        recipe.name,
        Modifier
            .clickable(
                role = Role.Button,
                onClick = onClick,
            ).semantics(mergeDescendants = true) {}
            .testTag("recipe-row-${recipe.name}"),
        detail = toBuy?.let { toBuyText(it) } ?: words.ifEmpty { null },
        leading =
            if (tokens.style == ClearlistStyle.LEDGER) {
                null
            } else {
                { ColorMarker(hex, "fork.knife", size = 34.dp) }
            },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (recipe.isFavourite) Symbol("heart.fill", 13f, pageColors(hex).accent, contentDescription = favourite)
                if (time != null) {
                    val color = if (tokens.style == ClearlistStyle.TINT) pageColors(hex).accent else tokens.colors.textSecondary
                    BasicText(time, style = AppFont.appNumber(if (tokens.style == ClearlistStyle.COMPACT) 13f else 15f).copy(color = color))
                }
            }
        },
    )
}

/** "1 thing to buy" (iOS `AtHome.summary`). */
@Composable
internal fun toBuyText(toBuy: Int): String =
    if (toBuy == 0) stringResource(R.string.recipes_have_all) else pluralStringResource(R.plurals.recipes_to_buy, toBuy, toBuy)

/** The meal plans and what is at home, two across while they fit. */
@Composable
private fun RecipeTiles(
    ui: LibraryUi,
    onOpenPlan: (UUID) -> Unit,
    onNewPlan: () -> Unit,
    onHome: () -> Unit,
) {
    val narrowest = 150.dp * LocalDensity.current.fontScale
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val tile = Modifier.weight(1f).widthIn(min = narrowest)
        for (plan in ui.plans) {
            val meals = ui.meals[plan.id] ?: 0
            PageTile(
                plan.name,
                if (meals == 0) stringResource(R.string.recipes_week_none) else pluralStringResource(R.plurals.recipes_week, meals, meals),
                tile.testTag("recipes-plan-${plan.name}"),
            ) { onOpenPlan(plan.id) }
        }
        if (ui.plans.isEmpty()) {
            PageTile(
                stringResource(R.string.recipes_new_plan),
                stringResource(R.string.recipes_new_plan_detail),
                tile.testTag("recipes-new-plan"),
                onNewPlan,
            )
        }
        if (ui.home.isShown) {
            val things = ui.home.enough.size
            val low = ui.home.low.size
            PageTile(
                stringResource(R.string.pantry_title),
                when {
                    things > 0 -> pluralStringResource(R.plurals.recipes_likely_have, things, things)
                    low > 0 -> pluralStringResource(R.plurals.recipes_running_low, low, low)
                    else -> stringResource(R.string.recipes_noted)
                },
                tile.testTag("recipes-pantry"),
                onHome,
            )
        }
    }
}
