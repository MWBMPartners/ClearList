package com.mwbm.clearlist.feature.listdetail

import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.StyleSectionTitle
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.featureslogic.CurrencyCatalog
import com.mwbm.clearlist.core.featureslogic.ProjectBudget
import com.mwbm.clearlist.core.featureslogic.ProjectEdits
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ProjectRole
import com.mwbm.clearlist.core.model.ProjectType
import com.mwbm.clearlist.core.model.Recipe
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.RecipeWire
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import com.mwbm.clearlist.feature.groups.R as GroupsR

/** What the New Project and Edit Project form starts from. */
public data class ProjectForm(
    val name: String = "",
    val type: ProjectType = ProjectType.GENERAL,
    val date: Instant? = null,
    val budget: String = "",
    val currency: String = "",
    /** Said under the name when the new project goes into a shared group. */
    val groupName: String? = null,
)

/** A new project, and why it couldn't go into the group, if it couldn't. */
public data class ProjectCreated(
    val id: UUID,
    val name: String,
    val groupProblem: String?,
)

/** New Project and Edit Project (iOS `ProjectSheet`, ViewsNewProjectSheet.swift). */
@HiltViewModel(assistedFactory = ProjectSheetViewModel.Factory::class)
public class ProjectSheetViewModel
    @AssistedInject
    constructor(
        /** The project being edited; null makes one. */
        @Assisted("project") private val projectId: UUID?,
        /** The group a new project goes into. */
        @Assisted("group") private val groupId: UUID?,
        private val store: ListStore,
        private val repository: ListRepository,
        private val engine: SharedListSyncEngine,
        auth: AuthClient,
        private val settings: AppSettings,
        private val clock: Clock,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(
                @Assisted("project") projectId: UUID?,
                @Assisted("group") groupId: UUID?,
            ): ProjectSheetViewModel
        }

        private val scope: String = auth.account.value.lease.scope
        private val loadedForm = MutableStateFlow<ProjectForm?>(null)

        /** Null until the project being edited, or the group, has been read. */
        public val form: StateFlow<ProjectForm?> = loadedForm.asStateFlow()

        private var saving = false

        public val isNew: Boolean get() = projectId == null

        init {
            viewModelScope.launch {
                val currency = settings[AppSetting.CURRENCY_CODE]
                val all = store.activeLists(scope).first()
                val project = all.firstOrNull { it.id == projectId }
                val budget = project?.let(ProjectEdits::budget)
                loadedForm.value =
                    ProjectForm(
                        name = project?.name.orEmpty(),
                        type = project?.projectKind ?: ProjectType.GENERAL,
                        date = project?.eventDate,
                        budget = budget?.let { ProjectEdits.budgetText(it) }.orEmpty(),
                        currency = budget?.currency ?: currency,
                        groupName = all.firstOrNull { it.id == groupId && it.isSharedRemotely }?.name,
                    )
            }
        }

        /** Saves [draft]: an edit, or a new project, which then moves into the group as any list does. */
        public fun save(
            draft: ProjectForm,
            onDone: (ProjectCreated?) -> Unit,
        ) {
            if (saving || draft.name.isBlank()) return
            val budget = ProjectEdits.budgetMinor(draft.budget, draft.currency)?.let { ProjectBudget(it, draft.currency) }
            if (budget == null && draft.budget.isNotBlank()) return
            saving = true
            viewModelScope.launch {
                if (projectId != null) {
                    val project = store.activeLists(scope).first().firstOrNull { it.id == projectId }
                    if (project != null) repository.editList(project) { edited(it, draft, budget) }
                    saving = false
                    onDone(null)
                    return@launch
                }
                val made =
                    repository.createList(
                        ProjectEdits.create(draft.name, draft.type, draft.date, budget, scope, clock.instant()),
                    )
                onDone(ProjectCreated(made.id, made.name, moveIntoGroup(made)))
                saving = false
            }
        }

        private fun edited(
            project: ClearList,
            draft: ProjectForm,
            budget: ProjectBudget?,
        ): ClearList =
            project.copy(
                name = draft.name.trim(),
                // A type this build doesn't know reads as General: it is kept unless another is picked.
                projectType = if (project.projectKind != draft.type) draft.type.raw else project.projectType,
                eventDate = draft.date,
                projectBudgetMinor = budget?.minor,
                projectBudgetCurrency = budget?.currency,
                updatedAt = clock.instant(),
            )

        private suspend fun moveIntoGroup(made: ClearList): String? {
            val group = groupId ?: return null
            return try {
                engine.moveListIntoGroup(made.id, group)
                null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.localizedMessage.orEmpty()
            }
        }
    }

