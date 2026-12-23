package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.Contrast
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.FormActionRow
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.featureslogic.DayMapPin
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TravelPoint

// Parts of the where-to-stay sheet (TripStaySheet.kt; iOS ViewsStayParts.swift): a choice from a menu and the map. The
// map shows where things are and draws no line between them: an estimate must not look like a route.

/** A row that shows what is chosen and opens the choices. */
@Composable
internal fun <T> StayPickRow(
    position: FormRowPosition,
    title: String,
    choices: List<Pair<T, String>>,
    selected: T,
    tag: String,
    enabled: Boolean = true,
    onPick: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        FormActionRow(
            position,
            title,
            { open = true },
            Modifier.testTag(tag),
            value = choices.firstOrNull { it.first == selected }?.second,
            enabled = enabled,
        )
        ContextMenu(
            open,
            onDismiss = { open = false },
            entries = choices.map { (value, label) -> MenuEntry(label, null, checked = value == selected) { onPick(value) } },
        )
    }
}

/** A point of Where to stay's map. */
internal data class StayMapPoint(
    val id: String,
    val name: String,
    val lat: Double,
    val lng: Double,
    /** A place to stay, not a plan. */
    val stay: Boolean,
)

/** Places to stay as beds, plans as numbers, so neither is told apart by colour. The names are in the lists above. */
@Composable
internal fun StayMapRow(
    position: FormRowPosition,
    points: List<StayMapPoint>,
    accent: Color,
) {
    var number = 0
    val pins =
        points.map {
            val at = TravelPoint(it.lat, it.lng)
            DayMapPin(it.id, if (it.stay) 0 else ++number, it.name, at, null, false, TravelMode.WALK, stay = it.stay)
        }
    // MapLibre's own views are out of TalkBack's reach, so the map says what each pin is.
    val spoken = mutableListOf<String>()
    for (pin in pins) {
        spoken +=
            if (pin.stay) stringResource(R.string.stay_map_bed, pin.name) else stringResource(R.string.stay_map_plan, pin.number, pin.name)
    }
    FormRow(position) {
        DayMapSurface(
            pins,
            selected = null,
            accent = accent,
            focus = null,
            onSelect = {},
            modifier = Modifier.fillMaxWidth().height(260.dp),
            route = false,
            description = spoken.joinToString(", "),
            tag = "stay-map",
        )
    }
}

/** A place to stay's pin: a bed on a rounded square, so its shape tells it from a plan's disc. */
@Composable
internal fun StayMapBed(accent: Color) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier.size(32.dp).background(accent, shape).border(2.dp, Color.White, shape),
        contentAlignment = Alignment.Center,
    ) { Symbol("bed.double.fill", 14f, Contrast.textOn(accent), scales = false) }
}
