package com.mwbm.clearlist.feature.itemdetail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.NearbyPlace
import com.mwbm.clearlist.core.data.WhenWhere
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.designsystem.component.PromptTextField
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.CapturePlace
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.model.ListItem

@Composable
internal fun PlaceFindAction(
    accent: Color,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("place-find"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("mappin.and.ellipse", 17f, accent)
        BasicText(stringResource(R.string.place_find), style = appText(15f, accent))
    }
}

/**
 * Places near where the photo was taken whose name fits, for the person to choose. Searched only when they open this: the
 * name shown and the area around the photo's position go to the phone's map service.
 */
@Composable
internal fun PlaceFindPrompt(
    page: ItemWhenWherePage,
    item: ListItem,
    facts: ItemFacts,
    shared: Boolean,
    onDismiss: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    var name by remember { mutableStateOf(CapturePlace.searchName(facts, item.name).orEmpty()) }
    var asked by remember { mutableStateOf(name) }
    var options by remember { mutableStateOf<List<WhenWhere.Option>?>(null) }
    var chosen by remember { mutableStateOf<NearbyPlace?>(null) }
    LaunchedEffect(asked) {
        options = null
        options = page.whenWhere.find(item.id, facts, asked)
    }

    fun add(place: NearbyPlace) {
        page.setFacts { CapturePlace.choosing(place.name, place.address, place.lat, place.lon, null, it) }
        onDismiss()
    }
    chosen?.let { place ->
        // A shared list's place is left out unless the person says so again.
        Prompt(
            title = stringResource(R.string.place_share_question),
            onDismiss = { chosen = null },
            buttons = {
                PromptButton(stringResource(R.string.details_cancel), { chosen = null })
                PromptButton(stringResource(R.string.place_share), { add(place) })
            },
        ) { PromptMessage(place.name) }
        return
    }
    Prompt(
        title = stringResource(R.string.place_title),
        onDismiss = onDismiss,
        buttons = {
            PromptButton(stringResource(R.string.details_cancel), onDismiss)
            PromptButton(stringResource(R.string.place_search), { asked = name })
        },
    ) {
        PromptMessage(stringResource(R.string.place_near, asked))
        Column(Modifier.fillMaxWidth()) {
            val found = options
            if (found != null && found.isEmpty()) PromptMessage(stringResource(R.string.place_none))
            found?.forEachIndexed { index, option ->
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button) { if (shared) chosen = option.place else add(option.place) }
                        .testTag("place-option-$index")
                        .semantics(mergeDescendants = true) {},
                    verticalArrangement = Arrangement.Center,
                ) {
                    BasicText(option.place.name, style = appText(16f, colors.text))
                    option.place.address?.let { BasicText(it, style = appText(13f, colors.textSecondary)) }
                    if (option.matched) BasicText(stringResource(R.string.place_matches), style = appText(13f, colors.textSecondary))
                }
            }
        }
        PromptTextField(name, { name = it }, stringResource(R.string.place_other))
        PromptMessage(stringResource(if (shared) R.string.place_everyone_sees else R.string.place_nothing_until))
    }
}
