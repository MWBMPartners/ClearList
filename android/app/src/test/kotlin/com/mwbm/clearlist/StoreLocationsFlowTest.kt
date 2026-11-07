package com.mwbm.clearlist

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Looper
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.AppSetting
import com.mwbm.clearlist.core.data.AppSettings
import com.mwbm.clearlist.core.data.FakeGeofencing
import com.mwbm.clearlist.core.data.FakeLocationProvider
import com.mwbm.clearlist.core.data.LocationService
import com.mwbm.clearlist.core.data.StoreLocationStore
import com.mwbm.clearlist.core.database.dao.ClearListDao
import com.mwbm.clearlist.core.database.entity.toDomain
import com.mwbm.clearlist.core.featureslogic.LocationAccess
import com.mwbm.clearlist.core.model.AppColorScheme
import com.mwbm.clearlist.core.model.ListType
import com.mwbm.clearlist.core.model.StoreLocation
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import kotlinx.coroutines.runBlocking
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
import java.time.Instant
import java.util.UUID
import javax.inject.Inject

/**
 * Store locations on the app's Hilt graph (M12i), with Play services' location and geofences faked
 * ([com.mwbm.clearlist.di.TestLocationModule]) and Android's permission prompts answered on Robolectric: Settings ▸
 * Store Locations asks as iOS does (notifications and foreground location from Enable Location, background next),
 * which sets the geofences; a store's Linked List and Delete reach Room and the geofences; a reboot sets them again;
 * arriving posts "You're at …" on Store arrival, whose tap opens the linked list. The geofence broadcast itself and the
 * real prompts are checked on the emulator (STATUS M12i). Add Store's text field, which Robolectric never settles in a
 * dialog window, is tested in place (`StoreLocationsScreenTest`).
 */
