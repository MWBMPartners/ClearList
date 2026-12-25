package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.data.cooking.CookingLauncher
import com.mwbm.clearlist.core.data.inbox.RecipeStore
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.LocalPageHex
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.PageAction
import com.mwbm.clearlist.core.designsystem.component.PageButton
import com.mwbm.clearlist.core.designsystem.component.PageCard
import com.mwbm.clearlist.core.designsystem.component.PageChevron
import com.mwbm.clearlist.core.designsystem.component.PageNote
import com.mwbm.clearlist.core.designsystem.component.PageRow
import com.mwbm.clearlist.core.designsystem.component.PageScreen
import com.mwbm.clearlist.core.designsystem.component.PageSection
import com.mwbm.clearlist.core.designsystem.component.PageStepper
import com.mwbm.clearlist.core.designsystem.component.PageTag
import com.mwbm.clearlist.core.designsystem.component.PageTitle
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.bodySize
import com.mwbm.clearlist.core.designsystem.component.isLargeText
import com.mwbm.clearlist.core.designsystem.component.noteSize
import com.mwbm.clearlist.core.designsystem.component.pageColors
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.CookPayload
import com.mwbm.clearlist.core.featureslogic.CookingDish
import com.mwbm.clearlist.core.featureslogic.CookingRequest
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.Kitchen
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.RecipeHue
import com.mwbm.clearlist.core.featureslogic.RecipeLineText
import com.mwbm.clearlist.core.featureslogic.RecipeMath
import com.mwbm.clearlist.core.featureslogic.document
import com.mwbm.clearlist.core.featureslogic.tags
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ErrorText
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Clock
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
        internal fun startCooking(
            servings: Int?,
            atSetTime: Boolean = false,
        ) {
            val document = state.value?.document?.takeIf { it.steps.isNotEmpty() } ?: return
            cooking.open(CookingRequest(listOf(CookingDish(document, servings)), atSetTime = atSetTime))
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
        onCookAtSetTime = { viewModel.startCooking(wanted, atSetTime = true) },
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
    onCookAtSetTime: () -> Unit = {},
    kitchen: KitchenUi = KitchenUi(),
    onOpenRecipe: (UUID) -> Unit = {},
) {
    val mine = ui.mine.takeUnless { ui.gone }
    val document = ui.document.takeUnless { ui.gone }
    val hasSteps = document?.steps?.isNotEmpty() == true
    val start = stringResource(R.string.recipe_start_cooking)
    CompositionLocalProvider(LocalPageHex provides RecipeHue.hex(ui.title)) {
        PageScreen(
            modifier,
            "recipe-page",
            bar = {
                RecipeBar("recipe-page", onBack) {
                    if (mine != null) RecipeButtons(mine, document, onFavourite, onEdit, onDelete, onAddToPlan, onCookAtSetTime)
                }
            },
            // A recipe with no steps has nothing to follow.
            foot =
                if (hasSteps) {
                    { PageButton(start, onStartCooking, Modifier.testTag("recipe-start-cooking"), primary = true) }
                } else {
                    null
                },
        ) {
            when {
                ui.gone -> RecipeNotice(stringResource(R.string.recipe_gone_title), stringResource(R.string.recipe_gone_body))
                document != null -> {
                    RecipeBody(ui, document, wanted ?: document.servings, onWanted, onAddIngredients, onResolve)
                    RecipeReuse(kitchen, onOpenRecipe)
                    RecipeSmallPrint(ui, document, kitchen)
                }
                ui.unreadable != null -> {
                    val why =
                        when (val unreadable = ui.unreadable) {
                            Unreadable.NoDetails -> stringResource(R.string.recipe_no_details)
                            is Unreadable.Refused -> unreadable.message
                        }
                    RecipeNotice(stringResource(R.string.recipe_gone_title), why)
                }
                mine != null ->
                    RecipeNotice(stringResource(R.string.recipe_too_large_title), stringResource(R.string.recipe_too_large))
                else -> RecipeNotice(stringResource(R.string.recipe_opening), "")
            }
        }
    }
}

