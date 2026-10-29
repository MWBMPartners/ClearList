package com.mwbm.clearlist.feature.shopping

import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveStart
import com.mwbm.clearlist.core.featureslogic.ShoppingLiveState

/**
 * A shopping screen's ongoing notification, driven as iOS's shopping views drive their Live Activity
 * (ViewsShoppingModeView.swift:208-251, 368-389; ViewsCombinedShoppingModeView.swift:88-121, 245-262): started once
 * shopping mode shows and the shop has been read, updated with every change to what it shows, ended at Done (the
 * last count stays a few seconds) and started again by Keep Shopping, and ended at once when shopping mode goes
 * without Done. A notification that couldn't start (the person hadn't allowed notifications yet; Android asks as
 * shopping mode shows) starts with the next change once it can.
 */
internal class TripActivity(
    private val activities: ShoppingActivityService,
    /** What the notice starts from; null until the shop has been read. */
    private val start: () -> ShoppingLiveStart?,
) {
    /** iOS `activityEnded`: Done ended it, or shopping mode isn't showing. */
    private var ended = true
    private var latest: ShoppingLiveState? = null

    /** Shopping mode showed (iOS `onAppear` → `startLiveActivity`). */
    fun shown() {
        ended = false
        changed(latest)
    }

    /** What the notice shows changed (iOS `updateLiveActivity`); null while it shows nothing (the summary is up). */
    fun changed(state: ShoppingLiveState?) {
        latest = state
        if (ended || state == null) return
        if (activities.isShopping) {
            activities.update(state)
            return
        }
        val begin = start() ?: return
        activities.start(begin, state)
    }

    /** Done Shopping (iOS `onDone`): [checked] of [total] stay on show for a few seconds. */
    fun done(
        checked: Int,
        total: Int,
    ) {
        activities.end(checked, total)
        ended = true
    }

    /** Keep Shopping (iOS `onKeepShopping` → `startLiveActivity`): it starts again with the shop. */
    fun keepShopping() {
        ended = false
        changed(latest)
    }

    /** Shopping mode went (iOS `onDisappear`): unless Done ended it, the notice goes at once. */
    fun hidden() {
        if (!ended) activities.endAll()
        ended = true
    }
}
