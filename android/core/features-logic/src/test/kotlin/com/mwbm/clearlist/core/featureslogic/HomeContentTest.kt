package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.GroupLayout
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListKey
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import java.time.Instant
import java.util.Locale
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * What the Lists screen shows (iOS `HomeView`), with ports of Cycle2HomeTests' search tests and Cycle3ListUXTests'
 * open-request test.
 */
class HomeContentTest {
    private val base: Instant = Instant.parse("2026-10-28T09:00:00Z")

    private fun content(
        active: List<ClearList>,
        templates: List<ClearList> = emptyList(),
        archived: List<ClearList> = emptyList(),
        items: Map<ListKey, List<ListItem>> = emptyMap(),
        scope: String = "guest",
        hidden: Set<UUID> = emptySet(),
        query: String = "",
        myUserId: String? = null,
        myHouseholdName: String? = null,
    ) = HomeContent.of(active, templates, archived, items, scope, hidden, query, myUserId, myHouseholdName, Locale.UK)

    private val pantry =
        listOf("Milk", "Eggs", "Bread", "Bananas", "Butter", "Cheese", "Apples", "Rice", "Pasta", "Tomatoes", "Onions", "Coffee")

    /** iOS Cycle2HomeTests `makeLists`: [count] lists (every fifth pinned) × [itemsPerList] items, plus two templates. */
    private class Fixture(
        val pinned: List<ClearList>,
        val regular: List<ClearList>,
        val templates: List<ClearList>,
        val items: Map<ListKey, List<ListItem>>,
    )

    private fun makeLists(
        count: Int,
        itemsPerList: Int,
    ): Fixture {
        val pinned = ArrayList<ClearList>()
        val regular = ArrayList<ClearList>()
        val items = HashMap<ListKey, List<ListItem>>()
        for (index in 0 until count) {
            val list = ClearList(name = if (index == 3) "Weekly Shop" else "List $index", isPinned = index % 5 == 0)
            items[list.key] = (0 until itemsPerList).map { ListItem(name = pantry[(index + it) % pantry.size] + " $it") }
            if (list.isPinned) pinned += list else regular += list
        }
        val templates = listOf("Weekly Basics", "Party").map { ClearList(name = it, isTemplate = true) }
        return Fixture(pinned, regular, templates, items)
    }

    private fun Fixture.sections(query: String) = HomeListSections.of(pinned, regular, templates, query) { items[it.key].orEmpty() }

    /** iOS Cycle2HomeTests `emptyOrBlankQueryShowsEverythingWithoutItemMatches`. */
    @Test
    fun `empty or blank query shows everything without item matches`() {
        val lists = makeLists(10, itemsPerList = 3)
        for (query in listOf("", "   ")) {
            val sections = lists.sections(query)
            assertTrue(sections.pinned.size == 2 && sections.regular.size == 8)
            assertEquals(2, sections.templates.size)
            assertTrue(sections.itemMatches.isEmpty())
            assertTrue(sections.hasAnyLists && !sections.isEmpty)
        }
    }

    /** iOS Cycle2HomeTests `nameMatchesAreCardsAndOtherListsSurfaceMatchingItems`. */
    @Test
    fun `name matches are cards and other lists surface matching items`() {
        val lists = makeLists(10, itemsPerList = 3)
        val byName = lists.sections(" weekly ")
        // Trimmed like list search, so the template matches too.
        assertEquals(listOf("Weekly Shop"), byName.regular.map { it.name })
        assertTrue(byName.pinned.isEmpty())
        assertEquals(listOf("Weekly Basics"), byName.templates.map { it.name })

        val byItem = lists.sections("bread")
        assertTrue(byItem.pinned.isEmpty() && byItem.regular.isEmpty() && byItem.templates.isEmpty())
        assertTrue(byItem.itemMatches.isNotEmpty())
        assertTrue(byItem.itemMatches.all { match -> match.items.isNotEmpty() && match.items.all { it.name.startsWith("Bread") } })

        val nothing = lists.sections("caviar")
        assertTrue(nothing.isEmpty && nothing.hasAnyLists)
    }

