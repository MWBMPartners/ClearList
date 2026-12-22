package com.mwbm.clearlist.feature.listdetail

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.FormSwitch
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.DinnerDraft
import com.mwbm.clearlist.core.featureslogic.DinnerPlan
import com.mwbm.clearlist.core.featureslogic.document
import com.mwbm.clearlist.core.model.ClearList
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

// "Review project" for a dinner party (ClearList V2 G5; iOS ViewsDinnerReview.swift): menu, shopping, preparation times,
// budget and who does what on one screen, all editable, saved together by `DinnerPlanWriter`. Filled by hand, from the
// project as it is, and from Ask's suggestion, which saves nothing until Save. Words are OWNER REVIEW.

/** [projectId] null makes a dinner party. [sheetKey] keeps one opening's typing apart from another's. */
@Composable
internal fun DinnerReviewSheet(
    sheetKey: String,
    projectId: UUID?,
    onDismiss: () -> Unit,
    suggestion: DinnerDraft? = null,
    onSaved: (ClearList) -> Unit = {},
) {
    val viewModel = hiltViewModel<DinnerReviewViewModel>(key = "dinner-review/$sheetKey")
    val ui by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(sheetKey) { viewModel.start(projectId, suggestion) }
    val context = LocalContext.current
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val cancel = {
        viewModel.close()
        onDismiss()
    }

    fun finish(project: ClearList) {
        viewModel.close()
        onSaved(project)
        onDismiss()
    }
    LaunchedEffect(ui.saved, ui.done) {
        val saved = ui.saved ?: ui.done ?: return@LaunchedEffect
        // A preparation time is a reminder: ask once, as iOS does.
        if (
            ui.draft.jobs.any { it.time != null } &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (ui.done != null) finish(saved.project)
    }
    RecipeSheet(
        stringResource(R.string.dinner_review),
        cancelTag = "dinner-cancel",
        onDismiss = cancel,
        tag = "dinner-review",
        confirm =
            SheetConfirm(
                stringResource(R.string.dinner_save),
                "dinner-save",
                enabled = ui.loaded && !ui.saving && ui.draft.title.isNotBlank(),
                onClick = viewModel::save,
            ),
        keepsOpen = true,
    ) {
        ui.failure?.let { WarningLine(failureText(it), "dinner-problem") }
        if (ui.loaded) {
            DinnerReviewContent(
                ui,
                DinnerReviewActions(viewModel::change, viewModel::amount, viewModel::addRecipe, viewModel::newId),
            )
        }
    }
    ui.saved?.let { saved ->
        AlertDialog(
            onDismissRequest = { finish(saved.project) },
            title = { Text(stringResource(R.string.dinner_saved)) },
            text = { Text(saved.notice.orEmpty()) },
            confirmButton = { TextButton({ finish(saved.project) }) { Text(stringResource(android.R.string.ok)) } },
        )
    }
}

@Composable
internal fun WarningLine(
    text: String,
    tag: String,
) {
    BasicText(text, Modifier.testTag(tag), style = appText(14f, WarningText.color()))
}

@Composable
private fun failureText(failure: DinnerFailure): String =
    when (failure) {
        DinnerFailure.BadAmount -> stringResource(R.string.dinner_bad_amount)
        is DinnerFailure.Words -> failure.text
        is DinnerFailure.Rule ->
            stringResource(
                when (failure.problem) {
                    DinnerPlan.Problem.NO_TITLE -> R.string.dinner_no_title
                    DinnerPlan.Problem.EMPTIED_ROW -> R.string.dinner_emptied_row
                    DinnerPlan.Problem.TIME_NEEDS_DAY -> R.string.dinner_time_needs_day
                    DinnerPlan.Problem.TOO_MANY -> R.string.dinner_too_many
                },
            )
    }

internal class DinnerReviewActions(
    val change: ((DinnerDraft) -> DinnerDraft) -> Unit,
    val amount: (String, String) -> Unit,
    val addRecipe: (com.mwbm.clearlist.core.model.Recipe) -> Unit,
    val newId: () -> String,
)

/** The sheet's sections, over [ui] as it is. */
@Composable
internal fun DinnerReviewContent(
    ui: DinnerReviewUi,
    actions: DinnerReviewActions,
) {
    Basics(ui, actions)
    Menu(ui, actions)
    Shopping(ui, actions)
    Preparation(ui, actions)
    Money(ui, actions)
}

@Composable
private fun Basics(
    ui: DinnerReviewUi,
    actions: DinnerReviewActions,
) {
    val draft = ui.draft
    var picking by remember { mutableStateOf(false) }
    RecipeCard {
        RecipeField(
            stringResource(R.string.dinner_name),
            draft.title,
            { value -> actions.change { it.copy(title = value) } },
            "dinner-title",
        )
        SwitchRow(stringResource(R.string.dinner_set_date), draft.day != null, "dinner-set-date") { on ->
            actions.change {
                it.copy(
                    day = if (on) LocalDate.now(ZoneId.systemDefault()).toString() else null,
                    time = "19:00".takeIf { on },
                )
            }
        }
        draft.day?.let { day ->
            RecipeChoiceRow(stringResource(R.string.dinner_date), mealDayTitle(day), "dinner-date", true) { picking = true }
            if (picking) DayDialog(day, { picked -> actions.change { it.copy(day = picked) } }) { picking = false }
            TimeField(stringResource(R.string.dinner_at), draft.time, "19:00", "dinner-time") { time ->
                actions.change { it.copy(time = time) }
            }
        }
        val guests = draft.guests
        RecipeStepper(
            guests?.let { stringResource(R.string.dinner_for, it) } ?: stringResource(R.string.dinner_how_many),
            onLess = guests?.let { n -> { actions.change { it.copy(guests = (n - 1).takeIf { left -> left > 0 }) } } },
            onMore =
                { actions.change { it.copy(guests = (it.guests ?: 0) + 1) } }.takeIf { (guests ?: 0) < DinnerPlan.MAX_GUESTS },
            modifier = Modifier.testTag("dinner-guests"),
        )
    }
    BasicText(stringResource(R.string.dinner_guests_note), style = recipeSecondary())
}

@Composable
private fun Menu(
    ui: DinnerReviewUi,
    actions: DinnerReviewActions,
) {
    StyleSectionTitle(stringResource(R.string.dinner_menu))
    ui.draft.dishes.forEach { dish ->
        fun set(change: (DinnerDraft.Dish) -> DinnerDraft.Dish) =
            actions.change { d -> d.copy(dishes = d.dishes.map { if (it.id == dish.id) change(it) else it }) }
        RecipeCard {
            NameRow(
                stringResource(R.string.dinner_dish),
                dish.name,
                { value -> set { it.copy(name = value) } },
                "dinner-dish",
                dish.saved,
                stringResource(R.string.dinner_remove_dish),
            ) { actions.change { d -> d.copy(dishes = d.dishes.filterNot { it.id == dish.id }) } }
            Who(ui, dish.who, stringResource(R.string.dinner_cooked_by), "dinner-cook") { who -> set { it.copy(who = who) } }
            val recipe = ui.recipes.firstOrNull { it.id.toString() == dish.recipeId }
            for (note in recipe?.document?.dietary.orEmpty()) {
                BasicText(stringResource(R.string.dinner_recipe_note, note.text), style = recipeSecondary())
            }
        }
    }
    RecipeAction(
        stringResource(R.string.dinner_add_dish),
        "plus",
        { actions.change { it.copy(dishes = it.dishes + DinnerDraft.Dish(actions.newId(), "")) } },
        Modifier.testTag("dinner-add-dish"),
    )
    if (ui.recipes.isNotEmpty()) {
        RecipeCard {
            RecipeChoice<UUID?>(
                stringResource(R.string.dinner_add_recipes),
                null,
                ui.recipes.map { it.id as UUID? to it.name },
                { id -> ui.recipes.firstOrNull { it.id == id }?.let(actions.addRecipe) },
                "dinner-add-recipe",
            )
        }
    }
    BasicText(stringResource(R.string.dinner_safety), style = recipeSecondary())
}

@Composable
private fun Shopping(
    ui: DinnerReviewUi,
    actions: DinnerReviewActions,
) {
    StyleSectionTitle(stringResource(R.string.dinner_shopping))
    ui.draft.shopping.forEach { line ->
        RecipeCard {
            NameRow(
                stringResource(R.string.dinner_item),
                line.name,
                { value ->
                    actions.change { d ->
                        d.copy(
                            shopping =
                                d.shopping.map {
                                    if (it.id ==
                                        line.id
                                    ) {
                                        it.copy(name = value)
                                    } else {
                                        it
                                    }
                                },
                        )
                    }
                },
                "dinner-item",
                line.saved,
                stringResource(R.string.dinner_remove_item),
            ) { actions.change { d -> d.copy(shopping = d.shopping.filterNot { it.id == line.id }) } }
            Amount(ui, actions, stringResource(R.string.dinner_price), line.id, "dinner-price")
        }
    }
    RecipeAction(
        stringResource(R.string.dinner_add_item),
        "plus",
        { actions.change { it.copy(shopping = it.shopping + DinnerDraft.Buy(actions.newId(), "", saved = false)) } },
        Modifier.testTag("dinner-add-shopping"),
    )
}

@Composable
private fun Preparation(
    ui: DinnerReviewUi,
    actions: DinnerReviewActions,
) {
    StyleSectionTitle(stringResource(R.string.dinner_preparation))
    ui.draft.jobs.forEach { job ->
        fun set(change: (DinnerDraft.Job) -> DinnerDraft.Job) =
            actions.change { d -> d.copy(jobs = d.jobs.map { if (it.id == job.id) change(it) else it }) }
        RecipeCard {
            NameRow(
                stringResource(R.string.dinner_job),
                job.name,
                { value -> set { it.copy(name = value) } },
                "dinner-job",
                job.saved,
                stringResource(R.string.dinner_remove_step),
            ) { actions.change { d -> d.copy(jobs = d.jobs.filterNot { it.id == job.id }) } }
            val time = job.time
            if (ui.draft.day != null) {
                TimeField(stringResource(R.string.dinner_set_time), time, "17:00", "dinner-job-time") { new -> set { it.copy(time = new) } }
                if (time != null) {
                    val days = job.daysBefore
                    RecipeStepper(
                        when (days) {
                            0 -> stringResource(R.string.dinner_on_day)
                            1 -> stringResource(R.string.dinner_day_before)
                            else -> stringResource(R.string.dinner_days_before, days)
                        },
                        onLess = { set { it.copy(daysBefore = days - 1) } }.takeIf { days > 0 },
                        onMore = { set { it.copy(daysBefore = days + 1) } }.takeIf { days < DinnerPlan.MAX_DAYS_BEFORE },
                    )
                }
            } else if (time != null) {
                BasicText(stringResource(R.string.dinner_time_needs_date, timeText(time)), style = recipeSecondary())
            }
            Who(ui, job.who, stringResource(R.string.dinner_done_by), "dinner-doer") { who -> set { it.copy(who = who) } }
        }
    }
    RecipeAction(
        stringResource(R.string.dinner_add_step),
        "plus",
        { actions.change { it.copy(jobs = it.jobs + DinnerDraft.Job(actions.newId(), "")) } },
        Modifier.testTag("dinner-add-job"),
    )
}

@Composable
private fun Money(
    ui: DinnerReviewUi,
    actions: DinnerReviewActions,
) {
    val money = DinnerPlan.money(ui.priced)
    val code = ui.draft.currency
    StyleSectionTitle(stringResource(R.string.dinner_budget))
    RecipeCard {
        Amount(ui, actions, stringResource(R.string.dinner_budget), DinnerReviewUi.BUDGET, "dinner-budget")
    }
    RecipeCard(Modifier.semantics(mergeDescendants = true) {}.testTag("dinner-money")) {
        val colors = ClearlistTheme.colors
        BasicText(stringResource(R.string.dinner_planned, MinorUnits.text(money.planned, code)), style = appText(15f, colors.text))
        money.left?.let { left ->
            val words =
                if (left < 0) {
                    stringResource(R.string.dinner_over, MinorUnits.text(-left, code))
                } else {
                    stringResource(R.string.dinner_left, MinorUnits.text(left, code))
                }
            BasicText(words, style = appText(15f, if (left < 0) WarningText.color() else colors.text))
        }
        if (money.unpriced > 0) {
            BasicText(
                pluralStringResource(R.plurals.dinner_unpriced, money.unpriced, money.unpriced),
                style = appText(15f, colors.textSecondary),
            )
        }
    }
}

@Composable
private fun NameRow(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    tag: String,
    saved: Boolean,
    removeLabel: String,
    onRemove: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        RecipeField(label, value, onChange, tag, Modifier.weight(1f))
        // A saved row is removed on its list, not here.
        if (!saved) StyleIconButton("minus.circle", removeLabel, onRemove, Modifier.testTag("$tag-remove"))
    }
}

