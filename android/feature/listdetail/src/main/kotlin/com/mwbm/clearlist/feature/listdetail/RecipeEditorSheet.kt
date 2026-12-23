package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.inbox.RecipeStore
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.CookPlan
import com.mwbm.clearlist.core.featureslogic.Kitchen
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.RecipeForm
import com.mwbm.clearlist.core.featureslogic.RecipeFormProblem
import com.mwbm.clearlist.core.featureslogic.StepOrder
import com.mwbm.clearlist.core.featureslogic.applying
import com.mwbm.clearlist.core.featureslogic.document
import com.mwbm.clearlist.core.featureslogic.tags
import com.mwbm.clearlist.core.featureslogic.withTags
import com.mwbm.clearlist.core.model.Recipe
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.util.UUID
import javax.inject.Inject

/** A recipe being written: nothing of it is saved until Save. */
internal data class EditorState(
    /** The recipe being edited; null makes one. */
    val recipeId: UUID?,
    val base: RecipeDocument,
    val form: RecipeForm,
    val problem: RecipeFormProblem? = null,
    val tooLong: Boolean = false,
)

/** A new or changed recipe (iOS `RecipeEditorSheet`, ViewsRecipeEditor.swift), however its fields were filled. */
@HiltViewModel
public class RecipeEditorViewModel
    @Inject
    constructor(
        private val recipes: RecipeStore,
        private val clock: Clock,
    ) : ViewModel() {
        private val editing = MutableStateFlow<EditorState?>(null)
        internal val state: StateFlow<EditorState?> = editing.asStateFlow()

        private var saving = false

        /** A new recipe: empty, or filled by an import. A sheet already open keeps what was typed. */
        internal fun start(
            base: RecipeDocument = RecipeDocument(),
            form: RecipeForm? = null,
        ) {
            if (editing.value != null) return
            val filled =
                form ?: RecipeForm.of(base).let {
                    if (base.ingredients.isEmpty()) {
                        it.copy(
                            ingredients = listOf(RecipeForm.Line()),
                            steps = listOf(RecipeForm.Step()),
                        )
                    } else {
                        it
                    }
                }
            editing.value = EditorState(null, base, filled)
        }

        internal fun edit(recipeId: UUID) {
            if (editing.value != null) return
            viewModelScope.launch {
                val recipe = recipes.recipe(recipeId) ?: return@launch
                val base = recipe.document ?: return@launch
                if (editing.value != null) return@launch
                editing.value = EditorState(recipeId, base, RecipeForm.of(base, recipe.tags, recipe.notes.orEmpty()))
            }
        }

        internal fun change(change: (RecipeForm) -> RecipeForm) {
            editing.update { it?.copy(form = change(it.form)) }
        }

        internal fun close() {
            editing.value = null
        }

        /** [onSaved] with the recipe's id; [onGone] when it was deleted while being edited. */
        internal fun save(
            onSaved: (UUID) -> Unit,
            onGone: () -> Unit,
        ) {
            val state = editing.value ?: return
            if (saving) return
            val problem = state.form.problem
            if (problem != null) {
                editing.value = state.copy(problem = problem, tooLong = false)
                return
            }
            val document = state.form.document(state.base)
            if (document == null) {
                editing.value = state.copy(problem = null, tooLong = true)
                return
            }
            saving = true
            viewModelScope.launch {
                try {
                    val existing = state.recipeId?.let { recipes.recipe(it) }
                    if (state.recipeId != null && existing == null) {
                        close()
                        onGone()
                        return@launch
                    }
                    val now = clock.instant()
                    val applied = (existing ?: Recipe(createdAt = now)).applying(document, now)
                    if (applied == null) {
                        editing.value = state.copy(tooLong = true)
                        return@launch
                    }
                    val saved =
                        applied
                            .withTags(RecipeForm.words(state.form.tags))
                            .copy(
                                notes =
                                    state.form.notes
                                        .trim()
                                        .ifEmpty { null },
                            )
                    recipes.save(saved)
                    close()
                    onSaved(saved.id)
                } finally {
                    saving = false
                }
            }
        }
    }

/** "New Recipe", by hand. */
@Composable
internal fun NewRecipeSheet(
    onDismiss: () -> Unit,
    onSaved: (UUID) -> Unit,
) {
    val viewModel = hiltViewModel<RecipeEditorViewModel>(key = "recipe-editor/new")
    LaunchedEffect(Unit) { viewModel.start() }
    RecipeEditorSheet(viewModel, onDismiss, onSaved)
}

