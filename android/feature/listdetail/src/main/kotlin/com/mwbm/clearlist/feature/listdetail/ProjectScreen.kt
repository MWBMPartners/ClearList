package com.mwbm.clearlist.feature.listdetail

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.catalog.ItemEmoji
import com.mwbm.clearlist.core.common.MinorUnits
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.SmartCapture
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.StyleProgressBar
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberItemPictures
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.featureslogic.AssignablePerson
import com.mwbm.clearlist.core.featureslogic.ItemRules
import com.mwbm.clearlist.core.featureslogic.ProjectSummary
import com.mwbm.clearlist.core.featureslogic.TickOutcome
import com.mwbm.clearlist.core.featureslogic.assigneeKey
import com.mwbm.clearlist.core.model.CaptureOrigin
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ProjectType
import com.mwbm.clearlist.core.network.ProjectWire
import com.mwbm.clearlist.feature.itemdetail.ItemDetailSheet
import com.mwbm.clearlist.feature.itemdetail.itemDetailViewModel
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

/**
 * The screen [listId] opens on with the V2 shell on (iOS `ListDestination`, ViewsListDestination.swift): a project's
 * page, or [content] (the list's own screen), which offers to make it a project again after an older app changed it.
 */
@Composable
public fun ProjectDestination(
    listId: UUID,
    onBack: () -> Unit,
    onOpenList: (UUID) -> Unit,
    onShare: (UUID) -> Unit,
    modifier: Modifier = Modifier,
    onOpenRecipe: (UUID, String?, Int?) -> Unit = { _, _, _ -> },
    /** V2: a dinner party can be reviewed in one place (Review Project). */
    reviewsDinner: Boolean = false,
    /** V2: "Ask ClearList…" about this project. Null while Ask isn't offered. */
    onAsk: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val viewModel =
        hiltViewModel<ProjectViewModel, ProjectViewModel.Factory>(key = "project/$listId") { it.create(listId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    var asList by rememberSaveable(listId.toString()) { mutableStateOf(viewModel.opensAsList) }
    var editing by rememberSaveable { mutableStateOf(false) }
    var linking by rememberSaveable { mutableStateOf(false) }
    var reviewing by rememberSaveable { mutableStateOf(0) }
    if (!state.loaded) return
    val page = state.page
    if (page == null || asList) {
        // "Open as List" comes back to the page.
        BackHandler(enabled = page != null && asList) { asList = false }
        Column(modifier.fillMaxSize()) {
            if (state.offersRestore) RestoreBanner(onRestore = viewModel::restore, onLater = viewModel::notNow)
            Box(Modifier.weight(1f)) { content() }
        }
        return
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.shown() }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { viewModel.hidden() }
    val error by viewModel.error.collectAsStateWithLifecycle()
    var detail by rememberSaveable { mutableStateOf<String?>(null) }
    var someoneElseFor by rememberSaveable { mutableStateOf<String?>(null) }
    // A meal plan shows its week; its tasks, people and budget are the project's page, one step in.
    var details by rememberSaveable(listId.toString()) { mutableStateOf(false) }
    val isMealPlan = page.list.projectKind == ProjectType.MEAL_PLAN
    if (isMealPlan && !details) {
        MealPlanDestination(
            listId,
            onBack = onBack,
            onDetails = { details = true },
            onEdit = { editing = true },
            onShare = { onShare(listId) },
            onOpenAsList = { asList = true },
            onOpenList = onOpenList,
            onOpenRecipe = onOpenRecipe,
            modifier = modifier,
        )
        if (editing) ProjectSheet(projectSheetViewModel(listId), onDismiss = { editing = false })
        return
    }
    BackHandler(enabled = isMealPlan && details) { details = false }
    ProjectPage(
        page,
        error,
        onBack = if (isMealPlan) ({ details = false }) else onBack,
        onEdit = { editing = true },
        onShare = { onShare(listId) },
        onOpenAsList = { asList = true },
        onOpenItem = { detail = it.toString() },
        onToggle = viewModel::toggle,
        onAssign = viewModel::assign,
        onSomeoneElse = { someoneElseFor = it.toString() },
        onAdd = { viewModel.add(it) },
        onAddSuggestion = { viewModel.add(it, suggested = true) },
        onHideSuggestions = viewModel::hideSuggestions,
        onAddLink = { linking = true },
        onOpenLink = onOpenList,
        onOpenRecipe = { onOpenRecipe(it, null, null) },
        onRemoveLink = viewModel::removeLink,
        modifier = modifier,
        onReview =
            ({ reviewing = -kotlin.math.abs(reviewing) - 1 })
                .takeIf { reviewsDinner && page.canEdit && page.list.projectKind == ProjectType.DINNER_PARTY },
        onAsk = onAsk,
    )
    // Negative while open, and a new number each time, so every opening reads the project afresh.
    if (reviewing < 0) {
        DinnerReviewSheet(sheetKey = "$listId/$reviewing", projectId = listId, onDismiss = { reviewing = -reviewing })
    }
    detail?.let(UUID::fromString)?.let { item ->
        ItemDetailSheet(itemDetailViewModel(listId, item), { detail = null })
    }
    someoneElseFor?.let(UUID::fromString)?.let { item ->
        SomeoneElseAlert(
            onAdd = {
                viewModel.assignToSomeoneElse(item, it)
                someoneElseFor = null
            },
            onDismiss = { someoneElseFor = null },
        )
    }
    if (editing) ProjectSheet(projectSheetViewModel(listId), onDismiss = { editing = false })
    if (linking) ProjectLinkSheet(projectLinkViewModel(listId), onDismiss = { linking = false })
}

@Composable
internal fun RestoreBanner(
    onRestore: () -> Unit,
    onLater: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.surface)
            .statusBarsPadding()
            .padding(start = 16.dp, end = 16.dp, top = 8.dp),
    ) {
        BasicText(stringResource(R.string.project_restore_message), style = appText(13f, colors.text))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            TextAction(stringResource(R.string.project_restore), onRestore, Modifier.testTag("project-restore"), bold = true)
            TextAction(stringResource(R.string.project_restore_later), onLater, Modifier.testTag("project-restore-later"))
        }
    }
}

