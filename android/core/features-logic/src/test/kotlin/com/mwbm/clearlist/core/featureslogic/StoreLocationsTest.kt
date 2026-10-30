package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.StoreLocation
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Settings ▸ Store Locations' rows and names (iOS `StoreLocationsView`, ViewsStoreLocationsView.swift). */
class StoreLocationsTest {
    private val now = Instant.parse("2026-10-30T12:00:00Z")
    private val london = ZoneId.of("Europe/London")

    private fun list(
        name: String,
        type: ListType = ListType.GROCERY,
        minutesAgo: Long = 0,
        archived: Boolean = false,
        template: Boolean = false,
    ) = ClearList(
        id = UUID.nameUUIDFromBytes(name.toByteArray()),
        name = name,
        listType = type,
        isArchived = archived,
        isTemplate = template,
        updatedAt = now.minusSeconds(minutesAgo * 60),
    )

    private fun store(
        name: String,
        visited: Instant? = null,
        linked: UUID? = null,
        created: Instant = now,
    ) = StoreLocation(
        id = UUID.nameUUIDFromBytes(name.toByteArray()),
        name = name,
        latitude = 51.5,
        longitude = -0.12,
        linkedListId = linked,
        createdAt = created,
        lastVisitedAt = visited,
    )

    @Test
    fun `a store links to grocery lists not archived, templates too, newest updated first`() {
        val groceries = list("Groceries", minutesAgo = 51)
        val party = list("Party", minutesAgo = 5)
        val weekly = list("Weekly basics", minutesAgo = 600, template = true)
        val old = list("Old shop", archived = true)
        val todo = list("Things to do", type = ListType.TODO)
        assertEquals(listOf(party, groceries, weekly), StoreLocations.linkableLists(listOf(groceries, old, todo, weekly, party)))
    }

    @Test
    fun `each row offers none, the grocery lists, and unavailable for a link to any other`() {
        val groceries = list("Groceries")
        val gone = UUID.fromString("00000000-0000-0000-0000-00000000c0de")
        val rows =
            StoreLocations.rows(
                listOf(
                    store("Corner Shop", linked = gone),
                    store("Sainsbury's Local", visited = now.minusSeconds(3 * 86_400)),
                    store("Tesco Extra", visited = now.minusSeconds(9_000), linked = groceries.id),
                ),
                listOf(groceries),
            )

        assertEquals(listOf("Tesco Extra", "Sainsbury's Local", "Corner Shop"), rows.map { it.store.name })
        val linked = StoreLink.Linked(groceries.id, "Groceries")
        assertEquals(listOf(StoreLink.None, linked), rows[0].links)
        assertEquals(linked, rows[0].selected)
        assertEquals(StoreLink.None, rows[1].selected)
        assertEquals(listOf(StoreLink.None, linked, StoreLink.Unavailable(gone)), rows[2].links)
        assertEquals(StoreLink.Unavailable(gone), rows[2].selected)
        assertNull(StoreLink.None.listId)
    }

    @Test
    fun `stores never visited come last, newest saved first`() {
        val older = store("Aldi", created = now.minusSeconds(86_400))
        val newer = store("Lidl", created = now)
        val visited = store("Co-op", visited = now.minusSeconds(60), created = now.minusSeconds(864_000))
        assertEquals(listOf("Co-op", "Lidl", "Aldi"), StoreLocations.rows(listOf(older, visited, newer), emptyList()).map { it.store.name })
    }

    @Test
    fun `the add alert trims spaces and tabs, the save prompt line breaks too`() {
        assertEquals("Tesco Extra", StoreLocations.addedName(" \tTesco Extra "))
        assertNull(StoreLocations.addedName("  \t "))
        // iOS's Add Store trims `.whitespaces` only: a pasted line break stays.
        assertEquals("Tesco\n", StoreLocations.addedName("Tesco\n"))
        assertEquals("Tesco", StoreLocations.savedName("\n Tesco \u0085"))
        assertNull(StoreLocations.savedName("\n  "))
    }

    @Test
    fun `the last visit reads as iOS's relative text, without ago`() {
        assertEquals("2 hrs, 30 mins", StoreLocations.visitText(now.minusSeconds(2 * 3_600 + 30 * 60), now, london))
        assertEquals("3 days, 4 hrs", StoreLocations.visitText(now.minusSeconds(3 * 86_400 + 4 * 3_600), now, london))
        assertEquals("1 hr", StoreLocations.visitText(now.minusSeconds(3_600), now, london))
        assertEquals("45 secs", StoreLocations.visitText(now.minusSeconds(45), now, london))
        // 145 hours across the clocks going back (25 Oct 2026) are six calendar days, as Foundation counts them.
        assertEquals("6 days", StoreLocations.visitText(Instant.parse("2026-10-24T11:00:00Z"), now, london))
        // A visit stamped ahead of the clock (it was changed) reads as the same distance.
        assertEquals("5 mins", StoreLocations.visitText(now.plusSeconds(300), now, london))
    }
}