/** The model for New Project ([projectId] null, into [groupId] if given) or Edit Project. */
@Composable
public fun projectSheetViewModel(
    projectId: UUID?,
    groupId: UUID? = null,
    key: String = "",
): ProjectSheetViewModel =
    hiltViewModel<ProjectSheetViewModel, ProjectSheetViewModel.Factory>(key = "project-sheet/$projectId/$groupId/$key") {
        it.create(projectId, groupId)
    }

@Composable
public fun ProjectSheet(
    viewModel: ProjectSheetViewModel,
    onDismiss: () -> Unit,
    onCreated: (ProjectCreated) -> Unit = {},
) {
    val loaded by viewModel.form.collectAsStateWithLifecycle()
    val form = loaded ?: return
    ClearlistBottomSheet(onDismissRequest = onDismiss) {
        ProjectFormContent(
            form,
            isNew = viewModel.isNew,
            onSave = { draft ->
                viewModel.save(draft) { created ->
                    onDismiss()
                    created?.let(onCreated)
                }
            },
            onCancel = onDismiss,
        )
    }
}

@Composable
internal fun ProjectFormContent(
    form: ProjectForm,
    isNew: Boolean,
    onSave: (ProjectForm) -> Unit,
    onCancel: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    var name by rememberSaveable { mutableStateOf(form.name) }
    var type by rememberSaveable { mutableStateOf(form.type) }
    var date by rememberSaveable { mutableStateOf(form.date?.toEpochMilli()) }
    var budget by rememberSaveable { mutableStateOf(form.budget) }
    var currency by rememberSaveable { mutableStateOf(form.currency) }
    var typeMenu by remember { mutableStateOf(false) }
    var currencyMenu by remember { mutableStateOf(false) }
    var pickingDate by remember { mutableStateOf(false) }
    var pickingTime by remember { mutableStateOf(false) }
    val zone = ZoneId.systemDefault()
    val budgetIsValid = budget.isBlank() || ProjectEdits.budgetMinor(budget, currency) != null
    val locale = LocalLocale.current.platformLocale
    Column(Modifier.fillMaxSize().imePadding()) {
        SheetBar(
            stringResource(if (isNew) R.string.project_new_title else R.string.project_edit_title),
            height = 56.dp,
            leading = {
                BarAction(R.string.project_cancel, "project-cancel", onClick = onCancel)
            },
            trailing = {
                BarAction(
                    if (isNew) R.string.project_create else R.string.project_save,
                    "project-save",
                    enabled = name.isNotBlank() && budgetIsValid,
                ) {
                    onSave(ProjectForm(name, type, date?.let(Instant::ofEpochMilli), budget, currency))
                }
            },
        )
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(vertical = 8.dp)) {
            FieldRow(
                FormRowPosition.FIRST,
                name,
                { name = it },
                stringResource(R.string.project_name),
                "project-name",
            )
            Box {
                FormActionRow(
                    FormRowPosition.LAST,
                    stringResource(R.string.project_type),
                    { typeMenu = true },
                    Modifier.testTag("project-type"),
                    value = type.title,
                )
                ContextMenu(
                    typeMenu,
                    onDismiss = { typeMenu = false },
                    entries = ProjectType.entries.map { MenuEntry(it.title, null, checked = it == type) { type = it } },
                )
            }
            form.groupName?.let {
                BasicText(
                    stringResource(GroupsR.string.groups_move_confirm_visible, it),
                    Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                    style = appText(13f, formSecondaryText()),
                )
            }
            Column(Modifier.padding(top = 24.dp)) {
                FormToggleRow(
                    if (date == null) FormRowPosition.ONLY else FormRowPosition.FIRST,
                    stringResource(R.string.project_has_date),
                    date != null,
                    { on -> date = if (on) System.currentTimeMillis() else null },
                    Modifier.testTag("project-has-date"),
                )
                date?.let { millis ->
                    val at = Instant.ofEpochMilli(millis).atZone(zone)
                    FormRow(FormRowPosition.LAST, Modifier.testTag("project-date")) {
                        BasicText(
                            stringResource(R.string.project_date),
                            Modifier.weight(1f),
                            style = formBody(colors.text),
                        )
                        PickerCapsule(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).format(at), enabled = true) {
                            pickingDate = true
                        }
                        Box(Modifier.padding(start = 8.dp)) {
                            PickerCapsule(
                                DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale).format(at),
                                enabled = true,
                            ) {
                                pickingTime = true
                            }
                        }
                    }
                }
            }
            Column(Modifier.padding(top = 24.dp)) {
                FieldRow(
                    FormRowPosition.FIRST,
                    budget,
                    { budget = it },
                    stringResource(R.string.project_budget_field),
                    "project-budget",
                    KeyboardType.Decimal,
                )
                Box {
                    FormActionRow(
                        FormRowPosition.LAST,
                        stringResource(R.string.project_currency),
                        { currencyMenu = true },
                        Modifier.testTag("project-currency"),
                        value = currency,
                    )
                    val catalog = remember(locale) { CurrencyCatalog.entries(locale) }
                    ContextMenu(
                        currencyMenu,
                        onDismiss = { currencyMenu = false },
                        entries =
                            catalog.common.map {
                                MenuEntry(it.code, null, subtitle = it.name, checked = it.code == currency) {
                                    currency =
                                        it.code
                                }
                            },
                    )
                }
                if (!budgetIsValid) {
                    BasicText(
                        stringResource(R.string.project_budget_invalid),
                        Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                        style = appText(13f, WarningText.color()),
                    )
                }
            }
        }
    }
    val millis = date
    if (millis != null && pickingDate) {
        val at = Instant.ofEpochMilli(millis).atZone(zone)
        EventDateDialog(at.toInstant(), zone, colors.accent, { pickingDate = false }) { day ->
            date = at.with(day).toInstant().toEpochMilli()
            pickingDate = false
        }
    }
    if (millis != null && pickingTime) {
        val at = Instant.ofEpochMilli(millis).atZone(zone)
        EventTimeDialog(
            at.toInstant(),
            zone,
            colors.accent,
            DateFormat.is24HourFormat(LocalContext.current),
            { pickingTime = false },
        ) { hour, minute ->
            date =
                at
                    .withHour(hour)
                    .withMinute(minute)
                    .toInstant()
                    .toEpochMilli()
            pickingTime = false
        }
    }
}