@Composable
private fun TextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    bold: Boolean = false,
    spoken: String? = null,
) {
    Box(
        modifier
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp)
            .then(if (spoken == null) Modifier else Modifier.semantics { contentDescription = spoken }),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicText(text, style = appText(15f, ClearlistTheme.colors.accent, if (bold) FontWeight.SemiBold else FontWeight.Normal))
    }
}

/** The page itself (iOS `ProjectPage`), drawn from [page] alone. */
@Composable
internal fun ProjectPage(
    page: ProjectUi,
    error: String?,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onOpenAsList: () -> Unit,
    onOpenItem: (UUID) -> Unit,
    onToggle: (UUID) -> Unit,
    onAssign: (UUID, AssignablePerson?) -> Unit,
    onSomeoneElse: (UUID) -> Unit,
    onAdd: (String) -> Unit,
    onAddSuggestion: (String) -> Unit,
    onHideSuggestions: () -> Unit,
    onAddLink: () -> Unit,
    onOpenLink: (UUID) -> Unit,
    onRemoveLink: (UUID) -> Unit,
    modifier: Modifier = Modifier,
    onOpenRecipe: (UUID) -> Unit = {},
    onReview: (() -> Unit)? = null,
    onAsk: (() -> Unit)? = null,
) {
    val colors = ClearlistTheme.colors
    val list = page.list
    val context = LocalContext.current
    val rows =
        RowsContent(
            accentColorHex = list.accentColorHex,
            isShared = list.isSharedRemotely,
            listType = list.listType,
            background = colors.surface,
            isReadOnly = !page.canEdit,
            people = page.people,
            offersAssigning = page.canEdit,
            showsControls = page.canEdit,
            isReordering = false,
            crossOutGesture = CrossOutGesture.DOUBLE_TAP,
            rules = page.rules,
            locale = LocalLocale.current.platformLocale,
            use24Hour = DateFormat.is24HourFormat(context),
        )
    Column(
        modifier
            .fillMaxSize()
            .background(colors.canvas)
            .imePadding()
            .testTag("project-page"),
    ) {
        ProjectTopBar(page, onBack, onEdit, onShare, onOpenAsList, onAsk)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 720.dp).fillMaxSize().navigationBarsPadding(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (error != null) item { BasicText(error, style = appText(13f, WarningText.color())) }
                onReview?.let { review ->
                    item(key = "review") {
                        RecipeAction(stringResource(R.string.dinner_review), "checklist", review, Modifier.testTag("project-review"))
                    }
                }
                overview(page)
                section(R.string.project_tasks)
                items(page.tasks, key = { "task-${it.id}" }) { item ->
                    TaskRow(item, page, rows, onOpenItem, onToggle, onAssign, onSomeoneElse)
                }
                if (page.canAdd) {
                    item(key = "add") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.weight(1f)) { AddTaskRow(onAdd) }
                            SmartCapture(CaptureOrigin.of(list))
                        }
                    }
                }
                suggestions(page.suggestions, onAddSuggestion, onHideSuggestions)
                people(page.summary)
                budget(page.summary)
                links(page, onAddLink, onOpenLink, onOpenRecipe, onRemoveLink)
            }
        }
    }
}

