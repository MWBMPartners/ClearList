package com.mwbm.clearlist.feature.cooking

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.CookDraft
import com.mwbm.clearlist.core.featureslogic.CookPlan
import com.mwbm.clearlist.core.featureslogic.CookingDish
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.RecipeJson
import com.mwbm.clearlist.core.featureslogic.RecipeReading
import com.mwbm.clearlist.core.network.ListShareMember
import com.mwbm.clearlist.feature.listdetail.EventDateDialog
import com.mwbm.clearlist.feature.listdetail.EventTimeDialog
import com.mwbm.clearlist.feature.listdetail.PickerCapsule
import kotlinx.coroutines.flow.flowOf
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** What the review screen draws (iOS `CookingReview`). */
internal data class CookingReviewUi(
    val dishes: List<CookingDish>,
    val draft: CookDraft,
    val servedTimePicked: Boolean,
    val opened: Long,
    /** Shared: the names of who would cook, this person first; null alone. */
    val cooks: List<String>?,
    val canTap: Boolean,
    val error: String?,
    val isStarting: Boolean,
)

@Composable
internal fun CookingReview(
    viewModel: CookingViewModel,
    onClose: () -> Unit,
) {
    val entry = viewModel.entry
    val plan = entry.plan
    val members by remember(plan?.id) { plan?.let { viewModel.members(it.id) } ?: flowOf(emptyList<ListShareMember>()) }
        .collectAsStateWithLifecycle(emptyList())
    val words = cookingWords()
    val cooks = viewModel.cooks(members)
    val draft =
        remember(entry.dishes, entry.equipment, entry.serveAt, entry.opened, cooks) {
            CookDraft.of(entry.dishes, entry.equipment, entry.serveAt, entry.opened, cooks)
        }
    val names = CookingPeople.names(members)
    val me = viewModel.me
    val you = stringResource(R.string.cooking_you)
    val someone = stringResource(R.string.cooking_someone)
    CookingReviewPage(
        CookingReviewUi(
            dishes = entry.dishes,
            draft = draft,
            servedTimePicked = entry.serveAt != null,
            opened = entry.opened,
            cooks = plan?.let { cooks.map { if (it == me) you else names[it] ?: someone } },
            canTap = plan?.isSharedViewer != true,
            error = entry.refusal?.let(words::refusal),
            isStarting = entry.isStarting,
        ),
        onClose = onClose,
        onAnswer = viewModel::answer,
        onServeAt = viewModel::serveAt,
        onEquipment = viewModel::equipment,
        onStart = { together -> viewModel.start(draft.payload, together, suggested = draft.plan != null && entry.serveAt == null) },
    )
}

private data class Question(
    val number: Int,
    val dish: Int,
    val step: Int,
)

/** Steps the recipe doesn't answer for, as they were when the screen opened plus those answered since. */
private fun questions(dishes: List<CookingDish>): List<Question> {
    val result = mutableListOf<Question>()
    dishes.forEachIndexed { d, dish ->
        dish.document.steps.forEachIndexed { s, step ->
            if (step.minutes == null || step.handsOn == null || ASKED in step.extra) result.add(Question(result.size, d, s))
        }
    }
    return result
}

private const val ASKED = "asked"

/** [document] with one step answered. The mark keeps its row; it is never sent or saved. */
private fun answered(
    document: RecipeDocument,
    index: Int,
    change: (RecipeDocument.Step) -> RecipeDocument.Step,
): RecipeDocument =
    document.copy(
        steps =
            document.steps.mapIndexed { i, step ->
                if (i == index) change(step.copy(extra = step.extra + (ASKED to RecipeJson.Bool(true)))) else step
            },
    )

