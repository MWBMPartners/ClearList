package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.DueReminderAlarms
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.ListReminders
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListScheduleResets
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.database.Fixtures.T0
import com.mwbm.clearlist.core.database.Fixtures.id
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Port of iOS `ReminderScheduleTests.reconcileResetsADueListOnceAndRearmsItsSchedules` (ReminderScheduleTests.swift, TB6 IOS-T37) on
 * Room. iOS's foreground `NotificationService.reconcile` resets what came due and re-arms every schedule in one pass; Android's
 * foreground step runs [ListScheduleResets.reconcile] and then [ListReminders.refresh] (AppStartupSteps), here over the real store,
 * repository and engine with a fake alarm manager.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ReminderReconcilePortTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val opened = mutableListOf<ClearlistDatabase>()
    private val now: Instant = Instant.parse("2026-10-28T21:00:00Z")
    private val utc: ZoneId = ZoneOffset.UTC

    private class FakeAlarms : DueReminderAlarms {
        val armed = linkedMapOf<String, ListNotifications.DueReminder>()

        override fun arm(reminder: ListNotifications.DueReminder) {
            armed[reminder.id] = reminder
        }

        override fun cancel(id: String) {
            armed.remove(id)
        }
    }

    @After
    fun close() {
        opened.forEach { it.close() }
    }

    @Test
    fun reconcileResetsADueListOnceAndRearmsItsSchedules() =
        runTest {
            val db = inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler)).also { opened += it }
            val store = RoomListStore(db)
            val due =
                ClearList(
                    id = id(1),
                    name = "Chores",
                    listType = ListType.TODO,
                    recurrence = RecurrenceFrequency.DAILY,
                    recurrenceHour = 6,
                    recurrenceMinute = 0,
                    lastResetAt = now.minus(Duration.ofDays(3)),
                    createdAt = T0,
                    updatedAt = T0,
                )
            val bins = ListItem(id = id(10), name = "Bins", isChecked = true, checkedAt = now.minus(Duration.ofDays(1)), sortOrder = 0)
            val plain = ClearList(id = id(2), name = "Plain", listType = ListType.TODO, createdAt = T0, updatedAt = T0)
            store.insertList(due, listOf(bins))
            store.insertList(plain, emptyList())

            val auth =
                AuthClient(
                    SupabaseConfig("https://example.invalid", "anon"),
                    HttpTransport { _, _ -> HttpResponse(500, "") },
                    InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, ACCOUNT_A.uppercase())),
                    backgroundScope,
                )
            val backend = FakeBackend().apply { offline = true }
            val engine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope)
            engine.configure()
            runCurrent()
            val repository = ListRepository(store, engine, auth, clock = { now })
            val resets = ListScheduleResets(store::scheduledLists, { ACCOUNT_A }, repository, { now }, { utc })
            val alarms = FakeAlarms()
            val reminders = ListReminders(store::scheduledLists, flowOf(ACCOUNT_A), alarms, InMemoryPreferenceStore(), { now }, { utc })

            // The foreground pass: what came due resets, then every schedule is armed again.
            assertEquals(1, resets.reconcile())
            runCurrent()
            reminders.refresh()
            assertFalse(store.items(due.key).single().isChecked)
            val stamp = checkNotNull(store.list(due.key)).lastResetAt
            assertEquals(now, stamp)
            assertEquals(listOf(ListNotifications.resetId(due.id)), alarms.armed.keys.toList())
            assertEquals(
                Instant.parse("2026-10-29T06:00:00Z"),
                alarms.armed.values
                    .single()
                    .at,
            )

            // Idempotent: a second pass finds nothing new due.
            repository.toggle(checkNotNull(store.list(due.key)), bins.id)
            runCurrent()
            assertTrue(store.items(due.key).single().isChecked)
            assertEquals(0, resets.reconcile())
            runCurrent()
            reminders.refresh()
            assertTrue(store.items(due.key).single().isChecked)
            assertEquals(stamp, store.list(due.key)?.lastResetAt)
            assertEquals(listOf(ListNotifications.resetId(due.id)), alarms.armed.keys.toList())
        }
}
