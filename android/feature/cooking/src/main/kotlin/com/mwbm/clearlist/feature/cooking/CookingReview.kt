package com.mwbm.clearlist.feature.cooking

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalPageHex
import com.mwbm.clearlist.core.designsystem.component.PageButton
import com.mwbm.clearlist.core.designsystem.component.PageCard
import com.mwbm.clearlist.core.designsystem.component.PageChips
import com.mwbm.clearlist.core.designsystem.component.PageField
import com.mwbm.clearlist.core.designsystem.component.PageNote
import com.mwbm.clearlist.core.designsystem.component.PageRow
import com.mwbm.clearlist.core.designsystem.component.PageScreen
import com.mwbm.clearlist.core.designsystem.component.PageSection
import com.mwbm.clearlist.core.designsystem.component.PageStepper
import com.mwbm.clearlist.core.designsystem.component.PageTag
import com.mwbm.clearlist.core.designsystem.component.PageTitle
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.bodySize
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.CookDraft
import com.mwbm.clearlist.core.featureslogic.CookPayload
import com.mwbm.clearlist.core.featureslogic.CookPlan
import com.mwbm.clearlist.core.featureslogic.CookingDish
import com.mwbm.clearlist.core.featureslogic.RecipeDocument
import com.mwbm.clearlist.core.featureslogic.RecipeHue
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
        onStart = { together ->
            val payload = if (draft.plan == null) CookPayload.stepByStep(entry.dishes) else draft.payload
            viewModel.start(payload, together, suggested = draft.plan != null && entry.serveAt == null)
        },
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
    val hex =
        ui.dishes
            .firstOrNull()
            ?.let { RecipeHue.hex(it.document.title) }
    CompositionLocalProvider(LocalPageHex provides hex) {
        PageScreen(
            Modifier.imePadding(),
            tag = "cooking-review",
            bar = { CookingTopBar(stringResource(R.string.cooking_plan_title), onClose) },
            foot = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val centred = appText(13f, ClearlistTheme.colors.textSecondary).copy(textAlign = TextAlign.Center)
                    if (ui.cooks != null && !together) {
                        BasicText(stringResource(R.string.cooking_add_times), Modifier.fillMaxWidth(), style = centred)
                    }
                    if (together && !ui.canTap) {
                        BasicText(stringResource(R.string.cooking_watching), Modifier.fillMaxWidth(), style = centred)
                    } else {
                        val title =
                            when {
                                together -> R.string.cooking_together
                                draft.plan != null -> R.string.cooking_start
                                else -> R.string.cooking_step_by_step
                            }
                        PageButton(
                            stringResource(title),
                            { onStart(together) },
                            Modifier.testTag("cooking-start"),
                            primary = true,
                            enabled = payload.steps.isNotEmpty() && !ui.isStarting,
                        )
                    }
                }
            },
        ) {
            ui.error?.let { PageNote(it, warning = true) }
            What(ui, words, onServeAt)
            if (ui.cooks != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    PageNote(stringResource(R.string.cooking_seen_by_all))
                    PageNote(stringResource(R.string.cooking_cooks, ui.cooks.joinToString(", ")))
                }
            }
            if (draft.plan == null && payload.steps.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val message = if (draft.problem == null) R.string.cooking_no_schedule else R.string.cooking_bad_plan
                    PageNote(stringResource(message))
                    draft.problem?.let { PageNote(words.problem(it)) }
                }
            }
            Questions(ui.dishes, words, onAnswer)
            Equipment(draft, words, onEquipment)
            Order(ui, words)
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
    PageTitle(
        payload.dishes.joinToString(", ") { it.title },
        detail =
            payload.dishes
                .singleOrNull()
                ?.servings
                ?.let { stringResource(R.string.cooking_serves, it) },
    )
    val plan = ui.draft.plan ?: return
    val tokens = ClearlistTheme.tokens
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PageCard {
            ServeAtRow(payload.serveAt, ui.opened, words, onServeAt)
            PageField(stringResource(R.string.cooking_start_at), Modifier.semantics(mergeDescendants = true) {}) {
                BasicText(
                    words.day(plan.start, ui.opened),
                    style = AppFont.appNumber(tokens.bodySize, FontWeight.SemiBold).copy(color = tokens.colors.text),
                )
            }
        }
        if (plan.lateBy > 0) {
            PageNote(stringResource(R.string.cooking_too_soon, words.duration(plan.lateBy)), warning = true)
        } else if (!ui.servedTimePicked) {
            PageNote(stringResource(R.string.cooking_suggested))
        }
    }
}

private enum class Picking { DATE, TIME }

