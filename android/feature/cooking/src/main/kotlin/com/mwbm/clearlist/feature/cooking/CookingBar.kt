package com.mwbm.clearlist.feature.cooking

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.PageChevron
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.pageInset
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.CookPlan
import com.mwbm.clearlist.core.featureslogic.CookingTimes
import kotlinx.coroutines.delay

/**
 * The way back (iOS `CookingBar`), shown above the tabs while something is cooking, with the running timer that ends
 * first; nothing otherwise.
 */
@Composable
public fun CookingBar(
    viewModel: CookingBarViewModel,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val snapshot by viewModel.cooking.collectAsStateWithLifecycle()
    val state = snapshot.state ?: return
    val plan = remember(state.payload, state.cooks) { state.plan }
    var now by remember(state.anchor) { mutableLongStateOf(viewModel.now) }
    val steps = state.live(plan, maxOf(now, viewModel.now)).steps
    val running = steps.filter { it.status == CookPlan.Status.RUNNING && state.isTimed(it.id) }
    LaunchedEffect(state.anchor, running.any { !it.overdue }) {
        while (running.any { !it.overdue }) {
            delay(TICK_MILLIS)
            now = viewModel.now
        }
    }
    CookingBarRow(
        state.payload.dishes.map { it.title },
        running.minOfOrNull { if (it.overdue) 0 else it.remaining ?: 0 },
        onOpen,
        modifier,
    )
}

private const val TICK_MILLIS = 1_000L

/** [left]: the seconds on the running timer that ends first; 0 when it is up, null with none. */
@Composable
internal fun CookingBarRow(
    titles: List<String>,
    left: Long?,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val back = stringResource(R.string.cooking_back)
    val density = LocalDensity.current
    // A bar, not the page: its words stop growing where the tab labels would crowd the screen out.
    CompositionLocalProvider(LocalDensity provides Density(density.density, minOf(density.fontScale, 1.5f))) {
        Column(modifier.fillMaxWidth().background(colors.surface)) {
            Row(
                Modifier
                    .testTag("cooking-bar")
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClick = onOpen)
                    .clearAndSetSemantics {
                        contentDescription = back
                        role = Role.Button
                        onClick {
                            onOpen()
                            true
                        }
                    }.heightIn(min = 48.dp)
                    .padding(horizontal = tokens.pageInset),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Symbol("frying.pan", 15f, colors.accent)
                BasicText(
                    stringResource(R.string.cooking_bar, titles.joinToString(", ")),
                    Modifier.weight(1f),
                    style = appText(15f, colors.text, FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (left != null) {
                    BasicText(
                        if (left > 0) CookingTimes.clock(left) else stringResource(R.string.cooking_times_up),
                        style =
                            AppFont.appNumber(15f, FontWeight.SemiBold).copy(
                                color = if (left > 0) colors.text else WarningText.color(),
                            ),
                        maxLines = 1,
                    )
                }
                PageChevron()
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(colors.rule))
        }
    }
}
