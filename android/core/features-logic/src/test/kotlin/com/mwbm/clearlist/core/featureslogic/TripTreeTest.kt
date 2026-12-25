package com.mwbm.clearlist.core.featureslogic

import com.mwbm.clearlist.core.common.SupabaseTimestamp
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The trip tree on this device (holiday plan M5, docs/plans/designs/M5-trips.md §1.1-1.3, §9.1): ordering, depth and roots
 * derived from plain ids, the edits that shape a tree (each refusing what the server would), plans moving between stops,
 * orphans, and copies keeping plan fields. Ports of iOS `TripTreeTests` (ClearlistTests/TripTreeTests.swift), under the
 * same names; the edits are pure on Android ([TripTreeEdits] returns the changed lists), and a plan's move through the
 * store is `TripRepositoryTest`'s. Android models are immutable, so where iOS reads a mutated model these read the
 * returned copy.
 */
class TripTreeTest {
    private val rome = Place("Rome", null, 41.893, 12.483, null, "Europe/Rome")
    private val tokyo = Place("Tokyo", null, 35.6762, 139.6503, null, "Asia/Tokyo")
    private val london: ZoneId = ZoneId.of("Europe/London")

    private fun trip(name: String = "Italy") =
        ClearList(name = name, emoji = "🧭", accentColorHex = "#2DD4BF", layout = TripLayout.ITINERARY, backupAccountScope = "acct")

    private fun stop(
        name: String,
        under: ClearList,
        order: Int? = null,
        start: Instant? = null,
    ): ClearList =
        TripTreeEdits.inheritSharing(
            ClearList(
                name = name,
                layout = TripLayout.ITINERARY,
                parentListId = under.id,
                rootListId = under.treeRootId,
                sortOrderInParent = order,
                eventDate = start,
            ).filedUnderTrip(),
            under,
        )

    private fun instant(iso: String): Instant = SupabaseTimestamp.parse(iso)!!

    /** iOS `childrenSortByOrderThenDateThenID` (TripTreeTests.swift:47-67). */
    @Test
    fun `children sort by order then date then ID`() {
        val root = trip()
        val june1 = Instant.ofEpochSecond(1_780_308_000)
        val june5 = Instant.ofEpochSecond(1_780_653_600)
        val late = stop("Late", root, order = 2)
        val early = stop("Early", root, order = 0)
        val datedLater = stop("Dated later", root, order = 1, start = june5)
        val datedSooner = stop("Dated sooner", root, order = 1, start = june1)
        val undated = stop("Undated", root, order = 1)
        val unordered = stop("Unordered", root) // null reads as 0
        val tieA = stop("Tie A", root, order = 3)
        val tieB = stop("Tie B", root, order = 3)
        val (first, second) = if (tieA.id.toString().uppercase() < tieB.id.toString().uppercase()) tieA to tieB else tieB to tieA
        val lists = listOf(late, tieB, early, datedLater, undated, datedSooner, unordered, tieA, root)
        val order = TripTree.children(root.id, lists).map { it.id }
        assertEquals(8, order.size)
        assertEquals(setOf(early.id, unordered.id), order.take(2).toSet())
        assertEquals(listOf(datedSooner.id, datedLater.id, undated.id), order.subList(2, 5))
        assertEquals(listOf(late.id, first.id, second.id), order.subList(5, 8))
        // A duplicate (one id twice) is listed once.
        assertEquals(8, TripTree.children(root.id, lists + late).size)
    }

    /** iOS `depthAndTreeAreDerivedFromIDs` (TripTreeTests.swift:69-83). */
    @Test
    fun `depth and tree are derived from IDs`() {
        val root = trip()
        val s1 = stop("S1", root, order = 0)
        val s2 = stop("S2", root, order = 1)
        val t1 = stop("T1", s1)
        val lists = listOf(t1, s2, root, s1)
        assertEquals(1, TripTree.depth(root, lists))
        assertEquals(2, TripTree.depth(s1, lists))
        assertEquals(3, TripTree.depth(t1, lists))
        assertEquals(2, TripTree.depth(t1, listOf(t1))) // a missing parent counts as a root above
        assertEquals(listOf(root.id, s1.id, s2.id, t1.id), TripTree.tree(root.id, lists).map { it.id })
        assertEquals(listOf(t1.id), TripTree.descendants(s1.id, lists).map { it.id })
        assertEquals(root, TripTree.root(t1, lists))
        assertEquals(root, TripTree.root(root, lists))
        assertEquals(root.id, t1.treeRootId)
        assertEquals(root.id, root.treeRootId)
        assertTrue(root.isItinerary && root.isTripNode && !root.isStop && t1.isStop)
        assertTrue(TripTree.canAddChild(s1, lists))
        assertFalse(TripTree.canAddChild(t1, lists))
        assertFalse(TripTree.canAddChild(ClearList(name = "Plain"), lists))
    }

