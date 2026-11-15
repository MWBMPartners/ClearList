package com.mwbm.clearlist.startup

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.LeaveAlarm
import com.mwbm.clearlist.core.data.NowNextNotices
import com.mwbm.clearlist.core.featureslogic.LeaveNotices
import com.mwbm.clearlist.core.platform.AndroidNowNext
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.Duration
import java.time.Instant
import javax.inject.Inject

/**
 * Now and next's leave-by alarm through [NowNextReceiver] (M9a §2.6): armed through the platform class, fired through
 * Robolectric's [ShadowAlarmManager], the receiver posts "Leave in N min for ..." on the Trip leave channel under the
 * plan's tag, and records it as delivered. No real alarm is set.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(AndroidJUnit4::class)
class NowNextReceiverTest {
    @get:Rule
    val hilt = HiltAndroidRule(this)

    @Inject lateinit var notices: NowNextNotices

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val alarmManager by lazy { context.getSystemService(AlarmManager::class.java) }
    private val notifications by lazy { context.getSystemService(NotificationManager::class.java) }
    private val platform by lazy { AndroidNowNext(context, NowNextReceiver::class.java) }

    @Before
    fun inject() {
        hilt.inject()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun reset() {
        ShadowAlarmManager.reset()
    }

    private fun alarm(
        planId: String,
        leaveIn: Duration,
        startIn: Duration,
    ): LeaveAlarm {
        val now = Instant.now()
        return LeaveAlarm(
            id = LeaveNotices.PREFIX + planId,
            fireAt = now.plus(leaveIn).minus(Duration.ofMinutes(10)),
            leaveBy = now.plus(leaveIn),
            start = now.plus(startIn),
            name = "Tower of London",
            body = "14 min walking · starts 11:00",
            rootId = "11111111-1111-1111-1111-111111111111",
            stopId = "22222222-2222-2222-2222-222222222222",
            day = "2026-06-02",
        )
    }

    private fun waitFor(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 10_000
        while (!condition()) {
            check(System.currentTimeMillis() < deadline) { "timed out" }
            MainLooper.idleFor(Duration.ofMillis(50))
            Thread.sleep(10)
        }
    }

    @Test
    fun `a leave-by alarm posts its notice`() {
        val plan = alarm("plan-1", leaveIn = Duration.ofMinutes(10), startIn = Duration.ofMinutes(40))
        platform.arm(plan)
        val armed = shadowOf(alarmManager).scheduledAlarms.single()
        assertEquals(AlarmManager.RTC_WAKEUP, armed.getType())
        assertEquals(plan.fireAt.toEpochMilli(), armed.triggerAtMs)

        shadowOf(alarmManager).fireAlarm(armed)
        MainLooper.idle()

        val posted = notifications.activeNotifications.single()
        assertEquals(plan.id, posted.tag)
        assertEquals(7, posted.id)
        assertEquals("trip_leave", posted.notification.channelId)
        assertTrue(
            posted.notification.extras
                .getString(NotificationCompat.EXTRA_TITLE)!!
                .startsWith("Leave in "),
        )
        assertTrue(
            posted.notification.extras
                .getString(NotificationCompat.EXTRA_TITLE)!!
                .endsWith(" min for Tower of London"),
        )
        assertEquals("14 min walking · starts 11:00", posted.notification.extras.getString(NotificationCompat.EXTRA_TEXT))
        // The tap opens the plan's day in the app.
        val tap = shadowOf(posted.notification.contentIntent).savedIntent
        assertEquals("com.mwbm.clearlist.MainActivity", tap.component?.className)
        // And the plan is recorded as delivered, keyed by its start.
        waitFor { notices.fired.isNotEmpty() }
        assertEquals(mapOf("plan-1" to plan.start.epochSecond), notices.fired)
    }

    @Test
    fun `a leave-by alarm for a plan that has started posts nothing but is still recorded`() {
        val plan = alarm("plan-2", leaveIn = Duration.ofMinutes(-20), startIn = Duration.ofMinutes(-5))
        platform.arm(plan)
        shadowOf(alarmManager).fireAlarm(shadowOf(alarmManager).scheduledAlarms.single())
        MainLooper.idle()

        assertTrue(notifications.activeNotifications.isEmpty())
        waitFor { notices.fired.isNotEmpty() }
        assertEquals(mapOf("plan-2" to plan.start.epochSecond), notices.fired)
    }

    @Test
    fun `an intent that is not a leave reminder posts nothing`() {
        val receiver = NowNextReceiver()
        receiver.notices = notices
        receiver.onReceive(context, Intent(AndroidNowNext.LEAVE_ACTION))
        MainLooper.idle()
        assertFalse(notifications.activeNotifications.isNotEmpty())
        assertTrue(notices.fired.isEmpty())
    }
}