/** The pencil, the heart and the rest: what can be done with a recipe of one's own. */
@Composable
private fun RecipeButtons(
    mine: Recipe,
    document: RecipeDocument?,
    onFavourite: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onAddToPlan: () -> Unit,
    onCookAtSetTime: () -> Unit,
) {
    val edit = stringResource(R.string.recipe_edit)
    val editable = document?.isReadOnly == false
    StyleIconButton(
        "pencil",
        edit,
        { if (editable) onEdit() },
        Modifier
            .testTag("recipe-edit")
            .alpha(if (editable) 1f else 0.4f)
            .semantics { if (!editable) disabled() },
    )
    StyleIconButton(
        if (mine.isFavourite) "heart.fill" else "heart",
        stringResource(R.string.recipes_favourite),
        onFavourite,
        Modifier.testTag("recipe-favourite").semantics { selected = mine.isFavourite },
    )
    val addToPlan = stringResource(R.string.recipe_add_to_plan)
    val setTime = stringResource(R.string.recipe_cook_set_time)
    val delete = stringResource(R.string.recipe_delete)
    var menu by remember { mutableStateOf(false) }
    Box {
        StyleIconButton("ellipsis", stringResource(R.string.recipe_more), { menu = true }, Modifier.testTag("recipe-more"))
        ContextMenu(
            menu,
            onDismiss = { menu = false },
            entries =
                listOfNotNull(
                    MenuEntry(addToPlan, "calendar.badge.plus", tag = "recipe-add-to-plan", onClick = onAddToPlan),
                    MenuEntry(setTime, "clock", tag = "recipe-cook-set-time", onClick = onCookAtSetTime)
                        .takeIf { document?.steps?.isNotEmpty() == true },
                    MenuEntry(delete, "trash", destructive = true, tag = "recipe-delete", onClick = onDelete),
                ),
        )
    }
}

/** A step's timer: the recipe's time, else the first its words give. */
internal fun stepTimer(step: RecipeDocument.Step): Int? = step.minutes ?: CookPayload.timers(step.text).firstOrNull()

@Composable
private fun RecipeBody(
    ui: RecipeUi,
    document: RecipeDocument,
    servings: Int?,
    onWanted: (Int) -> Unit,
    onAddIngredients: () -> Unit,
    onResolve: (Boolean) -> Unit,
) {
    ui.failure?.let { failure ->
        PageNote(
            if (failure.notDeleted) stringResource(R.string.recipe_not_deleted, failure.message) else failure.message,
            warning = true,
        )
    }
    if (ui.conflict) {
        PageCard {
            RecipeWords(stringResource(R.string.recipe_conflict))
            PageAction(stringResource(R.string.recipe_keep_this), "iphone", { onResolve(true) }, Modifier.testTag("recipe-conflict-mine"))
            PageAction(
                stringResource(R.string.recipe_use_other),
                "arrow.triangle.2.circlepath",
                { onResolve(false) },
                Modifier.testTag("recipe-conflict-theirs"),
            )
        }
    }
    val timers = document.steps.count { stepTimer(it) != null }
    val detail =
        (
            listOf(RecipeLineText.time(document)) + ui.mine?.tags.orEmpty() +
                (if (timers == 0) null else pluralStringResource(R.plurals.recipe_timers_ready, timers, timers))
        ).filterNotNull().joinToString(" · ")
    PageTitle(ui.title, Modifier.testTag("recipe-title"), detail = detail.ifEmpty { null })
    RecipeIngredients(document, servings, onWanted, onAddIngredients.takeIf { ui.mine != null })
    RecipeMethod(document)
    ui.mine?.notes?.takeIf { it.isNotEmpty() }?.let { notes ->
        PageSection(stringResource(R.string.editor_notes)) { RecipeWords(notes) }
    }
    RecipeDietary(document, ownRecipe = ui.mine != null, withheld = ui.dietaryWithheld)
}

/** A paragraph on a card. */
@Composable
private fun RecipeWords(text: String) {
    BasicText(
        text,
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        style = appText(15f, ClearlistTheme.colors.text),
    )
}