    /** iOS `onlyTheOwnerShapesATree` (TripTreeTests.swift:85-100). */
    @Test
    fun `only the owner shapes a tree`() {
        var root = trip().copy(isSharedRemotely = true, shareRole = ShareRole.EDITOR)
        var s1 = stop("S1", root, order = 0)
        var s2 = stop("S2", root, order = 1)
        assertFalse(root.canShapeTree)
        assertFalse(s1.canShapeTree)
        assertNull(TripTreeEdits.makeTrip(ClearList(name = "x", isSharedRemotely = true, shareRole = ShareRole.EDITOR)))
        assertNull(TripTreeEdits.turnBackIntoList(root, listOf(root)))
        assertNull(TripTreeEdits.reorder(listOf(s2, s1)))
        assertNull(TripTreeEdits.moveOutOfTrip(s1, listOf(root, s1, s2)))
        root = root.copy(shareRole = ShareRole.OWNER)
        s1 = s1.copy(shareRole = ShareRole.OWNER)
        s2 = s2.copy(shareRole = ShareRole.OWNER)
        val reordered = TripTreeEdits.reorder(listOf(s2, s1))!!
        assertEquals(listOf(0, 1), reordered.map { it.sortOrderInParent })
        val (s2Now, s1Now) = reordered
        assertEquals(s2.id, s2Now.id)
        val moved = TripTreeEdits.move(s1Now, up = true, lists = listOf(root, s1Now, s2Now))!!
        assertEquals(listOf(s1.id to 0, s2.id to 1), moved.map { it.id to it.sortOrderInParent })
        // Already first.
        assertNull(TripTreeEdits.move(moved[0], up = true, lists = listOf(root) + moved))
    }

    /** iOS `turningBackIntoAListNeedsNoStops` (TripTreeTests.swift:102-111). */
    @Test
    fun `turning back into a list needs no stops`() {
        val root = trip()
        val s1 = stop("S1", root)
        assertNull(TripTreeEdits.turnBackIntoList(root, listOf(root, s1)))
        assertNull(TripTreeEdits.turnBackIntoList(s1, listOf(root, s1))) // a stop is always an itinerary
        val plain = TripTreeEdits.turnBackIntoList(root, listOf(root))!!
        assertNull(plain.layout)
        assertFalse(plain.isTripNode)
        assertTrue(TripTreeEdits.makeTrip(plain)!!.isItinerary)
        assertNull(TripTreeEdits.makeTrip(ClearList(name = "Packing", isTemplate = true)))
        // The server refuses a trip in a folder it shares (D46; iOS `aListInASharedFolderIsNotMadeATrip`).
        val shared = ClearList(name = "Shop", isSharedRemotely = true, shareRole = ShareRole.OWNER)
        assertTrue(TripTreeEdits.makeTrip(shared)!!.isItinerary)
        assertNull(TripTreeEdits.makeTrip(shared.copy(groupId = UUID.randomUUID())))
    }