@HiltAndroidTest
@Config(application = HiltTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(AndroidJUnit4::class)
class StoreLocationsFlowTest {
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

    @Inject lateinit var stores: StoreLocationStore

    @Inject lateinit var location: LocationService

    @Inject lateinit var provider: FakeLocationProvider

    @Inject lateinit var geofencing: FakeGeofencing

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private var scenario: ActivityScenario<MainActivity>? = null

    private val tesco =
        StoreLocation(
            id = UUID.fromString("00000000-0000-0000-0000-0000000000b1"),
            name = "Tesco Extra",
            latitude = 51.5014,
            longitude = -0.1419,
            createdAt = Instant.parse("2026-10-01T12:00:00Z"),
        )

    @Before
    fun inject() {
        hilt.inject()
        runBlocking {
            settings.set(AppSetting.SKIPPED_AUTH, true)
            settings.set(AppSetting.COLOR_SCHEME, AppColorScheme.LIGHT)
            stores.add(tesco)
        }
    }

    private fun launch() {
        scenario = ActivityScenario.launch(Intent(context, MainActivity::class.java))
        compose.waitForIdle()
        waitFor { runBlocking { lists.allLists() }.isNotEmpty() }
    }

    private fun waitFor(condition: () -> Boolean) =
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    private fun shows(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    private fun heading(title: String) = compose.onAllNodes(hasText(title) and isHeading()).fetchSemanticsNodes().isNotEmpty()

    private fun groceriesId(): UUID =
        runBlocking { lists.allLists() }
            .map { it.toDomain() }
            .first { it.listType == ListType.GROCERY }
            .id

    /** Android's prompt for [permissions] answered: allowed, they're granted (Robolectric keeps no state of its own). */
    private fun answer(
        vararg permissions: String,
        granted: Boolean = true,
    ) {
        lateinit var asked: Array<String>
        // Android's prompt covers the app, which pauses, and comes back once it's answered: before the next prompt the
        // page resumes with a request still in flight (notifications' answer asks for location).
        scenario!!.moveToState(Lifecycle.State.STARTED)
        scenario!!.onActivity { activity ->
            val request = checkNotNull(shadowOf(activity).lastRequestedPermission) { "nothing was asked" }
            asked = request.requestedPermissions
            assertEquals(permissions.toList(), asked.toList())
            if (granted) shadowOf(context).grantPermissions(*permissions)
            // As Android's `dispatchRequestPermissionsResult` does before the callback, so the next prompt (location's,
            // asked from notifications' answer) isn't refused as a second request at once.
            android.app.Activity::class.java
                .getDeclaredField("mHasCurrentPermissionsRequest")
                .apply { isAccessible = true }
                .setBoolean(activity, false)
            @Suppress("DEPRECATION")
            activity.onRequestPermissionsResult(
                request.requestCode,
                asked,
                IntArray(asked.size) { if (granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED },
            )
        }
        scenario!!.moveToState(Lifecycle.State.RESUMED)
        shadowOf(Looper.getMainLooper()).idle()
        compose.waitForIdle()
    }

    /** Whether the Activity has asked Android for a permission. */
    private fun asked(): Boolean {
        var asked = false
        scenario!!.onActivity { asked = shadowOf(it).lastRequestedPermission != null }
        return asked
    }

    /** The permissions Android was last asked for. */
    private fun lastAsked(): List<String> {
        var asked = emptyList<String>()
        scenario!!.onActivity { activity ->
            val request = shadowOf(activity).lastRequestedPermission
            asked = request?.requestedPermissions?.toList().orEmpty()
        }
        return asked
    }

    private fun openStoreLocations() {
        launch()
        compose.onNodeWithContentDescription("Settings").performClick()
        waitFor { heading("Settings") }
        compose.onNode(hasText("Store Locations") and hasClickAction()).performScrollTo().performClick()
        waitFor { heading("Store Locations") && shows("Tesco Extra") }
    }

    @Test
    @Config(sdk = [36])
    fun `Store Locations asks as iOS does, and its stores' links and deletions reach Room and the geofences`() {
        openStoreLocations()
        assertTrue(shows("Location Access Required"))

        // Enable Location: notifications first (iOS asks for both), then foreground location, then background.
        compose.onNodeWithText("Enable Location").performClick()
        waitFor { asked() }
        answer(Manifest.permission.POST_NOTIFICATIONS)
        provider.access = LocationAccess.WHEN_IN_USE
        answer(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        waitFor { shows("Arrival Alerts Off") }
        // Android only: the disclosure before Android's background request, which waits for Continue.
        waitFor { shows(BACKGROUND_DISCLOSURE) }
        assertEquals(listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), lastAsked())
        assertFalse(settings[AppSetting.LOCATION_REQUESTED_ALWAYS])
        compose.onNode(hasText("Continue") and hasClickAction()).performClick()
        waitFor { settings[AppSetting.LOCATION_REQUESTED_ALWAYS] }
        provider.access = LocationAccess.ALWAYS
        answer(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        waitFor { !shows("Arrival Alerts Off") && geofencing.monitored == listOf(tesco) }
        assertFalse(shows(BACKGROUND_DISCLOSURE))

        // Linked List ▸ Groceries.
        compose.onNode(hasContentDescription("Linked List")).performClick()
        compose.waitForIdle()
        compose.onNode(hasText("Groceries") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected)).performClick()
        val groceries = groceriesId()
        waitFor { runBlocking { stores.store(tesco.id) }?.linkedListId == groceries }

        // Delete (TalkBack's action): gone at once, and from the geofences.
        val row = compose.onNode(hasText("Tesco Extra") and SemanticsMatcher.keyIsDefined(SemanticsActions.CustomActions))
        val delete = row.fetchSemanticsNode().config[SemanticsActions.CustomActions].single { it.label == "Delete" }
        compose.runOnIdle { delete.action() }
        waitFor { runBlocking { stores.all() }.isEmpty() && shows("No saved stores") }
        waitFor { geofencing.monitored.isEmpty() }
    }

    @Test
    @Config(sdk = [36])
    fun `Not Now on the background disclosure asks Android nothing, and Turn On Arrival Alerts discloses again`() {
        provider.access = LocationAccess.WHEN_IN_USE
        shadowOf(context).grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        openStoreLocations()
        waitFor { shows("Arrival Alerts Off") }

        compose.onNodeWithText("Turn On Arrival Alerts").performClick()
        waitFor { shows(BACKGROUND_DISCLOSURE) }
        assertFalse(asked())
        compose.onNode(hasText("Not Now") and hasClickAction()).performClick()
        waitFor { !shows(BACKGROUND_DISCLOSURE) }
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Android wasn't asked", asked())
        assertFalse(settings[AppSetting.LOCATION_REQUESTED_ALWAYS])
        assertTrue(shows("Arrival Alerts Off"))

        // Each time the app would ask, the disclosure comes first; Continue asks Android.
        compose.onNodeWithText("Turn On Arrival Alerts").performClick()
        waitFor { shows(BACKGROUND_DISCLOSURE) }
        assertFalse(asked())
        compose.onNode(hasText("Continue") and hasClickAction()).performClick()
        waitFor { asked() }
        assertEquals(listOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), lastAsked())
        provider.access = LocationAccess.ALWAYS
        answer(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        waitFor { !shows("Arrival Alerts Off") }
    }

    @Test
    @Config(sdk = [36])
    fun `a reboot sets the geofences again, and arriving posts You're at, whose tap opens the linked list`() {
        provider.access = LocationAccess.ALWAYS
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        launch()
        val groceries = groceriesId()
        runBlocking { stores.setLinkedList(tesco.id, groceries) }

        context.sendBroadcast(Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(context.packageName))
        waitFor { geofencing.monitored.map { it.id } == listOf(tesco.id) }

        runBlocking { location.entered(listOf(tesco.id.toString())) }
        val posted = notifications.activeNotifications.single()
        assertEquals("storeArrival-Tesco Extra", posted.tag)
        assertEquals("store_arrival", posted.notification.channelId)
        assertEquals("You're at Tesco Extra", posted.notification.extras.getString(NotificationCompat.EXTRA_TITLE))
        assertEquals("Start shopping for Groceries?", posted.notification.extras.getString(NotificationCompat.EXTRA_TEXT))
        assertTrue(runBlocking { stores.store(tesco.id) }?.lastVisitedAt != null)

        val tap = shadowOf(posted.notification.contentIntent).savedIntent
        assertEquals("com.mwbm.clearlist.MainActivity", tap.component?.className)
        scenario!!.onActivity { it.onNewIntent(tap) }
        waitFor { compose.onAllNodesWithTag("add-item").fetchSemanticsNodes().isNotEmpty() && shows("Groceries") }

        // A store linked to nothing alerts without a list, and its tap opens the app.
        runBlocking { stores.setLinkedList(tesco.id, null) }
        runBlocking { stores.add(tesco.copy(id = UUID.randomUUID(), name = "Corner Shop", lastVisitedAt = null)) }
        runBlocking { location.entered(runBlocking { stores.all() }.filter { it.name == "Corner Shop" }.map { it.id.toString() }) }
        val corner = notifications.activeNotifications.single { it.tag == "storeArrival-Corner Shop" }.notification
        assertEquals("Time to start shopping?", corner.extras.getString(NotificationCompat.EXTRA_TEXT))
        val opens = shadowOf(corner.contentIntent).savedIntent
        assertEquals(Intent.ACTION_MAIN, opens.action)
        assertEquals("com.mwbm.clearlist.MainActivity", opens.component?.className)
    }

    private companion object {
        /** The disclosure Android shows before its background-location request (Google Play's prominent disclosure). */
        const val BACKGROUND_DISCLOSURE =
            "ClearList uses your location in the background, even when the app is closed, to notice when you arrive at a " +
                "store you saved and remind you of its list."
    }
}
