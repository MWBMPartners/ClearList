package com.mwbm.clearlist.feature.analytics

import com.mwbm.clearlist.core.featureslogic.AnalyticsCalendar
import com.mwbm.clearlist.core.featureslogic.AnalyticsInputs
import com.mwbm.clearlist.core.featureslogic.AnalyticsSection
import com.mwbm.clearlist.core.featureslogic.BasketDetail
import com.mwbm.clearlist.core.featureslogic.BasketGallery
import com.mwbm.clearlist.core.featureslogic.BasketTracker
import com.mwbm.clearlist.core.featureslogic.BasketTrackerList
import com.mwbm.clearlist.core.featureslogic.CreateBasketForm
import com.mwbm.clearlist.core.featureslogic.TimePeriod
import com.mwbm.clearlist.core.featureslogic.TrackedBasket
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId

/**
 * The Basket Tracker's screens over tools/ios_gallery_basket.patch's receipts and baskets ([BasketGallery]), as the
 * iOS references in docs/ios-reference/analytics/basket-* were captured with it at 21:13-21:41 London time (GMT) on
 * 29 October 2026.
 */
internal object BasketSamples {
    val now: Instant = Instant.parse("2026-10-29T21:20:00Z")
    private val calendar = AnalyticsCalendar(ZoneId.of("Europe/London"), DayOfWeek.MONDAY)

    fun tracker(baskets: List<TrackedBasket> = BasketGallery.baskets): BasketTrackerState =
        BasketTrackerState(loaded = true, cards = BasketTrackerList.cards(baskets, BasketGallery.receipts))

    private val names = BasketTracker.receiptItemNames(BasketGallery.receipts)

    fun create(form: CreateBasketForm = CreateBasketForm()): CreateBasketState = CreateBasketState(form, form.matches(names))

    fun detail(
        basket: TrackedBasket = BasketGallery.weeklyEssentials,
        period: TimePeriod = TimePeriod.DEFAULT,
    ): BasketDetailState =
        BasketDetailState(
            loaded = true,
            basket = basket,
            period = period,
            figures = BasketDetail.figures(basket, BasketGallery.receipts, period, now, calendar),
        )

    /** Analytics' Overview over the gallery's receipts, with its two baskets' card. */
    fun overview(): AnalyticsState =
        AnalyticsSamples.state(
            AnalyticsSection.OVERVIEW,
            inputs = AnalyticsInputs(receipts = BasketGallery.receipts, trackedBaskets = BasketGallery.baskets.size),
            at = now,
        )
}