@Composable
private fun ProjectTopBar(
    page: ProjectUi,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onOpenAsList: () -> Unit,
    onAsk: (() -> Unit)?,
) {
    var menu by remember { mutableStateOf(false) }
    val edit = stringResource(R.string.project_edit)
    val share = stringResource(R.string.project_share)
    val asList = stringResource(R.string.project_open_list)
    val ask = stringResource(R.string.ask_about_this)
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StyleIconButton("chevron.left", stringResource(R.string.list_back), onBack, Modifier.testTag("project-back"))
        BasicText(
            "${page.list.emoji} ${page.list.name}",
            Modifier.weight(1f).semantics { heading() },
            style = appText(17f, ClearlistTheme.colors.text, FontWeight.SemiBold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Box {
            StyleIconButton("ellipsis.circle", stringResource(R.string.project_more), { menu = true }, Modifier.testTag("project-more"))
            ContextMenu(
                menu,
                onDismiss = { menu = false },
                entries =
                    listOfNotNull(
                        MenuEntry(edit, "pencil", tag = "project-edit", onClick = onEdit).takeIf { page.canEdit },
                        MenuEntry(share, "person.2", tag = "project-share", onClick = onShare),
                        MenuEntry(asList, "list.bullet", tag = "project-open-list", onClick = onOpenAsList),
                        onAsk?.let { MenuEntry(ask, "bubble.left.and.text.bubble.right", tag = "project-ask", onClick = it) },
                    ),
            )
        }
    }
}

private fun LazyListScope.section(title: Int) {
    item { StyleSectionTitle(stringResource(title), Modifier.padding(top = 12.dp)) }
}

@Composable
private fun Card(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .styledCard()
            .heightIn(min = 48.dp)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) { content() }
}

private fun LazyListScope.overview(page: ProjectUi) {
    item(key = "next") {
        val colors = ClearlistTheme.colors
        StyleSectionTitle(
            if (page.list.projectKind == ProjectType.GENERAL) stringResource(R.string.project_overview) else page.list.projectKind.title,
            Modifier.padding(bottom = 8.dp),
            detail = page.list.eventDate?.let { dateTimeText(it) },
        )
        Card(Modifier.semantics(mergeDescendants = true) {}.testTag("project-next-step")) {
            BasicText(stringResource(R.string.project_next_step), style = appText(13f, colors.textSecondary, FontWeight.SemiBold))
            val step = page.summary.nextStep
            val item = step?.let { next -> page.tasks.firstOrNull { it.id.toString() == next.taskId } }
            if (step != null && item != null) {
                BasicText(item.name, style = appText(20f, colors.text, FontWeight.SemiBold))
                val overdue = step.urgency == ProjectSummary.NextStep.Urgency.OVERDUE
                BasicText(whyText(step, item), style = appText(13f, if (overdue) WarningText.color() else colors.textSecondary))
            } else {
                val progress = page.summary.progress
                val text =
                    when {
                        progress.total == 0 -> R.string.project_no_tasks
                        progress.waiting > 0 -> R.string.project_all_waiting
                        else -> R.string.project_all_done
                    }
                BasicText(stringResource(text), style = appText(17f, colors.text))
            }
        }
    }
    item(key = "progress") {
        val colors = ClearlistTheme.colors
        val progress = page.summary.progress
        val done = stringResource(R.string.project_progress, progress.done, progress.total)
        val waiting = stringResource(R.string.project_progress_waiting, progress.waiting)
        val text = if (progress.waiting > 0) "$done · $waiting" else done
        Card(Modifier.clearAndSetSemantics { contentDescription = text }.testTag("project-progress")) {
            StyleProgressBar(
                progress.done.toFloat() / maxOf(progress.total, 1),
                ClearlistTheme.tokens.listBaseColor(page.list.accentColorHex),
                Modifier.fillMaxWidth(),
            )
            BasicText(text, style = appText(13f, colors.textSecondary))
        }
    }
}

