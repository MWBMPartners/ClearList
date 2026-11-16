package com.mwbm.clearlist.feature.itemdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.sync.ListAlerts
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Notes alerts (M9d; SYNC_SPEC §8.3; iOS `noteAlerts`, ServicesSharedListSyncEngine.swift:740-753, and
 * `ListAlerts.itemNoted`): a note written in Item Details on a shared item that's another member's is sent as a
 * field patch after the 400 ms pause, and the member is told through `list-notify` (`noted`, with the item) once
 * the 20 s pause is over, each new note restarting it. Notes on the user's own items, nobody's, someone without the
 * app's, a blanked note, a personal list and a view-only copy tell nobody. Over Room with the real engine and alert
 * batcher, on the test scheduler's clock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ItemDetailNotesAlertsTest : ItemDetailTestBase() {
    private val jo = "0b7e9c1a-2d3f-4a5b-8c6d-7e8f9a0b1c2d"

    private fun ListItem.jos() = copy(assignedTo = "Jo", assignedToUserId = jo)

    /** Lets the engine's 400 ms pause pass and its requests finish. */
    private fun TestScope.afterThePause() {
        advanceTimeBy(SharedListSyncEngine.PUSH_DEBOUNCE + SharedListSyncEngine.PUSH_DEBOUNCE)
        runCurrent()
    }

    private fun TestScope.later(time: Duration) {
        advanceTimeBy(time)
        runCurrent()
    }

    @Test
    fun `a note on a member's item is sent, and they're told once the 20 s pause is over`() =
        runTest {
            val sheet = sheet(shared, milk.jos())

            // Typed a key at a time, as the field reports it.
            for (typed in listOf("t", "th", "the oat one")) sheet.vm.setNotes(typed)
            runCurrent()
            afterThePause()
            val (patched, fields) = backend.patches.single()
            assertEquals(milk.id, patched)
            assertEquals(setOf("notes"), fields.keys)
            assertEquals(JsonPrimitive("the oat one"), fields["notes"])

            later(ListAlerts.GIVEN_PAUSE - 1.seconds)
            assertTrue(notified.isEmpty())
            later(1.seconds)
            assertEquals(listOf(Triple(shared.id, ListAlertKind.NOTED, listOf(milk.id))), notified)
        }

    @Test
    fun `writing more restarts the pause, and one alert names the item`() =
        runTest {
            val sheet = sheet(shared, milk.jos())

            sheet.vm.setNotes("Semi")
            afterThePause()
            later(15.seconds)
            sheet.vm.setNotes("Semi-skimmed")
            afterThePause()
            assertEquals(2, backend.patches.size)

            // Twenty seconds after the first note: the second one started the pause again.
            later(5.seconds)
            assertTrue(notified.isEmpty())
            later(ListAlerts.GIVEN_PAUSE)
            assertEquals(listOf(Triple(shared.id, ListAlertKind.NOTED, listOf(milk.id))), notified)
            later(ListAlerts.GIVEN_PAUSE * 3)
            assertEquals(1, notified.size)
        }

    @Test
    fun `notes on your own item, nobody's, or someone's without the app are sent but tell nobody`() =
        runTest {
            val mine = milk.copy(assignedTo = "Xavi", assignedToUserId = account)
            val nobodys = flour
            val grandmas = ListItem(id = id(12), name = "Eggs", assignedTo = "Grandma", sortOrder = 2, createdAt = t0)
            val sheet = sheet(shared, mine, others = listOf(nobodys, grandmas))

            sheet.vm.setNotes("Semi")
            val second = sheet.open(nobodys.id)
            val third = sheet.open(grandmas.id)
            runCurrent()
            second.vm.setNotes("Strong white")
            third.vm.setNotes("Free range")
            runCurrent()
            afterThePause()
            assertEquals(setOf(mine.id, nobodys.id, grandmas.id), backend.patches.map { it.first }.toSet())

            later(ListAlerts.GIVEN_PAUSE * 3)
            assertEquals(emptyList<Any>(), notified)
        }

    @Test
    fun `emptying or blanking a member's note tells nobody`() =
        runTest {
            val sheet = sheet(shared, milk.jos().copy(notes = "Semi"))

            sheet.vm.setNotes("")
            afterThePause()
            assertEquals(JsonNull, backend.patches.single().second["notes"])
            sheet.vm.setNotes(" \n ")
            afterThePause()
            // Blank to Swift's `.whitespacesAndNewlines` too, though not to Kotlin's `isBlank`.
            sheet.vm.setNotes("\u0085")
            afterThePause()
            assertEquals(3, backend.patches.size)

            later(ListAlerts.GIVEN_PAUSE * 3)
            assertEquals(emptyList<Any>(), notified)
        }

    @Test
    fun `changing something else on a member's item with a note tells nobody`() =
        runTest {
            val sheet = sheet(shared, milk.jos().copy(notes = "Semi"))

            sheet.vm.increaseQuantity()
            afterThePause()
            // Only the amount goes: the note is as it was.
            val (_, fields) = backend.patches.single()
            assertEquals(setOf("quantity"), fields.keys)

            later(ListAlerts.GIVEN_PAUSE * 3)
            assertEquals(emptyList<Any>(), notified)
        }

    @Test
    fun `a personal list's note, and a view-only copy, tell nobody`() =
        runTest {
            val personal = sheet(groceries, milk.copy(assignedTo = "Sam"))
            personal.vm.setNotes("Semi")
            val viewOnly = sheet(viewer, milk.jos())
            viewOnly.vm.setNotes("Semi")
            afterThePause()

            later(ListAlerts.GIVEN_PAUSE * 3)
            assertTrue(backend.patches.isEmpty())
            assertEquals(emptyList<Any>(), notified)
        }
}
