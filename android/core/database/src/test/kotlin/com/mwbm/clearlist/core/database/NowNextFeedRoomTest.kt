package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.data.NowNextData
import com.mwbm.clearlist.core.data.NowNextFeed
import com.mwbm.clearlist.core.data.TripTreeRows
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_B
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.ZoneId

/**
 * What Now and next reads from Room (holiday plan M9a §2.2, `ListStore.tripTrees`; iOS `NowNextCollectorTests`): the live trips the account
 * sees with their stops and plans, through [NowNextFeed.collect].
 */
@RunWith(AndroidJUnit4::class)
class NowNextFeedRoomTest : DatabaseTest() {
    private val store by lazy { RoomListStore(db) }
    private val london = ZoneId.of("Europe/London")
    private val day1 = "2026-06-02"
    private val day2 = "2026-06-03"

    private fun root(
        name: String,
        archived: Boolean = false,
        template: Boolean = false,
        shared: String? = null,
    ) = ClearList(
        name = name,
        layout = TripLayout.ITINERARY,
        eventDate = TripTime.noon(day1, london),
        eventEndDate = TripTime.noon(day2, london),
        isArchived = archived,
        isTemplate = template,
        isSharedRemotely = shared != null,
        sharedAccountScope = shared,
        shareRole = if (shared != null) ShareRole.OWNER else null,
        createdAt = T0,
        updatedAt = T0,
    )

    private fun stop(
        root: ClearList,
        name: String = "London",
    ) = ClearList(
        name = name,
        layout = TripLayout.ITINERARY,
        parentListId = root.id,
        rootListId = root.id,
        eventDate = root.eventDate,
        eventEndDate = root.eventEndDate,
        place = Place(name, null, 51.5, -0.12, null, "Europe/London"),
        isArchived = true,
        archiveReason = TripLayout.FILED_REASON,
        isSharedRemotely = root.isSharedRemotely,
        sharedAccountScope = root.sharedAccountScope,
        shareRole = root.shareRole,
        createdAt = T0,
        updatedAt = T0,
    )

    private fun plan(
        name: String,
        minute: Int?,
        day: String? = day1,
        order: Int = 0,
        at: Place? = null,
    ) = ListItem(
        name = name,
        category = AisleCategory.OTHER,
        sortOrder = order,
        dayDate = day,
        startAt = minute?.let { TripTime.instant(day ?: day1, it, london) },
        durationMinutes = 60,
        place = at,
        createdAt = T0,
    )

    private suspend fun collect(scope: String): NowNextData =
        NowNextFeed.collect(store.tripTrees(scope).first(), TravelMode.WALK, null, london) { null }

    @Test
    fun `collects plans of live trips only`() =
        runTest {
            val live = root("Live")
            store.insertList(live)
            val liveStop = stop(live)
            store.insertList(liveStop, listOf(plan("Museum", 600), plan("Idea", 660, day = null), plan("Untimed", null)))
            val archived = root("Archived", archived = true)
            store.insertList(archived)
            store.insertList(stop(archived, "Archived stop"), listOf(plan("Old plan", 600)))
            val template = root("Template", template = true)
            store.insertList(template)
            store.insertList(stop(template, "Template stop"), listOf(plan("Template plan", 600)))
            val plainList = ClearList(name = "Groceries", createdAt = T0, updatedAt = T0)
            store.insertList(plainList, listOf(plan("Milk", 600)))
            // Another account's shared trip, and this account's.
            val theirs = root("Theirs", shared = ACCOUNT_B)
            store.insertList(theirs)
            store.insertList(stop(theirs, "Their stop"), listOf(plan("Their plan", 600)))
            val ours = root("Ours", shared = ACCOUNT_A)
            store.insertList(ours)
            store.insertList(stop(ours, "Our stop"), listOf(plan("Our plan", 600)))

            val signedIn = collect(ACCOUNT_A)
            assertEquals(listOf("Museum", "Our plan"), signedIn.plans.map { it.name }.sorted())
            assertEquals(
                setOf("Live", "Ours"),
                signedIn.trips.values
                    .map { it.name }
                    .toSet(),
            )
            // A guest sees the personal trip only.
            assertEquals(listOf("Museum"), collect(ClearList.GUEST_SCOPE).plans.map { it.name })
        }

    @Test
    fun `travel leg is the previous place in day order`() =
        runTest {
            val live = root("Live")
            store.insertList(live)
            val museum = plan("Museum", 600, order = 1, at = Place("Museum", null, 51.5194, -0.127, null, "Europe/London"))
            val dinner = plan("Dinner", 1080, order = 0, at = Place("Padella", null, 51.5055, -0.091, null, "Europe/London"))
            store.insertList(stop(live), listOf(dinner, museum))
            val data = collect(ClearList.GUEST_SCOPE)
            val dinnerPlan = data.plans.first { it.name == "Dinner" }
            assertEquals("now-next|${museum.id.toString().lowercase()}|${dinnerPlan.id}", data.legs.getValue(dinnerPlan.id).slot)
            assertEquals(setOf(dinnerPlan.id), data.legs.keys)
        }

    @Test
    fun `the feed follows plan writes`() =
        runTest {
            val live = root("Live")
            store.insertList(live)
            val liveStop = stop(live)
            store.insertList(liveStop, listOf(plan("Museum", 600)))
            store.tripTrees(ClearList.GUEST_SCOPE).test {
                val first = awaitItem()
                assertEquals(
                    listOf(listOf(live.id, liveStop.id).toSet()),
                    first.map { rows: TripTreeRows ->
                        rows.lists.map { it.id }.toSet()
                    },
                )
                assertEquals(
                    listOf("Museum"),
                    first
                        .single()
                        .items
                        .getValue(liveStop.id)
                        .map { it.name },
                )
                store.insertList(liveStop, listOf(plan("Museum", 600), plan("Lunch", 780, order = 1)))
                var latest = awaitItem()
                while (latest
                        .single()
                        .items
                        .getValue(liveStop.id)
                        .size < 2
                ) {
                    latest = awaitItem()
                }
                assertTrue(
                    latest
                        .single()
                        .items
                        .getValue(liveStop.id)
                        .map { it.name }
                        .containsAll(listOf("Museum", "Lunch")),
                )
                cancelAndIgnoreRemainingEvents()
            }
        }
}