/** The heading above the first of a group of lines ("For the sauce"). */
@Composable
private fun LineGroup(
    name: String?,
    previous: String?,
) {
    if (name != null && name != previous) {
        BasicText(
            name,
            Modifier.semantics { heading() },
            style = appText(13f, ClearlistTheme.colors.textSecondary, FontWeight.SemiBold),
        )
    }
}

@Composable
private fun RecipeIngredients(
    document: RecipeDocument,
    servings: Int?,
    onWanted: (Int) -> Unit,
    onAdd: (() -> Unit)?,
) {
    val tokens = ClearlistTheme.tokens
    val base = document.servings
    val hasAmounts = document.ingredients.any { RecipeLineText.columns(it, base, servings).amount != null }
    PageSection(
        stringResource(R.string.recipe_ingredients),
        note = base?.takeIf { it != servings }?.let { stringResource(R.string.recipe_scaled_from, it) },
        trailing = {
            if (base != null && servings != null) {
                PageStepper(
                    stringResource(R.string.recipe_serves, servings),
                    "recipe-servings",
                    servings,
                    1..RecipeMath.MAX_SERVINGS.toInt(),
                    onWanted,
                )
            } else {
                BasicText(
                    document.servingsText?.let { stringResource(R.string.recipe_makes, it) }
                        ?: stringResource(R.string.recipe_servings_unknown),
                    style = appText(13f, tokens.colors.textSecondary),
                )
            }
        },
    ) {
        if (document.ingredients.isEmpty()) RecipeWords(stringResource(R.string.recipe_no_ingredients))
        document.ingredients.forEachIndexed { index, ingredient ->
            Column(
                Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                LineGroup(ingredient.section, document.ingredients.getOrNull(index - 1)?.section)
                IngredientLine(ingredient, base, servings, hasAmounts, Modifier.testTag("recipe-ingredient-${index + 1}"))
            }
        }
        if (onAdd != null && document.ingredients.isNotEmpty()) {
            PageAction(stringResource(R.string.recipe_add_ingredients), "cart", onAdd, Modifier.testTag("recipe-add-ingredients"))
        }
    }
}

/** The amount and what it is of, side by side; one under the other at the largest text. Read as one line. */
@Composable
private fun IngredientLine(
    ingredient: RecipeDocument.Ingredient,
    base: Int?,
    servings: Int?,
    hasAmounts: Boolean,
    modifier: Modifier = Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val columns = RecipeLineText.columns(ingredient, base, servings)
    val unclear = stringResource(R.string.recipe_unclear).takeIf { base != servings && ingredient.amount == null }
    val spoken = RecipeLineText.line(ingredient, base, servings).text
    val large = isLargeText()
    val amountWidth = 76.dp * LocalDensity.current.fontScale
    val amount: @Composable () -> Unit = {
        if (hasAmounts && (columns.amount != null || !large)) {
            BasicText(
                columns.amount.orEmpty(),
                if (large) Modifier else Modifier.width(amountWidth),
                style = AppFont.appNumber(tokens.bodySize).copy(color = pageColors().accent),
            )
        }
    }
    val words: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(columns.words, style = appText(tokens.bodySize, tokens.colors.text))
            if (unclear != null) BasicText(unclear, style = appText(tokens.noteSize, tokens.colors.textSecondary))
        }
    }
    val read =
        modifier.fillMaxWidth().clearAndSetSemantics {
            contentDescription = spoken
            unclear?.let { stateDescription = it }
        }
    if (large) {
        Column(read, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            amount()
            words()
        }
    } else {
        Row(read, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            amount()
            words()
        }
    }
}

@Composable
private fun RecipeMethod(document: RecipeDocument) {
    val tokens = ClearlistTheme.tokens
    PageSection(stringResource(R.string.recipe_method)) {
        if (document.steps.isEmpty()) RecipeWords(stringResource(R.string.recipe_no_method))
        document.steps.forEachIndexed { index, step ->
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .padding(vertical = 11.dp)
                    .semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                LineGroup(step.section, document.steps.getOrNull(index - 1)?.section)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BasicText(
                        "${index + 1}",
                        Modifier.widthIn(min = 20.dp),
                        style = AppFont.appNumber(tokens.bodySize, FontWeight.SemiBold).copy(color = pageColors().accent),
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        BasicText(step.text, style = appText(tokens.bodySize, tokens.colors.text))
                        if (step.equipment.isNotEmpty()) {
                            BasicText(step.equipment.joinToString(", "), style = appText(tokens.noteSize, tokens.colors.textSecondary))
                        }
                    }
                    stepTimer(step)?.let { PageTag(RecipeLineText.time(it)) }
                }
            }
        }
    }
}

