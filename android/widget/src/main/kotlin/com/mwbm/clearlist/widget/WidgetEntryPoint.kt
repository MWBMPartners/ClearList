package com.mwbm.clearlist.widget

import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.CompanionReviews
import com.mwbm.clearlist.core.data.CompanionToggles
import com.mwbm.clearlist.core.data.NowNextFeed
import com.mwbm.clearlist.core.data.ShoppingActivityService
import com.mwbm.clearlist.core.data.WidgetLists
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.time.Clock

/**
 * What the widget's Glance code, its row taps and its workers take from the app's graph: Android creates them, not
 * Hilt, so they ask for these through the application.
 */
@EntryPoint
@InstallIn(SingletonComponent::class)
public interface WidgetEntryPoint {
    public fun widgetLists(): WidgetLists

    public fun companionToggles(): CompanionToggles

    public fun clock(): Clock

    /** The app's settings: the style widgets follow (`APP_STYLE`, DESIGN W2). */
    public fun appSettings(): AppSettings

    /** What the Now and Next widget shows (M9a T6). */
    public fun nowNextFeed(): NowNextFeed

    /** The Chores widget's failure lines (W18). */
    public fun widgetNotices(): WidgetNotices

    /** The app's half of an approval (W17 to W19). */
    public fun companionReviews(): CompanionReviews

    /** The ongoing shopping notice, which a new app style draws again (DESIGN §6.6). */
    public fun shoppingActivities(): ShoppingActivityService
}
