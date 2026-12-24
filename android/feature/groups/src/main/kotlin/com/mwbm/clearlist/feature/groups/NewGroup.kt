package com.mwbm.clearlist.feature.groups

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.ListMarker
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.listMarkerWidth
import com.mwbm.clearlist.core.model.ListType
import java.util.UUID

/** What New Group holds (§5.3 2): the name, the icon and the accent. */
public data class NewGroupState(
    val name: String,
    val emoji: String,
    val accentColorHex: String,
)

/** The accents New Group offers: the list colour picker's presets. */
private val ACCENTS: List<String> = listOf("#007AFF", "#34C759", "#FF9500", "#FF2D55", "#AF52DE", "#5AC8FA")

/** The icons New Group offers (a group's emoji is shown on its card). */
private val ICONS: List<String> = listOf("📁", "🏖️", "🏠", "👨‍👩‍👧", "🎉", "💼")

/** What a new folder starts with. */
public const val NEW_FOLDER_EMOJI: String = "📁"
public const val NEW_FOLDER_ACCENT: String = "#007AFF"

/** New Group (§5.3 2): name, icon, colour; Create is on once there is a name. */
@Composable
public fun NewGroupSheet(
    state: NewGroupState,
    onNameChange: (String) -> Unit,
    onEmoji: (String) -> Unit,
    onAccent: (String) -> Unit,
    onCreate: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    GroupsPage(
        title = stringResource(R.string.groups_new_title),
        modifier = modifier.testTag("new-group"),
        leading = { BarButton(stringResource(R.string.groups_cancel), onCancel) },
        trailing = { BarButton(stringResource(R.string.groups_new_create), onCreate, enabled = state.name.isNotBlank(), bold = true) },
    ) {
        Column(Modifier.padding(top = 16.dp)) {
            FormRow(FormRowPosition.ONLY) {
                ListMarker(state.accentColorHex, state.emoji, ListType.GENERAL, size = 34.dp)
                Box(Modifier.weight(1f).padding(start = 12.dp)) {
                    if (state.name.isEmpty()) BasicText(stringResource(R.string.groups_new_name), style = formBody(formSecondaryText()))
                    BasicTextField(
                        value = state.name,
                        onValueChange = onNameChange,
                        singleLine = true,
                        textStyle = formBody(colors.text),
                        cursorBrush = SolidColor(colors.accent),
                        modifier = Modifier.fillMaxWidth().testTag("new-group-name"),
                    )
                }
            }
        }
        SectionLabel(stringResource(R.string.groups_new_emoji))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (icon in ICONS) {
                Box(
                    Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(if (icon == state.emoji) colors.accent.copy(alpha = 0.2f) else colors.field, CircleShape)
                        .clickable(role = Role.RadioButton) { onEmoji(icon) }
                        .semantics { selected = icon == state.emoji },
                    contentAlignment = Alignment.Center,
                ) { BasicText(icon) }
            }
        }
        SectionLabel(stringResource(R.string.groups_new_accent))
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (hex in ACCENTS) {
                val color = ClearlistTheme.tokens.listBaseColor(hex)
                Box(
                    Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(color, CircleShape)
                        .clickable(role = Role.RadioButton) { onAccent(hex) }
                        .semantics { selected = hex == state.accentColorHex },
                    contentAlignment = Alignment.Center,
                ) { if (hex == state.accentColorHex) Symbol("checkmark", 14f, androidx.compose.ui.graphics.Color.White) }
            }
        }
    }
}

/** A list the Add Lists picker offers. */
public data class AddListChoice(
    val id: UUID,
    val name: String,
    val emoji: String,
    val listType: ListType,
    val accentColorHex: String,
)

/** Add Lists (§5.3 2): a multi-select of the lists that can go in; Add moves the ticked ones, Skip leaves it for later. */
@Composable
public fun AddListsPicker(
    choices: List<AddListChoice>,
    selected: Set<UUID>,
    onToggle: (UUID) -> Unit,
    onAdd: () -> Unit,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    GroupsPage(
        title = stringResource(R.string.groups_add_lists_title),
        modifier = modifier.testTag("add-lists"),
        leading = { BarButton(stringResource(R.string.groups_skip), onSkip) },
        trailing = { BarButton(stringResource(R.string.groups_add_lists_add), onAdd, enabled = selected.isNotEmpty(), bold = true) },
    ) {
        if (choices.isEmpty()) {
            Footnote(stringResource(R.string.groups_add_lists_empty), Modifier.padding(top = 16.dp))
        } else {
            Column(Modifier.padding(top = 16.dp)) {
                choices.forEachIndexed { index, choice ->
                    val on = choice.id in selected
                    FormRow(
                        FormRowPosition.of(index, choices.size),
                        Modifier
                            .clickable(
                                role = Role.Checkbox,
                            ) { onToggle(choice.id) }
                            .semantics { this.selected = on }
                            .testTag("add-list-${choice.id}"),
                        separatorStart = 16.dp + listMarkerWidth(30.dp) + 12.dp,
                    ) {
                        ListMarker(choice.accentColorHex, choice.emoji, choice.listType, size = 30.dp)
                        BasicText(choice.name, Modifier.weight(1f).padding(start = 12.dp), style = formBody(colors.text), maxLines = 1)
                        Symbol(if (on) "checkmark.circle.fill" else "circle", 22f, if (on) colors.accent else formSecondaryText())
                    }
                }
            }
        }
        Footnote(stringResource(R.string.groups_add_lists_footer))
    }
}
