package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Lists in the Archive and on Home when they sit in a group (docs/groups/DESIGN.md D16, §5.3): an archived group shows with its lists beneath
 * it, read as archived though only its root is, and they leave Home; an archived list of a group that isn't archived shows under the
 * group's heading.
 */
class ArchiveGroupsTest {
    private val scope = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"
    private val t0: Instant = Instant.parse("2026-12-18T09:00:00Z")

    private fun id(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

    private fun group(
        n: Int,
        name: String,
        archived: Boolean = false,
        at: Long = 0,
    ) = ClearList(id = id(n), name = name, layout = GroupLayout.GROUP, isArchived = archived, updatedAt = t0.plusSeconds(at))

    private fun list(
        n: Int,
        name: String,
        group: ClearList? = null,
        archived: Boolean = false,
        at: Long = 0,
    ) = ClearList(id = id(n), name = name, groupId = group?.id, isArchived = archived, updatedAt = t0.plusSeconds(at))

    private fun archive(all: List<ClearList>) =
        ArchiveContent.of(all.filter { it.isArchived }, emptyMap<ListKey, List<ListItem>>(), ClearList.GUEST_SCOPE, allLists = all)

    private fun names(rows: List<ArchiveRow>) =
        rows.map {
            when (it) {
                is ArchiveRow.Header -> "[" + it.group.name + "]"
                is ArchiveRow.Line -> (if (it.nested) "  " else "") + it.entry.list.name
            }
        }

    @Test
    fun `an archived group shows with its lists beneath it, read as archived`() {
        val holiday = group(1, "Holiday", archived = true, at = 100)
        val packing = list(2, "Packing", holiday)
        val food = list(3, "Food", holiday)
        val old = list(4, "Old", at = 50, archived = true)
        val content = archive(listOf(holiday, packing, food, old))
        assertEquals(listOf("Holiday", "  Packing", "  Food", "Old"), names(content.rows))
        assertEquals(listOf("Holiday", "Old"), content.entries.map { it.list.name }, "the count is the archived lists")
        val holidayEntry = content.entries.first()
        assertEquals(2, holidayEntry.memberCount)
        // The lists that aren't archived themselves are read through the group: restoring one restores the group.
        val read = assertNotNull(content.entry(packing.key))
        assertEquals(holiday, read.through)
        assertEquals(holiday, read.restores)
        assertEquals(packing, read.list)
    }

    @Test
    fun `an archived list of a group that isn't archived shows under the group's heading`() {
        val family = group(1, "Family")
        val tickets = list(2, "Tickets", family, archived = true, at = 20)
        val plain = list(3, "Plain", archived = true, at = 10)
        val content = archive(listOf(family, tickets, plain))
        assertEquals(listOf("[Family]", "  Tickets", "Plain"), names(content.rows))
        assertEquals(listOf("Tickets", "Plain"), content.entries.map { it.list.name })
        assertNull(content.entry(tickets.key)?.through)
        assertTrue(content.members.isEmpty())
    }

    @Test
    fun `a list whose group can't be read is an ordinary archived list`() {
        val orphan = list(2, "Tickets", group(9, "Unreadable"), archived = true)
        val content = archive(listOf(orphan))
        assertEquals(listOf("Tickets"), names(content.rows))
    }

    @Test
    fun `lists inside an archived group leave Home`() {
        val holiday = group(1, "Holiday", archived = true)
        val packing = list(2, "Packing", holiday)
        val plain = list(3, "Plain")
        val home =
            HomeContent.of(
                active = listOf(packing, plain),
                templates = emptyList(),
                archived = listOf(holiday),
                items = emptyMap(),
                scope = ClearList.GUEST_SCOPE,
                hidden = emptySet(),
                query = "",
                myUserId = null,
                myHouseholdName = null,
                locale = Locale.UK,
            )
        assertEquals(listOf("Plain"), home.lists.map { it.name })
        assertFalse(home.groups.any { it.group.id == holiday.id })
    }

    @Test
    fun `a group that isn't archived keeps its lists on Home`() {
        val family = group(1, "Family")
        val tickets = list(2, "Tickets", family)
        val home =
            HomeContent.of(
                listOf(family, tickets),
                emptyList(),
                emptyList(),
                emptyMap(),
                ClearList.GUEST_SCOPE,
                emptySet(),
                "",
                null,
                null,
                Locale.UK,
            )
        assertEquals(
            listOf(tickets.id),
            home.groups
                .single()
                .lists
                .map { it.id },
        )
    }
}