@Composable
private fun dateTimeText(date: Instant): String =
    DateTimeFormatter
        .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(LocalLocale.current.platformLocale)
        .format(date.atZone(ZoneId.systemDefault()))

@Composable
private fun whyText(
    step: ProjectSummary.NextStep,
    item: ListItem,
): String {
    val due = item.dueDate
    val whenText =
        when (step.urgency) {
            ProjectSummary.NextStep.Urgency.OVERDUE -> stringResource(R.string.project_overdue)
            ProjectSummary.NextStep.Urgency.TODAY -> stringResource(R.string.project_due_today)
            ProjectSummary.NextStep.Urgency.LATER -> {
                val day =
                    due?.let {
                        DateTimeFormatter
                            .ofLocalizedDate(FormatStyle.MEDIUM)
                            .withLocale(LocalLocale.current.platformLocale)
                            .format(it.atZone(ZoneId.systemDefault()))
                    }
                stringResource(R.string.project_due_later, day.orEmpty())
            }
            ProjectSummary.NextStep.Urgency.UNDATED -> stringResource(R.string.project_no_date)
        }
    val whose =
        when (step.whose) {
            ProjectSummary.NextStep.Whose.MINE -> stringResource(R.string.project_step_mine)
            ProjectSummary.NextStep.Whose.UNASSIGNED -> stringResource(R.string.project_step_unassigned)
            ProjectSummary.NextStep.Whose.SOMEONE_ELSE ->
                stringResource(R.string.project_step_has_it, item.assignedTo ?: stringResource(R.string.project_step_someone))
        }
    return "$whenText · $whose"
}

/** The list's own row: a tap opens Item Details; the checkbox and the person button are its own. */
@Composable
private fun TaskRow(
    item: ListItem,
    page: ProjectUi,
    rows: RowsContent,
    onOpen: (UUID) -> Unit,
    onToggle: (UUID) -> Unit,
    onAssign: (UUID, AssignablePerson?) -> Unit,
    onSomeoneElse: (UUID) -> Unit,
) {
    val rules = page.rules
    val canTick =
        page.canEdit &&
            !item.isTickPending &&
            when {
                !rules.enforced -> true
                item.isChecked -> ItemRules.canUntick(item, rules.actor, rules.rules)
                else -> ItemRules.tick(item, rules.actor, rules.rules) != TickOutcome.REFUSED
            }
    val assignee = item.assigneeKey?.let { key -> page.people.firstOrNull { it.id == key } }
    val showsAssign =
        page.canEdit && !item.isChecked && !item.isCrossedOut && (page.list.isSharedRemotely || page.people.any { !it.isMe })
    Box(
        Modifier
            .fillMaxWidth()
            .styledCard()
            .clickable(role = Role.Button) { onOpen(item.id) }
            .padding(horizontal = 12.dp),
    ) {
        val emoji = ItemEmoji.shown(item.emoji, item.name, emptyMap())
        val picture = rememberItemPictures().shown(emoji, item.name, item.category, page.list.listType)
        ItemRowFor(
            item,
            rows,
            RowLook(
                emoji = picture?.emoji,
                drawing = picture?.drawing,
                assignee = assignee,
                hasPhoto = false,
                isNew = false,
                linkIcon = null,
                minute = null,
            ),
            onToggle = { if (canTick) onToggle(item.id) },
        ) {
            if (showsAssign) {
                AssignButton(item, assignee, rows, { onAssign(item.id, it) }, { onSomeoneElse(item.id) })
            }
        }
    }
}

