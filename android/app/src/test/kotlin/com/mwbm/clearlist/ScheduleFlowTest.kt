package com.mwbm.clearlist

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.DueReminders
import com.mwbm.clearlist.core.data.ListReminders
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.RecurrenceFrequency
import com.mwbm.clearlist.core.platform.AlarmManagerDueReminderAlarms
import com.mwbm.clearlist.di.ApplicationScope
import com.mwbm.clearlist.startup.AppStartupSteps
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlarmManager
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import javax.inject.Inject

/**
 * Schedule & Reminders on the app's Hilt graph (M12n): More ▸ Schedule & Reminders makes Groceries repeat daily and
 * remind; its reset and reminder are armed as AlarmManager alarms at their next times; when the reset's goes off "🛒
 * Groceries" / "Your list has reset — …" is posted on Reminders, its tap opening the list, and the next day's is
 * armed; the foreground pass un-ticks what was ticked before a reset that came due; ticking everything cancels the
 * reminder; a reboot re-arms them.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class, qualifiers = "en-rGB")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class ScheduleFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    /** Closes the Activity once the Compose test has ended. */
    @get:Rule(order = 1)
    val activity =
        object : ExternalResource() {
            override fun after() {
                scenario?.close()
            }
        }

    @get:Rule(order = 2)
    val compose = createEmptyComposeRule()

    @Inject lateinit var settings: AppSettings

    @Inject lateinit var lists: ClearListDao

    @Inject lateinit var store: ListStore

    @Inject lateinit var listReminders: dagger.Lazy<ListReminders>

    @Inject lateinit var repository: dagger.Lazy<ListRepository>

    @Inject lateinit var steps: dagger.Lazy<AppStartupSteps>

    @Inject
    @ApplicationScope
    lateinit var scope: CoroutineScope

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val alarmManager by lazy { context.getSystemService(AlarmManager::class.java) }
    private val notifications by lazy { context.getSystemService(NotificationManager::class.java) }
    private var scenario: ActivityScenario<MainActivity>? = null
    private var following: Job? = null

    @Before
    fun inject() {
        hilt.inject()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun stop() {
        following?.cancel()
        ShadowAlarmManager.reset()
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            condition()
        }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun settled() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DueReminders.SETTLE.inWholeMilliseconds + 100))

    /** The alarms armed now, soonest first. */
    private fun alarms() = shadowOf(alarmManager).scheduledAlarms.sortedBy { it.triggerAtMs }

    private fun groceries(): ClearList = runBlocking { lists.allLists() }.single().toDomain()

    /** The starter Groceries, opened by its link, its notices followed as ClearlistApp follows them. */
    private fun openGroceries() {
        following = listReminders.get().follow(scope)
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=${groceries().id}"))) }
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun pick(
        row: String,
        choice: String,
    ) {
        compose.onNode(hasText(row) and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.DropdownList)).performClick()
        compose.onNodeWithText(choice).performClick()
        compose.waitForIdle()
    }

    @Test
    fun `a daily schedule set in the sheet arms its reset and reminder, which post on Reminders and re-arm`() {
        openGroceries()
        // A thing to tick, so the reminder has something left.
        runBlocking { repository.get().addItem(groceries(), ListItem(name = "Tea")) }
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Schedule & Reminders").performClick()
        waitFor { shows("Recurring reset") }
        pick("Repeat", "Daily")
        compose.onNodeWithText("Remind me to finish").performClick()
        waitFor { groceries().let { it.recurrence == RecurrenceFrequency.DAILY && it.reminderEnabled } }
        compose.onNodeWithText("Done").performClick()
        waitFor { !shows("Recurring reset") }

        settled()
        waitFor { alarms().size == 2 }
        val zone = ZoneId.systemDefault()

        // Each alarm by the notice it carries: which goes off first depends on the time of day the test runs (after
        // 17:00 the reminder's next is tomorrow, after the reset's today).
        // Robolectric 4.17's ScheduledAlarm has only its deprecated `operation` field for the alarm's intent.
        @Suppress("DEPRECATION")
        val byNotice = alarms().associateBy { AlarmManagerDueReminderAlarms.notice(shadowOf(it.operation).savedIntent)?.first }
        val reminder = byNotice.getValue(ListNotifications.reminderId(groceries().id))
        val reset = byNotice.getValue(ListNotifications.resetId(groceries().id))
        val today = Instant.now().atZone(zone).toLocalDate()

        fun next(hour: Int) =
            today.atTime(hour, 0).atZone(zone).toInstant().let {
                if (it >
                    Instant.now()
                ) {
                    it
                } else {
                    today
                        .plusDays(1)
                        .atTime(hour, 0)
                        .atZone(zone)
                        .toInstant()
                }
            }
        assertEquals(next(17).toEpochMilli(), reminder.triggerAtMs)
        assertEquals(next(20).toEpochMilli(), reset.triggerAtMs)
        val list = groceries()
        assertEquals(
            setOf(ListNotifications.resetId(list.id), ListNotifications.reminderId(list.id)),
            listReminders
                .get()
                .armed
                .map { it.id }
                .toSet(),
        )

        // The reset's alarm goes off: posted on Reminders, its tap opening Groceries, and the next one armed.
        shadowOf(alarmManager).fireAlarm(reset)
        shadowOf(Looper.getMainLooper()).idle()
        val posted = notifications.activeNotifications.single().notification
        assertEquals("reminders", posted.channelId)
        assertEquals("${list.emoji} Groceries", posted.extras.getString(NotificationCompat.EXTRA_TITLE))
        assertEquals("Your list has reset — time to get everything ready.", posted.extras.getString(NotificationCompat.EXTRA_TEXT))
        assertEquals("com.mwbm.clearlist.MainActivity", shadowOf(posted.contentIntent).savedIntent.component?.className)
        waitFor { alarms().size == 2 }

        // Everything ticked: the reminder goes, the reset stays.
        waitFor { compose.onAllNodesWithTag("item-toggle-Tea").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("item-toggle-Tea").performClick()
        settled()
        waitFor { alarms().size == 1 }
        assertEquals(listOf(ListNotifications.resetId(list.id)), listReminders.get().armed.map { it.id })
    }

    @Test
    fun `the foreground pass un-ticks what was ticked before a reset that came due, and a reboot re-arms`() {
        openGroceries()
        val now = Instant.now()
        runBlocking {
            val tea = repository.get().addItem(groceries(), ListItem(name = "Tea"))!!
            repository.get().toggle(groceries(), tea.id)
            // Its reset clock last ran two days ago: last night's reset is due.
            repository.get().editList(groceries()) {
                it.copy(recurrence = RecurrenceFrequency.DAILY, recurrenceHour = 0, lastResetAt = now.minus(Duration.ofDays(2)))
            }
            // Ticked before that reset.
            store.edit(groceries().key) { current ->
                items().forEach { saveItem(it.copy(checkedAt = now.minus(Duration.ofDays(2)))) }
                current
            }
            steps.get().reconcileNotifications()
        }
        waitFor { runBlocking { store.items(groceries().key) }.none { it.isChecked } }
        assertTrue(groceries().lastResetAt!! > now.minusSeconds(60))

        ShadowAlarmManager.reset()
        context.sendBroadcast(Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(context.packageName))
        shadowOf(Looper.getMainLooper()).idle()
        waitFor { alarms().any { it.triggerAtMs > now.toEpochMilli() } }
        assertFalse(alarms().isEmpty())
    }
}