/** What was stated about diet. Nothing stated is said in the small print: it is unknown, never safe. */
@Composable
private fun RecipeDietary(
    document: RecipeDocument,
    ownRecipe: Boolean,
    withheld: Boolean,
) {
    if (document.dietary.isEmpty() && !withheld) return
    PageSection(
        stringResource(R.string.recipe_dietary),
        Modifier.testTag("recipe-dietary"),
        note = stringResource(R.string.recipe_no_check),
    ) {
        for (note in document.dietary) {
            val who =
                stringResource(
                    when {
                        note.fromSource -> R.string.recipe_says
                        ownRecipe -> R.string.recipe_your_note
                        else -> R.string.recipe_author_note
                    },
                )
            RecipeWords("$who: ${note.text}")
        }
        if (withheld) RecipeWords(stringResource(R.string.recipe_withheld))
    }
}

/** "Use up what you bought": saved recipes that would. */
@Composable
private fun RecipeReuse(
    kitchen: KitchenUi,
    onOpen: (UUID) -> Unit,
) {
    if (kitchen.reuse.isEmpty()) return
    PageSection(stringResource(R.string.kitchen_use_up)) {
        for (found in kitchen.reuse) {
            PageRow(
                if (found.planned) stringResource(R.string.kitchen_on_plan, found.name) else found.name,
                Modifier
                    .clickable(role = Role.Button) { onOpen(UUID.fromString(found.id)) }
                    .semantics(mergeDescendants = true) {}
                    .testTag("kitchen-reuse-${found.name}"),
                detail = stringResource(R.string.kitchen_uses, Kitchen.andList(found.shared), Kitchen.ago(found.days)),
                trailing = { PageChevron() },
            )
        }
    }
}

/** The price estimate, the times, who wrote it and where it came from. */
@Composable
private fun RecipeSmallPrint(
    ui: RecipeUi,
    document: RecipeDocument,
    kitchen: KitchenUi,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        kitchen.estimate?.let { estimate ->
            val amount = MinorUnits.text(estimate.minor, estimate.currency, LocalLocale.current.platformLocale)
            PageNote(
                stringResource(R.string.kitchen_about, amount) + ". " +
                    stringResource(R.string.kitchen_estimate_detail, estimate.priced, estimate.of, Kitchen.age(estimate.oldestDays)),
                Modifier.testTag("kitchen-estimate"),
            )
        }
        if (document.dietary.isEmpty() && !ui.dietaryWithheld) {
            PageNote(stringResource(R.string.recipe_allergens_unstated), Modifier.testTag("recipe-dietary"))
        }
        val prep = document.prepMinutes
        val cook = document.cookMinutes
        if (prep != null && cook != null) {
            PageNote(stringResource(R.string.recipe_times, RecipeLineText.time(prep), RecipeLineText.time(cook)))
        }
        val by = listOfNotNull(document.source.author, document.source.publisher)
        if (by.isNotEmpty()) PageNote(stringResource(R.string.recipe_by, by.joinToString(", ")))
        val url = document.source.url
        val host = recipeSourceHost(url)
        if (url != null && host != null) {
            val uri = LocalUriHandler.current
            val spoken = stringResource(R.string.recipe_original_on, host)
            PageAction(
                host,
                "link",
                { runCatching { uri.openUri(url) } },
                Modifier.semantics { contentDescription = spoken }.testTag("recipe-source"),
            )
        }
    }
}

/**
 * What the link to where a recipe came from says: the address's own host, never the name its author gave the site. Null, and
 * no link, for an address that hides where it goes (iOS `RecipePage.sourceLink`).
 */
internal fun recipeSourceHost(url: String?): String? = url?.let(ItemFacts::host)
