package com.mwbm.clearlist.feature.listdetail

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SelectableDates
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.KitchenSource
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.PantryStore
import com.mwbm.clearlist.core.data.RememberedEmoji
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ClearlistDatePickerDialog
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.PageAction
import com.mwbm.clearlist.core.designsystem.component.PageCard
import com.mwbm.clearlist.core.designsystem.component.PageChevron
import com.mwbm.clearlist.core.designsystem.component.PageField
import com.mwbm.clearlist.core.designsystem.component.PageLevel
import com.mwbm.clearlist.core.designsystem.component.PageRow
import com.mwbm.clearlist.core.designsystem.component.PageScreen
import com.mwbm.clearlist.core.designsystem.component.PageSection
import com.mwbm.clearlist.core.designsystem.component.PageTag
import com.mwbm.clearlist.core.designsystem.component.PageTitle
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.bodySize
import com.mwbm.clearlist.core.designsystem.component.noteSize
import com.mwbm.clearlist.core.designsystem.component.pageColors
import com.mwbm.clearlist.core.designsystem.component.utcMillis
import com.mwbm.clearlist.core.featureslogic.AtHome
import com.mwbm.clearlist.core.featureslogic.EmojiMemory
import com.mwbm.clearlist.core.featureslogic.Kitchen
import com.mwbm.clearlist.core.featureslogic.ListDetail
import com.mwbm.clearlist.core.featureslogic.MealWeek
import com.mwbm.clearlist.core.featureslogic.Pantry
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.sync.PreferenceStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import java.util.UUID
import javax.inject.Inject

/** What the page shows, and where "Add" puts things. */
@Immutable
internal data class PantryUi(
    val page: AtHome.Page = AtHome.Page(),
    /** The list "Add" puts things on; null until there is a grocery list. */
    val groceries: ClearList? = null,
    /** By ingredient key, what is on it and not yet bought. */
    val listed: Set<String> = emptySet(),
)

/** What is probably at home, and what the account has noted (iOS `PantryView`, ViewsPantry.swift). */
@HiltViewModel
public class PantryViewModel
    @Inject
    constructor(
        prefs: PreferenceStore,
        private val auth: AuthClient,
        private val clock: Clock,
        private val kitchen: KitchenSource,
        private val store: ListStore,
        private val repository: ListRepository,
        private val engine: SharedListSyncEngine,
        private val emoji: RememberedEmoji,
    ) : ViewModel() {
        private val scope: String = auth.account.value.lease.scope
        private val pantry = PantryStore(prefs, scope)
        private val page = MutableStateFlow(AtHome.Page())

        internal val state: StateFlow<PantryUi> =
            combine(page, store.activeLists(scope), store.visibleItems(scope)) { page, lists, items ->
                val groceries = shoppingLists(lists, scope, engine).firstOrNull { it.listType == ListType.GROCERY }
                val listed = groceries?.let { items[it.key] }.orEmpty().filter { !it.isChecked }
                PantryUi(page, groceries, listed.mapTo(HashSet()) { Kitchen.key(it.name) })
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(RECIPE_SUBSCRIBED_MILLIS), PantryUi())

        internal val today: String
            get() = MealWeek.day(LocalDate.now(clock))

        /** Read again: something may have been bought or noted since. */
        internal fun load() {
            viewModelScope.launch { page.value = kitchen.home(pantry.entries()) }
        }

        internal fun save(entry: Pantry.Entry) {
            pantry.save(entry)
            load()
        }

        internal fun remove(id: String) {
            pantry.remove(id)
            load()
        }

        /** The person's word on something estimated: it holds until they next buy it. */
        internal fun say(
            name: String,
            gone: Boolean,
        ) {
            pantry.say(name, gone, today)
            load()
        }

        private var buying = false

        /** Puts [name] on the grocery list, made now as [newListName] if there is none. */
        internal fun buy(
            name: String,
            newListName: String,
        ) {
            if (buying) return
            buying = true
            viewModelScope.launch {
                try {
                    val lists = store.activeLists(scope).first()
                    val list =
                        shoppingLists(lists, scope, engine).firstOrNull { it.listType == ListType.GROCERY }
                            ?: repository.createList(newGroceryList(newListName))
                    val (icon, category) = EmojiMemory.listItemStyle(name, emoji.remembered())
                    repository.addItems(list) { _, items ->
                        val held = items.any { !it.isChecked && Kitchen.key(it.name) == Kitchen.key(name) }
                        if (held) {
                            emptyList()
                        } else {
                            listOf(ListItem(name = name, emoji = icon, category = category, sortOrder = ListDetail.nextSortOrder(items)))
                        }
                    }
                } finally {
                    buying = false
                }
            }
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
    val ui by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.load() }
    BackHandler(onBack = onBack)
    var editing by remember { mutableStateOf<Pantry.Entry?>(null) }
    val newList = stringResource(R.string.shop_default_name)
    PantryContent(
        ui,
        viewModel.today,
        onBack = onBack,
        onAdd = { editing = Pantry.Entry(UUID.randomUUID().toString(), "", day = viewModel.today) },
        onEdit = { editing = it },
        onStill = { viewModel.save(it.copy(day = viewModel.today)) },
        onRemove = { viewModel.remove(it.id) },
        onSay = viewModel::say,
        onBuy = { viewModel.buy(it, newList) },
        modifier = modifier,
    )
    editing?.let { entry ->
        PantryEntrySheet(entry, ui.page.noted.none { it.id == entry.id }, viewModel.today, { editing = null }) {
            viewModel.save(it)
            editing = null
        }
    }
}

