package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [TripRepository.deleteTrip] (iOS `ListDeletion.delete`, ViewsHomeView.swift:1517-1524): no other test calls it directly,
 * though Home's Undo window ends in it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TripDeletionTest {
    private val store = InMemoryStore()
    private val backend = FakeBackend()
    private val me = "user-a"

    private fun TestScope.signedIn(account: String?): AuthClient =
        AuthClient(
            SupabaseConfig("https://example.invalid", "anon"),
            HttpTransport { _, _ -> throw IllegalStateException("no network in this test") },
            InMemorySessionStore(account?.let { SupabaseSession("jwt", "r", 4_102_444_800, it.uppercase()) }),
            backgroundScope,
        )

    private suspend fun TestScope.repository(account: String? = null): TripRepository {
        val auth = signedIn(account)
        val engine = SharedListSyncEngine(auth, backend, store, InMemoryPreferenceStore(), backgroundScope)
        if (account != null) {
            backend.offline = true
            engine.configure()
            runCurrent()
            backend.offline = false
            backend.calls.clear()
        }
        return TripRepository(store, engine, auth)
    }

    @Test
    fun `a personal trip is deleted with its stops and plans, a permanent one never`() =
        runTest {
            val trips = repository()
            val root = tripList()
            val rome = stopList("Rome", root, order = 0)
            val sub = stopList("Trastevere", rome, order = 0)
            val florence = stopList("Florence", root, order = 1)
            val other = tripList("Spain")
            val otherStop = stopList("Madrid", other, order = 0)
            val keep = ListItem(name = "Tickets", sortOrder = 0)
            store.put(root, ListItem(name = "Passports", sortOrder = 0))
            store.put(rome, ListItem(name = "Museum", sortOrder = 0), ListItem(name = "Lunch", sortOrder = 1))
            store.put(sub, ListItem(name = "Gelato", sortOrder = 0))
            store.put(florence)
            store.put(other)
            store.put(otherStop, keep)

            trips.deleteTrip(root)

            assertEquals(setOf(other.id, otherStop.id), store.lists.keys)
            assertEquals(listOf(keep.id), store.items.keys.toList())
            assertTrue(backend.calls.isEmpty())
        }

    @Test
    fun `a permanent trip is never deleted`() =
        runTest {
            val trips = repository()
            val root = tripList().copy(isPermanent = true)
            val stop = stopList("Rome", root, order = 0)
            store.put(root)
            store.put(stop, ListItem(name = "Museum", sortOrder = 0))

            trips.deleteTrip(root)

            assertEquals(setOf(root.id, stop.id), store.lists.keys)
            assertEquals(1, store.items.size)
        }

    @Test
    fun `a trip that is already gone is left alone`() =
        runTest {
            val trips = repository()
            val other = tripList("Spain")
            store.put(other)

            trips.deleteTrip(tripList())

            assertEquals(setOf(other.id), store.lists.keys)
        }

    @Test
    fun `a shared trip goes through the engine, which deletes it on the server and here`() =
        runTest {
            val trips = repository(me)
            val root = tripList(shared = true).copy(sharedAccountScope = me, shareRole = ShareRole.OWNER)
            val stop = stopList("Rome", root, order = 0)
            store.put(root, ListItem(name = "Passports", sortOrder = 0))
            store.put(stop, ListItem(name = "Museum", sortOrder = 0))

            trips.deleteTrip(root)

            assertTrue("softDeleteList" in backend.calls, backend.calls.toString())
            assertTrue(store.lists.isEmpty(), store.lists.values.map { it.name }.toString())
            assertTrue(store.items.isEmpty())
        }
}
