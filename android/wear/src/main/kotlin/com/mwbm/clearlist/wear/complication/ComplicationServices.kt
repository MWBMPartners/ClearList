package com.mwbm.clearlist.wear.complication

import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import com.mwbm.clearlist.core.wear.WatchState
import com.mwbm.clearlist.wear.watchGraph

/** The state a complication draws: the session, started if nothing has yet. */
private suspend fun android.content.Context.watchState(): WatchState {
    watchGraph.started()
    return watchGraph.session.state.value
}

/** The list's progress ring: `RANGED_VALUE` and `SHORT_TEXT` (docs/widgets/DESIGN.md §9.3). */
class ListRingComplicationService : SuspendingComplicationDataSourceService() {
    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? =
        WatchComplications.listRing(this, watchState(), request.complicationType)

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        WatchComplications.preview(this, type, WatchComplications.Kind.RING)
}

/** The first three items still to get: `LONG_TEXT`. */
class NextItemsComplicationService : SuspendingComplicationDataSourceService() {
    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? =
        WatchComplications.nextItems(this, watchState(), request.complicationType)

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        WatchComplications.preview(this, type, WatchComplications.Kind.ITEMS)
}

/** When to leave for the next plan: `LONG_TEXT` and `SHORT_TEXT`. */
class NextStopComplicationService : SuspendingComplicationDataSourceService() {
    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? =
        WatchComplications.nextStop(this, watchState(), request.complicationType)

    override fun getPreviewData(type: ComplicationType): ComplicationData? = null
}

/** The left count with the list's emoji: `SHORT_TEXT`, for corner slots. */
class CountComplicationService : SuspendingComplicationDataSourceService() {
    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? =
        WatchComplications.count(this, watchState(), request.complicationType)

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        WatchComplications.preview(this, type, WatchComplications.Kind.COUNT)
}
