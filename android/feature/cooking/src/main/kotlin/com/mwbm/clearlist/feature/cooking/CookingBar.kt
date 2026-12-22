package com.mwbm.clearlist.feature.cooking

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText

/** The way back (iOS `CookingBar`), shown above the tabs while something is cooking; nothing otherwise. */
@Composable
public fun CookingBar(
    viewModel: CookingBarViewModel,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val titles by viewModel.titles.collectAsStateWithLifecycle()
    titles?.let { CookingBarRow(it, onOpen, modifier) }
}

@Composable
internal fun CookingBarRow(
    titles: List<String>,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    val back = stringResource(R.string.cooking_back)
    val density = LocalDensity.current
    // A bar, not the page: its words stop growing where the tab labels would crowd the screen out.
    CompositionLocalProvider(LocalDensity provides Density(density.density, minOf(density.fontScale, 1.5f))) {
        Row(
            modifier
                .testTag("cooking-bar")
                .fillMaxWidth()
                .background(colors.surface)
                .clickable(role = Role.Button, onClick = onOpen)
                .clearAndSetSemantics {
                    contentDescription = back
                    role = Role.Button
                    onClick {
                        onOpen()
                        true
                    }
                }.heightIn(min = 48.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Symbol("frying.pan", 15f, colors.accent, Modifier.padding(end = 8.dp))
            BasicText(
                stringResource(R.string.cooking_bar, titles.joinToString(", ")),
                Modifier.weight(1f),
                style = appText(15f, colors.accent, FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Symbol("chevron.forward", 13f, colors.accent)
        }
    }
}
