package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.cooking.CookingLauncher
import com.mwbm.clearlist.core.data.inbox.RecipeStore
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.CookingDish
import com.mwbm.clearlist.core.featureslogic.CookingRequest
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.RecipeLineText
import com.mwbm.clearlist.core.featureslogic.RecipeMath
import com.mwbm.clearlist.core.featureslogic.RecipeReading
import com.mwbm.clearlist.core.featureslogic.document
import com.mwbm.clearlist.core.featureslogic.tags
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ErrorText
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException

/** A recipe's page. */
@Immutable
internal data class RecipeUi(
    val title: String,
    /** The person's own, from the library; null for someone else's on a shared plan. */
    val mine: Recipe? = null,
    val document: RecipeDocument? = null,
    /** Their own recipe was deleted. */
    val gone: Boolean = false,
    /** Why someone else's can't be shown. */
    val unreadable: Unreadable? = null,
    val dietaryWithheld: Boolean = false,
    val conflict: Boolean = false,
    val failure: RecipeFailure? = null,
)

internal sealed interface Unreadable {
    /** Its author hasn't added the details. */
    data object NoDetails : Unreadable

    data class Refused(
        val message: String,
    ) : Unreadable
}

internal data class RecipeFailure(
    val message: String,
    /** It was a delete: the message says it is still there. */
    val notDeleted: Boolean = false,
)

/**
 * A recipe (iOS `RecipePage`, ViewsRecipePage.swift): the person's own, or someone's shared on a plan, to read only.
 * [sharedName] is the plan's name for a recipe that isn't in this library.
 */
