package com.mwbm.clearlist.feature.listdetail

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.PantryStore
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.Kitchen
import com.mwbm.clearlist.core.featureslogic.MealWeek
import com.mwbm.clearlist.core.featureslogic.Pantry
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID
import javax.inject.Inject

/** What the account has noted at home (iOS `PantryView`, ViewsPantry.swift). */
@HiltViewModel
public class PantryViewModel
    @Inject
    constructor(
        prefs: PreferenceStore,
        auth: AuthClient,
        private val clock: Clock,
    ) : ViewModel() {
        private val store = PantryStore(prefs, auth.account.value.lease.scope)
        private val entries = MutableStateFlow<List<Pantry.Entry>>(emptyList())
        internal val state: StateFlow<List<Pantry.Entry>> = entries.asStateFlow()

        internal val today: String
            get() = MealWeek.day(LocalDate.now(clock))

        /** Read again: the screen or the shopping sheet may have been open while something changed. */
        internal fun load() {
            entries.value = store.entries()
        }

        internal fun save(entry: Pantry.Entry) {
            store.save(entry)
            load()
        }

        internal fun remove(id: String) {
            store.remove(id)
            load()
        }
    }

/** "500 g · noted 3 days ago". */
@Composable
internal fun pantryDetail(
    entry: Pantry.Entry,
    today: String,
): String {
    val whenNoted = Kitchen.age(Pantry.age(entry, today))
    val old = Pantry.isOld(entry, today)
    if (entry.quantity.isEmpty()) {
        return stringResource(if (old) R.string.pantry_noted_first_old else R.string.pantry_noted_first, whenNoted)
    }
    return entry.quantity + " · " + stringResource(if (old) R.string.pantry_noted_old else R.string.pantry_noted, whenNoted)
}

/** Beside a shopping line: "You may have this: 500 g, noted today". */
@Composable
internal fun pantryMayHave(
    entry: Pantry.Entry,
    today: String,
): String {
    val old = Pantry.isOld(entry, today)
    val noted =
        stringResource(
            if (old) R.string.pantry_noted_old else R.string.pantry_noted,
            Kitchen.age(Pantry.age(entry, today)),
        )
    return stringResource(R.string.pantry_may_have, if (entry.quantity.isEmpty()) noted else "${entry.quantity}, $noted")
}

@Composable
internal fun PantryScreen(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val viewModel = hiltViewModel<PantryViewModel>()
    val entries by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.load() }
    BackHandler(onBack = onBack)
    var editing by remember { mutableStateOf<Pantry.Entry?>(null) }
    PantryContent(
        entries,
        viewModel.today,
        onBack = onBack,
        onAdd = { editing = Pantry.Entry(UUID.randomUUID().toString(), "", day = viewModel.today) },
        onEdit = { editing = it },
        onStill = { viewModel.save(it.copy(day = viewModel.today)) },
        onRemove = { viewModel.remove(it.id) },
        modifier = modifier,
    )
    editing?.let { entry ->
        PantryEntrySheet(entry, entries.none { it.id == entry.id }, viewModel.today, { editing = null }) {
            viewModel.save(it)
            editing = null
        }
    }
}

@Composable
internal fun PantryContent(
    entries: List<Pantry.Entry>,
    today: String,
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (Pantry.Entry) -> Unit,
    onStill: (Pantry.Entry) -> Unit,
    onRemove: (Pantry.Entry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val still = stringResource(R.string.pantry_still)
    val change = stringResource(R.string.pantry_change)
    val remove = stringResource(R.string.pantry_remove)
    var menu by remember { mutableStateOf<String?>(null) }
    RecipeScaffold(stringResource(R.string.pantry_title), "pantry", onBack, modifier) {
        if (entries.isEmpty()) {
            item(key = "none") {
                RecipeCard {
                    BasicText(stringResource(R.string.pantry_none), style = appText(14f, ClearlistTheme.colors.textSecondary))
                }
            }
        }
        items(entries, key = { it.id }) { entry ->
            val more = stringResource(R.string.editor_more_for, entry.name)
            RecipeRow(entry.name, pantryDetail(entry, today), { onEdit(entry) }, Modifier.testTag("pantry-row-${entry.name}")) {
                Box {
                    StyleIconButton("ellipsis", more, { menu = entry.id }, Modifier.testTag("pantry-menu-${entry.name}"))
                    ContextMenu(
                        menu == entry.id,
                        onDismiss = { menu = null },
                        entries =
                            listOfNotNull(
                                MenuEntry(still, "checkmark", tag = "pantry-still-${entry.name}") { onStill(entry) }
                                    .takeIf { entry.day != today },
                                MenuEntry(change, "pencil") { onEdit(entry) },
                                MenuEntry(remove, "trash", destructive = true) { onRemove(entry) },
                            ),
                    )
                }
            }
        }
        item(key = "add") {
            RecipeAction(
                stringResource(R.string.pantry_add),
                "plus",
                onAdd,
                Modifier.testTag("pantry-add"),
                enabled = entries.size < Pantry.MAX_ENTRIES,
            )
        }
        item(key = "footer") {
            BasicText(stringResource(R.string.pantry_footer), style = appText(13f, ClearlistTheme.colors.textSecondary))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PantryEntrySheet(
    entry: Pantry.Entry,
    isNew: Boolean,
    today: String,
    onDismiss: () -> Unit,
    onSave: (Pantry.Entry) -> Unit,
) {
    var name by remember(entry.id) { mutableStateOf(entry.name) }
    var quantity by remember(entry.id) { mutableStateOf(entry.quantity) }
    var day by remember(entry.id) { mutableStateOf(entry.day) }
    var picking by remember { mutableStateOf(false) }
    val made = Pantry.entry(entry.id, name, quantity, day)
    RecipeSheet(
        stringResource(if (isNew) R.string.pantry_add_title else R.string.pantry_change_title),
        "pantry-form-cancel",
        onDismiss,
        "pantry-form",
        confirm = SheetConfirm(stringResource(R.string.pantry_save), "pantry-form-save", enabled = made != null) { made?.let(onSave) },
        keepsOpen = true,
    ) {
        RecipeCard {
            RecipeField(stringResource(R.string.pantry_name), name, { name = it }, "pantry-form-name")
            RecipeField(stringResource(R.string.pantry_quantity), quantity, { quantity = it }, "pantry-form-quantity")
        }
        RecipeChoiceRow(stringResource(R.string.pantry_day), dayText(day, "dMMMy"), "pantry-form-day", true) { picking = true }
    }
    if (picking) {
        val start = (MealWeek.date(day) ?: LocalDate.parse(today)).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val last =
            LocalDate
                .parse(today)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        val state =
            rememberDatePickerState(
                initialSelectedDateMillis = start,
                selectableDates =
                    object : SelectableDates {
                        override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis <= last
                    },
            )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton({
                    state.selectedDateMillis?.let { day = MealWeek.day(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                    picking = false
                }) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = { TextButton({ picking = false }) { Text(stringResource(R.string.recipe_cancel)) } },
        ) {
            DatePicker(state)
        }
    }
}
