package com.mwbm.clearlist.widget

import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.FormToggleRow
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formTextStyle
import com.mwbm.clearlist.core.designsystem.icon.ClearlistIcons
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.ChoresModel
import com.mwbm.clearlist.core.featureslogic.WidgetGroupSnapshot
import com.mwbm.clearlist.core.featureslogic.WidgetListSnapshot
import com.mwbm.clearlist.widget.theme.WidgetStyleChoice

/**
 * Which widget a configuration screen is for (docs/widgets/DESIGN.md W3): List chooses a list, Group a group, Chores what it shows
 * (its "Show" row); Now and Next, Today and the Smart Inbox have the Style row alone.
 */
internal enum class ConfigKind(
    @StringRes val title: Int,
    @StringRes val description: Int,
) {
    LIST(R.string.widget_select_list, R.string.widget_select_list_description),
    NOW_NEXT(R.string.now_next_widget_name, R.string.widget_style_description),
    TODAY(R.string.widget_today_name, R.string.widget_style_description),
    GROUP(R.string.widget_select_group, R.string.widget_select_group_description),
    CHORES(R.string.widget_chores_name, R.string.widget_chores_config_description),
    INBOX(R.string.widget_inbox_name, R.string.widget_style_description),
    ;

    /** The widget has no choice but its look (the Style row), which is a complete answer. */
    val styleOnly: Boolean get() = this == NOW_NEXT || this == TODAY || this == INBOX

    companion object {
        /** The configuration a widget's provider (the receiver's class name) gets. */
        fun forProvider(className: String?): ConfigKind =
            when {
                className == null -> LIST
                className.endsWith("TripNowNextWidgetReceiver") -> NOW_NEXT
                className.endsWith("TodayWidgetReceiver") -> TODAY
                className.endsWith("GroupWidgetReceiver") -> GROUP
                className.endsWith("ChoresWidgetReceiver") -> CHORES
                className.endsWith("InboxWidgetReceiver") -> INBOX
                else -> LIST
            }
    }
}

/** A group's row in Select Group, by its id (lowercase). */
internal fun selectGroupTag(id: String): String = "widget-group-$id"

/** A Chores "Show" row, by its raw value. */
internal fun choresShowTag(mode: ChoresModel.Mode): String = "widget-chores-show-${mode.raw}"

/** A list's row in Select List, by its id (lowercase). */
internal fun selectListTag(id: String): String = "widget-list-$id"

/**
 * Select List's screen (iOS `SelectListIntent`: "Select List", its description, and its "List" parameter, offering
 * every list as "{emoji} {name}", `ListEntity`'s display representation): the chosen list, or the one the widget shows
 * without a choice, is ticked. With no lists yet it says what the widget does: "Open Clearlist to sync lists".
 */