/** "Serve at" with its day and time, from now to six days on. */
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
    PageField(label, Modifier.testTag("cooking-serve-at")) {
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
    for (dish in dishes.filter { it.document.steps.isEmpty() }) {
        PageNote(stringResource(R.string.cooking_no_steps, dish.document.title))
    }
    val asked = questions(dishes)
    if (asked.isEmpty()) return
    PageSection(stringResource(R.string.cooking_for_schedule), note = stringResource(R.string.cooking_for_this_time)) {
        for (question in asked) {
            QuestionRow(question.number, dishes[question.dish].document.steps[question.step], words) { change ->
                onAnswer(question.dish, answered(dishes[question.dish].document, question.step, change))
            }
        }
    }
}

@Composable
private fun QuestionRow(
    number: Int,
    step: RecipeDocument.Step,
    words: CookingWords,
    onAnswer: ((RecipeDocument.Step) -> RecipeDocument.Step) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BasicText(step.text, style = appText(tokens.bodySize, colors.text), maxLines = 4)
        val label = stringResource(R.string.cooking_minutes_label)
        // What is typed stays typed: an amount out of range answers nothing.
        var typed by remember(number) { mutableStateOf(step.minutes?.toString().orEmpty()) }
        LaunchedEffect(step.minutes) {
            if (step.minutes != null && typed.toIntOrNull() != step.minutes) typed = step.minutes.toString()
        }
        PageField(label) {
            val shape = RoundedCornerShape(tokens.metrics.fieldRadius)
            BasicTextField(
                typed,
                { text ->
                    typed = text.filter(Char::isDigit).take(5)
                    val minutes = typed.toIntOrNull()?.takeIf { it in 1..CookPlan.MAX_MINUTES }
                    onAnswer { it.copy(minutes = minutes) }
                },
                Modifier
                    .width(112.dp * LocalDensity.current.fontScale)
                    .clip(shape)
                    .background(if (tokens.style == ClearlistStyle.TINT) colors.surface else colors.field, shape)
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 12.dp, vertical = 12.dp)
                    .testTag("cooking-minutes-$number")
                    .semantics { contentDescription = label },
                textStyle = AppFont.appNumber(tokens.bodySize).copy(color = colors.text, textAlign = TextAlign.End),
                singleLine = true,
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                decorationBox = { field ->
                    Box(contentAlignment = Alignment.CenterEnd) {
                        if (typed.isEmpty()) {
                            BasicText(
                                label,
                                Modifier.clearAndSetSemantics {},
                                style = appText(tokens.bodySize, colors.textTertiary),
                                maxLines = 1,
                            )
                        }
                        field()
                    }
                },
            )
        }
        val suggestion = remember(step.text) { RecipeReading.durations(step.text).firstOrNull() }
        if (step.minutes == null && suggestion != null) {
            Box(
                Modifier
                    .testTag("cooking-suggest-$number")
                    .clickable(role = Role.Button) { onAnswer { it.copy(minutes = suggestion.high) } }
                    .heightIn(min = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                PageTag(stringResource(R.string.cooking_use_time, words.duration(suggestion.high * 60L)))
            }
        }
        val needs = stringResource(R.string.cooking_needs_someone)
        val handsOn = stringResource(R.string.cooking_hands_on)
        val waiting = stringResource(R.string.cooking_just_waiting)
        PageChips<Boolean?>(
            listOf(true, false),
            { if (it == true) handsOn else waiting },
            step.handsOn,
            { value -> onAnswer { it.copy(handsOn = value) } },
            Modifier.selectableGroup().semantics { contentDescription = needs }.testTag("cooking-hands-$number"),
            tag = { "cooking-hands-$number-$it" },
        )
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
    val sharing = CookDraft.sharing(payload).firstOrNull()?.let { (name, uses, have) -> words.sharing(name, uses, have) }
    PageSection(stringResource(R.string.cooking_what_you_have), note = sharing) {
        for (name in payload.equipment.keys.sorted()) {
            val count = payload.equipment[name] ?: 0
            PageField(name.replaceFirstChar { it.titlecase() }) {
                PageStepper("$count", "cooking-have-$name", count, 1..MAX_EQUIPMENT, { onEquipment(name, it) })
            }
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
    val colors = ClearlistTheme.colors
    PageSection(stringResource(R.string.cooking_in_this_order)) {
        for (step in payload.steps.sortedBy { starts[it.id] ?: 0L }) {
            val detail =
                listOfNotNull(
                    step.minutes?.let { words.duration(it * 60L) },
                    waiting.takeIf { step.handsOn == false },
                    payload.dishTitle(step.dish).takeIf { payload.dishes.size > 1 },
                )
            PageRow(
                step.text,
                Modifier.semantics(mergeDescendants = true) {},
                detail = detail.takeIf { it.isNotEmpty() }?.joinToString(" · "),
                trailing =
                    starts[step.id]?.let { start ->
                        {
                            BasicText(
                                words.day(start, ui.opened),
                                style = AppFont.appNumber(14f).copy(color = colors.textSecondary),
                            )
                        }
                    },
            )
        }
    }
}
