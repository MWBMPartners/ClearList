package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.TripLayout
import java.time.Instant
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Ports of iOS `ViewsRuntimeTests` (the B6 views-runtime pins, IOS-E03, E04): the order of the sorts that stopped building id
 * strings, each checked against the same sort written plainly (sort key, then the id's upper-case string, as iOS's
 * `uuidString`), ties included, and the values Home's archive and list detail's filter work out.
 */
class ViewsRuntimePortTest {
    /**
     * Ids whose strings first differ at a digit against a letter, at the start, at the end and beside a dash (written in either
     * case), then some at random: every comparison a sort's tie-break meets.
     */
    private val crafted: List<UUID> =
        listOf(
            "00000000-0000-4000-8000-00000000000A",
            "00000000-0000-4000-8000-000000000009",
            "00000000-0000-4000-8000-00000000000b",
            "A0000000-0000-4000-8000-000000000000",
            "90000000-0000-4000-8000-000000000000",
            "b0000000-0000-4000-8000-000000000000",
            "0000000a-0000-4000-8000-000000000000",
            "00000009-0000-4000-8000-000000000000",
            "00000000-a000-4000-8000-000000000000",
            "00000000-9000-4000-8000-000000000000",
            "00000000-0000-4000-F000-000000000000",
            "00000000-0000-4000-8000-F00000000000",
            "00000000-0000-4000-8000-100000000000",
            "FFFFFFFF-FFFF-4FFF-BFFF-FFFFFFFFFFFF",
            "ffffffff-ffff-4fff-bfff-fffffffffffe",
            "00000000-0000-0000-0000-000000000000",
        ).map(UUID::fromString) + List(24) { UUID.randomUUID() }

    private fun UUID.iosString(): String = toString().uppercase()

    /** `orderedItems`: sort order, then the id. */
    @Test
    fun itemsKeepTheirOrderOnTies() {
        val items = crafted.mapIndexed { index, id -> ListItem(id = id, name = "Item $index", sortOrder = index % 3) }
        val before = items.sortedWith(compareBy({ it.sortOrder }, { it.id.iosString() }))
        assertEquals(before.map { it.id }, ListDetail.orderedItems(items).map { it.id })
        assertEquals(3, before.map { it.sortOrder }.toSet().size)
        assertNotEquals(items.map { it.id }, before.map { it.id })
    }

    /** `inHomeOrder`: pinned first, then the most recently updated, then the id. */
    @Test
    fun homeListsKeepTheirOrderOnTies() {
        val early = Instant.ofEpochSecond(1_700_000_000)
        val late = early.plusSeconds(60)
        val lists =
            crafted.mapIndexed { index, id ->
                ClearList(id = id, name = "List $index", isPinned = index % 4 == 0, updatedAt = if (index % 3 == 0) early else late)
            }
        val before =
            lists.sortedWith(
                compareBy<ClearList> { if (it.isPinned) 0 else 1 }.thenByDescending { it.updatedAt }.thenBy { it.id.iosString() },
            )
        assertEquals(before.map { it.id }, ListDetail.inHomeOrder(lists).map { it.id })
        assertEquals(before.map { it.id }, ListDetail.inHomeOrder(lists.reversed()).map { it.id }, "Whatever order it comes in")
        assertNotEquals(lists.map { it.id }, before.map { it.id })
    }

    /** Home's archive: the archived top-level lists and every orphan, newest first, those not shown left out. */
    @Test
    fun homeArchiveListsWhatItListedAndTheListsAreWhatTheyWere() {
        val old = Instant.ofEpochSecond(1_700_000_000)
        val trip = ClearList(name = "Trip", layout = TripLayout.ITINERARY, isArchived = true, updatedAt = old.plusSeconds(10))
        val stop = ClearList(name = "Stop", layout = TripLayout.ITINERARY, isArchived = true, parentListId = trip.id, rootListId = trip.id)
        val orphan =
            ClearList(
                name = "Orphan",
                layout = TripLayout.ITINERARY,
                isArchived = true,
                parentListId = UUID.randomUUID(),
                rootListId = UUID.randomUUID(),
                updatedAt = old.plusSeconds(20),
            )
        val plain = ClearList(name = "Plain", isArchived = true, updatedAt = old)
        val hidden = ClearList(name = "Hidden", isArchived = true, updatedAt = old.plusSeconds(1_000))
        val everyList = listOf(trip, stop, orphan, plain, hidden)

        val shown = ArchiveContent.of(everyList, emptyMap(), ClearList.GUEST_SCOPE, hidden = setOf(hidden.id), allLists = everyList)
        val before =
            TripTree
                .archiveShown(everyList.filter { it.id != hidden.id }, everyList)
                .filter { it.id != hidden.id }
                .sortedByDescending { it.updatedAt }
        assertEquals(before.map { it.name }, shown.entries.map { it.list.name })
        assertEquals(listOf("Orphan", "Trip", "Plain"), before.map { it.name })
    }

    /** List detail's filter: the one chosen, unless the person it names has nothing now. */
    @Test
    fun theActiveFilterIsTheChosenOneUnlessItsPersonHasNothing() {
        val given = ListItem(name = "Milk", assignedTo = "Sam", assignedToUserId = "sam-id")
        val loose = ListItem(name = "Eggs")
        val items = listOf(given, loose)
        val sam = checkNotNull(given.assigneeKey)
        assertEquals(PersonFilter.Everyone, PersonFilter.active(PersonFilter.Everyone, items))
        assertEquals(PersonFilter.Nobody, PersonFilter.active(PersonFilter.Nobody, items))
        assertEquals(PersonFilter.Nobody, PersonFilter.active(PersonFilter.Nobody, emptyList()))
        assertEquals(PersonFilter.Person(sam), PersonFilter.active(PersonFilter.Person(sam), items))
        assertEquals(
            PersonFilter.Everyone,
            PersonFilter.active(PersonFilter.Person("someone-else"), items),
            "Nobody has anything of theirs",
        )
        assertEquals(PersonFilter.Everyone, PersonFilter.active(PersonFilter.Person(sam), listOf(loose)))
        assertEquals(PersonFilter.Everyone, PersonFilter.active(PersonFilter.Person(sam), emptyList()))
        // What it keeps, through the filter.
        assertEquals(listOf("Milk"), items.filter(PersonFilter.active(PersonFilter.Person(sam), items)::includes).map { it.name })
        assertEquals(listOf("Eggs"), items.filter(PersonFilter.active(PersonFilter.Nobody, items)::includes).map { it.name })
    }
}