@Composable
internal fun PantryContent(
    ui: PantryUi,
    today: String,
    onBack: () -> Unit,
    onAdd: () -> Unit,
    onEdit: (Pantry.Entry) -> Unit,
    onStill: (Pantry.Entry) -> Unit,
    onRemove: (Pantry.Entry) -> Unit,
    onSay: (name: String, gone: Boolean) -> Unit,
    onBuy: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val page = ui.page
    // Used up is kept, so that what was bought before isn't taken to be there; it isn't shown.
    val noted = page.noted.filterNot { it.gone }
    val listName = ui.groceries?.name ?: stringResource(R.string.shop_default_name)
    PageScreen(modifier, "pantry", bar = { RecipeBar(null, "pantry", onBack) }) {
        PageTitle(
            stringResource(R.string.pantry_title),
            detail = stringResource(if (page.isReady) R.string.pantry_estimate else R.string.pantry_only_noted),
        )
        if (page.enough.isNotEmpty()) {
            PageSection(stringResource(R.string.pantry_enough)) {
                for (thing in page.enough) {
                    ThingRow(thing, ui, listName, onSay, onBuy) { PageLevel(thing.left / 100f) }
                }
            }
        }
        if (page.low.isNotEmpty()) {
            PageSection(stringResource(R.string.pantry_low)) {
                for (thing in page.low) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.weight(1f)) { ThingRow(thing, ui, listName, onSay, onBuy) }
                        if (thing.id in ui.listed) {
                            BasicText(
                                stringResource(R.string.pantry_on_list),
                                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                style = appText(ClearlistTheme.tokens.noteSize, ClearlistTheme.colors.textSecondary),
                            )
                        } else {
                            BuyButton(thing.name, listName) { onBuy(thing.name) }
                        }
                    }
                }
            }
        }
        PageSection(stringResource(R.string.pantry_noted_title)) {
            for (entry in noted) {
                MenuRow(
                    "pantry-row-${entry.name}",
                    listOfNotNull(
                        MenuEntry(stringResource(R.string.pantry_still), "checkmark", tag = "pantry-still-${entry.name}") {
                            onStill(entry)
                        }.takeIf { entry.day != today },
                        MenuEntry(stringResource(R.string.pantry_change), "pencil") { onEdit(entry) },
                        MenuEntry(stringResource(R.string.pantry_remove), "trash", destructive = true) { onRemove(entry) },
                    ),
                ) {
                    PageRow(entry.name, detail = pantryDetail(entry, today), trailing = { PageChevron("ellipsis") })
                }
            }
            PageAction(
                stringResource(R.string.pantry_add),
                "plus",
                onAdd,
                Modifier.testTag("pantry-add"),
                enabled = page.noted.size < Pantry.MAX_ENTRIES,
            )
        }
    }
}

