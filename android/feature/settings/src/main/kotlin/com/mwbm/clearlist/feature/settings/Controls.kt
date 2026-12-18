package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Contrast
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.scrollEdgeReach
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.model.AccentColors
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.CrossOutGesture
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.TemperatureUnit

/**
 * "Light & Dark" (iOS `Picker(…).pickerStyle(.segmented)`, ViewsSettingsView.swift:400-405): iOS 26's segmented
 * control, a 32-point capsule track with the chosen segment on a raised capsule 2 in from its edges, its titles in the
 * style's typeface at 13 (medium, the chosen one semibold, as `Theme.applyChrome` sets UIKit's). TalkBack reads it as
 * three radio buttons named for the picker.
 */
@Composable
internal fun LightDarkPicker(
    selection: AppColorScheme,
    onSelect: (AppColorScheme) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val title = stringResource(R.string.settings_light_dark)
    val choices =
        listOf(
            AppColorScheme.SYSTEM to stringResource(R.string.settings_scheme_system),
            AppColorScheme.LIGHT to stringResource(R.string.settings_scheme_light),
            AppColorScheme.DARK to stringResource(R.string.settings_scheme_dark),
        )
    // UIKit's, the same in every style (settings-0-*: #EEEEEF and white light, #313136 and #69696F dark).
    val track = if (tokens.darkMode) Color(0xFF313136) else Color(0xFFEEEEEF)
    val thumb = if (tokens.darkMode) Color(0xFF69696F) else Color.White
    Row(
        Modifier
            .fillMaxWidth()
            .height(SEGMENT_HEIGHT)
            .background(track, StyleMetrics.Capsule)
            .padding(SEGMENT_INSET)
            .selectableGroup()
            .semantics { contentDescription = title },
    ) {
        for ((scheme, name) in choices) {
            val chosen = scheme == selection
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .then(
                        if (chosen) {
                            Modifier
                                .shadow(
                                    2.dp,
                                    StyleMetrics.Capsule,
                                    ambientColor = Color.Black.copy(alpha = 0.1f),
                                    spotColor = Color.Black.copy(alpha = 0.1f),
                                ).background(thumb, StyleMetrics.Capsule)
                        } else {
                            Modifier
                        },
                    ).clip(StyleMetrics.Capsule)
                    .selectable(selected = chosen, role = Role.RadioButton) { onSelect(scheme) },
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    name,
                    style = appText(13f, colors.text, if (chosen) FontWeight.SemiBold else FontWeight.Medium),
                    maxLines = 1,
                )
            }
        }
    }
}

/**
 * "Default Accent Colour" (ViewsSettingsView.swift:425-489): Auto, then the ten presets, as 30-point circles 14 apart
 * (each with a 44-point target), swiped sideways within the row. Auto is grey with an "A"; the chosen one is ringed in
 * the text colour at 35% and ticked (in the text colour on Auto, white on a colour). TalkBack reads each colour's name
 * and which is chosen.
 */
@Composable
internal fun AccentSwatches(
    selectedHex: String,
    onPick: (String) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        BasicText(stringResource(R.string.settings_default_accent), style = appText(15f, colors.text))
        // iOS sets them 14 apart, each with a 44 pt target; 18 gives each 30 dp circle Android's 48 dp to touch (M14a). The
        // scroll view reaches past the row's edges by the 9 dp Compose adds round a circle, so Auto and the last colour
        // keep theirs (iOS's 7, ViewsSettingsView.swift:439-442).
        Row(
            Modifier
                .fillMaxWidth()
                .scrollEdgeReach(ACCENT_REACH)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = ACCENT_REACH, vertical = 2.dp)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(ACCENT_GAP),
        ) {
            AccentSwatch("", stringResource(R.string.settings_accent_auto), tokens.system.gray4, selectedHex.isEmpty(), onPick)
            for (preset in AccentColors.presets) {
                AccentSwatch(preset.hex, preset.label, Rgb.fromHex(preset.hex).toColor(), preset.hex == selectedHex, onPick)
            }
        }
    }
}

