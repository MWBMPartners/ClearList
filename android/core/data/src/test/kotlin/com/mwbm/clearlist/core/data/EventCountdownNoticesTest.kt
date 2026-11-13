package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.TripLayout
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

/** The final-hour notification's decisions (iOS's Live Activity planner, review point 13) over a fake surface. */
@OptIn(ExperimentalCoroutinesApi::class)
class EventCountdownNoticesTest {
    private class FakeSurface : EventCountdownSurface {
        val posted = linkedMapOf<String, CountdownEvent>()
        val alarms = linkedMapOf<String, Instant>()
        val calls = mutableListOf<String>()

        override fun post(event: CountdownEvent) {
            posted[event.id] = event
            calls += "post ${event.id}"
        }

        override fun cancel(id: String) {
            posted.remove(id)
            calls += "cancel $id"
        }

        override fun arm(
            id: String,
            at: Instant,
        ) {
            alarms[id] = at
        }

        override fun disarm(id: String) {
            alarms.remove(id)
        }
    }

    private var now = Instant.parse("2026-11-07T10:00:00Z")
    private val prefs = InMemoryPreferenceStore()
    private val surface = FakeSurface()
    private val lists = MutableStateFlow<List<ClearList>>(emptyList())
    private val notices = EventCountdownNotices({ lists.map { it } }, MutableStateFlow("guest"), surface, prefs, { now })

    private fun list(
        name: String,
        inSeconds: Long?,
        archived: Boolean = false,
        template: Boolean = false,
    ) = ClearList(
        name = name,
        emoji = "🎉",
        eventDate = inSeconds?.let { now.plusSeconds(it) },
        isArchived = archived,
        isTemplate = template,
    )

    @Test
    fun `only the soonest event inside its last hour is posted, with the others armed for their T-60`() =
        runTest {
            val soon = list("Soon", 600)
            val later = list("Later", 1_800)
            val far = list("Far", 7_200)
            lists.value = listOf(far, later, soon)
            notices.refresh()
            assertEquals(setOf(soon.id.toString().lowercase()), surface.posted.keys)
            // The next T-60 (Far's), and the handover at the posted event's moment.
            assertEquals(
                mapOf(far.id.toString().lowercase() to now.plusSeconds(3_600), soon.id.toString().lowercase() to now.plusSeconds(600)),
                surface.alarms,
            )
        }

    @Test
    fun `an event moved out of the hour, cleared, archived or deleted takes the notification away`() =
        runTest {
            val soon = list("Soon", 600)
            lists.value = listOf(soon)
            notices.refresh()
            assertEquals(1, surface.posted.size)
            lists.value = listOf(soon.copy(eventDate = now.plusSeconds(7_200)))
            notices.refresh()
            assertEquals(0, surface.posted.size)
            lists.value = listOf(soon)
            notices.refresh()
            lists.value = listOf(soon.copy(eventDate = null))
            notices.refresh()
            assertEquals(0, surface.posted.size)
            lists.value = listOf(soon)
            notices.refresh()
            lists.value = listOf(soon.copy(isArchived = true))
            notices.refresh()
            assertEquals(0, surface.posted.size)
            lists.value = listOf(soon)
            notices.refresh()
            lists.value = emptyList()
            notices.refresh()
            assertEquals(0, surface.posted.size)
        }

    @Test
    fun `an archived or template list never counts, and a moved date updates in place`() =
        runTest {
            lists.value = listOf(list("Old", 100, archived = true), list("Tpl", 100, template = true))
            notices.refresh()
            assertEquals(emptyMap(), surface.posted)
            val soon = list("Soon", 600)
            lists.value = listOf(soon)
            notices.refresh()
            lists.value = listOf(soon.copy(eventDate = now.plusSeconds(900)))
            notices.refresh()
            assertEquals(now.plusSeconds(900), surface.posted.getValue(soon.id.toString().lowercase()).date)
            assertEquals(1, surface.posted.size)
        }

