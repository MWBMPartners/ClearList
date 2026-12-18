package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Contrast
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.FormMetrics
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SwipeAction
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.featureslogic.HouseholdMemberForm
import com.mwbm.clearlist.core.model.HouseholdMember
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

// Settings ▸ Household (iOS `HouseholdView` and `AddHouseholdMemberSheet`, ViewsHouseholdView.swift), measured against
// docs/ios-reference/household/household-*.

/** What Household's controls do: the view model's Add and Delete. */
@Immutable
internal class HouseholdActions(
    /** Add Member ▸ Add: false when nobody can be added yet (no name). */
    val add: (HouseholdMemberForm) -> Boolean = { it.canAdd },
    /** A member's Delete, once confirmed. */
    val delete: (UUID) -> Unit = {},
)

/** Settings ▸ Household on its own view model, made as the page is pushed and cleared once it has been popped. */
@Composable
internal fun HouseholdRoute(onBack: () -> Unit) {
    val viewModel = pageViewModel<HouseholdViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(viewModel) { HouseholdActions(add = viewModel::add, delete = viewModel::delete) }
    HouseholdPage(state, actions, onBack)
}

/**
 * Household, pushed from Settings ▸ Features: "Household" with Back and + ("Add Member"); the members oldest first on
 * one card, "You" with its capsule, each with their avatar on their colour at 15%, "Member since …" and their colour's
 * dot; anyone but the user swipes (or offers TalkBack's action) to Delete, which asks first. With nobody, "Household
 * Members" on the sheet's own background, as iOS draws its empty state (opening adds "You", so it shows only until
 * then). [initialAdding] with [initialForm], and [initialDeleting], open it as screenshots need it.
 */
@Composable
internal fun HouseholdPage(
    state: HouseholdState,
    actions: HouseholdActions,
    onBack: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
    initialAdding: Boolean = false,
    initialForm: HouseholdMemberForm = HouseholdMemberForm(),
    initialDeleting: HouseholdMember? = null,
) {
    var adding by rememberSaveable { mutableStateOf(initialAdding) }
    // iOS `PendingMemberDeletion`: the id and the name as the question opens, so it can outlive the member.
    var deletingId by rememberSaveable { mutableStateOf(initialDeleting?.id) }
    var deletingName by rememberSaveable { mutableStateOf(initialDeleting?.name.orEmpty()) }
    val title = stringResource(R.string.household_title)
    val empty = state.loaded && state.members.isEmpty()
    Column(
        Modifier
            .fillMaxSize()
            .background(if (empty) systemSheetBackground() else Color.Transparent)
            .semantics { paneTitle = title },
    ) {
        SheetBar(
            title,
            BAR_HEIGHT,
            BAR_CENTRE,
            leading = { SheetBackButton(stringResource(R.string.currency_back), onBack) },
            trailing = { SheetIconButton("plus", stringResource(R.string.household_add_member)) { adding = true } },
        )
        when {
            !state.loaded -> Spacer(Modifier.weight(1f))
            empty -> HouseholdEmpty(Modifier.weight(1f))
            else -> {
                val locale = LocalLocale.current.platformLocale
                LazyColumn(
                    Modifier.weight(1f),
                    state = listState,
                    contentPadding = PaddingValues(top = LIST_TOP, bottom = footInset() + 32.dp),
                ) {
                    itemsIndexed(state.members, key = { _, member -> member.id }) { index, member ->
                        MemberRow(RowPosition.of(index, state.members.size), member, locale) {
                            deletingId = member.id
                            deletingName = member.name
                        }
                    }
                }
            }
        }
    }
    if (adding) AddHouseholdMemberSheet(onAdd = actions.add, onDismiss = { adding = false }, initialForm = initialForm)
    deletingId?.let { id ->
        // iOS's confirmation dialog (:57-73): Delete in red, Cancel.
        AlertDialog(
            onDismissRequest = { deletingId = null },
            title = { Text(stringResource(R.string.household_delete_title, deletingName)) },
            text = { Text(stringResource(R.string.household_delete_message)) },
            confirmButton = {
                TextButton({
                    deletingId = null
                    actions.delete(id)
                }) { Text(stringResource(R.string.household_delete), color = ClearlistTheme.tokens.system.red) }
            },
            dismissButton = { TextButton({ deletingId = null }) { Text(stringResource(R.string.settings_cancel)) } },
        )
    }
}

/**
 * A member's row (:86-131): their avatar (32) in a 44 circle of their colour at 15%, their name (16 semibold) with
 * "You" on the accent's capsule for the user, "Member since 1 Mar 2026" (13), and their colour's 14-point dot; 82 tall,
 * as the inset-grouped List's rows with iOS's extra 4 above and below. Anyone but the user swipes to Delete. TalkBack
 * reads the row as one element, Delete as its action.
 */