    /** iOS Cycle2HomeTests `templateOnlyMatchIsNotReportedAsNoResults`. */
    @Test
    fun `template only match is not reported as no results`() {
        val lists = makeLists(4, itemsPerList = 2)
        val sections = lists.sections("party")
        assertEquals(listOf("Party"), sections.templates.map { it.name })
        assertFalse(sections.isEmpty)
    }

    /**
     * iOS Cycle2HomeTests `searchMatchesThePreviousResultsForLists`: the sections agree with Home's search before
     * cycle 2 (lists filtered by name, then every other list holding a matching item).
     */
    @Test
    fun `search matches the previous results for lists`() {
        val lists = makeLists(50, itemsPerList = 30)

        fun legacyFilteredLists(
            all: List<ClearList>,
            searchText: String,
        ): List<ClearList> {
            val query = searchText.trim(' ')
            if (query.isEmpty()) return all
            return all.filter { HomeSearch.matches(it.name, query) }
        }

        fun legacyItemLevelMatches(
            all: List<ClearList>,
            searchText: String,
        ): List<Pair<ClearList, List<ListItem>>> {
            val query = searchText.trim(' ')
            if (query.isEmpty()) return emptyList()
            val named = legacyFilteredLists(all, searchText).map { it.id }.toSet()
            return all.mapNotNull { list ->
                if (list.id in named) return@mapNotNull null
                val matched = lists.items[list.key].orEmpty().filter { HomeSearch.matches(it.name, query) }
                if (matched.isEmpty()) null else list to matched
            }
        }
        for (query in listOf("", "b", "bread 1", "list 4", "weekly", "caviar")) {
            val all = lists.pinned + lists.regular
            val sections = lists.sections(query)
            assertEquals(legacyFilteredLists(all, query).map { it.id }, (sections.pinned + sections.regular).map { it.id }, query)
            val legacyItems = legacyItemLevelMatches(all, query)
            assertEquals(legacyItems.map { it.first.id }, sections.itemMatches.map { it.list.id }, query)
            assertEquals(legacyItems.map { it.second.size }, sections.itemMatches.map { it.items.size }, query)
        }
    }

    @Test
    fun `lists go pinned first then most recently updated, and templates by name`() {
        val old = ClearList(name = "Old", updatedAt = base)
        val recent = ClearList(name = "Recent", updatedAt = base.plusSeconds(60))
        val pinnedOld = ClearList(name = "Pinned old", isPinned = true, updatedAt = base.minusSeconds(60))
        val pinnedNew = ClearList(name = "Pinned new", isPinned = true, updatedAt = base)
        val templates =
            listOf("List 10", "zebra", "List 2", "Éclair", "eclair", "apple", "Banana")
                .map { ClearList(name = it, isTemplate = true) }
        val home = content(listOf(old, pinnedOld, recent, pinnedNew), templates)

        assertEquals(listOf(pinnedNew, pinnedOld), home.sections.pinned)
        assertEquals(listOf(recent, old), home.sections.regular)
        assertEquals(listOf(pinnedNew, pinnedOld, recent, old), home.lists)
        // Case ignored, accents counted, numbers by value (iOS sorts a String key path with localizedStandard).
        assertEquals(
            listOf("apple", "Banana", "eclair", "Éclair", "List 2", "List 10", "zebra"),
            home.sections.templates.map { it.name },
        )
    }