@HiltViewModel(assistedFactory = RecipeViewModel.Factory::class)
public class RecipeViewModel
    @AssistedInject
    constructor(
        @Assisted private val recipeId: UUID,
        @Assisted private val sharedName: String?,
        store: ListStore,
        private val recipes: RecipeStore,
        engine: SharedListSyncEngine,
        private val auth: AuthClient,
        private val clock: Clock,
        private val cooking: CookingLauncher,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(
                recipeId: UUID,
                sharedName: String?,
            ): RecipeViewModel
        }

        private val shares = engine.projectLinks.recipes

        private data class Server(
            val document: RecipeDocument? = null,
            val unreadable: Unreadable? = null,
            val dietaryWithheld: Boolean = false,
            val conflict: Boolean = false,
            val failure: RecipeFailure? = null,
            val deleted: Boolean = false,
        )

        private val server = MutableStateFlow(Server())

        internal val state: StateFlow<RecipeUi?> =
            combine(store.recipes(auth.account.value.lease.scope), server) { all, server ->
                val mine = all.firstOrNull { it.id == recipeId }
                val document = mine?.document ?: server.document
                RecipeUi(
                    title = mine?.name ?: server.document?.title ?: sharedName.orEmpty(),
                    mine = mine,
                    document = document,
                    gone = mine == null && (sharedName == null || server.deleted),
                    unreadable = server.unreadable,
                    dietaryWithheld = server.dietaryWithheld,
                    conflict = server.conflict,
                    failure = server.failure,
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(RECIPE_SUBSCRIBED_MILLIS), null)

        init {
            viewModelScope.launch {
                if (recipes.recipe(recipeId) == null) {
                    if (sharedName != null) read()
                } else {
                    publish()
                }
            }
        }

        private suspend fun read() {
            try {
                val read = shares.read(recipeId)
                val document = read.document?.let(RecipeDocument::decode)
                server.update {
                    it.copy(
                        document = document,
                        unreadable = Unreadable.NoDetails.takeIf { document == null },
                        dietaryWithheld = read.dietaryWithheld,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                server.update { it.copy(unreadable = Unreadable.Refused(ErrorText.message(e))) }
            }
        }

        /** A recipe on a shared plan is kept up to date there. */
        internal fun published() {
            viewModelScope.launch { publish() }
        }

        private suspend fun publish() {
            if (recipes.recipe(recipeId)?.sharedRevision == null || !auth.isAuthenticated) return
            try {
                val saved = shares.publish(recipeId)
                server.update { it.copy(conflict = !saved) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Offline: it goes the next time the recipe is opened or saved.
            }
        }

        /** Opens cooking with this recipe for [servings], null as written; someone else's too. */
        internal fun startCooking(servings: Int?) {
            val document = state.value?.document?.takeIf { it.steps.isNotEmpty() } ?: return
            cooking.open(CookingRequest(listOf(CookingDish(document, servings))))
        }

        internal fun toggleFavourite() {
            viewModelScope.launch {
                val recipe = recipes.recipe(recipeId) ?: return@launch
                recipes.save(recipe.copy(isFavourite = !recipe.isFavourite, updatedAt = clock.instant()))
            }
        }

        private var working = false

        internal fun resolve(keepMine: Boolean) {
            attempt {
                shares.resolve(recipeId, keepMine)
                server.update { it.copy(conflict = false) }
            }
        }

        /** The server's copy goes first, so it can't be left behind. [onDeleted] once it has gone from here too. */
        internal fun delete(onDeleted: () -> Unit) {
            attempt(notDeleted = true) {
                val recipe = recipes.recipe(recipeId) ?: return@attempt
                shares.deleteShared(recipe)
                server.update { it.copy(deleted = true) }
                recipes.delete(recipeId)
                onDeleted()
            }
        }

        private fun attempt(
            notDeleted: Boolean = false,
            call: suspend () -> Unit,
        ) {
            if (working) return
            working = true
            server.update { it.copy(failure = null) }
            viewModelScope.launch {
                try {
                    call()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    server.update { it.copy(failure = RecipeFailure(ErrorText.message(e), notDeleted)) }
                } finally {
                    working = false
                }
            }
        }
    }

@Composable
internal fun recipeViewModel(
    recipeId: UUID,
    sharedName: String?,
): RecipeViewModel = hiltViewModel<RecipeViewModel, RecipeViewModel.Factory>(key = "recipe/$recipeId") { it.create(recipeId, sharedName) }

/** A recipe's page. [servings] is the meal's, when opened from a plan; [onOpenList] after ingredients went to a list. */
@Composable
public fun RecipeScreen(
    recipeId: UUID,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    sharedName: String? = null,
    servings: Int? = null,
    /** Another saved recipe that would use up what was bought. */
    onOpenRecipe: (UUID) -> Unit = {},
) {
    val viewModel = recipeViewModel(recipeId, sharedName)
    val kitchen = hiltViewModel<KitchenViewModel>(key = "kitchen/recipe/$recipeId")
    val hints by kitchen.state.collectAsStateWithLifecycle()
    val state by viewModel.state.collectAsStateWithLifecycle()
    var wanted by rememberSaveable(recipeId.toString()) { mutableStateOf(servings) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var planning by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    val ui = state ?: return
    LaunchedEffect(ui.document) { ui.document?.let { kitchen.recipe(it, recipeId) } }
    RecipeContent(
        ui,
        wanted,
        onWanted = { wanted = it },
        onBack = onBack,
        onFavourite = viewModel::toggleFavourite,
        onEdit = { editing = true },
        onDelete = { deleting = true },
        onAddIngredients = { adding = true },
        onAddToPlan = { planning = true },
        onResolve = viewModel::resolve,
        onStartCooking = { viewModel.startCooking(wanted) },
        modifier = modifier,
        kitchen = hints,
        onOpenRecipe = onOpenRecipe,
    )
    val document = ui.document
    if (editing && ui.mine != null && document != null) {
        EditRecipeSheet(recipeId, onDismiss = { editing = false }) {
            editing = false
            viewModel.published()
        }
    }
    if (adding && document != null) {
        RecipeShoppingSheet(recipeId, document, ui.title, wanted ?: document.servings, onDismiss = { adding = false })
    }
    if (planning && ui.mine != null) {
        AddRecipeToPlanSheet(recipeId, wanted ?: document?.servings, onDismiss = { planning = false })
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.recipe_delete_title, ui.title)) },
            text = { Text(stringResource(R.string.recipe_delete_message)) },
            confirmButton = {
                TextButton({
                    deleting = false
                    viewModel.delete(onBack)
                }, Modifier.testTag("recipe-delete-confirm")) {
                    Text(stringResource(R.string.recipe_delete_confirm), color = ClearlistTheme.tokens.system.red)
                }
            },
            dismissButton = { TextButton({ deleting = false }) { Text(stringResource(R.string.recipe_cancel)) } },
        )
    }
}

