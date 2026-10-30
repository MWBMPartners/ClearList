package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.model.StoreLocation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.util.UUID

/** Settings ▸ Store Locations' stores on Room ([RoomStoreLocationStore]): iOS's order, and changes to stores gone meanwhile. */
@RunWith(AndroidJUnit4::class)
class RoomStoreLocationStoreTest : DatabaseTest() {
    private val now = Instant.parse("2026-10-30T12:00:00Z")
    private val store get() = RoomStoreLocationStore(db)

    private fun location(
        name: String,
        visited: Instant? = null,
        created: Instant = now,
    ) = StoreLocation(
        id = UUID.nameUUIDFromBytes(name.toByteArray()),
        name = name,
        latitude = 51.5,
        longitude = -0.12,
        createdAt = created,
        lastVisitedAt = visited,
    )

    @Test
    fun `stores come most recently visited first, never-visited last and newest saved first`() =
        runTest {
            store.add(location("Corner Shop", created = now.minusSeconds(86_400)))
            store.add(location("Tesco Extra", visited = now.minusSeconds(9_000)))
            store.add(location("Aldi", created = now))
            store.add(location("Sainsbury's Local", visited = now.minusSeconds(273_600)))

            val order = listOf("Tesco Extra", "Sainsbury's Local", "Aldi", "Corner Shop")
            assertEquals(order, store.all().map { it.name })
            store.stores().test { assertEquals(order, awaitItem().map { it.name }) }
        }

    @Test
    fun `a visit, a link and deletions change only the stores still saved`() =
        runTest {
            val tesco = location("Tesco Extra")
            val aldi = location("Aldi")
            store.add(tesco)
            store.add(aldi)
            val list = UUID.randomUUID()
            val gone = UUID.randomUUID()

            store.markVisited(tesco.id, now)
            store.setLinkedList(tesco.id, list)
            store.markVisited(gone, now)
            store.setLinkedList(gone, list)

            assertEquals(now, store.store(tesco.id)?.lastVisitedAt)
            assertEquals(list, store.store(tesco.id)?.linkedListId)
            assertNull(store.store(gone))
            store.setLinkedList(tesco.id, null)
            assertNull(store.store(tesco.id)?.linkedListId)

            store.delete(listOf(aldi.id, gone))
            store.delete(emptyList())
            assertEquals(listOf("Tesco Extra"), store.all().map { it.name })
        }
}
