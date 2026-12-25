package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.inbox.RecipeStore
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormSwitch
import com.mwbm.clearlist.core.designsystem.component.PageAction
import com.mwbm.clearlist.core.designsystem.component.PageCard
import com.mwbm.clearlist.core.designsystem.component.PageField
import com.mwbm.clearlist.core.designsystem.component.PageNote
import com.mwbm.clearlist.core.designsystem.component.PageSection
import com.mwbm.clearlist.core.designsystem.component.PageTag
import com.mwbm.clearlist.core.designsystem.component.PageTick
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.bodySize
import com.mwbm.clearlist.core.designsystem.component.pageColors
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.CookPayload
import com.mwbm.clearlist.core.featureslogic.CookPlan
import com.mwbm.clearlist.core.featureslogic.Kitchen
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.RecipeForm
import com.mwbm.clearlist.core.featureslogic.RecipeFormProblem
import com.mwbm.clearlist.core.featureslogic.RecipeLineText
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
    /** Said at the top: how an import's words were read. */
    val note: RecipeNote? = null,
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
            note: RecipeNote? = null,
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
            editing.value = EditorState(null, base, filled, note = note)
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
    RecipePageSheet(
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

/** The recipe laid out as its page is: each section is added to, taken from and put in order where it stands. */
@Composable
internal fun RecipeEditorFields(
    editor: EditorState,
    change: ((RecipeForm) -> RecipeForm) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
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
    editor.note?.let { PageNote(it.words(), Modifier.testTag("recipe-form-note")) }
    problem?.let { PageNote(it, Modifier.testTag("recipe-form-problem"), warning = true) }
    // The row just added, which is then typed in.
    var added by remember { mutableStateOf<String?>(null) }
    PageCard {
        RecipeInput(
            form.title,
            { value -> change { it.copy(title = value) } },
            stringResource(R.string.editor_title),
            "recipe-form-title",
            Modifier.fillMaxWidth(),
            style =
                appText(
                    if (tokens.style == ClearlistStyle.COMPACT) 18f else 21f,
                    tokens.colors.text,
                    if (tokens.style == ClearlistStyle.LEDGER) FontWeight.Normal else FontWeight.Bold,
                ),
            height = 52.dp,
        )
    }
    PageSection(stringResource(R.string.recipe_ingredients)) {
        IngredientRows(form, added, change)
        PageAction(
            stringResource(R.string.editor_add_ingredient),
            "plus",
            {
                val line = RecipeForm.Line()
                added = line.key
                change { it.copy(ingredients = it.ingredients + line) }
            },
            Modifier.testTag("recipe-form-add-ingredient"),
        )
    }
    PageSection(stringResource(R.string.recipe_method)) {
        StepRows(form, added, change)
        PageAction(
            stringResource(R.string.editor_add_step),
            "plus",
            {
                val step = RecipeForm.Step()
                added = step.key
                change { it.copy(steps = it.steps + step) }
            },
            Modifier.testTag("recipe-form-add-step"),
        )
    }
    PageSection(stringResource(R.string.editor_details), note = stringResource(R.string.editor_details_footer)) {
        val optional = stringResource(R.string.editor_optional)
        NumberRow(stringResource(R.string.editor_servings), form.servings, optional, "recipe-form-servings") { value ->
            change { it.copy(servings = value) }
        }
        NumberRow(stringResource(R.string.editor_prep), form.prepMinutes, optional, "recipe-form-prep") { value ->
            change { it.copy(prepMinutes = value) }
        }
        NumberRow(stringResource(R.string.editor_cook), form.cookMinutes, optional, "recipe-form-cook") { value ->
            change { it.copy(cookMinutes = value) }
        }
        RecipeInput(
            form.tags,
            { value -> change { it.copy(tags = value) } },
            stringResource(R.string.editor_tags),
            "recipe-form-tags",
            Modifier.fillMaxWidth(),
        )
        RecipeInput(
            form.notes,
            { value -> change { it.copy(notes = value) } },
            stringResource(R.string.editor_notes),
            "recipe-form-notes",
            Modifier.fillMaxWidth(),
        )
        RecipeInput(
            form.dietary,
            { value -> change { it.copy(dietary = value) } },
            stringResource(R.string.editor_dietary),
            "recipe-form-dietary",
            Modifier.fillMaxWidth(),
        )
    }
}

/** A row's id for [ReorderColumn]. */
private fun rowId(key: String): UUID = UUID.nameUUIDFromBytes(key.toByteArray())

/** One ingredient or step: what takes it away, its words and [trailing], the grip last. */
@Composable
private fun EditorRow(
    removeLabel: String,
    removeTag: String,
    onRemove: () -> Unit,
    value: String,
    onChange: (String) -> Unit,
    label: String,
    placeholder: String,
    tag: String,
    focus: Boolean,
    trailing: @Composable () -> Unit,
) {
    val red = ClearlistTheme.tokens.system.red
    val requester = remember { FocusRequester() }
    LaunchedEffect(focus) { if (focus) requester.requestFocus() }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            Modifier
                .testTag(removeTag)
                // Grows with its symbol at the largest text, so it never covers the words.
                .sizeIn(minWidth = 30.dp, minHeight = 44.dp)
                .clickable(role = Role.Button, onClick = onRemove)
                .semantics { contentDescription = removeLabel },
            contentAlignment = Alignment.CenterStart,
        ) {
            Symbol("minus.circle.fill", 20f, red)
        }
        RecipeInput(value, onChange, label, tag, Modifier.weight(1f).focusRequester(requester), placeholder = placeholder)
        trailing()
    }
}

