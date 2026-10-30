package com.mwbm.clearlist.feature.listdetail

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.ListScheduleForm
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.model.ShareRole
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Schedule & Reminders on the list screen's view model (iOS `ListScheduleSheet` writing the list, then `apply`), over
 * Room and the real engine: each change is written to the list as stored, marking it updated, with the screen's time;
 * the screen offers it, with its tick, where iOS's More does; nothing on a view-only copy or a template.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ListDetailScheduleViewModelTest : ViewModelTestBase() {
    private val packing = groceries.copy(id = id(6), name = "Packing", listType = ListType.PACKING)

    @Test
    fun `each change is written to the list as stored, marking it updated, and More shows it's set`() =
        runTest {
            val screen = screen(packing) { it.insertList(packing, emptyList()) }
            assertTrue(screen.content.offersSchedule)
            assertFalse(screen.content.hasSchedule)

            screen.vm.editSchedule { list, at -> ListScheduleForm.repeating(list, RecurrenceFrequency.WEEKLY, at) }
            runCurrent()
            screen.vm.editSchedule { list, _ -> list.copy(recurrenceWeekday = 6, recurrenceHour = 7, recurrenceMinute = 15) }
            runCurrent()
            val stored = checkNotNull(screen.store.list(packing.key))
            assertEquals(RecurrenceFrequency.WEEKLY, stored.recurrence)
            assertEquals(6, stored.recurrenceWeekday)
            assertEquals(7, stored.recurrenceHour)
            assertEquals(15, stored.recurrenceMinute)
            assertEquals(now, stored.lastResetAt)
            assertEquals(now, stored.updatedAt)
            assertTrue(screen.content.hasSchedule)
        }

    @Test
    fun `nothing is written on a view-only copy or a template, which More doesn't offer it for`() =
        runTest {
            val viewer = shared.copy(shareRole = ShareRole.VIEWER)
            val viewing = screen(viewer) { it.insertList(viewer, emptyList()) }
            assertFalse(viewing.content.offersSchedule)
            viewing.vm.editSchedule { list, _ -> list.copy(reminderEnabled = true) }
            runCurrent()
            assertFalse(checkNotNull(viewing.store.list(viewer.key)).reminderEnabled)

            val template = packing.copy(id = id(7), isTemplate = true)
            val templating = screen(template) { it.insertList(template, emptyList()) }
            assertFalse(templating.content.offersSchedule)
            templating.vm.editSchedule { list, _ -> list.copy(reminderEnabled = true) }
            runCurrent()
            assertFalse(checkNotNull(templating.store.list(template.key)).reminderEnabled)
        }

    @Test
    fun `a shared list's member can set a reminder, which stays on this device`() =
        runTest {
            val editor = shared.copy(shareRole = ShareRole.EDITOR)
            val screen = screen(editor) { it.insertList(editor, emptyList()) }
            assertTrue(screen.content.offersSchedule)
            backend.calls.clear()
            screen.vm.editSchedule { list, _ -> list.copy(reminderEnabled = true) }
            runCurrent()
            assertTrue(checkNotNull(screen.store.list(editor.key)).reminderEnabled)
            // Schedules aren't shared metadata (SYNC_SPEC §5.1): nothing goes to the server.
            assertEquals(emptyList<Any>(), backend.metadataPatches)
        }
}
