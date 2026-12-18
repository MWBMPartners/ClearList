package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Ports of iOS Cycle1HomeTests' delete-with-Undo tests and
 * PendingItemDeleteTests' `recordAndClear`, plus the windows' timing and
 * shared-list and item cases.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DeleteWithUndoTest {
    private class FakeLists(
        vararg lists: ClearList,
    ) : ListDeletionPort {
        val stored = lists.associateBy { it.id }.toMutableMap()
        val sharedCalls = mutableListOf<String>()
        var serverAnswer: CompletableDeferred<Unit>? = null

        val names: List<String> get() = stored.values.map { it.name }.sorted()

        override fun isAvailable(list: ClearList) = list.id in stored

        val personalCalls = mutableListOf<String>()

        override fun deletePersonal(list: ClearList) {
            personalCalls += list.name
            stored -= list.id
        }

        override suspend fun deleteShared(list: ClearList) {
            sharedCalls += list.name
            serverAnswer?.await()
            stored -= list.id
        }
    }

    private fun list(
        name: String,
        permanent: Boolean = false,
        role: ShareRole? = null,
    ) = ClearList(
        name = name,
        emoji = "🛒",
        listType = ListType.GROCERY,
        accentColorHex = "#34C759",
        isPermanent = permanent,
        isSharedRemotely = role != null,
        shareRole = role,
    )

    private fun TestScope.wait(duration: kotlin.time.Duration) {
        advanceTimeBy(duration.inWholeMilliseconds)
        runCurrent()
    }

    @Test
    fun `deleting hides the list until undo or the window ends`() =
        runTest {
            val weekly = list("Weekly shop")
            val party = list("Party")
            val lists = FakeLists(weekly, party)
            val deleter = ListDeleter(this, lists)

            deleter.delete(weekly)
            assertTrue(deleter.isHidden(weekly))
            assertEquals(
                "Deleted \u201CWeekly shop\u201D",
                deleter.state.value.pending
                    ?.message,
            )
            assertEquals(
                "Deleted \u201CWeekly shop\u201D. Undo available.",
                deleter.state.value.pending
                    ?.announcement,
            )
            deleter.undo()
            assertFalse(deleter.isHidden(weekly))
            assertNull(deleter.state.value.pending)
            assertEquals(listOf("Party", "Weekly shop"), lists.names)

            // One Undo at a time: a second deletion lets the first go ahead.
            deleter.delete(party)
            deleter.delete(weekly)
            assertEquals(listOf("Weekly shop"), lists.names)
            assertEquals(setOf(weekly.id), deleter.state.value.hiddenIds)

            deleter.commit()
            assertTrue(lists.names.isEmpty())
            assertTrue(
                deleter.state.value.hiddenIds
                    .isEmpty(),
            )
            assertNull(deleter.state.value.pending)
        }

    @Test
    fun `permanent lists are never deleted`() =
        runTest {
            val staples = list("Staples", permanent = true)
            val deleter = ListDeleter(this, FakeLists(staples))
            deleter.delete(staples)
            assertNull(deleter.state.value.pending)
            assertFalse(deleter.isHidden(staples))
        }

    @Test
    fun `undo message says what happens to a shared list`() {
        val weekly = list("Weekly shop")
        assertEquals("Deleted \u201CWeekly shop\u201D", ListDeleter.message(weekly))
        assertEquals(
            "Deleted \u201CWeekly shop\u201D and stopped sharing",
            ListDeleter.message(weekly.copy(isSharedRemotely = true, shareRole = ShareRole.OWNER)),
        )
        assertEquals(
            "Left \u201CWeekly shop\u201D",
            ListDeleter.message(weekly.copy(isSharedRemotely = true, shareRole = ShareRole.EDITOR)),
        )
        assertEquals(
            "Left \u201CWeekly shop\u201D",
            ListDeleter.message(weekly.copy(isSharedRemotely = true, shareRole = ShareRole.VIEWER)),
        )
        assertEquals("Left \u201CWeekly shop\u201D", ListDeleter.message(weekly.copy(isSharedRemotely = true, shareRole = null)))
        assertEquals(
            "Deleted \u201CWeekly shop\u201D",
            ListDeleter.message(weekly.copy(isSharedRemotely = true, shareRole = ShareRole.REVOKED)),
        )
        // The role alone, without a shared copy, is a personal list.
        assertEquals("Deleted \u201CWeekly shop\u201D", ListDeleter.message(weekly.copy(shareRole = ShareRole.OWNER)))
    }

    @Test
    fun `the deletion runs when the six second window ends`() =
        runTest {
            val weekly = list("Weekly shop")
            val lists = FakeLists(weekly)
            val deleter = ListDeleter(this, lists)
            deleter.delete(weekly)
            wait(ListDeleter.UNDO_WINDOW - kotlin.time.Duration.parse("1ms"))
            assertEquals(listOf("Weekly shop"), lists.names)
            wait(kotlin.time.Duration.parse("1ms"))
            assertTrue(lists.names.isEmpty())
            assertNull(deleter.state.value.pending)
            assertFalse(deleter.isHidden(weekly))

            // Undo stops the timer.
            val party = list("Party")
            lists.stored[party.id] = party
            deleter.delete(party)
            deleter.undo()
            wait(ListDeleter.UNDO_WINDOW * 2)
            assertEquals(listOf("Party"), lists.names)
        }

    @Test
    fun `a shared list stays hidden until the server answers`() =
        runTest {
            val shared = list("Flat", role = ShareRole.EDITOR)
            val lists = FakeLists(shared).apply { serverAnswer = CompletableDeferred() }
            val deleter = ListDeleter(this, lists)
            deleter.delete(shared)
            deleter.commit()
            runCurrent()
            assertEquals(listOf("Flat"), lists.sharedCalls)
            assertNull(deleter.state.value.pending)
            assertTrue(deleter.isHidden(shared))
            lists.serverAnswer!!.complete(Unit)
            runCurrent()
            assertFalse(deleter.isHidden(shared))
            assertTrue(lists.names.isEmpty())
            assertNull(deleter.state.value.errorMessage)
        }

    @Test
    fun `a shared list the server refuses comes back with a message`() =
        runTest {
            val shared = list("Flat", role = ShareRole.OWNER)
            val lists =
                object : ListDeletionPort by FakeLists(shared) {
                    override suspend fun deleteShared(list: ClearList): Unit = throw IOException("You're offline.")
                }
            val deleter = ListDeleter(this, lists)
            deleter.delete(shared)
            deleter.commit()
            runCurrent()
            assertFalse(deleter.isHidden(shared))
            assertEquals("\u201CFlat\u201D is still on this device. Check your connection and try again.", deleter.state.value.errorMessage)
            deleter.dismissError()
            assertNull(deleter.state.value.errorMessage)
        }

    @Test
    fun `a list sync removed during the window needs nothing more`() =
        runTest {
            val shared = list("Flat", role = ShareRole.EDITOR)
            val personal = list("Mine")
            val lists = FakeLists(shared, personal)
            val deleter = ListDeleter(this, lists)
            deleter.delete(shared)
            lists.stored -= shared.id
            deleter.commit()
            runCurrent()
            assertTrue(lists.sharedCalls.isEmpty())
            assertFalse(deleter.isHidden(shared))

            // Gone after the window ended but before the server call ran.
            val other = list("Other flat", role = ShareRole.EDITOR)
            lists.stored[other.id] = other
            deleter.delete(other)
            deleter.commit()
            lists.stored -= other.id
            runCurrent()
            assertTrue(lists.sharedCalls.isEmpty())
            assertFalse(deleter.isHidden(other))

            // A personal list sync removed isn't deleted again.
            val mine = list("Mine too")
            lists.stored[mine.id] = mine
            deleter.delete(mine)
            lists.stored -= mine.id
            deleter.commit()
            assertTrue(lists.personalCalls.isEmpty())

            // Already gone when deleted: nothing to undo.
            lists.stored -= personal.id
            deleter.delete(personal)
            assertNull(deleter.state.value.pending)
        }

    // Items

    @Test
    fun `record and clear`() {
        val record = PendingItemDelete(InMemoryPreferenceStore())
        val id = UUID.randomUUID()
        record.record(id)
        assertEquals(id, record.recordedId)
        record.clear()
        assertNull(record.recordedId)
    }

    @Test
    fun `an interrupted item deletion is finished once at launch`() {
        val store = InMemoryPreferenceStore()
        val id = UUID.randomUUID()
        PendingItemDelete(store).record(id)
        // Stored like iOS's `uuidString`.
        assertEquals(id.toString().uppercase(), store.getString(PendingItemDelete.KEY))
        val relaunched = PendingItemDelete(store)
        assertEquals(id, relaunched.takeInterrupted())
        assertNull(relaunched.takeInterrupted())
        store.putString(PendingItemDelete.KEY, "not a uuid")
        assertNull(relaunched.takeInterrupted())
        assertNull(store.getString(PendingItemDelete.KEY))
    }

    private class FakeItems(
        vararg items: ListItem,
    ) : ItemDeletionPort {
        val stored = items.associateBy { it.id }.toMutableMap()

        override fun isAvailable(item: ListItem) = item.id in stored

        val deleted = mutableListOf<String>()

        override fun delete(item: ListItem) {
            deleted += item.name
            stored -= item.id
        }
    }

    @Test
    fun `an item is deleted when its four second window ends, unless undone`() =
        runTest {
            val milk = ListItem(name = "Milk")
            val eggs = ListItem(name = "Eggs")
            val items = FakeItems(milk, eggs)
            val store = InMemoryPreferenceStore()
            val undo = ItemDeleteUndo(this, items, PendingItemDelete(store))

            assertTrue(undo.delete(milk, listIsReadOnly = false))
            assertEquals(milk, undo.pending.value)
            assertEquals("Deleted \u201CMilk\u201D", ItemDeleteUndo.message(milk))
            assertEquals(milk.id, PendingItemDelete(store).recordedId)
            wait(ItemDeleteUndo.UNDO_WINDOW - kotlin.time.Duration.parse("1ms"))
            assertTrue(milk.id in items.stored)
            wait(kotlin.time.Duration.parse("1ms"))
            assertFalse(milk.id in items.stored)
            assertNull(undo.pending.value)
            assertNull(PendingItemDelete(store).recordedId)

            undo.delete(eggs, listIsReadOnly = false)
            assertEquals(eggs, undo.undo())
            assertNull(PendingItemDelete(store).recordedId)
            wait(ItemDeleteUndo.UNDO_WINDOW * 2)
            assertTrue(eggs.id in items.stored)
            assertNull(undo.undo())
        }

    @Test
    fun `item undo refuses view-only lists and finishes the previous deletion first`() =
        runTest {
            val milk = ListItem(name = "Milk")
            val eggs = ListItem(name = "Eggs")
            val items = FakeItems(milk, eggs)
            val undo = ItemDeleteUndo(this, items, PendingItemDelete(InMemoryPreferenceStore()))
            assertFalse(undo.delete(milk, listIsReadOnly = true))
            assertNull(undo.pending.value)

            undo.delete(milk, listIsReadOnly = false)
            undo.delete(eggs, listIsReadOnly = false)
            assertFalse(milk.id in items.stored)
            assertEquals(eggs, undo.pending.value)

            // A collaborator deleted it meanwhile: nothing to bring back or delete.
            items.stored -= eggs.id
            assertNull(undo.undo())
            assertNull(undo.pending.value)
            assertFalse(undo.delete(eggs, listIsReadOnly = false))

            // Gone when the window ends: nothing to delete.
            val ham = ListItem(name = "Ham")
            items.stored[ham.id] = ham
            undo.delete(ham, listIsReadOnly = false)
            items.stored -= ham.id
            undo.commit()
            assertEquals(listOf("Milk"), items.deleted)
            assertNull(undo.pending.value)
        }
}
