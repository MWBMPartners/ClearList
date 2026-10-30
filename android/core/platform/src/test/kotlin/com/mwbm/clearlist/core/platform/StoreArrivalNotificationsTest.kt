package com.mwbm.clearlist.core.platform

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.LocationAccess
import com.mwbm.clearlist.core.featureslogic.StoreArrival
import com.mwbm.clearlist.core.model.StoreLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Instant
import java.util.UUID

/**
 * Store arrival on Android: "You're at {store}" on its own channel in iOS's words, one per store, opening the linked list
 * (or the app); location access read in iOS's terms; and Play services' broadcast read. The geofences themselves need
 * Play services, which Robolectric lacks: checked on the emulator (STATUS M12i).
 */
@RunWith(AndroidJUnit4::class)
class StoreArrivalNotificationsTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val list = UUID.fromString("11111111-1111-4111-8111-111111111111")
    private val now = Instant.parse("2026-10-30T12:00:00Z")

    private fun arrival(
        name: String,
        linked: UUID?,
        listName: String?,
    ) = checkNotNull(
        StoreArrival
            .entered(StoreLocation(name = name, latitude = 51.5, longitude = -0.12, linkedListId = linked), now, listName)
            .notification,
    )

    @Before
    fun allowed() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    }

    @Test
    fun `arriving posts iOS's words on Store arrival, and a tap opens the linked list`() {
        ClearlistNotifications.postStoreArrival(context, arrival("Tesco Extra", list, "Groceries"))
        val posted = notifications.activeNotifications.single()
        assertEquals("storeArrival-Tesco Extra", posted.tag)
        val notification = posted.notification
        assertEquals("store_arrival", notification.channelId)
        assertEquals("You're at Tesco Extra", notification.extras.getString(NotificationCompat.EXTRA_TITLE))
        assertEquals("Start shopping for Groceries?", notification.extras.getString(NotificationCompat.EXTRA_TEXT))
        assertEquals("clearlist://list?id=${list.toString().uppercase()}", shadowOf(notification.contentIntent).savedIntent.dataString)
        assertTrue(notification.flags and android.app.Notification.FLAG_AUTO_CANCEL != 0)
    }

    @Test
    fun `a store's next alert replaces its last, and another store's shows beside it`() {
        ClearlistNotifications.postStoreArrival(context, arrival("Tesco Extra", list, "Groceries"))
        ClearlistNotifications.postStoreArrival(context, arrival("Tesco Extra", null, null))
        ClearlistNotifications.postStoreArrival(context, arrival("Aldi", null, null))
        val byTag = notifications.activeNotifications.associateBy { it.tag }
        assertEquals(setOf("storeArrival-Tesco Extra", "storeArrival-Aldi"), byTag.keys)
        val tesco = byTag.getValue("storeArrival-Tesco Extra").notification
        assertEquals("Time to start shopping?", tesco.extras.getString(NotificationCompat.EXTRA_TEXT))
        // Its tap opens the app as its launcher icon does (StoreLocationsFlowTest; a library has no launcher Activity).
    }

    @Test
    @Config(sdk = [36])
    fun `without permission to post, nothing shows`() {
        shadowOf(context).denyPermissions(Manifest.permission.POST_NOTIFICATIONS)
        ClearlistNotifications.postStoreArrival(context, arrival("Tesco Extra", list, "Groceries"))
        assertTrue(notifications.activeNotifications.isEmpty())
    }

    @Test
    @Config(sdk = [36])
    fun `access is iOS's, precise foreground When In Use and with background Always, else whether Android would ask`() {
        val app = shadowOf(context)
        app.denyPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
            Manifest.permission.ACCESS_BACKGROUND_LOCATION,
        )
        assertEquals(LocationAccess.NOT_DETERMINED, AndroidLocationAccess.read(context, askedBefore = false))
        // Asked and refused, with no screen to say whether Android would ask again: a refusal.
        assertEquals(LocationAccess.DENIED, AndroidLocationAccess.read(context, askedBefore = true))
        // Approximate alone can't place a store.
        app.grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        assertEquals(LocationAccess.NOT_DETERMINED, AndroidLocationAccess.read(context, askedBefore = false))
        app.grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertEquals(LocationAccess.WHEN_IN_USE, AndroidLocationAccess.read(context, askedBefore = true))
        app.grantPermissions(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        assertEquals(LocationAccess.ALWAYS, AndroidLocationAccess.read(context, askedBefore = true))
        assertTrue(AndroidLocationAccess.hasBackground(context))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun `before Android 10 foreground access is Always, as geofences need nothing more`() {
        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        assertEquals(LocationAccess.ALWAYS, AndroidLocationAccess.read(context, askedBefore = true))
    }

    @Test
    fun `Play services' broadcast is read only when it's the app's geofence action`() {
        assertNull(GmsGeofencing.event(Intent("something.else")))
        // Location turned off: Play services drops every geofence and says so with GEOFENCE_NOT_AVAILABLE (1000).
        val lapsed = Intent(GmsGeofencing.ACTION).putExtra("gms_error_code", 1000)
        assertEquals(GmsGeofencing.Event.Lapsed, GmsGeofencing.event(lapsed))
    }
}