    /** iOS `movingInNeedsAPersonalChildlessListOfTheSameOwner` (TripTreeTests.swift:113-151). */
    @Test
    fun `moving in needs a personal childless list of the same owner`() {
        val root = trip()
        val s1 = stop("S1", root, order = 3)
        val list = ClearList(name = "Rome sights", backupAccountScope = "acct")
        var lists = listOf(root, s1, list)
        val moved = TripTreeEdits.moveIntoTrip(list, s1, lists)!!
        assertEquals(s1.id, moved.parentListId)
        assertEquals(root.id, moved.rootListId)
        assertEquals(0, moved.sortOrderInParent)
        assertEquals("itinerary", moved.layout)
        assertTrue(moved.isArchived)
        assertEquals("In a trip", moved.archiveReason)

        val shared = ClearList(name = "Shared", isSharedRemotely = true, shareRole = ShareRole.OWNER)
        val parentWithChild = ClearList(name = "Has a stop")
        val child = stop("Child", parentWithChild)
        val template = ClearList(name = "Template", isTemplate = true)
        lists = lists + listOf(shared, parentWithChild, child, template)
        assertNull(TripTreeEdits.moveIntoTrip(shared, root, lists))
        assertNull(TripTreeEdits.moveIntoTrip(parentWithChild, root, lists))
        assertNull(TripTreeEdits.moveIntoTrip(template, root, lists))
        assertNull(TripTreeEdits.moveIntoTrip(root, s1, lists)) // into itself
        assertNull(TripTreeEdits.moveIntoTrip(ClearList(name = "Under a plain list"), ClearList(name = "Plain"), lists))
        assertNull(TripTreeEdits.moveIntoTrip(ClearList(name = "Too deep"), moved, lists + moved)) // a 4th level

        // A shared trip takes only a list of its own account, which joins its sharing.
        val sharedTrip =
            trip("Shared trip").copy(isSharedRemotely = true, sharedAccountScope = "acct", shareRole = ShareRole.OWNER, shareOwnerId = "me")
        val otherAccount = ClearList(name = "Other account's", backupAccountScope = "other")
        assertNull(TripTreeEdits.moveIntoTrip(otherAccount, sharedTrip, listOf(sharedTrip, otherAccount)))
        val mine = ClearList(name = "Mine", backupAccountScope = "acct")
        val joined = TripTreeEdits.moveIntoTrip(mine, sharedTrip, listOf(sharedTrip, mine))!!
        assertTrue(joined.isSharedRemotely)
        assertEquals("acct", joined.sharedAccountScope)
        assertEquals(ShareRole.OWNER, joined.shareRole)
        assertEquals("me", joined.shareOwnerId)
    }

    /** iOS `movingOutUnfilesTheList` (TripTreeTests.swift:153-161). */
    @Test
    fun `moving out unfiles the list`() {
        val root = trip()
        val s1 = stop("S1", root, order = 2)
        val t1 = stop("T1", s1)
        assertNull(TripTreeEdits.moveOutOfTrip(s1, listOf(root, s1, t1))) // leaves only
        val out = TripTreeEdits.moveOutOfTrip(t1, listOf(root, s1, t1))!!
        assertNull(out.parentListId)
        assertNull(out.rootListId)
        assertNull(out.sortOrderInParent)
        assertFalse(out.isArchived)
        assertNull(out.archiveReason)
        assertFalse(out.isStop)
        assertFalse(TripTreeEdits.moveOutOfTrip(s1, listOf(root, s1, out))!!.isArchived)
        assertNull(TripTreeEdits.moveOutOfTrip(root, listOf(root)))
    }

    /** iOS `reidentifyRewritesParentsAndRoots` (TripTreeTests.swift:163-173). */
    @Test
    fun `reidentify rewrites parents and roots`() {
        val root = trip()
        val s1 = stop("S1", root)
        val t1 = stop("T1", s1)
        val outside = UUID.randomUUID()
        val loose = stop("Loose", trip("Elsewhere")).copy(parentListId = outside)
        val result = TripTreeEdits.reidentify(listOf(root, s1, t1, loose))
        val (newRoot, newS1, newT1, newLoose) = result.lists
        assertEquals(listOf(newRoot.id, newS1.id, newT1.id), listOf(root.id, s1.id, t1.id).map { result.ids.getValue(it) })
        assertEquals(newRoot.id, newS1.parentListId)
        assertEquals(newS1.id, newT1.parentListId)
        assertEquals(newRoot.id, newT1.rootListId)
        assertEquals(outside, newLoose.parentListId) // ids outside the map are kept
    }

