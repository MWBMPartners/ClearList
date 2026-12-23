package com.mwbm.clearlist.core.database

import androidx.test.ext.junit.runners.AndroidJUnit4
import app.cash.turbine.test
import com.mwbm.clearlist.core.data.TripTreeRows
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_B
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.model.TripLayout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * What [RoomListStore.scheduledLists] and [RoomListStore.tripTrees] hand the reminders and the Now feed: only the scheduled
 * lists' own items, only the live trips' plans, in the same order and scope rules as before the observers read only those items.
 */
@RunWith(AndroidJUnit4::class)
class RoomObserversTest : DatabaseTest() {
    private val store by lazy { RoomListStore(db) }

    private fun list(
        name: String,
        scheduled: Boolean = false,
        reminder: Boolean = false,
        archived: Boolean = false,
        template: Boolean = false,
        shared: String? = null,
        parent: ClearList? = null,
    ) = ClearList(
        name = name,
        recurrence = if (scheduled) RecurrenceFrequency.WEEKLY else RecurrenceFrequency.OFF,
        recurrenceWeekday = 2,
        reminderEnabled = reminder,
        isArchived = archived,
        isTemplate = template,
        isSharedRemotely = shared != null,
        sharedAccountScope = shared,
        shareRole = if (shared != null) ShareRole.OWNER else null,
        parentListId = parent?.id,
        createdAt = T0,
        updatedAt = T0,
    )

    private fun item(
        name: String,
        order: Int = 0,
        createdAt: java.time.Instant = T0,
    ) = ListItem(name = name, sortOrder = order, createdAt = createdAt)

    private fun trip(
        name: String,
        archived: Boolean = false,
        template: Boolean = false,
        shared: String? = null,
    ) = list(name, archived = archived, template = template, shared = shared).copy(layout = TripLayout.ITINERARY)

    private fun stop(root: ClearList) =
        trip("${root.name} stop", archived = true, shared = root.sharedAccountScope).copy(parentListId = root.id, rootListId = root.id)

    @Test
    fun `a scheduled list's reminders see only its own items`() =
        runTest {
            val weekly = list("Weekly", scheduled = true)
            val remind = list("Remind", reminder = true)
            val plain = list("Plain")
            val archived = list("Archived weekly", scheduled = true, archived = true)
            val template = list("Template weekly", scheduled = true, template = true)
            val below = list("Below", scheduled = true, parent = weekly)
            store.insertList(
                weekly,
                listOf(item("w2", order = 1), item("w1", order = 0), item("w1b", order = 0, createdAt = T0.plusSeconds(1))),
            )
            store.insertList(remind, listOf(item("r1")))
            store.insertList(plain, listOf(item("p1"), item("p2", order = 1)))
            store.insertList(archived, listOf(item("a1")))
            store.insertList(template, listOf(item("t1")))
            store.insertList(below, listOf(item("b1")))
            store.insertList(list("Empty weekly", scheduled = true))

            val seen = store.scheduledLists(ClearList.GUEST_SCOPE).first().associate { (l, items) -> l.name to items.map { it.name } }
            assertEquals(
                mapOf(
                    "Weekly" to listOf("w1", "w1b", "w2"),
                    "Remind" to listOf("r1"),
                    "Template weekly" to listOf("t1"),
                    "Empty weekly" to emptyList(),
                ),
                seen,
            )
        }

    @Test
    fun `scheduled lists keep each scope's answer`() =
        runTest {
            val mine = list("Mine", scheduled = true)
            val ours = list("Ours", scheduled = true, shared = ACCOUNT_A)
            val theirs = list("Theirs", scheduled = true, shared = ACCOUNT_B)
            store.insertList(mine, listOf(item("m")))
            store.insertList(ours, listOf(item("o")))
            store.insertList(theirs, listOf(item("t")))

            suspend fun seen(scope: String) =
                store.scheduledLists(scope).first().associate { (l, items) -> l.name to items.map { it.name } }
            assertEquals(mapOf("Mine" to listOf("m")), seen(ClearList.GUEST_SCOPE))
            assertEquals(mapOf("Mine" to listOf("m"), "Ours" to listOf("o")), seen(ACCOUNT_A))
            assertEquals(mapOf("Mine" to listOf("m"), "Theirs" to listOf("t")), seen(ACCOUNT_B))
        }