    @Test
    fun `only this account's lists show, less those waiting out a delete`() {
        val mine = ClearList(name = "Mine")
        val oursA = ClearList(name = "Ours (A)", isSharedRemotely = true, sharedAccountScope = "a", shareRole = ShareRole.EDITOR)
        val oursB = oursA.copy(name = "Ours (B)", sharedAccountScope = "b")
        val deleting = ClearList(name = "Going")
        val archived = listOf(ClearList(name = "Done", isArchived = true), oursB.copy(isArchived = true))
        val home = content(listOf(mine, oursA, oursB, deleting), archived = archived, scope = "a", hidden = setOf(deleting.id))

        assertEquals(listOf("Mine", "Ours (A)"), home.lists.map { it.name }.sorted())
        assertEquals(1, home.archivedCount)
        // A guest sees personal lists only.
        assertEquals(listOf("Going", "Mine"), content(listOf(mine, oursA, deleting), scope = "guest").lists.map { it.name }.sorted())
        // Anything archived or a template that reached the active lists is left out of them.
        assertTrue(content(listOf(mine.copy(isArchived = true), mine.copy(id = UUID.randomUUID(), isTemplate = true))).lists.isEmpty())
    }

    @Test
    fun `each list's counts, the open totals and what's given to the user`() {
        val groceries = ClearList(name = "Groceries", listType = ListType.GROCERY, budget = 20.0)
        val party = ClearList(name = "Party", isSharedRemotely = true, sharedAccountScope = "a", shareRole = ShareRole.EDITOR)
        val template = ClearList(name = "Basics", isTemplate = true)
        val camping = ClearList(name = "Camping", layout = GroupLayout.GROUP)
        val packing = ClearList(name = "Packing", folderId = camping.id)
        val milk = ListItem(name = "Milk", estimatedPrice = 1.5, assignedTo = "Xavi")
        val eggs = ListItem(name = "Eggs", isChecked = true)
        val cake = ListItem(name = "Cake", assignedTo = "Sam", assignedToUserId = "a")
        val balloons = ListItem(name = "Balloons", assignedTo = "Jo", assignedToUserId = "jo")
        val items =
            mapOf(
                groceries.key to listOf(milk, eggs),
                party.key to listOf(cake, balloons),
                template.key to listOf(ListItem(name = "Bread")),
                packing.key to listOf(ListItem(name = "Tent")),
            )
        val lists = listOf(groceries, party, camping, packing)
        val home = content(lists, listOf(template), items = items, scope = "a", myUserId = "A", myHouseholdName = "Xavi")

        assertEquals(2, home.stats(groceries).totalCount)
        assertEquals(1, home.stats(groceries).checkedCount)
        assertEquals(1.5, home.stats(groceries).estimatedTotal)
        assertEquals(20.0, home.stats(groceries).budget)
        assertEquals(1, home.stats(template).totalCount)
        // Not the one in a folder.
        assertEquals(OpenTotals(remaining = 3, lists = 2), home.openTotals)
        // By household name on a personal list, by account on a shared one.
        assertEquals(1, home.yours(groceries))
        assertEquals(1, home.yours(party))
        assertEquals(0, home.stats(ClearList(name = "Unknown")).totalCount)
    }

    @Test
    fun `items of another account's copy never count on this one`() {
        val id = UUID.randomUUID()
        val copyA = ClearList(id = id, name = "Ours", isSharedRemotely = true, sharedAccountScope = "a", shareRole = ShareRole.EDITOR)
        val copyB = copyA.copy(sharedAccountScope = "b")
        val items = mapOf(copyA.key to listOf(ListItem(name = "A's")), copyB.key to List(5) { ListItem(name = "B's $it") })
        assertEquals(1, content(listOf(copyA, copyB), items = items, scope = "a").stats(copyA).totalCount)
    }

    @Test
    fun `the primary writable list is the first writable grocery list, else the first writable one`() {
        val todo = ClearList(name = "Jobs", listType = ListType.TODO, updatedAt = base.plusSeconds(3))
        val viewer =
            ClearList(
                name = "Theirs",
                listType = ListType.GROCERY,
                isSharedRemotely = true,
                sharedAccountScope = "a",
                shareRole = ShareRole.VIEWER,
                updatedAt = base.plusSeconds(2),
            )
        val groceries = ClearList(name = "Groceries", listType = ListType.GROCERY, updatedAt = base)
        assertSame(groceries, content(listOf(todo, viewer, groceries), scope = "a").primaryWritableList)
        assertSame(todo, content(listOf(todo, viewer), scope = "a").primaryWritableList)
        assertNull(content(listOf(viewer), scope = "a").primaryWritableList)
        assertFalse(HomeContent.EMPTY.hasAnyLists)
    }

