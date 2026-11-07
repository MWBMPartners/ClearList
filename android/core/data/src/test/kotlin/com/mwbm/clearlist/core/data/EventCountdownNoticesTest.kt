package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

/** The final-hour notification's decisions (iOS's Live Activity planner, review point 13) over a fake surface. */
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

    private val now = Instant.parse("2026-11-07T10:00:00Z")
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
            assertEquals(mapOf(far.id.toString().lowercase() to now.plusSeconds(3_600)), surface.alarms)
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
}
