package com.mwbm.clearlist.wear.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import com.mwbm.clearlist.core.wear.CookingGlance
import com.mwbm.clearlist.wear.R
import kotlinx.coroutines.delay
import java.time.Instant

/**
 * The cooking step in hand on the phone and its timer (ClearList V2 G9; iOS `WatchHomeView.cookingRow`). Only read here:
 * it is tapped on the phone. Gone once the session is over by itself. Words are OWNER REVIEW.
 */
@Composable
fun WatchCookingRow(
    cooking: CookingGlance,
    modifier: Modifier = Modifier,
    transformation: SurfaceTransformation? = null,
    clock: () -> Instant = Instant::now,
) {
    val now by produceState(clock(), cooking) {
        value = clock()
        while (cooking.status == CookingGlance.Status.RUNNING && value < cooking.expiresAt) {
            delay(SECOND)
            value = clock()
        }
    }
    if (now >= cooking.expiresAt) return
    val look = LocalWatchLook.current
    val colors = look.buttonColors()
    FilledTonalButton(
        onClick = {},
        enabled = false,
        modifier = with(look) { modifier.fillMaxWidth().ruled() },
        transformation = transformation,
        shape = look.shape(),
        // View only, not out of use: the step is read at a glance, so it isn't dimmed.
        colors = colors.copy(disabledSecondaryContentColor = colors.secondaryContentColor),
        label = { Text(stringResource(R.string.watch_cooking, cooking.number, cooking.total), maxLines = 2) },
        secondaryLabel = {
            Column {
                Text(cooking.text, style = MaterialTheme.typography.bodyMedium)
                val seconds =
                    when {
                        cooking.status == CookingGlance.Status.PAUSED -> cooking.remaining
                        cooking.status != CookingGlance.Status.RUNNING || cooking.isTimeUp(now) -> null
                        // Rounded up, so it reaches 0:00 as the time is up.
                        else -> cooking.endsAt?.let { (it.toEpochMilli() - now.toEpochMilli() + SECOND - 1) / SECOND }
                    }
                seconds?.let { Text(timerText(it), style = MaterialTheme.typography.numeralExtraSmall) }
                Text(
                    stringResource(
                        if (cooking.isTimeUp(now)) {
                            R.string.watch_cooking_time_up
                        } else {
                            when (cooking.status) {
                                CookingGlance.Status.WAITING -> R.string.watch_cooking_waiting
                                CookingGlance.Status.READY -> R.string.watch_cooking_ready
                                CookingGlance.Status.RUNNING -> R.string.watch_cooking_running
                                CookingGlance.Status.PAUSED -> R.string.watch_cooking_paused
                            }
                        },
                    ),
                )
            }
        },
    )
}

private const val SECOND = 1_000L

/** "4:05", "1:02:00". */
private fun timerText(seconds: Long): String {
    fun two(n: Long) = n.toString().padStart(2, '0')
    return if (seconds >=
        3600
    ) {
        "${seconds / 3600}:${two(seconds / 60 % 60)}:${two(seconds % 60)}"
    } else {
        "${seconds / 60}:${two(seconds % 60)}"
    }
}
