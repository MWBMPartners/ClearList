package com.mwbm.clearlist

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.SharedListPush
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.featureslogic.ListNotifications
import com.mwbm.clearlist.core.featureslogic.StoreArrivalNotification
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.platform.ClearlistNotifications
import com.mwbm.clearlist.feature.home.NEW_LIST_TAG
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID
import javax.inject.Inject

/**
 * Every notification's tap while a sheet is up (M12i's finding: a store's arrival alert tapped with Settings open
 * didn't bring its list forward). iOS writes `clearlist.openListID` for any tapped notice (ClearlistApp.swift:41-46) and
 * HomeView pushes the list (ViewsHomeView.swift:249, :1280-1286) under the sheet: on the iOS 26.5 simulator Settings
 * stays up over the list until closed, while New List goes (docs/ios-reference/notification-tap,
 * tools/ios_gallery_notification_tap.patch). Android's sheets are windows over every screen, so the list opened behind
 * whichever was up; the shell now puts its sheets away first, for every tap alike: a store's arrival, a list's
 * reminder, a due item, a shared-list alert posted while the app was open (each the `clearlist://list?id=` link,
 * [ClearlistNotifications.openListIntent]) and one FCM showed in the background (the message's extras).
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class NotificationTapFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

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

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun inject() {
        hilt.inject()
        runBlocking {
            settings.set(AppSetting.SKIPPED_AUTH, true)
            settings.set(AppSetting.COLOR_SCHEME, AppColorScheme.LIGHT)
        }
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            MainLooper.idle()
            condition()
        }

    private fun groceries(): UUID =
        runBlocking { lists.allLists() }
            .map { it.toDomain() }
            .first { it.listType == ListType.GROCERY }
            .id

    private fun settingsShown() = compose.onAllNodes(hasText("Settings") and isHeading()).fetchSemanticsNodes().isNotEmpty()

    private fun listShown() = compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty()

    /** The app open on Home with Settings up, as when the alert came in. */
    private fun launchWithSettingsUp() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
        compose.onNodeWithContentDescription("Settings").performClick()
        waitFor { settingsShown() }
    }

    /** The posted notice's tap, delivered as Android delivers it to the running `singleTop` Activity. */
    private fun tapLatest() {
        val posted = notifications.activeNotifications.maxBy { it.postTime }
        val tap = shadowOf(posted.notification.contentIntent).savedIntent
        scenario!!.onActivity { it.onNewIntent(tap) }
    }

    /** The list comes up in front, Settings gone, and the request is used. */
    private fun opensTheList() {
        waitFor { listShown() && !settingsShown() }
        waitFor { settings[AppSetting.OPEN_LIST_ID].isEmpty() }
    }

    @Test
    fun `a store-arrival alert's tap with Settings up opens its list`() {
        launchWithSettingsUp()
        ClearlistNotifications.postStoreArrival(
            context,
            StoreArrivalNotification("storeArrival-Tesco", "You're at Tesco", "Start shopping for Groceries?", groceries()),
        )
        tapLatest()
        opensTheList()
    }

    @Test
    fun `a list reminder's tap with Settings up opens its list`() {
        launchWithSettingsUp()
        val id = groceries()
        ClearlistNotifications.postReminder(
            context,
            ListNotifications.reminderId(id),
            ListNotifications.Notice("🛒 Groceries", "Time to shop", id),
        )
        tapLatest()
        opensTheList()
    }

    @Test
    fun `a due item's tap with Settings up opens its list`() {
        launchWithSettingsUp()
        val id = groceries()
        ClearlistNotifications.postDue(context, "clearlist.due.1", ListNotifications.Notice("Milk is due", "Groceries", id))
        tapLatest()
        opensTheList()
    }

    @Test
    fun `a shared-list alert's tap with Settings up opens its list`() {
        launchWithSettingsUp()
        ClearlistNotifications.postSharedList(context, SharedListPush("🛒 Groceries", "Jo collected 3 items", groceries()), "0:1")
        tapLatest()
        opensTheList()
    }

    @Test
    fun `a tap with New List up opens the list in front of it`() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
        waitFor { compose.onAllNodesWithTag("list-Groceries").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag(NEW_LIST_TAG).performClick()
        waitFor { compose.onAllNodesWithTag("new-list-name").fetchSemanticsNodes().isNotEmpty() }
        ClearlistNotifications.postStoreArrival(
            context,
            StoreArrivalNotification("storeArrival-Tesco", "You're at Tesco", "Start shopping for Groceries?", groceries()),
        )
        tapLatest()
        waitFor { listShown() && compose.onAllNodesWithTag("new-list-name").fetchSemanticsNodes().isEmpty() }
    }

    @Test
    fun `a shared-list alert FCM showed in the background, tapped with Settings up, opens its list`() {
        launchWithSettingsUp()
        val tapped =
            Intent(context, MainActivity::class.java)
                .setAction(Intent.ACTION_MAIN)
                .putExtra("google.message_id", "0:3")
                .putExtra(SharedListPush.LIST_ID_KEY, groceries().toString())
        scenario!!.onActivity { it.onNewIntent(tapped) }
        opensTheList()
    }
}