@Composable
internal fun SelectListScreen(
    lists: List<WidgetListSnapshot>,
    selectedId: String?,
    style: WidgetStyleChoice = WidgetStyleChoice.MATCH_APP,
    onStyle: (WidgetStyleChoice) -> Unit = {},
    showHideOnLockScreen: Boolean = false,
    hideOnLockScreen: Boolean = false,
    onHideOnLockScreen: (Boolean) -> Unit = {},
    nowNext: Boolean = false,
    kind: ConfigKind = if (nowNext) ConfigKind.NOW_NEXT else ConfigKind.LIST,
    groups: List<WidgetGroupSnapshot> = emptyList(),
    selectedGroupId: String? = null,
    onSelectGroup: (String) -> Unit = {},
    choresShow: ChoresModel.Mode = ChoresModel.Mode.AUTOMATIC,
    onChoresShow: (ChoresModel.Mode) -> Unit = {},
    onSelect: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(
        Modifier
            .fillMaxSize()
            .background(colors.canvas)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .verticalScroll(rememberScrollState()),
    ) {
        BasicText(
            stringResource(kind.title),
            Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp).semantics { heading() },
            style = formTextStyle(AppTextStyle.LARGE_TITLE, colors.text, FontWeight.Bold),
        )
        BasicText(
            stringResource(kind.description),
            Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp),
            style = formBody(formSecondaryText()),
        )
        if (kind == ConfigKind.LIST && lists.isEmpty()) {
            BasicText(
                stringResource(R.string.widget_empty).replace('\n', ' '),
                Modifier.padding(20.dp),
                style = formBody(formSecondaryText()),
            )
        }
        val sections = mutableListOf<FormSection>()
        if (kind == ConfigKind.GROUP) {
            if (groups.isEmpty()) {
                BasicText(
                    stringResource(R.string.widget_group_empty),
                    Modifier.padding(20.dp),
                    style = formBody(formSecondaryText()),
                )
            } else {
                sections +=
                    FormSection(
                        header = stringResource(R.string.widget_group),
                        rows =
                            groups.map { group ->
                                { position ->
                                    val selected = group.id.equals(selectedGroupId, ignoreCase = true)
                                    FormRow(
                                        position,
                                        Modifier
                                            .testTag(selectGroupTag(group.id))
                                            .selectable(selected = selected, role = Role.RadioButton) { onSelectGroup(group.id) },
                                    ) {
                                        BasicText(
                                            "${group.emoji} ${group.name}",
                                            Modifier.weight(1f),
                                            style = formBody(colors.text),
                                            maxLines = 1,
                                        )
                                        if (selected) Tick(colors.accent)
                                    }
                                }
                            },
                    )
            }
        }
        // The Chores "Show" row (iOS `ChoresShowOption`): Automatic, To Approve and My Chores.
        if (kind == ConfigKind.CHORES) {
            sections +=
                FormSection(
                    header = stringResource(R.string.widget_chores_show),
                    rows =
                        ChoresModel.Mode.entries.map { mode ->
                            { position ->
                                val selected = mode == choresShow
                                FormRow(
                                    position,
                                    Modifier
                                        .testTag(choresShowTag(mode))
                                        .selectable(selected = selected, role = Role.RadioButton) { onChoresShow(mode) },
                                ) {
                                    BasicText(
                                        stringResource(mode.label()),
                                        Modifier.weight(1f),
                                        style = formBody(colors.text),
                                        maxLines = 1,
                                    )
                                    if (selected) Tick(colors.accent)
                                }
                            }
                        },
                )
        }
        if (kind == ConfigKind.LIST && lists.isNotEmpty()) {
            sections +=
                FormSection(
                    header = stringResource(R.string.widget_list),
                    rows =
                        lists.map { list ->
                            { position ->
                                val selected = list.id.equals(selectedId, ignoreCase = true)
                                FormRow(
                                    position,
                                    Modifier
                                        .testTag(selectListTag(list.id))
                                        .selectable(selected = selected, role = Role.RadioButton) { onSelect(list.id) },
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        BasicText(
                                            "${list.emoji} ${list.name}",
                                            style = formBody(colors.text),
                                            maxLines = 1,
                                        )
                                        // iOS `DisplayRepresentation` subtitle (docs/groups/DESIGN.md D40; OWNER REVIEW).
                                        list.groupName?.let {
                                            BasicText(
                                                stringResource(R.string.widget_in_group, it),
                                                style = formBody(formSecondaryText()).copy(fontSize = 13.sp),
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                    if (selected) Tick(colors.accent)
                                }
                            }
                        },
                )
        }
        // The Style row (DESIGN W3): Match App, Material You and the five styles; the choice is kept as it is made.
        sections +=
            FormSection(
                header = stringResource(R.string.widget_style),
                footer = stringResource(R.string.widget_style_footer),
                rows =
                    WidgetStyleChoice.entries.map { choice ->
                        { position ->
                            val selected = choice == style
                            FormRow(
                                position,
                                Modifier
                                    .testTag(styleTag(choice))
                                    .selectable(selected = selected, role = Role.RadioButton) { onStyle(choice) },
                            ) {
                                BasicText(stringResource(choice.label()), Modifier.weight(1f), style = formBody(colors.text), maxLines = 1)
                                if (selected) Tick(colors.accent)
                            }
                        }
                    },
            )
        // The keyguard Hide switch, offered on a lock screen host only (DESIGN W25).
        if (showHideOnLockScreen) {
            sections +=
                FormSection(
                    header = null,
                    rows =
                        listOf { position ->
                            FormToggleRow(
                                position,
                                title = stringResource(R.string.widget_hide_on_lock_screen),
                                checked = hideOnLockScreen,
                                onCheckedChange = onHideOnLockScreen,
                                modifier = Modifier.testTag(HIDE_ON_LOCK_SCREEN_TAG),
                            )
                        },
                )
        }
        FormSections(sections)
        Spacer(Modifier.fillMaxWidth().padding(bottom = 20.dp))
    }
}

@Composable
private fun Tick(color: androidx.compose.ui.graphics.Color) {
    Spacer(Modifier.width(8.dp))
    Image(
        painterResource(checkNotNull(ClearlistIcons.forSymbol("checkmark"))),
        contentDescription = null,
        modifier = Modifier.size(21.dp),
        colorFilter = ColorFilter.tint(color),
    )
}

/** A style's row in Select List, by its raw value. */
internal fun styleTag(choice: WidgetStyleChoice): String = "widget-style-${choice.raw}"

/** The keyguard Hide switch. */
internal const val HIDE_ON_LOCK_SCREEN_TAG: String = "widget-hide-on-lock-screen"

@StringRes
internal fun ChoresModel.Mode.label(): Int =
    when (this) {
        ChoresModel.Mode.AUTOMATIC -> R.string.widget_chores_automatic
        ChoresModel.Mode.TO_APPROVE -> R.string.widget_chores_to_approve
        ChoresModel.Mode.MY_CHORES -> R.string.widget_chores_my_chores
    }

@StringRes
internal fun WidgetStyleChoice.label(): Int =
    when (this) {
        WidgetStyleChoice.MATCH_APP -> R.string.widget_style_match_app
        WidgetStyleChoice.MATERIAL_YOU -> R.string.widget_style_material_you
        WidgetStyleChoice.NATIVE -> R.string.widget_style_native
        WidgetStyleChoice.LEDGER -> R.string.widget_style_ledger
        WidgetStyleChoice.TINT -> R.string.widget_style_tint
        WidgetStyleChoice.SOFT -> R.string.widget_style_soft
        WidgetStyleChoice.COMPACT -> R.string.widget_style_compact
    }