@Composable
private fun MemberRow(
    position: RowPosition,
    member: HouseholdMember,
    locale: Locale,
    onDelete: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val color = Rgb.fromHex(member.colorHex).toColor()
    val since = stringResource(R.string.household_member_since, memberSince(member.createdAt, locale))
    val content: @Composable RowScope.() -> Unit = {
        Box(Modifier.size(AVATAR_SIZE).background(color.copy(alpha = 0.15f), CircleShape), contentAlignment = Alignment.Center) {
            BasicText(member.emoji, style = appText(32f, colors.text), maxLines = 1)
        }
        Spacer(Modifier.width(ROW_SPACING))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                BasicText(member.name, Modifier.weight(1f, fill = false), style = appText(16f, colors.text, FontWeight.SemiBold))
                if (member.isCurrentUser) {
                    BasicText(
                        stringResource(R.string.household_you),
                        Modifier.background(colors.accentFill, StyleMetrics.Capsule).padding(horizontal = 8.dp, vertical = 2.dp),
                        style = appText(12f, colors.onAccentFill, FontWeight.Medium),
                        maxLines = 1,
                    )
                }
            }
            BasicText(since, style = appText(13f, colors.textSecondary))
        }
        Spacer(Modifier.width(ROW_SPACING))
        Box(Modifier.size(DOT_SIZE).background(color, CircleShape))
    }
    if (member.isCurrentUser) {
        FormRow(
            position,
            Modifier.semantics(mergeDescendants = true) {
            },
            separatorStart = SEPARATOR_START,
            vertical = MEMBER_ROW_PADDING,
            content = content,
        )
    } else {
        SwipeFormRow(
            position,
            listOf(SwipeAction(stringResource(R.string.household_delete), "trash", tokens.system.red, onDelete)),
            separatorStart = SEPARATOR_START,
            vertical = MEMBER_ROW_PADDING,
            content = content,
        )
    }
}

/** Apple's `.formatted(date: .abbreviated, time: .omitted)`: the locale's medium date in the device's zone ("1 Mar 2026"). */
private fun memberSince(
    at: Instant,
    locale: Locale,
): String =
    DateTimeFormatter
        .ofLocalizedDate(FormatStyle.MEDIUM)
        .withLocale(locale)
        .withZone(ZoneId.systemDefault())
        .format(at)

/**
 * "No Household Members" (iOS's `ContentUnavailableView`, ViewsHouseholdView.swift:140-141): three people, the title and the
 * hint, centred as the app's other empty states draw it.
 */
@Composable
private fun HouseholdEmpty(modifier: Modifier = Modifier) {
    val colors = ClearlistTheme.colors
    Column(
        modifier.fillMaxWidth().padding(start = 32.dp, top = PLAIN_VIEW_TOP, end = 32.dp, bottom = footInset()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Spacer(Modifier.weight(1f))
        Symbol("person.3.fill", 44f, colors.textSecondary)
        Spacer(Modifier.height(14.dp))
        BasicText(
            stringResource(R.string.household_empty_title),
            Modifier.semantics { heading() },
            style = appText(22f, colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(4.dp))
        BasicText(
            stringResource(R.string.household_empty_message),
            style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.weight(1f))
    }
}

/**
 * Add Member (:182-283), a large sheet over Household: Cancel, the title and Add (off until a name is typed), then
 * iOS's Form: Name ("Member name"), Avatar (iOS's nine, five to a row, the chosen one on the chosen colour at 20% and
 * ringed in it) and Color (the eight member colours, the chosen one ringed and ticked). The sheet keeps its choices, as
 * iOS's `@State` does; [onAdd] adds the member, and the sheet slides away once it has.
 */
@Composable
internal fun AddHouseholdMemberSheet(
    onAdd: (HouseholdMemberForm) -> Boolean,
    onDismiss: () -> Unit,
    initialForm: HouseholdMemberForm = HouseholdMemberForm(),
    scroll: ScrollState = rememberScrollState(),
) {
    var form by rememberSaveable(stateSaver = HouseholdMemberFormSaver) { mutableStateOf(initialForm) }
    val sheetState = rememberClearlistSheetState(listOf(SheetDetent.Large))
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheetState.hide()
            dismissed()
        }
    }
    val title = stringResource(R.string.household_add_member)
    val memberName = stringResource(R.string.household_member_name)
    ClearlistBottomSheet(onDismissRequest = { dismissed() }, state = sheetState, containerColor = ClearlistTheme.colors.canvas) {
        Column(Modifier.fillMaxSize().imePadding().semantics { paneTitle = title }) {
            SheetBar(
                title,
                BAR_HEIGHT,
                BAR_CENTRE,
                leading = { SheetButton(stringResource(R.string.settings_cancel), sheetButtonText(), onClick = close) },
                trailing = {
                    SheetButton(
                        stringResource(R.string.household_add),
                        sheetButtonText(),
                        enabled = form.canAdd,
                    ) { if (onAdd(form)) close() }
                },
            )
            Column(Modifier.weight(1f).verticalScroll(scroll)) {
                FormSections(
                    listOf(
                        FormSection(
                            stringResource(R.string.household_name),
                            listOf { position ->
                                FormRow(
                                    position,
                                ) { FormTextField(form.name, { form = form.copy(name = it) }, memberName, Modifier.weight(1f)) }
                            },
                        ),
                        FormSection(
                            stringResource(R.string.household_avatar),
                            listOf { position -> AvatarGrid(position, form) { form = form.copy(emoji = it) } },
                        ),
                        FormSection(
                            stringResource(R.string.household_color),
                            listOf { position -> ColorGrid(position, form) { form = form.copy(colorHex = it) } },
                        ),
                    ),
                )
                Spacer(Modifier.height(footInset() + 32.dp))
            }
        }
    }
}