    @Test
    fun `a nearer event takes over from the one posted, and a restart still removes a stale one`() =
        runTest {
            val a = list("A", 1_800)
            val b = list("B", 600)
            lists.value = listOf(a)
            notices.refresh()
            lists.value = listOf(a, b)
            notices.refresh()
            assertEquals(setOf(b.id.toString().lowercase()), surface.posted.keys)
            // A new process over the same prefs.
            val again = EventCountdownNotices({ lists.map { it } }, MutableStateFlow("guest"), surface, prefs, { now })
            lists.value = emptyList()
            again.refresh()
            assertEquals(emptyMap(), surface.posted)
        }

    @Test
    fun `trip roots leave the event countdown`() =
        runTest {
            // A trip root's eventDate is an arbitrary noon on day 1: Now and next covers trips (M9a §2.8), so neither the root nor
            // its stops count down; an ordinary list's event still does.
            val root = ClearList(name = "Spring tour", emoji = "🧭", layout = TripLayout.ITINERARY, eventDate = now.plusSeconds(600))
            val stop =
                ClearList(
                    name = "London",
                    layout = TripLayout.ITINERARY,
                    parentListId = root.id,
                    rootListId = root.id,
                    eventDate = now.plusSeconds(600),
                )
            val plain = list("Birthday", 900)
            lists.value = listOf(root, stop, plain)
            notices.refresh()
            assertEquals(setOf(id(plain)), surface.posted.keys, "Only an ordinary event keeps its countdown")
            assertEquals(setOf(id(plain)), surface.alarms.keys)
        }

    private fun id(list: ClearList) = list.id.toString().lowercase()

    @Test
    fun `when the posted event passes the next one takes over (A 10 minutes out, B 30)`() =
        runTest {
            val a = list("A", 600)
            val b = list("B", 1_800)
            lists.value = listOf(b, a)
            notices.refresh()
            // Both are inside their last hour, A is nearer; B waits behind it, and A's moment is armed to hand over.
            assertEquals(setOf(id(a)), surface.posted.keys)
            assertEquals(mapOf(id(a) to a.eventDate), surface.alarms)
            now = a.eventDate!!
            notices.refresh()
            assertEquals(setOf(id(b)), surface.posted.keys)
            assertEquals(mapOf(id(b) to b.eventDate), surface.alarms)
            now = b.eventDate!!
            notices.refresh()
            assertEquals(emptyMap(), surface.posted)
            assertEquals(emptyMap(), surface.alarms)
        }

    @Test
    fun `only the next T-60 is armed, however many events lie ahead`() =
        runTest {
            val ahead = (1..40L).map { list("E$it", 3_600 + it * 3_600) }
            lists.value = ahead
            notices.refresh()
            assertEquals(mapOf(id(ahead[0]) to now.plusSeconds(3_600)), surface.alarms)
            // Once that one is posted the next T-60 is armed instead of it, and the posted one's moment too.
            now = now.plusSeconds(3_600)
            notices.refresh()
            assertEquals(setOf(id(ahead[0])), surface.posted.keys)
            assertEquals(
                mapOf(id(ahead[0]) to ahead[0].eventDate, id(ahead[1]) to now.plusSeconds(3_600)),
                surface.alarms,
            )
        }

    @Test
    fun `follow keeps the notification in step with the store and a changed account`() =
        runTest {
            val mine = list("Mine", 600)
            val theirs = list("Theirs", 900)
            val scope = MutableStateFlow("guest")
            val bySc = mapOf("guest" to flowOf(listOf(mine)), "acct" to flowOf(listOf(theirs)))
            val following = EventCountdownNotices({ bySc.getValue(it) }, scope, surface, prefs, { now })
            following.follow(backgroundScope)
            advanceTimeBy(DueReminders.SETTLE * 2)
            runCurrent()
            assertEquals(setOf(id(mine)), surface.posted.keys)
            scope.value = "acct"
            advanceTimeBy(DueReminders.SETTLE * 2)
            runCurrent()
            // The other account's list replaces it; the first account's notification and alarm are gone.
            assertEquals(setOf(id(theirs)), surface.posted.keys)
            assertEquals(mapOf(id(theirs) to theirs.eventDate), surface.alarms)
        }
}