@Composable
private fun BarAction(
    title: Int,
    tag: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    SheetButton(
        stringResource(title),
        appText(17f, if (enabled) colors.text else formSecondaryText(), FontWeight.SemiBold),
        Modifier.testTag(tag),
        enabled = enabled,
        onClick = onClick,
    )
}

@Composable
private fun FieldRow(
    position: FormRowPosition,
    value: String,
    onChange: (String) -> Unit,
    prompt: String,
    tag: String,
    keyboard: KeyboardType = KeyboardType.Text,
) {
    val colors = ClearlistTheme.colors
    FormRow(position) {
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) BasicText(prompt, style = formBody(formSecondaryText()))
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = true,
                textStyle = formBody(colors.text),
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, keyboardType = keyboard),
                modifier = Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = prompt },
            )
        }
    }
}

/** What Add Link offers. */
public data class ProjectLinkChoices(
    val lists: List<ClearList> = emptyList(),
    /** Recipes saved on this device. On a shared project one goes to the server first, and stays private until asked. */
    val recipes: List<Recipe> = emptyList(),
    /** A shared project on a server that can't share recipes: it says so instead of offering them. */
    val recipesUnavailable: Boolean = false,
)

/** Add Link (iOS `ProjectLinkSheet`, ViewsProjectLinkSheet.swift): a role, then a list, a trip or a recipe. */
@HiltViewModel(assistedFactory = ProjectLinkViewModel.Factory::class)
public class ProjectLinkViewModel
    @AssistedInject
    constructor(
        @Assisted private val projectId: UUID,
        private val store: ListStore,
        engine: SharedListSyncEngine,
        auth: AuthClient,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(projectId: UUID): ProjectLinkViewModel
        }

        private val scope: String = auth.account.value.lease.scope
        private val links = engine.projectLinks
        private val failure = MutableStateFlow<String?>(null)
        private var adding = false

        public val error: StateFlow<String?> = failure.asStateFlow()

        public fun clearError() {
            failure.value = null
        }

        /** The link of a recipe just added to a shared project, waiting for its author to say what members may read. */
        private val asked = MutableStateFlow<UUID?>(null)
        public val asking: StateFlow<UUID?> = asked.asStateFlow()

        public val choices: StateFlow<ProjectLinkChoices> =
            combine(
                store.activeLists(scope),
                store.recipes(scope),
                links.isUnavailable,
                links.recipes.isUnavailable,
            ) { all, recipes, noLinks, noRecipes ->
                val project = all.firstOrNull { it.id == projectId }
                val unavailable = project != null && links.isShared(project) && (noLinks || noRecipes)
                ProjectLinkChoices(
                    all.filter { it.id != projectId && it.canBeProjectTarget && it.shareRole != ShareRole.REVOKED },
                    if (project == null || unavailable) emptyList() else recipes,
                    unavailable && recipes.isNotEmpty(),
                )
            }.stateIn(viewModelScope, SharingStarted.Eagerly, ProjectLinkChoices())

        public fun addList(
            listId: UUID,
            role: ProjectRole,
            onDone: () -> Unit,
        ): Unit = add(onDone) { links.add(listId, role, projectId) }

        public fun addRecipe(
            recipeId: UUID,
            role: ProjectRole,
            onDone: () -> Unit,
        ): Unit =
            add(onDone = { if (asked.value == null) onDone() }) {
                val project = store.activeLists(scope).first().firstOrNull { it.id == projectId }
                if (project != null && links.isShared(project)) {
                    asked.value = links.linkRecipe(recipeId, projectId, role, serverOnly = true)
                } else {
                    links.addRecipe(recipeId, role, projectId)
                }
            }

        /** What members may read. A failure leaves it private, which a meal or the project can change later. */
        public fun answer(
            share: RecipeWire.Share,
            onDone: () -> Unit,
        ) {
            val link = asked.value ?: return
            viewModelScope.launch {
                if (share != RecipeWire.Share.NONE) {
                    try {
                        links.recipes.share(share, projectId, link)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                    }
                }
                asked.value = null
                onDone()
            }
        }

        private fun add(
            onDone: () -> Unit,
            work: suspend () -> Unit,
        ) {
            if (adding) return
            adding = true
            failure.value = null
            viewModelScope.launch {
                try {
                    work()
                    onDone()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    failure.value = e.localizedMessage
                } finally {
                    adding = false
                }
            }
        }
    }

