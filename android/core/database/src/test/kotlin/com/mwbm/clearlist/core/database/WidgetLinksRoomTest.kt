package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.DirectionsTarget
import com.mwbm.clearlist.core.data.StoreWidgetLinks
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** `clearlist://group` and `clearlist://directions` over the real store (docs/widgets/DESIGN.md W21; iOS DirectionsLinkTests). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class WidgetLinksRoomTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val place = Place(name = "Torre de Belém", latitude = 38.6916, longitude = -9.2160)

    @After
    fun close() {
        opened.forEach { it.close() }
    }

    private class World(
        val links: StoreWidgetLinks,
        val shown: MutableList<Place>,
    )

    private suspend fun TestScope.world(seed: suspend RoomListStore.() -> Unit): World {
        val db = inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler)).also { opened += it }
        val store = RoomListStore(db)
        store.seed()
        val auth =
            AuthClient(
                SupabaseConfig("https://example.invalid", "anon"),
                HttpTransport { _, _ -> HttpResponse(500, "") },
                InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, ACCOUNT_A.uppercase())),
                backgroundScope,
            )
        val shown = mutableListOf<Place>()
        return World(StoreWidgetLinks(store, auth) { shown += it }, shown)
    }

    private fun trip(archived: Boolean = false) =
        ClearList(id = id(1), name = "Lisbon", layout = TripLayout.ITINERARY, isArchived = archived, createdAt = T0, updatedAt = T0)

    private fun stop(root: ClearList) =
        ClearList(
            id = id(2),
            name = "Day trip",
            layout = TripLayout.ITINERARY,
            parentListId = root.id,
            rootListId = root.id,
            createdAt = T0,
            updatedAt = T0,
        )

    private fun plan(
        n: Int,
        withPlace: Boolean,
    ) = ListItem(id = id(n), name = "Tower", dayDate = "2026-12-19", place = if (withPlace) place else null, createdAt = T0)

    @Test
    fun `a plan with a place goes to the maps app`() =
        runTest {
            val root = trip()
            val w =
                world {
                    insertList(root, emptyList())
                    insertList(stop(root), listOf(plan(30, true)))
                }
            val target = w.links.directions(id(1), id(30))
            assertEquals(DirectionsTarget.Maps(place), target)
        }

    @Test
    fun `a plan without a place opens the trip's day`() =
        runTest {
            val root = trip()
            val w =
                world {
                    insertList(root, emptyList())
                    insertList(stop(root), listOf(plan(30, false)))
                }
            assertEquals(DirectionsTarget.Day(id(1).toString(), id(2).toString(), "2026-12-19"), w.links.directions(id(1), id(30)))
        }

    @Test
    fun `an unknown plan opens the trip, an unknown or archived trip opens Home`() =
        runTest {
            val root = trip()
            val w =
                world {
                    insertList(root, emptyList())
                    insertList(stop(root), listOf(plan(30, true)))
                }
            assertEquals(DirectionsTarget.Day(id(1).toString(), id(1).toString(), null), w.links.directions(id(1), id(99)))
            assertEquals(DirectionsTarget.None, w.links.directions(id(98), id(30)))
            val archived = trip(archived = true)
            val gone =
                world {
                    insertList(archived, emptyList())
                    insertList(stop(archived), listOf(plan(30, true)))
                }
            assertEquals(DirectionsTarget.None, gone.links.directions(id(1), id(30)))
        }

    @Test
    fun `a plan of another trip does not leak its place`() =
        runTest {
            val root = trip()
            val other = ClearList(id = id(5), name = "Other", layout = TripLayout.ITINERARY, createdAt = T0, updatedAt = T0)
            val otherStop = stop(other).copy(id = id(6))
            val w =
                world {
                    insertList(root, emptyList())
                    insertList(other, emptyList())
                    insertList(otherStop, listOf(plan(40, true)))
                }
            assertEquals(DirectionsTarget.Day(id(1).toString(), id(1).toString(), null), w.links.directions(id(1), id(40)))
        }

    @Test
    fun `only a live group the account can read opens`() =
        runTest {
            val group = ClearList(id = id(7), name = "Holiday", layout = GroupLayout.GROUP, createdAt = T0, updatedAt = T0)
            val archived = group.copy(id = id(8), isArchived = true)
            val plain = ClearList(id = id(9), name = "Plain", createdAt = T0, updatedAt = T0)
            val w =
                world {
                    insertList(group, emptyList())
                    insertList(archived, emptyList())
                    insertList(plain, emptyList())
                }
            assertTrue(w.links.isVisibleGroup(id(7)))
            assertFalse(w.links.isVisibleGroup(id(8)))
            assertFalse("a list isn't a group", w.links.isVisibleGroup(id(9)))
            assertFalse(w.links.isVisibleGroup(id(77)))
            w.links.openDirections(place)
            assertEquals(listOf(place), w.shown)
        }
}
