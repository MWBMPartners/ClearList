package com.mwbm.clearlist

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.DueReminderAlarms
import com.mwbm.clearlist.core.data.DueReminders
import com.mwbm.clearlist.core.data.ListRepository
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.NotificationPrompt
import com.mwbm.clearlist.core.data.SharedListStore
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ShareRole
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.PersistedAuthState
import com.mwbm.clearlist.core.network.SessionStore
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.di.ApplicationScope
import com.mwbm.clearlist.di.AssignmentsGraphTest
import com.mwbm.clearlist.di.TestServer
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
import java.util.UUID
import javax.inject.Inject

/**
 * Due reminders on the app's Hilt graph (M9e): a due date switched on in Item Details is armed as an alarm when the
 * sheet closes; when it goes off "⏰ …" is posted on Due items and its tap opens the list; ticking the item, deleting
 * it or giving it to someone else on a shared list cancels it; a reboot, a new time zone or clock and an update
 * re-arm them all. And a shared list's screen asks once for permission to post (iOS ViewsListDetailView.swift:458-462),
 * a personal list's never.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class DueRemindersFlowTest {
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

    @Inject lateinit var alarmsOnDevice: DueReminderAlarms

    // Lazily: they bring the auth client, which reads the stored session once, when it's made.
    @Inject lateinit var dueReminders: dagger.Lazy<DueReminders>

    @Inject lateinit var listRepository: dagger.Lazy<ListRepository>

    private val reminders get() = dueReminders.get()
    private val repository get() = listRepository.get()

    @Inject lateinit var prompt: NotificationPrompt

    @Inject lateinit var testServer: TestServer

    @Inject lateinit var sessions: SessionStore

    @Inject lateinit var sharedStore: SharedListStore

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

    /** ClearlistApp starts following the lists as the app starts; Hilt's tests run on HiltTestApplication instead. */
    private fun follow() {
        following = reminders.follow(scope)
    }

    @After
    fun stopFollowing() {
        following?.cancel()
        ShadowAlarmManager.reset()
    }

    /** Waits for [condition], running the main looper meanwhile: saved settings and Room results resume there. */
    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(10_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
            condition()
        }

    private fun tagShows(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** The alarms armed now, by when they go off. */
    private fun alarms() = shadowOf(alarmManager).scheduledAlarms.sortedBy { it.triggerAtMs }

    /** Lets the reminders' follower see the store settle. */
    private fun settled() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(DueReminders.SETTLE.inWholeMilliseconds + 100))

    /** The seeded Groceries, opened by its link. */
    private fun openGroceries(): ClearList {
        follow()
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
        val groceries = runBlocking { lists.allLists() }.single().toDomain()
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=${groceries.id}"))) }
        waitFor { tagShows("add-item") }
        return groceries
    }

    private fun add(name: String) {
        compose.onNodeWithTag("add-item").performTextInput(name)
        compose.onNodeWithTag("add-item").performImeAction()
        waitFor { tagShows("item-toggle-$name") }
    }

    private fun stored(name: String): ListItem =
        runBlocking {
            lists
                .allLists()
                .map { it.toDomain() }
                .flatMap { store.items(it.key) }
        }.single { it.name == name }

    @Test
    fun `a due date set in Item Details is armed as it closes, posts at its minute, and the notice opens the list`() {
        val groceries = openGroceries()
        add("Cake")
        compose.onNodeWithText("Cake").performClick()
        waitFor { tagShows("item-due-toggle") }
        compose.onNodeWithTag("item-due-toggle").performScrollTo().performClick()
        waitFor { stored("Cake").dueDate != null }
        val due = checkNotNull(stored("Cake").dueDate)
        compose.onNodeWithText("Done").performClick()
        waitFor { alarms().isNotEmpty() }

        val alarm = alarms().single()
        assertEquals(AlarmManager.RTC_WAKEUP, alarm.getType())
        // On its minute (6 pm, whole minutes in every zone the test runs in).
        assertEquals(due.toEpochMilli(), alarm.triggerAtMs)
        assertEquals(listOf(ListNotifications.dueId(stored("Cake").id)), reminders.armed.map { it.id })

        // It goes off: "⏰ …" on Due items, and the tap opens Groceries.
        shadowOf(alarmManager).fireAlarm(alarm)
        shadowOf(Looper.getMainLooper()).idle()
        val posted = notifications.activeNotifications.single().notification
        assertEquals("due_items", posted.channelId)
        assertEquals("⏰  Cake", posted.extras.getString(NotificationCompat.EXTRA_TITLE))
        assertEquals("Due now · ${groceries.emoji} Groceries", posted.extras.getString(NotificationCompat.EXTRA_TEXT))
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor { tagShows("list-Groceries") }
        val tap = shadowOf(posted.contentIntent).savedIntent
        assertEquals("com.mwbm.clearlist.MainActivity", tap.component?.className)
        scenario!!.onActivity { it.onNewIntent(tap) }
        waitFor { tagShows("add-item") && tagShows("item-toggle-Cake") }
    }

    @Test
    fun `ticking or deleting a due item cancels its reminder`() {
        openGroceries()
        add("Cake")
        add("Candles")
        val groceries = runBlocking { lists.allLists() }.single().toDomain()
        val tomorrow = Instant.now().plus(Duration.ofDays(1)).truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
        runBlocking {
            for (name in listOf("Cake", "Candles")) repository.editItem(groceries, stored(name).id) { it.copy(dueDate = tomorrow) }
        }
        settled()
        waitFor { alarms().size == 2 }

        compose.onNodeWithTag("item-toggle-Cake").performClick()
        waitFor { stored("Cake").isChecked }
        settled()
        waitFor { alarms().size == 1 }
        assertEquals(listOf(ListNotifications.dueId(stored("Candles").id)), reminders.armed.map { it.id })

        runBlocking { repository.deleteItem(groceries, stored("Candles").id) }
        settled()
        waitFor { alarms().isEmpty() }
        assertTrue(reminders.armed.isEmpty())
    }

    @Test
    fun `a reboot, a new time zone or clock, and an update each re-arm every reminder`() {
        openGroceries()
        add("Cake")
        val groceries = runBlocking { lists.allLists() }.single().toDomain()
        val tomorrow = Instant.now().plus(Duration.ofDays(1)).truncatedTo(java.time.temporal.ChronoUnit.MINUTES)
        runBlocking { repository.editItem(groceries, stored("Cake").id) { it.copy(dueDate = tomorrow) } }
        settled()
        waitFor { alarms().size == 1 }

        for (action in listOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )) {
            // A reboot clears every alarm; the others leave them, and re-arming replaces them.
            for (armed in reminders.armed) alarmsOnDevice.cancel(armed.id)
            assertTrue(alarms().isEmpty())
            context.sendBroadcast(Intent(action).setPackage(context.packageName))
            waitFor { alarms().size == 1 }
            assertEquals(tomorrow.toEpochMilli(), alarms().single().triggerAtMs)
        }
    }

    @Test
    fun `a shared list's screen asks once to post notifications, and a personal list's never`() {
        val account = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        val shared =
            ClearList(
                id = UUID.fromString("11111111-1111-4111-8111-111111111111"),
                name = "Party",
                isSharedRemotely = true,
                sharedAccountScope = account,
                shareRole = ShareRole.EDITOR,
                shareOwnerId = "0b7e9c1a-2d3f-4a5b-8c6d-7e8f9a0b1c2d",
            )
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        // The project, with the list's members (Jo owns it, the user edits it), so the copy stays the user's.
        val project = AssignmentsGraphTest.Project()
        testServer.script { request, timeout ->
            if (request.method == "GET" && request.url.encodedPath == "/rest/v1/list_shares") {
                HttpResponse(
                    200,
                    """[{"id":"s1","list_id":"${shared.id}","user_id":"${shared.shareOwnerId}","role":"owner","display_name":"Jo"},""" +
                        """{"id":"s2","list_id":"${shared.id}","user_id":"$account","role":"editor","display_name":"Sam"}]""",
                )
            } else {
                project.send(request, timeout)
            }
        }
        sessions.saveState(PersistedAuthState(SupabaseSession("a", "ra", 4_102_444_800, account.uppercase())))
        val groceries = ClearList(name = "Groceries")
        runBlocking {
            sharedStore.saveList(shared)
            store.insertList(groceries, emptyList())
        }
        assertFalse(prompt.hasAsked)

        scenario =
            ActivityScenario.launch(
                Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=${groceries.id}"), context, MainActivity::class.java),
            )
        waitFor { shows("Groceries") && tagShows("add-item") }
        scenario!!.onActivity { assertNull(shadowOf(it).lastRequestedPermission) }
        assertFalse(prompt.hasAsked)

        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse("clearlist://list?id=${shared.id}"))) }
        waitFor { shows("Party") && tagShows("add-item") }
        var asked: Any? = null
        waitFor {
            scenario!!.onActivity { asked = shadowOf(it).lastRequestedPermission }
            asked != null
        }
        scenario!!.onActivity {
            assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), shadowOf(it).lastRequestedPermission.requestedPermissions.toList())
        }
        assertTrue(prompt.hasAsked)

        // Back and in again: never asked twice, whatever the answer was.
        scenario!!.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        waitFor { tagShows("list-Party") && !tagShows("add-item") }
        compose.onNodeWithTag("list-Party").performClick()
        waitFor { tagShows("add-item") }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        scenario!!.onActivity { assertSame(asked, shadowOf(it).lastRequestedPermission) }
        assertNotNull(asked)
    }
}