/** The page itself, drawn from [ui] alone. */
@Composable
internal fun RecipeContent(
    ui: RecipeUi,
    wanted: Int?,
    onWanted: (Int) -> Unit,
    onBack: () -> Unit,
    onFavourite: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onAddIngredients: () -> Unit,
    onAddToPlan: () -> Unit,
    onResolve: (Boolean) -> Unit,
    onStartCooking: () -> Unit,
    modifier: Modifier = Modifier,
    kitchen: KitchenUi = KitchenUi(),
    onOpenRecipe: (UUID) -> Unit = {},
) {
    val favourite = stringResource(R.string.recipes_favourite)
    val more = stringResource(R.string.recipe_more)
    val edit = stringResource(R.string.recipe_edit)
    val delete = stringResource(R.string.recipe_delete)
    var menu by remember { mutableStateOf(false) }
    val mine = ui.mine.takeUnless { ui.gone }
    RecipeScaffold(
        stringResource(R.string.recipe_bar),
        "recipe-page",
        onBack,
        modifier,
        actions = {
            if (mine != null) {
                StyleIconButton(
                    if (mine.isFavourite) "heart.fill" else "heart",
                    favourite,
                    onFavourite,
                    Modifier.testTag("recipe-favourite").semantics { selected = mine.isFavourite },
                )
                androidx.compose.foundation.layout.Box {
                    StyleIconButton("ellipsis.circle", more, { menu = true }, Modifier.testTag("recipe-more"))
                    ContextMenu(
                        menu,
                        onDismiss = { menu = false },
                        entries =
                            listOf(
                                MenuEntry(
                                    edit,
                                    "pencil",
                                    enabled = ui.document?.isReadOnly == false,
                                    tag = "recipe-edit",
                                    onClick = onEdit,
                                ),
                                MenuEntry(delete, "trash", destructive = true, tag = "recipe-delete", onClick = onDelete),
                            ),
                    )
                }
            }
        },
    ) {
        val document = ui.document
        when {
            ui.gone ->
                item { RecipeNotice(stringResource(R.string.recipe_gone_title), stringResource(R.string.recipe_gone_body)) }
            document != null -> {
                recipeBody(
                    ui,
                    document,
                    wanted ?: document.servings,
                    onWanted,
                    onAddIngredients,
                    onAddToPlan,
                    onResolve,
                    onStartCooking,
                )
                item(key = "kitchen") {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) { KitchenSections(kitchen, onOpenRecipe) }
                }
            }
            ui.unreadable != null ->
                item {
                    val why =
                        when (val unreadable = ui.unreadable) {
                            Unreadable.NoDetails -> stringResource(R.string.recipe_no_details)
                            is Unreadable.Refused -> unreadable.message
                        }
                    RecipeNotice(stringResource(R.string.recipe_gone_title), why)
                }
            mine != null ->
                item {
                    RecipeNotice(stringResource(R.string.recipe_too_large_title), stringResource(R.string.recipe_too_large))
                }
            else -> item { RecipeNotice(stringResource(R.string.recipe_opening), "") }
        }
    }
}