@Composable
private fun AddTaskRow(onAdd: (String) -> Unit) {
    val colors = ClearlistTheme.colors
    var text by rememberSaveable { mutableStateOf("") }
    val prompt = stringResource(R.string.project_add_task)
    val submit = {
        if (text.isNotBlank()) {
            onAdd(text)
            text = ""
        }
    }
    Row(
        Modifier
            .fillMaxWidth()
            .styledCard()
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Symbol("plus", 17f, colors.accent)
        Box(Modifier.weight(1f)) {
            if (text.isEmpty()) BasicText(prompt, Modifier.clearAndSetSemantics {}, style = appText(16f, colors.textTertiary))
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                textStyle = appText(16f, colors.text),
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                modifier = Modifier.fillMaxWidth().testTag("project-add-task").semantics { contentDescription = prompt },
            )
        }
    }
}

private fun LazyListScope.suggestions(
    names: List<String>,
    onAdd: (String) -> Unit,
    onHide: () -> Unit,
) {
    if (names.isEmpty()) return
    section(R.string.project_suggested)
    items(names, key = { "suggestion-$it" }) { name ->
        Row(
            Modifier.fillMaxWidth().styledCard().padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicText(name, Modifier.weight(1f), style = appText(15f, ClearlistTheme.colors.textSecondary))
            TextAction(
                stringResource(R.string.project_suggestion_add),
                { onAdd(name) },
                Modifier.widthIn(min = 52.dp).testTag("project-suggestion-$name"),
                bold = true,
                spoken = stringResource(R.string.project_suggestion_add_label, name),
            )
        }
    }
    item { TextAction(stringResource(R.string.project_suggestions_hide), onHide, Modifier.testTag("project-suggestions-hide")) }
}

private fun LazyListScope.people(summary: ProjectSummary) {
    if (summary.people.isEmpty()) return
    section(R.string.project_people)
    item(key = "people") {
        val colors = ClearlistTheme.colors
        Card(Modifier.testTag("project-people")) {
            for (person in summary.people) {
                val counts = stringResource(R.string.project_person_counts, person.open, person.done)
                val overdue = stringResource(R.string.project_person_overdue, person.overdue)
                Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                    BasicText(
                        when {
                            person.isMe -> stringResource(R.string.project_you)
                            else -> person.name ?: stringResource(R.string.project_member)
                        },
                        style = appText(15f, colors.text),
                    )
                    BasicText(if (person.overdue > 0) "$counts · $overdue" else counts, style = appText(13f, colors.textSecondary))
                }
            }
            if (summary.unassigned > 0) {
                val one = summary.unassigned == 1
                BasicText(
                    if (one) {
                        stringResource(R.string.project_unassigned_one)
                    } else {
                        stringResource(R.string.project_unassigned_many, summary.unassigned)
                    },
                    style = appText(13f, colors.textSecondary),
                )
            }
        }
    }
}

private fun LazyListScope.budget(summary: ProjectSummary) {
    if (summary.budget == null && summary.money.isEmpty() && summary.unknownCosts == 0 && summary.privateLinks == 0) return
    section(if (summary.budget == null) R.string.project_spending else R.string.project_budget)
    item(key = "budget") {
        val colors = ClearlistTheme.colors
        val secondary = appText(13f, colors.textSecondary)
        val locale = LocalLocale.current.platformLocale
        val money = { minor: Long, currency: String -> MinorUnits.text(minor, currency, locale) }
        Card(Modifier.semantics(mergeDescendants = true) {}.testTag("project-budget-status")) {
            summary.budget?.let { budget ->
                val over = budget.left < 0
                BasicText(
                    if (over) {
                        stringResource(R.string.project_over_budget, money(-budget.left, budget.currency))
                    } else {
                        stringResource(R.string.project_left, money(budget.left, budget.currency))
                    },
                    style = appText(20f, if (over) WarningText.color() else colors.text, FontWeight.SemiBold),
                )
                BasicText(
                    stringResource(R.string.project_spent_of, money(budget.spent, budget.currency), money(budget.minor, budget.currency)),
                    style = secondary,
                )
            }
            for (amount in summary.money) {
                BasicText(
                    stringResource(
                        R.string.project_spent_planned,
                        money(amount.spent, amount.currency),
                        money(amount.planned, amount.currency),
                    ),
                    style = secondary,
                )
            }
            if (summary.unknownCosts == 1) BasicText(stringResource(R.string.project_unknown_one), style = secondary)
            if (summary.unknownCosts > 1) {
                BasicText(stringResource(R.string.project_unknown_many, summary.unknownCosts), style = secondary)
            }
            if (summary.privateLinks > 0) BasicText(stringResource(R.string.project_private_costs), style = secondary)
            val budget = summary.budget
            if (budget != null && summary.money.any { it.currency != budget.currency && it.spent > 0 }) {
                BasicText(stringResource(R.string.project_other_currencies), style = secondary)
            }
        }
    }
}

