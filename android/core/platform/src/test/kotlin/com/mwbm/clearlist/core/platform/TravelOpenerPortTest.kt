package com.mwbm.clearlist.core.platform

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.TravelDirections
import com.mwbm.clearlist.core.featureslogic.TravelMode
import com.mwbm.clearlist.core.featureslogic.TravelPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * Ports of iOS `TravelOpenerTests` (PlaceResolverTests.swift, TB6 IOS-T39): a gap row's directions link handed to the system, with
 * Robolectric recording what is started (no app opens). iOS `TravelOpener.openAppleMaps` and `openGoogleMaps` are what the trip
 * screen's `DirectionsOpener` calls on Android (TravelGap.kt): [openLink] for Apple Maps' link (no Apple Maps app on Android: the
 * page opens in a Custom Tab, else the browser) and [openGoogleMapsDirections] for Google's (the app when installed, else the
 * browser, as iOS's universal link does).
 */
@RunWith(AndroidJUnit4::class)
class TravelOpenerPortTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val from = TravelPoint(41.38, 2.17)
    private val to = TravelPoint(41.4036, 2.1744)

    @Test
    fun appleMapsOpensTheLinkDirectly() {
        val url = TravelDirections.appleMaps(from, to, TravelMode.WALK)
        assertEquals("https://maps.apple.com/?saddr=41.380000,2.170000&daddr=41.403600,2.174400&dirflg=w", url)
        assertTrue(app.openLink(url))
        val started = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(Uri.parse(url), started.data)
        assertNotEquals(GOOGLE_MAPS_PACKAGE, started.`package`)
        // Opened once, and nothing else.
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun googleMapsTriesTheAppFirstAndFallsBackToTheBrowser() {
        val url = TravelDirections.googleMaps(from, to, TravelMode.TRANSIT)
        assertEquals(
            "https://www.google.com/maps/dir/?api=1&origin=41.380000,2.170000&destination=41.403600,2.174400&travelmode=transit",
            url,
        )
        // Installed: the app opens the link, and nothing opens a second time.
        assertTrue(app.openGoogleMapsDirections(url))
        val inApp = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Uri.parse(url), inApp.data)
        assertEquals(GOOGLE_MAPS_PACKAGE, inApp.`package`)
        assertNull(shadowOf(app).nextStartedActivity)

        // Not installed (only a browser can take it): the same URL opens in the browser.
        shadowOf(app).checkActivities(true)
        val browser = ComponentName("com.example.browser", "Main")
        shadowOf(app.packageManager).addActivityIfNotPresent(browser)
        shadowOf(app.packageManager).addIntentFilterForActivity(
            browser,
            IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addCategory(Intent.CATEGORY_BROWSABLE)
                addDataScheme("https")
            },
        )
        assertTrue(app.openGoogleMapsDirections(url))
        val inBrowser = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Uri.parse(url), inBrowser.data)
        assertNull(inBrowser.`package`)
        assertNull(shadowOf(app).nextStartedActivity)
    }
}