private fun LazyListScope.recipeBody(
    ui: RecipeUi,
    document: RecipeDocument,
    servings: Int?,
    onWanted: (Int) -> Unit,
    onAddIngredients: () -> Unit,
    onAddToPlan: () -> Unit,
    onResolve: (Boolean) -> Unit,
    onStartCooking: () -> Unit,
) {
    ui.failure?.let { failure ->
        item(key = "failure") {
            val text =
                if (failure.notDeleted) stringResource(R.string.recipe_not_deleted, failure.message) else failure.message
            BasicText(text, style = appText(13f, WarningText.color()))
        }
    }
    if (ui.conflict) {
        item(key = "conflict") {
            RecipeCard {
                BasicText(stringResource(R.string.recipe_conflict), style = appText(15f, ClearlistTheme.colors.text))
                RecipeLink(stringResource(R.string.recipe_keep_this), { onResolve(true) }, Modifier.testTag("recipe-conflict-mine"))
                RecipeLink(stringResource(R.string.recipe_use_other), { onResolve(false) }, Modifier.testTag("recipe-conflict-theirs"))
            }
        }
    }
    item(key = "header") { RecipeHeader(ui.title, document) }
    item(key = "servings") { RecipeServings(document, servings, onWanted) }
    if (ui.mine != null) {
        item(key = "add-ingredients") {
            RecipeAction(
                stringResource(R.string.recipe_add_ingredients),
                "cart.badge.plus",
                onAddIngredients,
                Modifier.testTag("recipe-add-ingredients"),
                enabled = document.ingredients.isNotEmpty(),
            )
        }
        item(key = "add-to-plan") {
            RecipeAction(
                stringResource(R.string.recipe_add_to_plan),
                "calendar.badge.plus",
                onAddToPlan,
                Modifier.testTag("recipe-add-to-plan"),
            )
        }
    }
    // A recipe with no steps has nothing to follow.
    if (document.steps.isNotEmpty()) {
        item(key = "start-cooking") {
            RecipeAction(
                stringResource(R.string.recipe_start_cooking),
                "frying.pan",
                onStartCooking,
                Modifier.testTag("recipe-start-cooking"),
            )
        }
    }
    item(key = "ingredients-title") { StyleSectionTitle(stringResource(R.string.recipe_ingredients), Modifier.padding(top = 8.dp)) }
    if (document.ingredients.isEmpty()) {
        item { RecipeCard { BasicText(stringResource(R.string.recipe_no_ingredients), style = recipeSecondary()) } }
    }
    itemsIndexed(document.ingredients, key = { index, it -> "ingredient-$index-${it.id}" }) { index, ingredient ->
        val line = RecipeLineText.line(ingredient, document.servings, servings)
        RecipeCard(Modifier.semantics(mergeDescendants = true) {}.testTag("recipe-ingredient-${index + 1}")) {
            val section = ingredient.section
            if (section != null && (index == 0 || document.ingredients[index - 1].section != section)) {
                SubHeading(section)
            }
            BasicText(line.text, style = appText(16f, ClearlistTheme.colors.text))
            val asWritten = line.asWritten
            if (asWritten != null) {
                BasicText(stringResource(R.string.recipe_as_written, asWritten), style = recipeSecondary())
            } else if (servings != document.servings && ingredient.amount == null) {
                BasicText(stringResource(R.string.recipe_unclear), style = recipeSecondary())
            }
        }
    }
    item(key = "method-title") { StyleSectionTitle(stringResource(R.string.recipe_method), Modifier.padding(top = 8.dp)) }
    if (document.steps.isEmpty()) {
        item { RecipeCard { BasicText(stringResource(R.string.recipe_no_method), style = recipeSecondary()) } }
    }
    itemsIndexed(document.steps, key = { index, it -> "step-$index-${it.id}" }) { index, step ->
        val detail =
            listOfNotNull(step.minutes?.let(RecipeReading::timeText), step.equipment.joinToString(", ").ifEmpty { null })
                .joinToString(" · ")
        RecipeCard(Modifier.semantics(mergeDescendants = true) {}) {
            val section = step.section
            if (section != null && (index == 0 || document.steps[index - 1].section != section)) SubHeading(section)
            BasicText("${index + 1}. ${step.text}", style = appText(16f, ClearlistTheme.colors.text))
            if (detail.isNotEmpty()) BasicText(detail, style = recipeSecondary())
        }
    }
    val mine = ui.mine
    if (mine != null && (mine.tags.isNotEmpty() || !mine.notes.isNullOrEmpty())) {
        item(key = "own-title") { StyleSectionTitle(stringResource(R.string.recipe_tags_notes), Modifier.padding(top = 8.dp)) }
        item(key = "own") {
            RecipeCard {
                if (mine.tags.isNotEmpty()) {
                    BasicText(mine.tags.joinToString(" · "), style = appText(15f, ClearlistTheme.colors.text))
                }
                mine.notes?.takeIf { it.isNotEmpty() }?.let { BasicText(it, style = appText(15f, ClearlistTheme.colors.text)) }
            }
        }
    }
    item(key = "dietary-title") { StyleSectionTitle(stringResource(R.string.recipe_dietary), Modifier.padding(top = 8.dp)) }
    item(key = "dietary") { RecipeDietary(document, ownRecipe = ui.mine != null, withheld = ui.dietaryWithheld) }
}