/** The line over every row but the first of those that move together. */
@Composable
private fun RowLine(position: Int) {
    if (position > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(ClearlistTheme.colors.separator))
}

@Composable
private fun IngredientRows(
    form: RecipeForm,
    added: String?,
    change: ((RecipeForm) -> RecipeForm) -> Unit,
) {
    val example = stringResource(R.string.editor_ingredient_example)
    ReorderColumn(
        form.ingredients.map { rowId(it.key) },
        onMove = { _, from, destination ->
            val to = if (destination > from) destination - 1 else destination
            change { it.copy(ingredients = it.ingredients.toMutableList().apply { add(to, removeAt(from)) }) }
        },
    ) { index, position, handle ->
        val line = form.ingredients[index]
        val name = stringResource(R.string.editor_ingredient_n, position + 1)
        Column {
            RowLine(position)
            EditorRow(
                stringResource(R.string.editor_remove_ingredient, position + 1),
                "recipe-form-remove-ingredient-${position + 1}",
                { change { f -> f.copy(ingredients = f.ingredients.filter { it.key != line.key }) } },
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
                name,
                example,
                "recipe-form-ingredient-${position + 1}",
                added == line.key,
            ) { handle(name) }
        }
    }
}

/**
 * The steps, each with its timer and when it can start ([StepOrder]) behind it. A move that would put a step above one
 * it starts after is refused and says why.
 */
@Composable
private fun StepRows(
    form: RecipeForm,
    added: String?,
    change: ((RecipeForm) -> RecipeForm) -> Unit,
) {
    // The step whose timer and other details are open, and the one whose "Can start after…" is.
    var opened by remember { mutableStateOf<String?>(null) }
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

    key(refusals) {
        ReorderColumn(
            form.steps.map { rowId(it.key) },
            onMove = { _, from, destination -> move(from, if (destination > from) destination - 1 else destination) },
        ) { index, position, handle ->
            val step = form.steps[index]
            val number = position + 1
            val name = stringResource(R.string.editor_step_n, number)
            val set: ((RecipeForm.Step) -> RecipeForm.Step) -> Unit = { edit ->
                change { f -> f.copy(steps = f.steps.map { if (it.key == step.key) edit(it) else it }) }
            }
            Column {
                RowLine(position)
                EditorRow(
                    stringResource(R.string.editor_remove_step, number),
                    "recipe-form-remove-step-$number",
                    { rows { StepOrder.removing(it, index) } },
                    step.text,
                    { value -> set { it.copy(text = value) } },
                    name,
                    name,
                    "recipe-form-step-$number",
                    added == step.key,
                ) {
                    TimerButton(step, number, opened == step.key) { opened = step.key.takeIf { it != opened } }
                    handle(name)
                }
                refused?.takeIf { it.first == step.key }?.second?.let {
                    PageNote(
                        stringResource(R.string.step_blocked, it.later + 1, it.earlier + 1),
                        Modifier.testTag("recipe-form-step-move-notice").semantics { liveRegion = LiveRegionMode.Polite },
                        warning = true,
                    )
                }
                if (opened == step.key) {
                    StepDetails(step, number, set) {
                        if (index > 0) {
                            StepStart(form, index, choosing == step.key, { choosing = step.key.takeIf { it != choosing } }, ::rows)
                        }
                    }
                }
            }
        }
    }
}

/** "10 min", from the step's own time or else its words; "+ Timer" without either. Opens the step's details. */
@Composable
private fun TimerButton(
    step: RecipeForm.Step,
    number: Int,
    open: Boolean,
    onClick: () -> Unit,
) {
    val minutes = step.minutes.trim().toIntOrNull() ?: CookPayload.timers(step.text).firstOrNull()
    val label =
        minutes?.let { stringResource(R.string.editor_timer_for, number, RecipeLineText.time(it)) }
            ?: stringResource(R.string.editor_add_timer_to, number)
    val state = stringResource(if (open) R.string.step_open else R.string.step_closed)
    Box(
        Modifier
            .testTag("recipe-form-step-timer-$number")
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = label
                stateDescription = state
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.clearAndSetSemantics {}) {
            if (minutes != null) {
                PageTag(RecipeLineText.time(minutes))
            } else {
                BasicText(
                    stringResource(R.string.editor_add_timer),
                    style = appText(13f, ClearlistTheme.colors.textSecondary, FontWeight.SemiBold),
                )
            }
        }
    }
}