    @Test
    fun `writes to an unscheduled list's items leave the reminder plan unchanged`() =
        runTest {
            val weekly = list("Weekly", scheduled = true)
            val plain = list("Plain")
            val w1 = item("w1")
            val p1 = item("p1")
            store.insertList(weekly, listOf(w1))
            store.insertList(plain, listOf(p1))
            store.scheduledLists(ClearList.GUEST_SCOPE).test {
                val first = awaitItem()
                assertEquals(listOf("w1"), first.single().second.map { it.name })
                store.insertList(plain, listOf(p1, item("p2", order = 1), item("p3", order = 2)))
                // A write to the scheduled list afterwards marks the end of the unrelated writes' effects.
                store.insertList(weekly, listOf(w1, item("w9", order = 1)))
                var latest = first
                val between = mutableListOf<List<Pair<ClearList, List<ListItem>>>>()
                while (latest.single().second.size < 2) {
                    latest = awaitItem()
                    if (latest.single().second.size < 2) between += latest
                }
                assertTrue(between.all { it == first })
                assertEquals(listOf("w1", "w9"), latest.single().second.map { it.name })
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `Home reads only meals and meal shopping on the everyday lists this account sees`() =
        runTest {
            val mine = list("Mine")
            val theirs = list("Theirs").copy(isSharedRemotely = true, sharedAccountScope = ACCOUNT_B)
            val archived = list("Old").copy(isArchived = true)
            store.insertList(mine, listOf(item("curry", order = 0).copy(mealJson = "{}"), item("plain", order = 1)))
            store.insertList(theirs, listOf(item("their curry").copy(mealJson = "{}")))
            store.insertList(archived, listOf(item("old rice").copy(mealShoppingJson = "{}")))

            val rows = store.mealRows(ACCOUNT_A).first()

            assertEquals(
                listOf("curry"),
                rows.items.values
                    .flatten()
                    .map { it.name },
            )
            assertTrue(rows.lists.none { it.name == "Theirs" })
        }

    @Test
    fun `the Now feed reads only live trips' plans`() =
        runTest {
            val live = trip("Live")
            val liveStop = stop(live)
            val archived = trip("Archived", archived = true)
            val archivedStop = stop(archived)
            val template = trip("Template", template = true)
            val templateStop = stop(template)
            val ours = trip("Ours", shared = ACCOUNT_A)
            val ourStop = stop(ours)
            val theirs = trip("Theirs", shared = ACCOUNT_B)
            val theirStop = stop(theirs)
            store.insertList(live, listOf(item("live root")))
            store.insertList(liveStop, listOf(item("stop2", order = 1), item("stop1", order = 0)))
            store.insertList(archived, listOf(item("arch root")))
            store.insertList(archivedStop, listOf(item("arch stop")))
            store.insertList(template, listOf(item("tmpl root")))
            store.insertList(templateStop, listOf(item("tmpl stop")))
            store.insertList(ours, listOf(item("our root")))
            store.insertList(ourStop, listOf(item("our stop")))
            store.insertList(theirs, listOf(item("their root")))
            store.insertList(theirStop, listOf(item("their stop")))
            store.insertList(list("Groceries"), listOf(item("milk")))

            suspend fun seen(scope: String): Map<String, Map<String, List<String>>> =
                store.tripTrees(scope).first().associate { rows: TripTreeRows ->
                    val names = rows.lists.associate { it.id to it.name }
                    rows.lists.first { it.rootListId == null }.name to
                        rows.items.entries.associate { (id, items) -> names.getValue(id) to items.map { it.name } }
                }

            val liveTree = mapOf("Live" to listOf("live root"), "Live stop" to listOf("stop1", "stop2"))
            assertEquals(mapOf("Live" to liveTree), seen(ClearList.GUEST_SCOPE))
            assertEquals(
                mapOf(
                    "Live" to liveTree,
                    "Ours" to mapOf("Ours" to listOf("our root"), "Ours stop" to listOf("our stop")),
                ),
                seen(ACCOUNT_A),
            )
        }

    @Test
    fun `writes to a plain list's items leave the trip trees unchanged`() =
        runTest {
            val live = trip("Live")
            val liveStop = stop(live)
            val plain = list("Plain")
            store.insertList(live)
            val museum = item("museum")
            val p1 = item("p1")
            store.insertList(liveStop, listOf(museum))
            store.insertList(plain, listOf(p1))
            store.tripTrees(ClearList.GUEST_SCOPE).test {
                val first = awaitItem()
                store.insertList(plain, listOf(p1, item("p2", order = 1)))
                store.insertList(liveStop, listOf(museum, item("lunch", order = 1)))
                var latest = first
                val between = mutableListOf<List<TripTreeRows>>()
                while (latest
                        .single()
                        .items
                        .getValue(liveStop.id)
                        .size < 2
                ) {
                    latest = awaitItem()
                    if (latest
                            .single()
                            .items
                            .getValue(liveStop.id)
                            .size < 2
                    ) {
                        between += latest
                    }
                }
                assertTrue(between.all { it == first })
                assertEquals(
                    listOf("museum", "lunch"),
                    latest
                        .single()
                        .items
                        .getValue(liveStop.id)
                        .map { it.name },
                )
                cancelAndIgnoreRemainingEvents()
            }
        }

    @Test
    fun `the linked rows are only what shows another item or is shown, on lists this account sees`() =
        runTest {
            val pantry = list("Pantry")
            val shopping = list("Shopping")
            val theirs = list("Theirs", shared = ACCOUNT_B)
            val milk = item("milk")
            val theirRice = item("their rice")
            store.insertList(pantry, listOf(milk, item("eggs", order = 1), item("rice", order = 2)))
            store.insertList(shopping, listOf(item("milk row").copy(sameItemId = milk.id), item("bread", order = 1)))
            store.insertList(theirs, listOf(theirRice, item("their row", order = 1).copy(sameItemId = theirRice.id)))

            val linked = store.linkedItems(ACCOUNT_A).first()

            assertEquals(
                mapOf(pantry.key to listOf("milk"), shopping.key to listOf("milk row")),
                linked.mapValues { (_, rows) -> rows.map { it.name } },
            )
        }

    @Test
    fun `date reminders read the items with details on Home's lists and below them`() =
        runTest {
            val home = list("Home")
            val holiday = trip("Holiday")
            val holidayStop = stop(holiday)
            val old = trip("Old trip", archived = true)

            fun dated(name: String) = item(name).copy(factsJson = "{}")
            store.insertList(home, listOf(dated("voucher"), item("milk", order = 1)))
            store.insertList(holiday, emptyList())
            store.insertList(holidayStop, listOf(dated("museum")))
            store.insertList(old, emptyList())
            store.insertList(stop(old), listOf(dated("gone")))
            store.insertList(list("Template", template = true), listOf(dated("template")))
            store.insertList(list("Archived", archived = true), listOf(dated("archived")))
            store.insertList(list("Theirs", shared = ACCOUNT_B), listOf(dated("theirs")))

            val read = store.datedItems(ACCOUNT_A).first()

            assertEquals(
                setOf("voucher" to "Home", "museum" to "Holiday stop"),
                read.map { (item, list) -> item.name to list.name }.toSet(),
            )
            assertEquals(2, read.size)
        }
}