@Composable
private fun Amount(
    ui: DinnerReviewUi,
    actions: DinnerReviewActions,
    label: String,
    id: String,
    tag: String,
) {
    RecipeField(
        label,
        ui.amounts[id].orEmpty(),
        { actions.amount(id, it) },
        tag,
        keyboard = KeyboardType.Decimal,
        spoken = stringResource(R.string.dinner_amount_label, label, ui.draft.currency),
    )
}

@Composable
private fun Who(
    ui: DinnerReviewUi,
    who: String?,
    label: String,
    tag: String,
    onPick: (String?) -> Unit,
) {
    if (ui.people.isEmpty()) return
    val nobody = stringResource(R.string.dinner_nobody)
    RecipeChoice<String?>(label, who, listOf<Pair<String?, String>>(null to nobody) + ui.people.map { it.id to it.name }, onPick, tag)
}

@Composable
private fun SwitchRow(
    title: String,
    on: Boolean,
    tag: String,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(on, role = Role.Switch, onValueChange = onChange)
            .testTag(tag)
            .heightIn(min = 48.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BasicText(title, Modifier.weight(1f), style = appText(16f, ClearlistTheme.colors.text))
        FormSwitch(on)
    }
}

/** A switch for whether there is a time, and the time itself. */
@Composable
private fun TimeField(
    label: String,
    time: String?,
    start: String,
    tag: String,
    onTime: (String?) -> Unit,
) {
    var picking by remember { mutableStateOf(false) }
    SwitchRow(label, time != null, "$tag-on") { on -> onTime(start.takeIf { on }) }
    if (time == null) return
    RecipeChoiceRow(stringResource(R.string.dinner_time), timeText(time), tag, true) { picking = true }
    if (picking) {
        val zone = ZoneId.systemDefault()
        val context = LocalContext.current
        EventTimeDialog(
            date =
                LocalDate
                    .now(zone)
                    .atTime(LocalTime.parse(time))
                    .atZone(zone)
                    .toInstant(),
            zone = zone,
            accent = ClearlistTheme.colors.accent,
            use24Hour = DateFormat.is24HourFormat(context),
            onDismiss = { picking = false },
        ) { hour, minute ->
            picking = false
            onTime(String.format(Locale.ROOT, "%02d:%02d", hour, minute))
        }
    }
}

/** "7:00 pm" or "19:00", as the person's locale writes it. */
private fun timeText(time: String): String =
    runCatching { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(LocalTime.parse(time)) }.getOrDefault(time)