@Composable
public fun projectLinkViewModel(projectId: UUID): ProjectLinkViewModel =
    hiltViewModel<ProjectLinkViewModel, ProjectLinkViewModel.Factory>(key = "project-link/$projectId") { it.create(projectId) }

@Composable
public fun ProjectLinkSheet(
    viewModel: ProjectLinkViewModel,
    onDismiss: () -> Unit,
) {
    val choices by viewModel.choices.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    var role by rememberSaveable { mutableStateOf(ProjectRole.SHOPPING) }
    var roleMenu by remember { mutableStateOf(false) }
    // A model kept from an earlier showing starts with no error.
    LaunchedEffect(Unit) { viewModel.clearError() }
    ClearlistBottomSheet(onDismissRequest = onDismiss) {
        val colors = ClearlistTheme.colors
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                stringResource(R.string.project_add_link),
                height = 56.dp,
                leading = {
                    BarAction(R.string.project_cancel, "project-link-cancel", onClick = onDismiss)
                },
            )
            Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(vertical = 8.dp)) {
                error?.let {
                    BasicText(it, Modifier.padding(horizontal = 32.dp, vertical = 8.dp), style = appText(13f, WarningText.color()))
                }
                Box {
                    FormActionRow(
                        FormRowPosition.ONLY,
                        stringResource(R.string.project_link_as),
                        { roleMenu = true },
                        Modifier.testTag("project-link-role"),
                        value = role.title,
                    )
                    ContextMenu(
                        roleMenu,
                        onDismiss = { roleMenu = false },
                        entries = ProjectRole.entries.map { MenuEntry(it.title, null, checked = it == role) { role = it } },
                    )
                }
                BasicText(
                    stringResource(R.string.project_link_footer),
                    Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                    style = appText(13f, formSecondaryText()),
                )
                StyleSectionTitle(
                    stringResource(R.string.project_link_lists),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
                if (choices.lists.isEmpty()) {
                    BasicText(
                        stringResource(R.string.project_link_none),
                        Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                        style = formBody(colors.textSecondary),
                    )
                }
                choices.lists.forEachIndexed { index, list ->
                    val kind =
                        if (list.isItinerary) {
                            R.string.project_link_trip
                        } else {
                            R.string.project_link_list
                        }
                    ChoiceRow(
                        FormRowPosition.of(index, choices.lists.size),
                        list.emoji,
                        list.name,
                        stringResource(kind),
                        "project-link-list-${list.name}",
                    ) { viewModel.addList(list.id, role, onDismiss) }
                }
                if (choices.recipesUnavailable) {
                    BasicText(
                        RecipeWire.message(RecipeWire.Refusal.Unavailable),
                        Modifier.padding(horizontal = 32.dp, vertical = 8.dp),
                        style = appText(13f, formSecondaryText()),
                    )
                }
                if (choices.recipes.isNotEmpty()) {
                    StyleSectionTitle(
                        stringResource(R.string.project_link_recipes),
                        Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    choices.recipes.forEachIndexed { index, recipe ->
                        ChoiceRow(
                            FormRowPosition.of(index, choices.recipes.size),
                            "📖",
                            recipe.name,
                            stringResource(R.string.project_link_recipe),
                            "project-link-recipe-${recipe.name}",
                        ) { viewModel.addRecipe(recipe.id, role, onDismiss) }
                    }
                }
            }
        }
    }
    val asking by viewModel.asking.collectAsStateWithLifecycle()
    if (asking != null) ShareRecipeQuestion { viewModel.answer(it, onDismiss) }
}

@Composable
private fun ChoiceRow(
    position: FormRowPosition,
    emoji: String,
    name: String,
    kind: String,
    tag: String,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    FormRow(position, Modifier.clickable(role = Role.Button, onClick = onClick).semantics(mergeDescendants = true) {}.testTag(tag)) {
        BasicText(emoji, Modifier.padding(end = 12.dp), style = appText(20f, colors.text))
        Column(Modifier.weight(1f)) {
            BasicText(name, style = formBody(colors.text), maxLines = 2)
            BasicText(kind, style = appText(12f, colors.textSecondary))
        }
    }
}