/** iOS's `LazyVGrid` of five flexible columns, 12 between rows: [items] in rows of five, each centred in its column. */
@Composable
private fun <T> Grid(
    position: RowPosition,
    items: List<T>,
    cell: @Composable (T) -> Unit,
) {
    FormRow(position, vertical = GRID_ROW_PADDING) {
        Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (row in items.chunked(GRID_COLUMNS)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(GRID_COLUMN_SPACING)) {
                    for (column in 0 until GRID_COLUMNS) {
                        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { row.getOrNull(column)?.let { cell(it) } }
                    }
                }
            }
        }
    }
}

/** Avatar (:201-224): each emoji (32) in a 48 circle; the chosen one on the chosen colour at 20%, ringed 2 in it. */
@Composable
private fun AvatarGrid(
    position: RowPosition,
    form: HouseholdMemberForm,
    onPick: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val color = Rgb.fromHex(form.colorHex).toColor()
    Grid(position, HouseholdMember.avatars) { emoji ->
        val chosen = emoji == form.emoji
        Box(
            Modifier
                .size(AVATAR_CHOICE_SIZE)
                .background(if (chosen) color.copy(alpha = 0.2f) else Color.Transparent, CircleShape)
                .border(2.dp, if (chosen) color else Color.Transparent, CircleShape)
                .clip(CircleShape)
                .selectable(selected = chosen, role = Role.RadioButton) { onPick(emoji) },
            contentAlignment = Alignment.Center,
        ) { BasicText(emoji, style = appText(32f, colors.text), maxLines = 1) }
    }
}

/**
 * Color (:226-252): each member colour as a 36 circle; the chosen one ringed in the text colour at 50% (2.5) and ticked
 * in white. TalkBack names each colour (iOS's palette labels: Teal, Coral, …).
 */
@Composable
private fun ColorGrid(
    position: RowPosition,
    form: HouseholdMemberForm,
    onPick: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    Grid(position, HouseholdMember.memberColors) { item ->
        val chosen = item.hex == form.colorHex
        val fill = Rgb.fromHex(item.hex).toColor()
        Box(
            Modifier
                .size(COLOR_CHOICE_SIZE)
                .background(fill, CircleShape)
                .border(2.5.dp, if (chosen) colors.text.copy(alpha = 0.5f) else Color.Transparent, CircleShape)
                .clip(CircleShape)
                .selectable(selected = chosen, role = Role.RadioButton) { onPick(item.hex) }
                .semantics { contentDescription = item.label },
            contentAlignment = Alignment.Center,
        ) { if (chosen) Symbol("checkmark", 14f, Contrast.textOn(fill)) }
    }
}

/** What a configuration change keeps of the sheet. */
private val HouseholdMemberFormSaver: Saver<HouseholdMemberForm, Any> =
    listSaver<HouseholdMemberForm, String>(
        save = { listOf(it.name, it.emoji, it.colorHex) },
        restore = { HouseholdMemberForm(name = it[0], emoji = it[1], colorHex = it[2]) },
    )

/** The card's top below the bar: an inset-grouped List with no header (household-*: 39 below the bar). */
private val LIST_TOP = 39.dp
private val AVATAR_SIZE = 44.dp
private val DOT_SIZE = 14.dp
private val ROW_SPACING = 14.dp

/** iOS's row padding (4) inside the List's own (15): rows 82 apart (household-tint-light). */
private val MEMBER_ROW_PADDING = 19.dp

/** A row's separator starts under its first text, the avatar's emoji: 6 in from the 44 circle (household-soft-light). */
private val SEPARATOR_START = FormMetrics.CardPadding + 6.dp
private const val GRID_COLUMNS = 5
private val GRID_COLUMN_SPACING = 8.dp
private val GRID_ROW_PADDING = 14.dp
private val AVATAR_CHOICE_SIZE = 48.dp
private val COLOR_CHOICE_SIZE = 36.dp
