package com.mwbm.clearlist

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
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
import com.mwbm.clearlist.core.data.ShoppingNotices
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.dao.ListItemDao
import com.mwbm.clearlist.core.database.dao.PurchaseHistoryDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.database.entity.toEntity
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.platform.AndroidShoppingNotices
import com.mwbm.clearlist.testing.screenshot.MainLooper
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

/**
 * The ongoing shopping notification on the app's Hilt graph (M10c; iOS's Live Activity): Start Shopping posts it with
 * the next item, collecting in shopping mode moves it on, a tap on its row collects the item through the app's
 * receiver (stored, bought, the screen and the notification following), Done leaves the last count for five seconds,
 * and closing without Done takes it away. Shopping mode asks once for permission to post it.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class ShoppingNotificationFlowTest {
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

    @Inject lateinit var items: ListItemDao

    @Inject lateinit var purchases: PurchaseHistoryDao

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val manager = context.getSystemService(NotificationManager::class.java)
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun inject() {
        hilt.inject()
        runBlocking { settings.set(AppSetting.SKIPPED_AUTH, true) }
    }

    private fun launch() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
    }

    private fun open(link: String) {
        scenario!!.onActivity { it.onNewIntent(Intent(Intent.ACTION_VIEW, Uri.parse(link))) }
        compose.waitForIdle()
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            MainLooper.idle()
            condition()
        }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun shoppingShows() = compose.onAllNodesWithContentDescription("Close Shopping Mode").fetchSemanticsNodes().isNotEmpty()

    private fun notice(): Notification? =
        manager.activeNotifications
            .firstOrNull {
                it.id == AndroidShoppingNotices.SHOPPING_NOTIFICATION
            }?.notification

    private fun Notification.title() = extras.getCharSequence(NotificationCompat.EXTRA_TITLE)?.toString()

    private fun Notification.text() = extras.getCharSequence(NotificationCompat.EXTRA_TEXT)?.toString()

    private fun Notification.subText() = extras.getCharSequence(NotificationCompat.EXTRA_SUB_TEXT)?.toString()

    private fun stored(listId: UUID) = runBlocking { items.items("", listId) }.map { it.toDomain() }

    /** The seeded Groceries with Milk collected and Bread to get. */
    private fun milkAndBread(): UUID {
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
        val groceries =
            runBlocking { lists.allLists() }
                .map { it.toDomain() }
                .single { it.listType == ListType.GROCERY && !it.isArchived }
        val now = Instant.now()
        runBlocking {
            items.upsertAll(
                listOf(
                    ListItem(
                        name = "Milk",
                        category = AisleCategory.DAIRY,
                        sortOrder = 0,
                        isChecked = true,
                        checkedAt = now,
                        createdAt = now,
                    ),
                    ListItem(name = "Bread", category = AisleCategory.BAKERY, sortOrder = 1, createdAt = now),
                ).map { it.toEntity(groceries.id, "") },
            )
        }
        return groceries.id
    }

    /** The only grocery list: Start Shopping opens shopping mode at once, with no sheet (F3 §2). */
    private fun startShopping() {
        waitFor { shows("Start Shopping") }
        compose.onNode(hasText("Start Shopping") and hasClickAction()).performClick()
        waitFor { shoppingShows() }
        assertTrue(compose.onAllNodesWithTag("start-shopping-solo").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun `shopping posts the notification, a tap on its row collects the item, and Done leaves the count a few seconds`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        launch()
        val listId = milkAndBread()
        open("clearlist://list?id=$listId")
        assertNull(notice())

        startShopping()
        waitFor { notice() != null }
        val shopping = notice()!!
        // DESIGN §6.6: "🛒 Groceries · 1 left", then "Next: Bread".
        assertEquals("🛒 Groceries · 1 left", shopping.title())
        assertEquals("Next: Bread", shopping.text())
        assertEquals("1 of 2 items · 🍞 Bakery", shopping.subText())
        assertTrue(shopping.flags and Notification.FLAG_ONGOING_EVENT != 0)
        val row = shopping.actions.single()
        assertEquals("○ Bread", row.title.toString())

        // The row's tap reaches the app's receiver, which collects Bread as iOS applies its queued toggle.
        row.actionIntent.send()
        waitFor { stored(listId).single { it.name == "Bread" }.isChecked }
        waitFor { runBlocking { purchases.all() }.any { it.itemName == "bread" && it.listName == "Groceries" } }
        waitFor { shows("2 of 2 items") }
        waitFor { notice()?.text() == "All collected" }
        assertEquals("🛒 Groceries · Done", notice()?.title())
        assertTrue(notice()!!.actions.isNullOrEmpty())

        compose.onNodeWithText("Done Shopping").performClick()
        waitFor { shows("items collected") }
        val last = notice()!!
        assertEquals(ShoppingNotices.LINGER_MILLIS, last.timeoutAfter)
        assertFalse(last.flags and Notification.FLAG_ONGOING_EVENT != 0)
        assertEquals("2 of 2 items", last.subText())
        compose.onNodeWithText("Finish").performClick()
        waitFor { !shoppingShows() }
        // Left to go on its own after the five seconds.
        assertEquals(ShoppingNotices.LINGER_MILLIS, notice()?.timeoutAfter)
    }

    @Test
    fun `closing shopping mode without Done takes the notification away`() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        launch()
        val listId = milkAndBread()
        open("clearlist://list?id=$listId")
        startShopping()
        waitFor { notice() != null }
        compose.onNodeWithContentDescription("Close Shopping Mode").performClick()
        waitFor { !shoppingShows() }
        waitFor { notice() == null }
        compose.onNodeWithTag("add-item").assertExists()
    }

    @Test
    fun `shopping mode asks once for permission to post, and without it shops with no notification`() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        launch()
        val listId = milkAndBread()
        open("clearlist://list?id=$listId")
        startShopping()
        var asked: Any? = null
        waitFor {
            scenario!!.onActivity { asked = shadowOf(it).lastRequestedPermission }
            asked != null
        }
        scenario!!.onActivity {
            assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), shadowOf(it).lastRequestedPermission.requestedPermissions.toList())
        }
        assertNull(notice())
        // Asked once: shopping again doesn't ask again.
        compose.onNodeWithContentDescription("Close Shopping Mode").performClick()
        waitFor { !shoppingShows() }
        startShopping()
        MainLooper.idle()
        scenario!!.onActivity { assertTrue(asked === shadowOf(it).lastRequestedPermission) }
        assertNull(notice())
    }
}