private fun LazyListScope.links(
    page: ProjectUi,
    onAddLink: () -> Unit,
    onOpen: (UUID) -> Unit,
    onOpenRecipe: (UUID) -> Unit,
    onRemove: (UUID) -> Unit,
) {
    section(R.string.project_linked)
    items(page.links, key = { "link-${it.id}" }) { row -> LinkRow(row, page.canEditLinks, onOpen, onOpenRecipe, onRemove) }
    if (page.linksUnavailable) {
        item {
            BasicText(ProjectWire.message(ProjectWire.Refusal.Unavailable), style = appText(13f, ClearlistTheme.colors.textSecondary))
        }
    } else if (page.canEditLinks) {
        item { TextAction(stringResource(R.string.project_add_link), onAddLink, Modifier.testTag("project-add-link")) }
    }
}

@Composable
private fun LinkRow(
    row: ProjectLinkRow,
    canEdit: Boolean,
    onOpen: (UUID) -> Unit,
    onOpenRecipe: (UUID) -> Unit,
    onRemove: (UUID) -> Unit,
) {
    val colors = ClearlistTheme.colors
    var menu by remember { mutableStateOf(false) }
    val title =
        when {
            row.name == null -> stringResource(R.string.project_private_item)
            row.missing == ProjectLinkRow.Missing.DELETED -> stringResource(R.string.project_deleted_item)
            row.missing == ProjectLinkRow.Missing.UNNAMED -> stringResource(R.string.project_item)
            else -> row.name
        }
    val kind =
        when (row.kind) {
            ProjectLinkRow.Kind.NONE -> null
            ProjectLinkRow.Kind.LIST -> stringResource(R.string.project_link_list)
            ProjectLinkRow.Kind.TRIP -> stringResource(R.string.project_link_trip)
            ProjectLinkRow.Kind.RECIPE -> stringResource(R.string.project_link_recipe)
        }
    val device = stringResource(R.string.project_link_device_only).takeIf { row.isDeviceOnly }
    // A private link says nothing but that it is one.
    val detail = if (row.name == null) "" else listOfNotNull(row.role.title, kind, device).joinToString(" · ")
    Row(Modifier.fillMaxWidth().styledCard(), verticalAlignment = Alignment.CenterVertically) {
        val open: (() -> Unit)? =
            row.listId?.let { id -> { onOpen(id) } } ?: row.recipeId?.let { id -> { onOpenRecipe(id) } }
        Row(
            Modifier
                .weight(1f)
                .then(if (open == null) Modifier else Modifier.clickable(role = Role.Button, onClick = open))
                .semantics(mergeDescendants = true) {}
                .testTag(if (row.name == null) "project-link-private" else "project-link-$title")
                .heightIn(min = 48.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BasicText(row.emoji, Modifier.clearAndSetSemantics {}, style = appText(20f, colors.text))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(title, style = appText(16f, colors.text), maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (detail.isNotEmpty()) BasicText(detail, style = appText(12f, colors.textSecondary))
            }
        }
        if (canEdit) {
            val remove = stringResource(R.string.project_remove_link)
            Box {
                StyleIconButton(
                    "ellipsis",
                    stringResource(R.string.project_link_more, title),
                    { menu = true },
                    Modifier.testTag("project-link-menu-$title"),
                )
                ContextMenu(
                    menu,
                    onDismiss = { menu = false },
                    entries = listOf(MenuEntry(remove, "minus.circle", destructive = true) { onRemove(row.id) }),
                )
            }
        }
    }
}
