package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.mwbm.clearlist.core.designsystem.component.Prompt
import com.mwbm.clearlist.core.designsystem.component.PromptButton
import com.mwbm.clearlist.core.designsystem.component.PromptMessage
import com.mwbm.clearlist.core.featureslogic.TripCalendar
import com.mwbm.clearlist.feature.analytics.shareIntent

/**
 * Runs a calendar export whenever [scope] is set, then calls [onDone] (iOS `tripCalendarExport`, ServicesTripCalendarExport.swift:
 * 94-133): the system share sheet for the file, or the "Nothing to Export" alert (`ics-nothing`, no file) or the "Couldn't Export"
 * alert (`ics-failed`). No network. [onDone] comes after the share sheet or the alert is up, so the effect that runs the export is
 * not cancelled by the request being cleared.
 */
@Composable
internal fun TripCalendarExporter(
    scope: TripCalendar.Scope?,
    onDone: () -> Unit,
    actions: TripActions,
) {
    val context = LocalContext.current
    val export by rememberUpdatedState(actions.exportCalendar)
    val done by rememberUpdatedState(onDone)
    var alert by remember { mutableStateOf<TripCalendarShare.Outcome?>(null) }
    LaunchedEffect(scope) {
        val requested = scope ?: return@LaunchedEffect
        when (val outcome = export(requested)) {
            is TripCalendarShare.Outcome.File -> context.startActivity(shareIntent(outcome.file))
            else -> alert = outcome
        }
        done()
    }
    val close = { alert = null }
    when (alert) {
        TripCalendarShare.Outcome.Nothing ->
            Prompt(
                stringResource(R.string.trip_export_nothing_title),
                onDismiss = close,
                buttons = { PromptButton(stringResource(R.string.trip_ok), close, bold = true) },
            ) { Box(Modifier.testTag("ics-nothing")) { PromptMessage(stringResource(R.string.trip_export_nothing_message)) } }
        TripCalendarShare.Outcome.Failed ->
            Prompt(
                stringResource(R.string.trip_export_failed_title),
                onDismiss = close,
                buttons = { PromptButton(stringResource(R.string.trip_ok), close, bold = true) },
            ) { Box(Modifier.testTag("ics-failed")) { PromptMessage(stringResource(R.string.trip_export_failed_message)) } }
        else -> Unit
    }
}
