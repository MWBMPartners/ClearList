package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.featureslogic.LeaveNotices
import com.mwbm.clearlist.core.featureslogic.NowNextPlan
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TripDayLink
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.DeepLink
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.OutgoingShare
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * iOS `NowNextServiceTests.aReminderTapRoundTripsThroughTheRequestsUserInfo` (ClearlistTests/NowNextServiceTests.swift:757): a "Leave in 10
 * min" reminder carries the trip, stop and day, and its tap stores the same day to open and opens the trip's list. iOS carries them in the
 * notification request's user info; Android's reminder opens the link [TripDayLink.url] makes, which [AppLinkRouter] reads.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NowNextTapPortTest {
    private val settings = InMemoryAppSettings()

    @Test
    fun aReminderTapRoundTripsThroughTheRequestsUserInfo() =
        runTest {
            val plan =
                NowNextPlan(
                    id = "p1",
                    tripId = "11111111-2222-3333-4444-555555555555",
                    stopId = "66666666-7777-8888-9999-aaaaaaaaaaaa",
                    day = "2026-06-02",
                    name = "Museum",
                    start = 1_780_007_200,
                    zoneId = "Europe/London",
                    travelSeconds = 600,
                    travelMode = TravelMode.WALK,
                )
            val notice = LeaveNotices.plan(listOf(plan), now = 1_780_000_000, fired = emptyMap()).single()
            val link = TripDayLink.url(notice.plan.tripId, notice.plan.stopId, notice.plan.day)

            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
                    InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, "USER-A")),
                    backgroundScope,
                )
            val engine = SharedListSyncEngine(auth, FakeBackend(), InMemoryStore(), InMemoryPreferenceStore(), backgroundScope)
            val none =
                object : LinkedItemImports {
                    override suspend fun addItems(link: DeepLink.AddItems) = Unit

                    override suspend fun importRecipe(link: DeepLink.Recipe) = Unit
                }
            val router =
                AppLinkRouter(
                    settings,
                    OutgoingShare(),
                    InviteRedemption(auth, settings, engine, backgroundScope),
                    none,
                    shortcuts = { },
                )

            router.open(link)
            assertEquals(TripDayLink.Target(plan.stopId, plan.day), TripDayLink.parseStored(settings[AppSetting.OPEN_TRIP_DAY]))
            assertEquals(plan.tripId, settings[AppSetting.OPEN_LIST_ID], "The list opens through the open-list setting as before")
        }
}