@Composable
internal fun EditRecipeSheet(
    recipeId: UUID,
    onDismiss: () -> Unit,
    onSaved: () -> Unit,
) {
    val viewModel = hiltViewModel<RecipeEditorViewModel>(key = "recipe-editor/$recipeId")
    LaunchedEffect(Unit) { viewModel.edit(recipeId) }
    RecipeEditorSheet(viewModel, onDismiss) { onSaved() }
}

/** The sheet over [viewModel]'s recipe, once it has one. */
@Composable
internal fun RecipeEditorSheet(
    viewModel: RecipeEditorViewModel,
    onDismiss: () -> Unit,
    onSaved: (UUID) -> Unit,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val editor = state ?: return
    val cancel = {
        viewModel.close()
        onDismiss()
    }
    RecipeSheet(
        stringResource(if (editor.recipeId == null) R.string.editor_new else R.string.editor_edit),
        "recipe-form-cancel",
        cancel,
        "recipe-form",
        confirm =
            SheetConfirm(stringResource(R.string.editor_save), "recipe-form-save", enabled = editor.form.title.isNotBlank()) {
                viewModel.save(onSaved, onDismiss)
            },
        keepsOpen = true,
    ) {
        RecipeEditorFields(editor, viewModel::change)
    }
}

@Composable
internal fun RecipeEditorFields(
    editor: EditorState,
    change: ((RecipeForm) -> RecipeForm) -> Unit,
) {
    val form = editor.form
    val problem =
        when {
            editor.tooLong -> stringResource(R.string.editor_too_long)
            else ->
                when (editor.problem) {
                    RecipeFormProblem.TITLE -> stringResource(R.string.editor_need_title)
                    RecipeFormProblem.SERVINGS -> stringResource(R.string.editor_need_servings)
                    RecipeFormProblem.TIMES -> stringResource(R.string.editor_need_times, CookPlan.MAX_MINUTES)
                    null -> null
                }
        }
    problem?.let { BasicText(it, Modifier.testTag("recipe-form-problem"), style = appText(13f, WarningText.color())) }
    val optional = stringResource(R.string.editor_optional)
    RecipeCard {
        RecipeField(
            stringResource(R.string.editor_title),
            form.title,
            { value -> change { it.copy(title = value) } },
            "recipe-form-title",
        )
        NumberField(stringResource(R.string.editor_servings), form.servings, optional, "recipe-form-servings") { value ->
            change { it.copy(servings = value) }
        }
        NumberField(stringResource(R.string.editor_prep), form.prepMinutes, optional, "recipe-form-prep") { value ->
            change { it.copy(prepMinutes = value) }
        }
        NumberField(stringResource(R.string.editor_cook), form.cookMinutes, optional, "recipe-form-cook") { value ->
            change { it.copy(cookMinutes = value) }
        }
    }
    StyleSectionTitle(stringResource(R.string.recipe_ingredients))
    val example = stringResource(R.string.editor_ingredient_example)
    form.ingredients.forEachIndexed { index, line ->
        val name = stringResource(R.string.editor_ingredient_n, index + 1)
        RecipeCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RecipeField(
                    name,
                    line.text,
                    { value ->
                        change { f ->
                            f.copy(
                                ingredients =
                                    f.ingredients.map {
                                        if (it.key ==
                                            line.key
                                        ) {
                                            it.copy(text = value)
                                        } else {
                                            it
                                        }
                                    },
                            )
                        }
                    },
                    "recipe-form-ingredient-${index + 1}",
                    Modifier.weight(1f),
                    placeholder = example,
                )
                RowMenu(
                    name,
                    index,
                    form.ingredients.size,
                    onMove = { to -> change { it.copy(ingredients = it.ingredients.swapped(index, to)) } },
                    onRemove = { change { f -> f.copy(ingredients = f.ingredients.filter { it.key != line.key }) } },
                )
            }
        }
    }
    RecipeAction(
        stringResource(R.string.editor_add_ingredient),
        "plus",
        { change { it.copy(ingredients = it.ingredients + RecipeForm.Line()) } },
        Modifier.testTag("recipe-form-add-ingredient"),
    )
    StyleSectionTitle(stringResource(R.string.recipe_method))
    StepFields(form, change)
    RecipeAction(
        stringResource(R.string.editor_add_step),
        "plus",
        { change { it.copy(steps = it.steps + RecipeForm.Step()) } },
        Modifier.testTag("recipe-form-add-step"),
    )
    RecipeCard {
        RecipeField(
            stringResource(R.string.editor_tags),
            form.tags,
            { value -> change { it.copy(tags = value) } },
            "recipe-form-tags",
        )
        RecipeField(
            stringResource(R.string.editor_notes),
            form.notes,
            { value -> change { it.copy(notes = value) } },
            "recipe-form-notes",
            lines = 2,
        )
    }
    BasicText(stringResource(R.string.editor_tags_footer), style = appText(13f, ClearlistTheme.colors.textSecondary))
    RecipeCard {
        RecipeField(
            stringResource(R.string.editor_dietary),
            form.dietary,
            { value -> change { it.copy(dietary = value) } },
            "recipe-form-dietary",
            lines = 2,
        )
    }
    BasicText(stringResource(R.string.editor_dietary_footer), style = appText(13f, ClearlistTheme.colors.textSecondary))
}

