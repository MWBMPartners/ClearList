package com.mwbm.clearlist.feature.trip

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.featureslogic.TripPlanEdits
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.featureslogic.TripZoneBanner
import com.mwbm.clearlist.core.featureslogic.TripZoneText
import com.mwbm.clearlist.core.model.ClearList
import java.time.Instant

/**
 * The zone note's place for [node] (iOS `StopAgendaView.zoneBanner` and `DayPage.zoneBanner`, ViewsStopAgendaView.swift:201-206,
 * ViewsTripDayView.swift:216-221): the zone-less note when the node has no zone and a timed plan, else the note when its zone
 * differs from the phone's at the reference instant, else nothing. A timed plan is any plan with a start time, on any day,
 * crossed-out ones and Ideas with a remembered time included.
 */
internal fun TripState.zoneBanner(
    node: ClearList,
    now: Instant,
): TripZoneBanner? =
    TripZoneText.banner(
        stopZone = zone(node),
        hasZone = TripTree.hasZone(node, lists),
        timedPlanCount = TripPlanEdits.plans(items(node.id)).count { it.startAt != null },
        deviceZone = deviceZone,
        days = days(node),
        now = now,
        canEdit = access.canEdit,
    )

/**
 * One footnote line under the stop agenda's day strip and above the Day screen's "Now and next" (iOS `TripZoneNoteView`,
 * ViewsTripZoneNote.swift): "Tokyo time (GMT+9) · 8 h ahead of you" (`trip-zone-note`, read as "Times are Tokyo time, 8 hours ahead
 * of you"), or "Times follow this phone's time zone." (`trip-zone-none`) with an "Add a Place" button (`trip-zone-add-place`) for
 * someone who can edit.
 */
@Composable
internal fun TripZoneNote(
    banner: TripZoneBanner,
    onAddPlace: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    when (banner) {
        is TripZoneBanner.Note ->
            BasicText(
                banner.text,
                modifier
                    .fillMaxWidth()
                    // TalkBack reads the spoken form instead of the text (iOS `.accessibilityElement(children: .ignore)` and a label).
                    .semantics {
                        testTag = "trip-zone-note"
                        contentDescription = banner.spoken
                    },
                style = appText(13f, colors.textSecondary),
            )
        is TripZoneBanner.Zoneless ->
            Column(modifier.fillMaxWidth()) {
                BasicText(
                    stringResource(R.string.trip_zone_none),
                    Modifier.testTag("trip-zone-none"),
                    style = appText(13f, colors.textSecondary),
                )
                if (banner.canAddPlace) {
                    BasicText(
                        stringResource(R.string.trip_zone_add_place),
                        Modifier
                            .heightIn(min = 48.dp)
                            .clickable(role = Role.Button, onClick = onAddPlace)
                            .padding(vertical = 14.dp)
                            .testTag("trip-zone-add-place"),
                        style = appText(13f, colors.accent, FontWeight.Medium),
                    )
                }
            }
    }
}