    /**
     * iOS `movingAPlanCopiesEveryFieldAndDeletesTheOriginal` (TripTreeTests.swift:175-223), the copy's part: every field,
     * the day, the target's next sort order, and the local time of day kept across zones. Storing the copy and deleting
     * the original is `TripRepositoryTest`'s, under the same name.
     */
    @Test
    fun `moving a plan copies every field`() {
        val root = trip()
        val romeStop = stop("Rome", root, order = 0).copy(eventPlace = "Rome", place = rome)
        val tokyoStop = stop("Tokyo", root, order = 1).copy(eventPlace = "Tokyo", place = tokyo)
        val lists = listOf(root, romeStop, tokyoStop)
        val plan =
            ListItem(
                name = "Museum",
                notes = "Book ahead",
                estimatedPrice = 12.0,
                dayDate = "2026-06-02",
                startAt = instant("2026-06-02T08:30:00Z"), // 10:30 in Rome
                endAt = instant("2026-06-02T10:00:00Z"),
                place = Place("Vatican Museums", null, 41.9065, 12.4536, null, "Europe/Rome"),
                bookingRef = "VAT-77",
                costMinor = 2_000,
                currency = "EUR",
                travelModeToNext = "walk",
                link = "https://www.museivaticani.va",
                assignedTo = "Sam",
            ).withCrossedOut(true, "Sam", Instant.ofEpochSecond(1_780_000_000))
        val moved = TripTreeEdits.movePlan(plan, romeStop, tokyoStop, "2026-06-05", lists, sortOrder = 5, fallback = london)
        assertNotEquals(plan.id, moved.id)
        assertEquals(5, moved.sortOrder)
        assertEquals("2026-06-05", moved.dayDate)
        // 10:30 local time kept, now in Tokyo (UTC+9), and the end moves with it.
        assertEquals(instant("2026-06-05T01:30:00Z"), moved.startAt)
        assertEquals(instant("2026-06-05T03:00:00Z"), moved.endAt)
        assertEquals("Vatican Museums", moved.place?.name)
        assertEquals("VAT-77", moved.bookingRef)
        assertEquals(2_000L, moved.costMinor)
        assertEquals("EUR", moved.currency)
        assertEquals("walk", moved.travelModeToNext)
        assertEquals("Book ahead", moved.notes)
        assertEquals(12.0, moved.estimatedPrice)
        assertEquals("https://www.museivaticani.va", moved.link)
        assertEquals("Sam", moved.assignedTo)
        assertEquals("Sam", moved.crossedOutBy)
        assertNotNull(moved.crossedOutAt)

        // To Ideas: the day goes, the times stay.
        val ideas = TripTreeEdits.movePlan(moved, tokyoStop, romeStop, null, lists, sortOrder = 0, fallback = london)
        assertNull(ideas.dayDate)
        assertEquals(instant("2026-06-05T01:30:00Z"), ideas.startAt)
    }

    /** iOS `orphansAreStopsWhoseTripIsMissing` (TripTreeTests.swift:225-234). */
    @Test
    fun `orphans are stops whose trip is missing`() {
        val root = trip()
        val s1 = stop("S1", root)
        val t1 = stop("T1", s1)
        val orphan = stop("Orphan", trip("Gone"))
        val half = stop("Half", root).copy(parentListId = UUID.randomUUID()) // parent missing, root here
        val lists = listOf(root, s1, t1, orphan, half)
        assertEquals(setOf(orphan.id, half.id), TripTree.orphans(lists).map { it.id }.toSet())
        assertTrue(TripTree.orphans(listOf(root, s1, t1)).isEmpty())
        assertEquals(setOf(s1.id, t1.id), TripTree.orphans(listOf(s1, t1)).map { it.id }.toSet()) // the trip hasn't arrived yet
    }

    /** iOS `copiesKeepPlanFields` (TripTreeTests.swift:236-254): `ListTemplates.copy` is Android's `PermanentListCycle.copyOf`. */
    @Test
    fun `copies keep plan fields`() {
        val plan =
            ListItem(
                name = "Train",
                startAt = Instant.ofEpochSecond(1_780_389_000),
                endAt = Instant.ofEpochSecond(1_780_396_200),
                durationMinutes = null,
                dayDate = "2026-06-02",
                place = rome,
                bookingRef = "PNR",
                costMinor = 4_500,
                currency = "EUR",
                travelModeToNext = "transit",
            )
        val copy = PermanentListCycle.copyOf(plan)
        assertEquals(plan.startAt, copy.startAt)
        assertEquals(plan.endAt, copy.endAt)
        assertEquals("2026-06-02", copy.dayDate)
        assertEquals(rome, copy.place)
        assertEquals("PNR", copy.bookingRef)
        assertEquals(4_500L, copy.costMinor)
        assertEquals("EUR", copy.currency)
        assertEquals("transit", copy.travelModeToNext)
        // A plain item's copy has none.
        val plain = PermanentListCycle.copyOf(ListItem(name = "Milk"))
        assertNull(plain.startAt)
        assertNull(plain.place)
        assertNull(plain.costMinor)
    }