/** What an opened step holds: its timer, whether someone is needed, its equipment and then [order]. */
@Composable
private fun StepDetails(
    step: RecipeForm.Step,
    number: Int,
    set: ((RecipeForm.Step) -> RecipeForm.Step) -> Unit,
    order: @Composable () -> Unit,
) {
    val someone = stringResource(R.string.editor_someone)
    Column(Modifier.padding(start = 34.dp, bottom = 8.dp)) {
        NumberRow(
            stringResource(R.string.editor_minutes),
            step.minutes,
            CookPayload.timers(step.text).firstOrNull()?.toString() ?: stringResource(R.string.editor_no_timer),
            "recipe-form-step-minutes-$number",
        ) { value -> set { it.copy(minutes = value) } }
        PageField(someone) {
            RecipePicker<Boolean?>(
                someone,
                step.handsOn,
                listOf(
                    null to stringResource(R.string.editor_not_said),
                    true to stringResource(R.string.editor_yes),
                    false to stringResource(R.string.editor_waits),
                ),
                { value -> set { it.copy(handsOn = value) } },
                "recipe-form-step-hands-$number",
            )
        }
        RecipeInput(
            step.equipment,
            { value -> set { it.copy(equipment = value) } },
            stringResource(R.string.editor_equipment_for, number),
            "recipe-form-step-equipment-$number",
            Modifier.fillMaxWidth(),
            placeholder = stringResource(R.string.editor_equipment),
        )
        order()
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
    val accent = pageColors().accent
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
    Box(Modifier.fillMaxWidth().height(1.dp).background(colors.separator))
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(sideBySide, role = Role.Switch) { on -> rows { StepOrder.settingSideBySide(it, index, on) } }
            .testTag("recipe-form-step-same-${index + 1}")
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BasicText(stringResource(R.string.step_same_time, index), Modifier.weight(1f), style = appText(16f, colors.text))
        FormSwitch(sideBySide)
    }
    val state = stringResource(if (open) R.string.step_open else R.string.step_closed)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onOpen)
            .semantics(mergeDescendants = true) { stateDescription = state }
            .testTag("recipe-form-step-after-${index + 1}")
            .heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(stringResource(R.string.step_start_after), style = appText(16f, accent))
            BasicText(starts, style = appText(13f, colors.textSecondary))
        }
        Symbol(if (open) "chevron.up" else "chevron.down", 13f, colors.textTertiary)
    }
    if (open) {
        for (other in 0 until index) {
            val id = current[other].id
            val text = form.steps[other].text.trim()
            val title = if (text.isEmpty()) stringResource(R.string.editor_step_n, other + 1) else "${other + 1}. $text"
            val ticked = id in waiting
            Row(
                Modifier
                    .fillMaxWidth()
                    .toggleable(ticked, role = Role.Checkbox) { rows { StepOrder.toggled(it, index, id) } }
                    .testTag("recipe-form-step-after-${index + 1}-${other + 1}")
                    .heightIn(min = 44.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                PageTick(ticked)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    BasicText(title, style = appText(16f, colors.text), maxLines = 3)
                    if (!ticked && id in done) {
                        BasicText(stringResource(R.string.step_through), style = appText(12f, colors.textSecondary))
                    }
                }
            }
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
        PageAction(
            stringResource(R.string.step_suggested, also),
            "lightbulb",
            { rows { StepOrder.accepting(it, index) } },
            Modifier.testTag("recipe-form-step-suggestion-${index + 1}"),
        )
    }
}

/** A name and the number it is set to; empty says [prompt]. */
@Composable
private fun NumberRow(
    label: String,
    value: String,
    prompt: String,
    tag: String,
    onChange: (String) -> Unit,
) {
    PageField(label) {
        RecipeInput(
            value,
            onChange,
            label,
            tag,
            // The rest of its line, so the number is at the end beside its name or under it.
            Modifier.weight(1f).widthIn(min = 110.dp * LocalDensity.current.fontScale),
            placeholder = prompt,
            style =
                AppFont
                    .appNumber(ClearlistTheme.tokens.bodySize)
                    .copy(color = ClearlistTheme.colors.text, textAlign = TextAlign.End),
            keyboard = KeyboardType.Number,
            height = 44.dp,
        )
    }
}
