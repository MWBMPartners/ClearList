package com.mwbm.clearlist.feature.itemdetail

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.mwbm.clearlist.core.data.WhenWhere
import com.mwbm.clearlist.core.featureslogic.CapturePlace
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem

/** What the item page offers about its dates and photo, with V2 on. */
internal class ItemWhenWherePage(
    val whenWhere: WhenWhere,
    /** Writes a change to the item's details; false when it couldn't. */
    val setFacts: ((ItemFacts) -> ItemFacts?) -> Boolean,
)

internal val LocalItemWhenWhere = compositionLocalOf<ItemWhenWherePage?> { null }

/** Under the details: finding the place of a photo. Nothing for an item with no photo place (iOS `ItemWhenWhere`). */
@Composable
internal fun ItemWhenWhereSection(
    page: ItemWhenWherePage,
    item: ListItem,
    list: ClearList?,
    rows: List<Pair<ListItem, ClearList>>,
    readOnly: Boolean,
    accent: Color,
) {
    val facts = remember(item.factsJson) { (ItemFacts.read(item.factsJson) as? ItemFacts.Reading.Facts)?.facts } ?: return
    var finding by rememberSaveable(item.id) { mutableStateOf(false) }
    ItemReminderRows(page.whenWhere, item, facts, list, rows, accent)
    if (!readOnly && CapturePlace.taken(facts) != null && !CapturePlace.isPlaced(facts)) {
        PlaceFindAction(accent) { finding = true }
    }
    if (finding) PlaceFindPrompt(page, item, facts, list?.isSharedRemotely == true) { finding = false }
}