    /** iOS Cycle3ListUXTests `openRequestIgnoresArchivedUnknownAndMalformedIDs`. */
    @Test
    fun `open request ignores archived unknown and malformed ids`() {
        val archived = ClearList(name = "Old", isArchived = true)
        val lists = listOf(archived)
        assertNull(OpenListRequest.resolve(archived.id.toString().uppercase(), lists, "guest"))
        assertNull(OpenListRequest.resolve(UUID.randomUUID().toString().uppercase(), lists, "guest"))
        assertNull(OpenListRequest.resolve("", lists, "guest"))
        assertNull(OpenListRequest.resolve("not-a-uuid", lists, "guest"))
    }

    @Test
    fun `an open request names its list in either case, templates too, and only this account's copies`() {
        val list = ClearList(name = "Groceries")
        val template = ClearList(name = "Basics", isTemplate = true)
        val theirs = ClearList(name = "Theirs", isSharedRemotely = true, sharedAccountScope = "b", shareRole = ShareRole.EDITOR)
        val lists = listOf(list, template, theirs)
        assertSame(list, OpenListRequest.resolve(list.id.toString().uppercase(), lists, "a"))
        assertSame(list, OpenListRequest.resolve(list.id.toString(), lists, "a"))
        assertSame(template, OpenListRequest.resolve(template.id.toString(), lists, "a"))
        assertNull(OpenListRequest.resolve(theirs.id.toString(), lists, "a"))
        assertSame(theirs, OpenListRequest.resolve(theirs.id.toString(), lists, "b"))
        // The id must be a whole UUID (UUID.fromString would take "1-2-3-4-5").
        assertNull(OpenListRequest.resolve("1-2-3-4-5", lists, "a"))
        assertEquals(30, OpenListRequest.EXPIRY.inWholeSeconds)
    }

    /** Seams review S1 (iOS `aStopsAlertOpensItsTrip`): a stop's request opens its trip, unless that is archived or isn't one. */
    @Test
    fun `a stop's open request opens its trip`() {
        val trip = ClearList(name = "Italy", layout = TripLayout.ITINERARY)
        val rome = ClearList(name = "Rome", layout = TripLayout.ITINERARY, parentListId = trip.id, rootListId = trip.id)
        val id = rome.id.toString().uppercase()
        assertSame(trip, OpenListRequest.resolve(id, listOf(trip), "a", rome))
        // Without the stop to look up, or with a stop the request doesn't name, nothing opens.
        assertNull(OpenListRequest.resolve(id, listOf(trip), "a"))
        assertNull(OpenListRequest.resolve(UUID.randomUUID().toString(), listOf(trip), "a", rome))
        // Home's lists are the active ones: an archived trip isn't among them.
        assertNull(OpenListRequest.resolve(id, emptyList(), "a", rome))
        // A trip that isn't one (a plain list under a plain list) opens nothing.
        val plain = ClearList(name = "Plain")
        val under = ClearList(name = "Under", parentListId = plain.id, rootListId = plain.id)
        assertNull(OpenListRequest.resolve(under.id.toString(), listOf(plain), "a", under))
        // The list itself still opens as before.
        assertSame(trip, OpenListRequest.resolve(trip.id.toString(), listOf(trip), "a", rome))
    }

    @Test
    fun `names tie only when they are the same text`() {
        val order = LocalizedStandardOrder(Locale.UK)
        assertTrue(order.compare("Apple", "apple") != 0)
        assertEquals(0, order.compare("List 07", "List 07"))
        assertTrue(order.compare("List 7", "List 07") != 0)
        assertTrue(order.compare("a", "a1") < 0)
        assertTrue(order.compare("a1", "ab") < 0)
        assertTrue(order.compare("", "a") < 0)
    }
}