@Composable
private fun SubHeading(text: String) {
    BasicText(
        text,
        Modifier.semantics { heading() },
        style = appText(13f, ClearlistTheme.colors.textSecondary, FontWeight.SemiBold),
    )
}

/**
 * What the link to where a recipe came from says: the address's own host, never the name its author gave the site. Null, and
 * no link, for an address that hides where it goes (iOS `RecipePage.sourceLink`).
 */
internal fun recipeSourceHost(url: String?): String? = url?.let(ItemFacts::host)

/** The title, who wrote it, and where it came from. */
@Composable
private fun RecipeHeader(
    title: String,
    document: RecipeDocument,
) {
    val colors = ClearlistTheme.colors
    RecipeCard {
        BasicText(
            title,
            Modifier.semantics { heading() }.testTag("recipe-title"),
            style = appText(24f, colors.text, FontWeight.Bold),
        )
        val by = listOfNotNull(document.source.author, document.source.publisher)
        if (by.isNotEmpty()) BasicText(stringResource(R.string.recipe_by, by.joinToString(", ")), style = recipeSecondary())
        val url = document.source.url
        val host = recipeSourceHost(url)
        if (url != null && host != null) {
            val uri = LocalUriHandler.current
            val spoken = stringResource(R.string.recipe_original_on, host)
            RecipeLink(
                host,
                { runCatching { uri.openUri(url) } },
                Modifier.semanticsLabel(spoken).testTag("recipe-source"),
            )
        }
    }
}

@Composable
private fun RecipeServings(
    document: RecipeDocument,
    servings: Int?,
    onWanted: (Int) -> Unit,
) {
    val colors = ClearlistTheme.colors
    RecipeCard {
        val base = document.servings
        if (base != null && servings != null) {
            RecipeStepper(
                stringResource(R.string.recipe_servings, servings),
                onLess = { onWanted(servings - 1) }.takeIf { servings > 1 },
                onMore = { onWanted(servings + 1) }.takeIf { servings < RecipeMath.MAX_SERVINGS },
                modifier = Modifier.testTag("recipe-servings"),
            )
            if (servings != base) BasicText(stringResource(R.string.recipe_scaled_from, base), style = recipeSecondary())
        } else {
            val text =
                document.servingsText?.let { stringResource(R.string.recipe_makes, it) }
                    ?: stringResource(R.string.recipe_servings_unknown)
            BasicText(text, style = appText(15f, colors.textSecondary))
        }
        val prep = document.prepMinutes?.let(RecipeReading::timeText) ?: document.prepText
        val cook = document.cookMinutes?.let(RecipeReading::timeText) ?: document.cookText
        prep?.let { TimeLine(stringResource(R.string.recipe_preparation), it) }
        cook?.let { TimeLine(stringResource(R.string.recipe_cooking), it) }
    }
}

@Composable
private fun TimeLine(
    label: String,
    value: String,
) {
    androidx.compose.foundation.layout.FlowRow(
        Modifier.semantics(mergeDescendants = true) {},
        horizontalArrangement =
            androidx.compose.foundation.layout.Arrangement
                .spacedBy(8.dp),
    ) {
        BasicText(label, style = appText(15f, ClearlistTheme.colors.text))
        BasicText(value, style = appText(15f, ClearlistTheme.colors.textSecondary))
    }
}

/** Only what the source or the author said; nothing entered reads as unknown, never as safe. */
@Composable
private fun RecipeDietary(
    document: RecipeDocument,
    ownRecipe: Boolean,
    withheld: Boolean,
) {
    val colors = ClearlistTheme.colors
    RecipeCard(Modifier.semantics(mergeDescendants = true) {}.testTag("recipe-dietary")) {
        for (note in document.dietary) {
            val who =
                stringResource(
                    when {
                        note.fromSource -> R.string.recipe_says
                        ownRecipe -> R.string.recipe_your_note
                        else -> R.string.recipe_author_note
                    },
                )
            BasicText("$who: ${note.text}", style = appText(15f, colors.text))
        }
        if (withheld) BasicText(stringResource(R.string.recipe_withheld), style = appText(15f, WarningText.color()))
        if (document.dietary.isEmpty()) BasicText(stringResource(R.string.recipe_unknown), style = appText(15f, colors.text))
        BasicText(stringResource(R.string.recipe_no_check), style = appText(13f, colors.textSecondary))
    }
}
