package com.mwbm.clearlist

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.database.dao.DetectedTripDao
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.feature.share.ShareActivity
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

/**
 * The share target on the app's Hilt graph (M13b; iOS ClearlistShare): text shared from another app reaches
 * "Add to Clearlist", whose Add puts the items on the grocery list in the app's Room store, and a booking's Create
 * Packing List makes the trip and its list.
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@RunWith(AndroidJUnit4::class)
class ShareFlowTest {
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

    @Inject lateinit var store: ListStore

    @Inject lateinit var trips: DetectedTripDao

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private var scenario: ActivityScenario<ShareActivity>? = null
    private val now = Instant.now()
    private val groceries =
        ClearList(
            id = UUID.randomUUID(),
            name = "Groceries",
            listType = ListType.GROCERY,
            isPinned = true,
            createdAt = now,
            updatedAt = now,
        )

    @Before
    fun setUp() {
        hilt.inject()
        runBlocking { store.insertList(groceries, listOf(ListItem(name = "Sourdough", sortOrder = 0, createdAt = now))) }
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** Whether the share target has finished (gone already, or finishing: Robolectric doesn't destroy it by itself). */
    private fun closing(): Boolean {
        val current = scenario ?: return false
        if (current.state == Lifecycle.State.DESTROYED) return true
        var finishing = false
        current.onActivity { finishing = it.isFinishing }
        return finishing
    }

    private fun share(text: String): Intent =
        Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_TEXT, text)
            .setComponent(ComponentName(context, ShareActivity::class.java))

    @Test
    fun `shared text is offered to the app's share target`() {
        val targets =
            context.packageManager.queryIntentActivities(Intent(Intent.ACTION_SEND).setType("text/plain"), 0) +
                context.packageManager.queryIntentActivities(Intent(Intent.ACTION_SEND).setType("text/uri-list"), 0)
        assertEquals(listOf(ShareActivity::class.java.name, ShareActivity::class.java.name), targets.map { it.activityInfo.name })
    }

    @Test
    fun `shared items go on the grocery list`() {
        scenario = ActivityScenario.launch(share("Milk, Eggs"))
        waitFor { shown("share-add") && shown("share-item-name-1") }
        // iOS's title (ShareView.swift:173), not the share sheet's "Share List" from another module.
        assertTrue(shows("Add to Clearlist"))
        compose.onNodeWithTag("share-add").performClick()
        waitFor { runBlocking { store.items(groceries.key) }.size == 3 }
        val added = runBlocking { store.items(groceries.key) }.sortedBy { it.sortOrder }
        assertEquals(listOf("Sourdough", "Milk", "Eggs"), added.map { it.name })
        // The sheet slides away (the clock moved on for its frames), then the share target closes.
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            closing()
        }
    }

    @Test
    fun `a shared booking makes a trip and its packing list`() {
        scenario = ActivityScenario.launch(share("Your flight to Barcelona is confirmed. Booking reference ABC123."))
        waitFor { shows("Travel Booking Detected") }
        compose.onNodeWithTag("share-create-packing-list").performClick()
        // Kept, then made into its list.
        waitFor { runBlocking { trips.all() }.any { it.isConvertedToList } }
        val trip = runBlocking { trips.all() }.single()
        assertEquals("shareSheet", trip.source)
        assertTrue(trip.isConvertedToList)
        waitFor { runBlocking { store.activeLists("guest").first() }.any { it.id == trip.convertedListID } }
        val packing = runBlocking { store.activeLists("guest").first() }.single { it.id == trip.convertedListID }
        assertEquals("Trip to Barcelona is confirmed", packing.name)
        assertEquals(ListType.PACKING, packing.listType)
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
            closing()
        }
    }
}
