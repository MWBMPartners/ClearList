package com.mwbm.clearlist.feature.itemdetail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.ListExtras
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.PillChip
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import kotlinx.coroutines.launch

/** Given by the sheet that has a view model. */
internal val LocalItemPlaces = staticCompositionLocalOf<ListExtras?> { null }

/** One thing in several lists (V2 A12): where else it shows, where its details are, and "Show in Another List". */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ItemPlacesSection(
    list: ClearList,
    item: ListItem,
    extras: ListExtras,
    readOnly: Boolean,
) {
    val colors = ClearlistTheme.colors
    val scope = rememberCoroutineScope()
    var places by remember(item.id) { mutableStateOf<ListExtras.Places?>(null) }
    var picking by remember(item.id) { mutableStateOf(false) }
    var made by remember(item.id) { mutableIntStateOf(0) }
    LaunchedEffect(item.id, made) { places = extras.places(list, item) }
    val found = places ?: return
    val canAdd = !readOnly && found.keptIn == null && found.others.isNotEmpty()
    if (found.keptIn == null && found.alsoIn.isEmpty() && !canAdd) return
    Column(Modifier.fillMaxWidth().styledCard().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        found.keptIn?.let { BasicText(stringResource(R.string.places_kept_in, it), style = appText(15f, colors.text)) }
        if (found.alsoIn.isNotEmpty()) {
            BasicText(stringResource(R.string.places_also_in, found.alsoIn.joinToString(", ")), style = appText(15f, colors.text))
        }
        if (canAdd) {
            PillChip(stringResource(R.string.places_show_in), { picking = !picking }, Modifier.heightIn(min = MinTouch))
        }
        if (picking && canAdd) {
            BasicText(stringResource(R.string.places_name_only), style = appText(13f, colors.textSecondary))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                found.others.forEach { target ->
                    val name = if (target.isSharedRemotely) stringResource(R.string.places_shared, target.name) else target.name
                    PillChip(name, {
                        picking = false
                        scope.launch {
                            extras.showIn(item, target)
                            made++
                        }
                    }, Modifier.heightIn(min = MinTouch))
                }
            }
        }
    }
}