@Composable
private fun AccentSwatch(
    hex: String,
    label: String,
    fill: Color,
    isSelected: Boolean,
    onPick: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val auto = hex.isEmpty()
    Box(
        Modifier
            .size(ACCENT_SIZE)
            .background(fill, CircleShape)
            .then(if (isSelected) Modifier.border(2.dp, colors.text.copy(alpha = 0.35f), CircleShape) else Modifier)
            .clip(CircleShape)
            .selectable(selected = isSelected, role = Role.RadioButton) { onPick(hex) }
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        when {
            isSelected -> Symbol("checkmark", 14f, if (auto) colors.text else Contrast.textOn(fill))
            auto ->
                BasicText(
                    stringResource(R.string.settings_accent_auto_mark),
                    style = appText(12f, formSecondaryText(), FontWeight.Bold),
                )
        }
    }
}

/**
 * "Default List Type" (ViewsSettingsView.swift:740-759): iOS 26's menu `Picker` in a Form row, the chosen type's icon
 * and name with `chevron.up.chevron.down` in the accent at the trailing edge, or on a line of its own under the title
 * when the two don't fit side by side (as "Grocery / Shopping" doesn't). A tap opens the five types with their icons,
 * the chosen one ticked.
 */
@Composable
internal fun ListTypePicker(
    position: RowPosition,
    selection: ListType,
    onPick: (ListType) -> Unit,
) {
    val colors = ClearlistTheme.colors
    var open by remember { mutableStateOf(false) }
    val title = stringResource(R.string.settings_default_list_type)
    val chosen = listTypeName(selection)
    Box {
        FormRow(
            position,
            Modifier
                .clickable(role = Role.DropdownList) { open = true }
                .clearAndSetSemantics {
                    contentDescription = title
                    stateDescription = chosen
                    role = Role.DropdownList
                },
            vertical = PICKER_ROW_PADDING,
        ) {
            Layout(
                content = {
                    BasicText(title, style = formBody(colors.text))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(PICKER_ICON_WIDTH), contentAlignment = Alignment.Center) {
                            Symbol(listTypeSymbol(selection), 17f, colors.text)
                        }
                        // A menu picker's value ends in "…" when it can't fit, as iOS's does.
                        BasicText(
                            chosen,
                            Modifier.weight(1f, fill = false),
                            style = formBody(colors.accent),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(4.dp))
                        Symbol("chevron.up.chevron.down", 13f, colors.accent)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { measurables, constraints ->
                val loose = constraints.copy(minWidth = 0, minHeight = 0)
                val label = measurables[0].measure(loose)
                val value = measurables[1].measure(loose)
                val gap = 8.dp.roundToPx()
                if (label.width + gap + value.width <= constraints.maxWidth) {
                    val height = maxOf(label.height, value.height)
                    layout(constraints.maxWidth, height) {
                        label.placeRelative(0, (height - label.height) / 2)
                        value.placeRelative(constraints.maxWidth - value.width, (height - value.height) / 2)
                    }
                } else {
                    // Stacked, as iOS lays out a value too wide to sit beside its label: the value's icon 14 in.
                    val indent = STACKED_VALUE_INDENT.roundToPx()
                    val spacing = STACKED_SPACING.roundToPx()
                    layout(constraints.maxWidth, label.height + spacing + value.height) {
                        label.placeRelative(0, 0)
                        value.placeRelative(indent, label.height + spacing)
                    }
                }
            }
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.widthIn(min = 250.dp),
            shape = RoundedCornerShape(MENU_RADIUS),
            containerColor = colors.surface,
        ) {
            for (type in ListType.entries) {
                val name = listTypeName(type)
                val picked = type == selection
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) {
                                if (picked) Symbol("checkmark", 14f, colors.text)
                            }
                            Box(
                                Modifier.width(44.dp),
                                contentAlignment = Alignment.Center,
                            ) { Symbol(listTypeSymbol(type), 17f, colors.accent) }
                            BasicText(name, style = appText(17f, colors.text), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    onClick = {
                        open = false
                        onPick(type)
                    },
                    modifier = Modifier.semantics { selected = picked },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/**
 * "Cross Out With" (ViewsSettingsView.swift:769-772): the same menu `Picker` row as [ListTypePicker] without a leading
 * symbol, Double Tap or Long-Press Menu, tagged `cross-out-gesture` (its accessibility identifier).
 */
@Composable
internal fun CrossOutGesturePicker(
    position: RowPosition,
    selection: CrossOutGesture,
    onPick: (CrossOutGesture) -> Unit,
) {
    val title = stringResource(R.string.settings_cross_out_with)
    MenuPickerRow(position, title, "cross-out-gesture", null, CrossOutGesture.entries, selection, { crossOutGestureName(it) }, onPick)
}

/**
 * "Default Travel Mode" (ViewsSettingsView.swift:776-780; holiday plan M6): a menu `Picker` whose options are `Label`s, Walk, Drive
 * or Transit with their symbols, tagged `settings-travel-mode`.
 */
@Composable
internal fun TravelModePicker(
    position: RowPosition,
    selection: TravelMode,
    onPick: (TravelMode) -> Unit,
) {
    val title = stringResource(R.string.settings_default_travel_mode)
    MenuPickerRow(position, title, "settings-travel-mode", null, TravelMode.entries, selection, { travelModeName(it) }, onPick)
}

/** A mode's name (iOS `TravelText.modeName`, UtilitiesTravel.swift:313-319). */
@Composable
internal fun travelModeName(mode: TravelMode): String =
    stringResource(
        when (mode) {
            TravelMode.WALK -> R.string.settings_travel_walk
            TravelMode.DRIVE -> R.string.settings_travel_drive
            TravelMode.TRANSIT -> R.string.settings_travel_transit
        },
    )

/**
 * "Temperature" (ViewsSettingsView.swift:737-742): a menu `Picker` whose label is `thermometer.medium` and the word,
 * Automatic, Celsius (°C) or Fahrenheit (°F), tagged `temperature-unit`.
 */
@Composable
internal fun TemperatureUnitPicker(
    position: RowPosition,
    selection: TemperatureUnit,
    onPick: (TemperatureUnit) -> Unit,
) {
    val title = stringResource(R.string.settings_temperature)
    MenuPickerRow(position, title, "temperature-unit", "thermometer.medium", TemperatureUnit.entries, selection, {
        temperatureUnitName(it)
    }, onPick)
}

/** A temperature unit's name (iOS `TemperatureUnit.label`, UtilitiesWeather.swift:85-91). */
@Composable
internal fun temperatureUnitName(unit: TemperatureUnit): String =
    stringResource(
        when (unit) {
            TemperatureUnit.AUTO -> R.string.settings_temperature_automatic
            TemperatureUnit.CELSIUS -> R.string.settings_temperature_celsius
            TemperatureUnit.FAHRENHEIT -> R.string.settings_temperature_fahrenheit
        },
    )

/**
 * A menu `Picker` row (iOS `Picker` in a Form, iOS 26's menu style): the [title], with [symbol] before it as a `Label`
 * draws it, and the chosen name in the accent with `chevron.up.chevron.down`, or under the title when the two don't fit
 * side by side; a tap opens [entries] with the chosen one ticked.
 */
@Composable
internal fun <T> MenuPickerRow(
    position: RowPosition,
    title: String,
    tag: String,
    symbol: String?,
    entries: List<T>,
    selection: T,
    name: @Composable (T) -> String,
    onPick: (T) -> Unit,
    enabled: Boolean = true,
) {
    val colors = ClearlistTheme.colors
    var open by remember { mutableStateOf(false) }
    val chosen = name(selection)
    Box {
        FormRow(
            position,
            Modifier
                .clickable(enabled = enabled, role = Role.DropdownList) { open = true }
                .alpha(if (enabled) 1f else DISABLED_PICKER_ALPHA)
                .clearAndSetSemantics {
                    testTag = tag
                    contentDescription = title
                    stateDescription = chosen
                    role = Role.DropdownList
                },
            vertical = PICKER_ROW_PADDING,
        ) {
            Layout(
                content = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (symbol != null) {
                            Box(
                                Modifier.width(PICKER_ICON_WIDTH),
                                contentAlignment = Alignment.CenterStart,
                            ) { Symbol(symbol, 17f, colors.text) }
                        }
                        BasicText(title, style = formBody(colors.text))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        BasicText(
                            chosen,
                            Modifier.weight(1f, fill = false),
                            style = formBody(colors.accent),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.width(4.dp))
                        Symbol("chevron.up.chevron.down", 13f, colors.accent)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { measurables, constraints ->
                val loose = constraints.copy(minWidth = 0, minHeight = 0)
                val label = measurables[0].measure(loose)
                val value = measurables[1].measure(loose)
                val gap = 8.dp.roundToPx()
                if (label.width + gap + value.width <= constraints.maxWidth) {
                    val height = maxOf(label.height, value.height)
                    layout(constraints.maxWidth, height) {
                        label.placeRelative(0, (height - label.height) / 2)
                        value.placeRelative(constraints.maxWidth - value.width, (height - value.height) / 2)
                    }
                } else {
                    // Stacked, as iOS lays out a value too wide to sit beside its label (as in [ListTypePicker]).
                    val spacing = STACKED_SPACING.roundToPx()
                    layout(constraints.maxWidth, label.height + spacing + value.height) {
                        label.placeRelative(0, 0)
                        value.placeRelative(0, label.height + spacing)
                    }
                }
            }
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            modifier = Modifier.widthIn(min = 250.dp),
            shape = RoundedCornerShape(MENU_RADIUS),
            containerColor = colors.surface,
        ) {
            for (entry in entries) {
                val picked = entry == selection
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(24.dp), contentAlignment = Alignment.Center) {
                                if (picked) Symbol("checkmark", 14f, colors.text)
                            }
                            BasicText(name(entry), style = appText(17f, colors.text), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    },
                    onClick = {
                        open = false
                        onPick(entry)
                    },
                    modifier = Modifier.semantics { selected = picked },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

/** A gesture's name (iOS `CrossOutGesture.label`, UtilitiesCrossOut.swift:24). */
@Composable
internal fun crossOutGestureName(gesture: CrossOutGesture): String =
    stringResource(
        if (gesture ==
            CrossOutGesture.DOUBLE_TAP
        ) {
            R.string.settings_cross_out_double_tap
        } else {
            R.string.settings_cross_out_long_press
        },
    )

/** A list type's name (iOS `ListType.displayName`, ModelsEnums.swift:23-31). */
@Composable
internal fun listTypeName(type: ListType): String =
    stringResource(
        when (type) {
            ListType.GROCERY -> R.string.list_type_grocery
            ListType.TODO -> R.string.list_type_todo
            ListType.PACKING -> R.string.list_type_packing
            ListType.GIFT -> R.string.list_type_gift
            ListType.GENERAL -> R.string.list_type_general
        },
    )

/** Each type's icon in the picker (iOS `listTypeIcon`, ViewsSettingsView.swift:797-805). */
internal fun listTypeSymbol(type: ListType): String =
    when (type) {
        ListType.GROCERY -> "cart"
        ListType.TODO -> "checkmark.square"
        ListType.PACKING -> "suitcase"
        ListType.GIFT -> "gift"
        ListType.GENERAL -> "list.bullet"
    }

private val SEGMENT_HEIGHT = 32.dp
private val SEGMENT_INSET = 2.dp
private val ACCENT_SIZE = 30.dp
private val ACCENT_GAP = 18.dp
private val ACCENT_REACH = (MinTouch - ACCENT_SIZE) / 2
private val PICKER_ROW_PADDING = 13.dp
private val PICKER_ICON_WIDTH = 28.dp
private val STACKED_VALUE_INDENT = 12.dp
private val STACKED_SPACING = 10.dp
private val MENU_RADIUS = 22.dp

/** A picker row that is off draws at half strength, as a disabled iOS control dims. */
private const val DISABLED_PICKER_ALPHA = 0.5f