/** A row that opens a menu about it. */
@Composable
private fun MenuRow(
    tag: String,
    entries: List<MenuEntry>,
    row: @Composable () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val hint = stringResource(R.string.pantry_menu_hint)
    Box(
        Modifier
            .fillMaxWidth()
            .clickable(onClickLabel = hint, role = Role.Button) { open = true }
            .semantics(mergeDescendants = true) {}
            .testTag(tag),
    ) {
        row()
        ContextMenu(open, onDismiss = { open = false }, entries = entries)
    }
}

/** Something worked out: tapping it says whether it is still there. */
@Composable
private fun ThingRow(
    thing: AtHome.Thing,
    ui: PantryUi,
    listName: String,
    onSay: (name: String, gone: Boolean) -> Unit,
    onBuy: (String) -> Unit,
    level: (@Composable () -> Unit)? = null,
) {
    val name = thing.name
    MenuRow(
        "pantry-thing-$name",
        listOfNotNull(
            MenuEntry(stringResource(R.string.pantry_still), "checkmark", tag = "pantry-still-$name") { onSay(name, false) }
                .takeIf { thing.level == AtHome.Thing.Level.LOW },
            MenuEntry(stringResource(R.string.pantry_used_up), "trash", tag = "pantry-gone-$name") { onSay(name, true) },
            MenuEntry(stringResource(R.string.pantry_add_to, listName), "cart.badge.plus") { onBuy(name) }
                .takeIf { thing.id !in ui.listed },
        ),
    ) {
        PageRow(name.replaceFirstChar { it.uppercaseChar() }, detail = thingText(thing), trailing = level)
    }
}

/** "Bought 3 days ago, usually lasts 14 days". */
@Composable
internal fun thingText(thing: AtHome.Thing): String =
    stringResource(R.string.pantry_thing, Kitchen.ago(thing.elapsedDays), thing.typicalDays)

@Composable
private fun BuyButton(
    name: String,
    listName: String,
    onClick: () -> Unit,
) {
    val label = stringResource(R.string.pantry_add_named, name, listName)
    Box(
        Modifier
            .testTag("pantry-buy-$name")
            .sizeIn(minWidth = 44.dp, minHeight = 44.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.clearAndSetSemantics {}) { PageTag(stringResource(R.string.pantry_buy)) }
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
    RecipePageSheet(
        stringResource(if (isNew) R.string.pantry_add_title else R.string.pantry_change_title),
        "pantry-form-cancel",
        onDismiss,
        "pantry-form",
        confirm = SheetConfirm(stringResource(R.string.pantry_save), "pantry-form-save", enabled = made != null) { made?.let(onSave) },
        keepsOpen = true,
    ) {
        val dayLabel = stringResource(R.string.pantry_day)
        val dayShown = dayText(day, "dMMMy")
        PageCard {
            val nameLabel = stringResource(R.string.pantry_name)
            val quantityLabel = stringResource(R.string.pantry_quantity)
            RecipeInput(name, { name = it }, nameLabel, "pantry-form-name", Modifier.fillMaxWidth())
            RecipeInput(quantity, { quantity = it }, quantityLabel, "pantry-form-quantity", Modifier.fillMaxWidth())
            PageField(dayLabel) {
                BasicText(
                    dayShown,
                    Modifier
                        .testTag("pantry-form-day")
                        .clickable(role = Role.Button) { picking = true }
                        .heightIn(min = 44.dp)
                        .wrapContentHeight()
                        .semantics { contentDescription = "$dayLabel, $dayShown" },
                    style = appText(ClearlistTheme.tokens.bodySize, pageColors().accent),
                )
            }
        }
    }
    if (picking) {
        val last = LocalDate.parse(today).utcMillis()
        ClearlistDatePickerDialog(
            day = MealWeek.date(day) ?: LocalDate.parse(today),
            cancel = stringResource(R.string.recipe_cancel),
            onDismiss = { picking = false },
            onPick = {
                it?.let { picked -> day = MealWeek.day(picked) }
                picking = false
            },
            selectable =
                object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis <= last
                },
        )
    }
}