    /**
     * iOS `placeAccessorOnItemsWritesOnlyWhatChanges` (TripTreeTests.swift:256-281). Android's item holds its place as one
     * value (the Room entity keeps the six flat columns, `ListItemEntity.storedPlace`), so this pins the plan's end and what
     * makes an item a plan: being on a trip node.
     */
    @Test
    fun `place accessor on items writes only what changes`() {
        var item = ListItem(name = "Lunch", place = rome)
        assertEquals(rome, item.place)
        item = item.copy(place = Place("Rome", null, 41.893, 12.483))
        assertNull(item.place?.timeZoneId)
        assertEquals(41.893, item.place?.latitude)
        item = item.copy(place = null)
        assertNull(item.place)
        // A plan is an item of a trip node; its end falls back to start + duration, then the start.
        assertTrue(trip().isTripNode)
        assertNull(item.planEnd)
        item = item.copy(startAt = Instant.ofEpochSecond(1_000))
        assertEquals(Instant.ofEpochSecond(1_000), item.planEnd)
        item = item.copy(durationMinutes = 30)
        assertEquals(Instant.ofEpochSecond(2_800), item.planEnd)
        item = item.copy(endAt = Instant.ofEpochSecond(5_000))
        assertEquals(Instant.ofEpochSecond(5_000), item.planEnd)
    }

    /** iOS `makingATripStoresItsDatesAtNoon` (TripTreeTests.swift:283-299). */
    @Test
    fun `making a trip stores its dates at noon`() {
        // An event at 23:30 London on 1 June (00:30 in Rome, on the 2nd), ending 08:00 on 3 June.
        val list =
            ClearList(
                name = "Italy",
                eventDate = instant("2026-06-01T22:30:00Z"),
                eventEndDate = instant("2026-06-03T07:00:00Z"),
                place = rome,
                eventPlace = rome.name,
            )
        val made = TripTreeEdits.makeTrip(list, fallback = london)!!
        assertEquals(instant("2026-06-02T10:00:00Z"), made.eventDate)
        assertEquals(instant("2026-06-03T10:00:00Z"), made.eventEndDate)
        assertEquals(listOf("2026-06-02", "2026-06-03"), TripTree.days(made, listOf(made), london))
        // Already at noon: nothing changes; without dates, none are made.
        assertEquals(made.eventDate, TripTreeEdits.makeTrip(made, fallback = london)!!.eventDate)
        val undated = TripTreeEdits.makeTrip(ClearList(name = "Someday"), fallback = london)!!
        assertNull(undated.eventDate)
        assertNull(undated.eventEndDate)
    }

    /** iOS `zonesReadTheStoredPlaceAndInheritFromParents` (TripTreeTests.swift:301-321). */
    @Test
    fun `zones read the stored place and inherit from parents`() {
        val root = trip().copy(place = tokyo, eventPlace = tokyo.name)
        var romeStop = stop("Rome", root).copy(place = rome, eventPlace = rome.name)
        val sub = stop("Trastevere", romeStop)
        assertEquals("Europe/Rome", TripTree.zone(sub, listOf(root, romeStop, sub), london).id) // inherited
        assertNull(TripTree.ownZone(sub))
        assertEquals("Europe/Rome", TripTree.ownZone(romeStop)?.id)
        // An older build edits the place's text: the stored place (and its zone) is kept, so the stop's days and times don't
        // move under it.
        romeStop = romeStop.copy(eventPlace = "Roma")
        assertNull(EventPlace.effective(romeStop))
        assertEquals("Europe/Rome", TripTree.zone(romeStop, listOf(root, romeStop, sub), london).id)
        // Without any place: the parent's, then the device's.
        romeStop = romeStop.copy(place = null)
        assertEquals("Asia/Tokyo", TripTree.zone(sub, listOf(root, romeStop, sub), london).id)
        assertEquals(london, TripTree.zone(trip(), emptyList(), london))
    }

    /** iOS `everydayListsSkipStops` (TripTreeTests.swift:323-345). */
    @Test
    fun `everyday lists skip stops`() {
        val root = trip()
        var s1 = stop("Rome", root)
        assertTrue(root.isEverydayList)
        assertFalse(s1.isEverydayList)
        // An older iPhone restored the stop from its Archive: still a stop, still not an everyday list.
        s1 = s1.copy(isArchived = false, archiveReason = null)
        assertFalse(s1.isEverydayList)
        assertFalse(ClearList(name = "Old", isArchived = true).isEverydayList)
        // Due-date reminders follow it.
        val item = ListItem(name = "Colosseum", dueDate = Instant.now().plusSeconds(3_600))
        assertFalse(ListNotifications.remindsHere(item, s1, null))
        assertTrue(ListNotifications.remindsHere(item, root, null))
    }
}