@Composable
internal fun CookingReviewPage(
    ui: CookingReviewUi,
    onClose: () -> Unit,
    onAnswer: (Int, RecipeDocument) -> Unit,
    onServeAt: (Long) -> Unit,
    onEquipment: (String, Int) -> Unit,
    onStart: (together: Boolean) -> Unit,
) {
    val words = cookingWords()
    val draft = ui.draft
    val payload = draft.payload
    val together = ui.cooks != null && payload.isComplete
    Column(Modifier.fillMaxSize().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        CookingTopBar(stringResource(R.string.cooking_plan_title), onClose)
        Column(
            Modifier
                .weight(1f)
                .widthIn(max = 720.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .testTag("cooking-review")
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            ui.error?.let { BasicText(it, style = appText(15f, WarningText.color())) }
            What(ui, words, onServeAt)
            if (ui.cooks != null) {
                CookingCard {
                    CookingText(stringResource(R.string.cooking_seen_by_all), 14f)
                    CookingText(stringResource(R.string.cooking_cooks, ui.cooks.joinToString(", ")), 14f, secondary = true)
                }
            }
            if (draft.plan == null && payload.steps.isNotEmpty()) {
                CookingCard {
                    val message = if (draft.problem == null) R.string.cooking_no_schedule else R.string.cooking_bad_plan
                    CookingText(stringResource(message), 15f)
                    draft.problem?.let { CookingText(words.problem(it), 13f, secondary = true) }
                }
            }
            Questions(ui.dishes, words, onAnswer)
            Equipment(draft, words, onEquipment)
            Order(ui, words)
        }
        Column(
            Modifier
                .widthIn(max = 720.dp)
                .fillMaxWidth()
                .background(ClearlistTheme.colors.canvas)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val centred = appText(13f, ClearlistTheme.colors.textSecondary).copy(textAlign = TextAlign.Center)
            if (ui.cooks != null && !together) BasicText(stringResource(R.string.cooking_add_times), style = centred)
            if (together && !ui.canTap) {
                BasicText(stringResource(R.string.cooking_watching), style = centred)
            } else {
                val title =
                    when {
                        together -> R.string.cooking_together
                        draft.plan != null -> R.string.cooking_start
                        else -> R.string.cooking_step_by_step
                    }
                CookingButton(
                    stringResource(title),
                    { onStart(together) },
                    Modifier.testTag("cooking-start"),
                    primary = true,
                    enabled = payload.steps.isNotEmpty() && !ui.isStarting,
                )
            }
        }
    }
}

@Composable
private fun What(
    ui: CookingReviewUi,
    words: CookingWords,
    onServeAt: (Long) -> Unit,
) {
    val payload = ui.draft.payload
    CookingCard {
        for (dish in payload.dishes) {
            Column(Modifier.semantics(mergeDescendants = true) {}) {
                CookingText(dish.title, 17f, weight = FontWeight.SemiBold)
                dish.servings?.let { CookingText(words.servings(it), 13f, secondary = true) }
            }
        }
        val plan = ui.draft.plan ?: return@CookingCard
        ServeAtRow(payload.serveAt, ui.opened, words, onServeAt)
        if (!ui.servedTimePicked) CookingText(stringResource(R.string.cooking_suggested), 13f, secondary = true)
        LabelValue(stringResource(R.string.cooking_start_at), words.day(plan.start, ui.opened))
        if (plan.lateBy > 0) {
            CookingNote(
                stringResource(R.string.cooking_too_soon, words.duration(plan.lateBy)),
                "exclamationmark.triangle",
                warning = true,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LabelValue(
    label: String,
    value: String,
) {
    FlowRow(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        CookingText(label, 15f)
        CookingText(value, 15f, secondary = true)
    }
}

private enum class Picking { DATE, TIME }

/** "Serve at" with its day and time, from now to six days on. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ServeAtRow(
    serveAt: Long,
    from: Long,
    words: CookingWords,
    onPick: (Long) -> Unit,
) {
    var picking by remember { mutableStateOf<Picking?>(null) }
    val zone = ZoneId.systemDefault()
    val value = Instant.ofEpochSecond(serveAt)
    val accent = ClearlistTheme.colors.accent
    val label = stringResource(R.string.cooking_serve_at)
    val day = value.atZone(zone).toLocalDate()
    // The pickers go under the label together when the line has no room for both.
    FlowRow(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("cooking-serve-at"),
        horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        CookingText(label, 15f, Modifier.padding(end = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                PickerCapsule(dayText(day), enabled = true) { picking = Picking.DATE }
            }
            Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                PickerCapsule(words.time(serveAt), enabled = true) { picking = Picking.TIME }
            }
        }
    }
    val first = Instant.ofEpochSecond(from).atZone(zone).toLocalDate()
    val time = value.atZone(zone).toLocalTime()
    when (picking) {
        Picking.DATE ->
            EventDateDialog(value, zone, accent, { picking = null }, selectable = first..first.plusDays(SERVING_DAYS)) {
                picking = null
                onPick(maxOf(from, it.atTime(time).atZone(zone).toEpochSecond()))
            }
        Picking.TIME ->
            EventTimeDialog(value, zone, accent, DateFormat.is24HourFormat(LocalContext.current), { picking = null }) { h, m ->
                picking = null
                onPick(maxOf(from, day.atTime(h, m).atZone(zone).toEpochSecond()))
            }
        null -> Unit
    }
}

private const val SERVING_DAYS = 6L

@Composable
private fun dayText(day: LocalDate): String {
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val pattern = DateFormat.getBestDateTimePattern(locale, "EEEdMMM")
    return java.time.format.DateTimeFormatter
        .ofPattern(pattern, locale)
        .format(day)
}

@Composable
private fun Questions(
    dishes: List<CookingDish>,
    words: CookingWords,
    onAnswer: (Int, RecipeDocument) -> Unit,
) {
    val empty = dishes.filter { it.document.steps.isEmpty() }
    if (empty.isNotEmpty()) {
        CookingCard { for (dish in empty) CookingText(stringResource(R.string.cooking_no_steps, dish.document.title), 15f) }
    }
    val asked = questions(dishes)
    if (asked.isEmpty()) return
    StyleSectionTitle(stringResource(R.string.cooking_for_schedule))
    for (question in asked) {
        CookingCard {
            QuestionRow(question.number, dishes[question.dish].document.steps[question.step], words) { change ->
                onAnswer(question.dish, answered(dishes[question.dish].document, question.step, change))
            }
        }
    }
    CookingText(stringResource(R.string.cooking_for_this_time), 13f, secondary = true)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuestionRow(
    number: Int,
    step: RecipeDocument.Step,
    words: CookingWords,
    onAnswer: ((RecipeDocument.Step) -> RecipeDocument.Step) -> Unit,
) {
    val colors = ClearlistTheme.colors
    BasicText(step.text, style = appText(15f, colors.text), maxLines = 4)
    val label = stringResource(R.string.cooking_minutes_label)
    // What is typed stays typed: an amount out of range answers nothing.
    var typed by remember(number) { mutableStateOf(step.minutes?.toString().orEmpty()) }
    LaunchedEffect(step.minutes) { if (step.minutes != null && typed.toIntOrNull() != step.minutes) typed = step.minutes.toString() }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CookingText(label, 14f, secondary = true)
        val shape = RoundedCornerShape(ClearlistTheme.metrics.fieldRadius)
        BasicTextField(
            typed,
            { text ->
                typed = text.filter(Char::isDigit).take(5)
                val minutes = typed.toIntOrNull()?.takeIf { it in 1..CookPlan.MAX_MINUTES }
                onAnswer { it.copy(minutes = minutes) }
            },
            Modifier
                .weight(1f)
                .clip(shape)
                .background(colors.field, shape)
                .heightIn(min = 48.dp)
                .padding(horizontal = 12.dp, vertical = 12.dp)
                .testTag("cooking-minutes-$number")
                .semantics { contentDescription = label },
            textStyle = appText(16f, colors.text).copy(textAlign = TextAlign.End),
            singleLine = true,
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
    }
    val suggestion = remember(step.text) { RecipeReading.durations(step.text).firstOrNull() }
    if (step.minutes == null && suggestion != null) {
        CookingTextButton(
            stringResource(R.string.cooking_use_time, words.duration(suggestion.high * 60L)),
            { onAnswer { it.copy(minutes = suggestion.high) } },
            Modifier.testTag("cooking-suggest-$number"),
        )
    }
    val needs = stringResource(R.string.cooking_needs_someone)
    FlowRow(
        Modifier
            .fillMaxWidth()
            .selectableGroup()
            .semantics { contentDescription = needs }
            .testTag("cooking-hands-$number"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for ((value, title) in listOf(true to R.string.cooking_hands_on, false to R.string.cooking_just_waiting)) {
            Choice(stringResource(title), step.handsOn == value) { onAnswer { it.copy(handsOn = value) } }
        }
    }
}

@Composable
private fun Choice(
    title: String,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val shape = RoundedCornerShape(ClearlistTheme.metrics.fieldRadius)
    Box(
        Modifier
            .clip(shape)
            .background(if (selected) colors.cta else colors.field, shape)
            .selectable(selected, role = Role.RadioButton, onClick = onSelect)
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(title, style = appText(15f, if (selected) colors.onCta else colors.text, FontWeight.Medium))
    }
}

@Composable
private fun Equipment(
    draft: CookDraft,
    words: CookingWords,
    onEquipment: (String, Int) -> Unit,
) {
    val payload = draft.payload
    if (draft.plan == null || payload.equipment.isEmpty()) return
    StyleSectionTitle(stringResource(R.string.cooking_what_you_have))
    CookingCard {
        for (name in payload.equipment.keys.sorted()) {
            val count = payload.equipment[name] ?: 0
            val label =
                stringResource(R.string.cooking_equipment_count, name.replaceFirstChar { it.titlecase() }, count)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CookingText(label, 15f, Modifier.weight(1f))
                // The signs carry the row's words, so TalkBack says which count each changes.
                StyleIconButton("minus.circle", "− $label", { if (count > 1) onEquipment(name, count - 1) })
                StyleIconButton("plus.circle", "+ $label", { if (count < MAX_EQUIPMENT) onEquipment(name, count + 1) })
            }
        }
        for ((name, uses, have) in CookDraft.sharing(payload)) {
            CookingNote(words.sharing(name, uses, have), "arrow.triangle.swap")
        }
    }
}

private const val MAX_EQUIPMENT = 10

@Composable
private fun Order(
    ui: CookingReviewUi,
    words: CookingWords,
) {
    val payload = ui.draft.payload
    if (payload.steps.isEmpty()) return
    val starts =
        ui.draft.plan
            ?.steps
            .orEmpty()
            .associate { it.id to it.start }
    val waiting = stringResource(R.string.cooking_waiting)
    StyleSectionTitle(stringResource(R.string.cooking_in_this_order))
    CookingCard {
        for (step in payload.steps.sortedBy { starts[it.id] ?: 0L }) {
            Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                CookingText(step.text, 15f)
                val detail =
                    listOfNotNull(
                        starts[step.id]?.let { words.day(it, ui.opened) },
                        step.minutes?.let { words.duration(it * 60L) },
                        waiting.takeIf { step.handsOn == false },
                        payload.dishTitle(step.dish).takeIf { payload.dishes.size > 1 },
                    )
                if (detail.isNotEmpty()) CookingText(detail.joinToString(" · "), 12f, secondary = true)
            }
        }
    }
}