/**
 * The steps, each with when it can start ([StepOrder]). They move by the grip or by Move Up and Move Down; a move that
 * would put a step above one it starts after is refused and says why.
 */
@Composable
private fun StepFields(
    form: RecipeForm,
    change: ((RecipeForm) -> RecipeForm) -> Unit,
) {
    val optional = stringResource(R.string.editor_optional)
    val notSaid = stringResource(R.string.editor_not_said)
    val yes = stringResource(R.string.editor_yes)
    val waits = stringResource(R.string.editor_waits)
    var choosing by remember { mutableStateOf<String?>(null) }
    // The step that couldn't be moved and why, as positions.
    var refused by remember { mutableStateOf<Pair<String, StepOrder.Blocked>?>(null) }
    // A refused drag leaves the column showing the new order: it is drawn afresh.
    var refusals by remember { mutableIntStateOf(0) }

    fun rows(apply: (List<StepOrder.Row>) -> List<StepOrder.Row>) {
        refused = null
        change { it.withSteps(apply(it.stepRows)) }
    }

    fun move(
        from: Int,
        to: Int,
    ) {
        val current = form.stepRows
        val blocked = StepOrder.blocked(current, from, to)
        if (blocked != null) {
            refused = current[from].id to blocked
            refusals++
        } else {
            rows { StepOrder.moved(it, from, to) ?: it }
        }
    }

    val ids = form.steps.map { UUID.nameUUIDFromBytes(it.key.toByteArray()) }
    key(refusals) {
        val moveTo = { _: List<UUID>, from: Int, destination: Int -> move(from, if (destination > from) destination - 1 else destination) }
        ReorderColumn(ids, onMove = moveTo) { index, position, handle ->
            val step = form.steps[index]
            val name = stringResource(R.string.editor_step_n, position + 1)
            val set: ((RecipeForm.Step) -> RecipeForm.Step) -> Unit = { edit ->
                change { f -> f.copy(steps = f.steps.map { if (it.key == step.key) edit(it) else it }) }
            }
            RecipeCard(Modifier.padding(bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RecipeField(
                        name,
                        step.text,
                        { value -> set { it.copy(text = value) } },
                        "recipe-form-step-${position + 1}",
                        Modifier.weight(1f),
                    )
                    RowMenu(
                        name,
                        index,
                        form.steps.size,
                        onMove = { to -> move(index, to) },
                        onRemove = { rows { StepOrder.removing(it, index) } },
                    )
                    handle(name)
                }
                refused?.takeIf { it.first == step.key }?.second?.let {
                    BasicText(
                        stringResource(R.string.step_blocked, it.later + 1, it.earlier + 1),
                        Modifier.testTag("recipe-form-step-move-notice").semantics { liveRegion = LiveRegionMode.Polite },
                        style = appText(13f, WarningText.color()),
                    )
                }
                NumberField(
                    stringResource(R.string.editor_minutes),
                    step.minutes,
                    optional,
                    "recipe-form-step-minutes-${position + 1}",
                ) { value ->
                    set { it.copy(minutes = value) }
                }
                RecipeChoice<Boolean?>(
                    stringResource(R.string.editor_someone),
                    step.handsOn,
                    listOf(null to notSaid, true to yes, false to waits),
                    { value -> set { it.copy(handsOn = value) } },
                    "recipe-form-step-hands-${position + 1}",
                )
                RecipeField(
                    stringResource(R.string.editor_equipment),
                    step.equipment,
                    { value -> set { it.copy(equipment = value) } },
                    "recipe-form-step-equipment-${position + 1}",
                    spoken = stringResource(R.string.editor_equipment_for, position + 1),
                )
                if (index > 0) {
                    StepStart(form, index, choosing == step.key, { choosing = step.key.takeIf { key -> key != choosing } }, ::rows)
                }
            }
        }
    }
}

