package com.mwbm.clearlist.wear.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.mwbm.clearlist.wear.R
import kotlin.math.PI

/**
 * Shown above a list's ticked items once every item is ticked (iOS `WatchCompletionView`): the list's emoji, 44 pt,
 * growing to 1.2 on iOS's spring (response 0.5, damping 0.6), "All Done!" and "{list} is complete".
 */
@Composable
fun WatchCompletionView(
    listName: String,
    emoji: String,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
) {
    val scale = remember { Animatable(if (animate) 1f else GROWN) }
    LaunchedEffect(Unit) {
        // PLAN §2.4: iOS's spring(response, damping) as stiffness (2π/response)².
        if (animate) scale.animateTo(GROWN, spring(dampingRatio = 0.6f, stiffness = ((2 * PI / 0.5) * (2 * PI / 0.5)).toFloat()))
    }
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(emoji, fontSize = 44.sp, modifier = Modifier.scale(scale.value))
        Text(stringResource(R.string.watch_all_done), style = MaterialTheme.typography.titleMedium)
        Text(
            stringResource(R.string.watch_is_complete, listName),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

private const val GROWN = 1.2f