/** "Can be done at the same time as step 2" and "Can start after…", with what is only ever suggested. */
@Composable
private fun StepStart(
    form: RecipeForm,
    index: Int,
    open: Boolean,
    onOpen: () -> Unit,
    rows: ((List<StepOrder.Row>) -> List<StepOrder.Row>) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val current = form.stepRows
    val waiting = StepOrder.waits(current, index).toSet()
    val done = StepOrder.before(current, index)
    val numbers = current.indices.filter { current[it].id in waiting }.map { "${it + 1}" }
    val starts =
        when (numbers.size) {
            0 -> stringResource(R.string.step_starts_now)
            1 -> stringResource(R.string.step_starts_one, numbers.first())
            else -> stringResource(R.string.step_starts_many, Kitchen.andList(numbers))
        }
    val sideBySide = StepOrder.isSideBySide(current, index)
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(sideBySide, role = Role.Switch) { on -> rows { StepOrder.settingSideBySide(it, index, on) } }
            .testTag("recipe-form-step-same-${index + 1}")
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Symbol(if (sideBySide) "checkmark.circle.fill" else "circle", 20f, if (sideBySide) colors.accent else colors.textTertiary)
        BasicText(stringResource(R.string.step_same_time, index), Modifier.weight(1f), style = appText(16f, colors.text))
    }
    val state = stringResource(if (open) R.string.step_open else R.string.step_closed)
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) { stateDescription = state }
            .testTag("recipe-form-step-after-${index + 1}")
            .heightIn(min = 48.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        BasicText(stringResource(R.string.step_start_after), style = appText(16f, colors.accent))
        BasicText(starts, style = appText(13f, colors.textSecondary))
    }
    if (open) {
        for (other in 0 until index) {
            val id = current[other].id
            val text = form.steps[other].text.trim()
            val title = if (text.isEmpty()) stringResource(R.string.editor_step_n, other + 1) else "${other + 1}. $text"
            val ticked = id in waiting
            val through = if (!ticked && id in done) stringResource(R.string.step_through) else null
            RecipeTick(
                title,
                through,
                ticked,
                { rows { StepOrder.toggled(it, index, id) } },
                Modifier.testTag("recipe-form-step-after-${index + 1}-${other + 1}"),
            )
        }
        if (form.steps[index].after != null) {
            RecipeLink(stringResource(R.string.step_usual, index), { rows { StepOrder.settingSideBySide(it, index, false) } })
        }
    }
    val extra = StepOrder.suggestion(current, index).toSet()
    if (extra.isNotEmpty()) {
        // A suggestion, said as one: nothing changes unless it is tapped.
        val missed = current.indices.filter { current[it].id in extra }.map { "${it + 1}" }
        val also =
            if (missed.size == 1) {
                stringResource(R.string.step_also_one, missed.first())
            } else {
                stringResource(R.string.step_also_many, Kitchen.andList(missed))
            }
        RecipeLink(
            stringResource(R.string.step_suggested, also),
            { rows { StepOrder.accepting(it, index) } },
            Modifier.testTag("recipe-form-step-suggestion-${index + 1}"),
        )
    }
}

@Composable
private fun NumberField(
    label: String,
    value: String,
    optional: String,
    tag: String,
    onChange: (String) -> Unit,
) {
    RecipeField(label, value, onChange, tag, placeholder = optional, keyboard = KeyboardType.Number)
}

private fun <T> List<T>.swapped(
    a: Int,
    b: Int,
): List<T> {
    if (a !in indices || b !in indices) return this
    return toMutableList().also {
        it[a] = this[b]
        it[b] = this[a]
    }
}

@Composable
private fun RowMenu(
    name: String,
    index: Int,
    count: Int,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val up = stringResource(R.string.editor_move_up)
    val down = stringResource(R.string.editor_move_down)
    val remove = stringResource(R.string.editor_remove)
    Box {
        StyleIconButton("ellipsis", stringResource(R.string.editor_more_for, name), { open = true })
        ContextMenu(
            open,
            onDismiss = { open = false },
            entries =
                listOfNotNull(
                    MenuEntry(up, "arrow.up") { onMove(index - 1) }.takeIf { index > 0 },
                    MenuEntry(down, "arrow.down") { onMove(index + 1) }.takeIf { index < count - 1 },
                    MenuEntry(remove, "minus.circle", destructive = true, onClick = onRemove),
                ),
        )
    }
}
