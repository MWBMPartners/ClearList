package com.mwbm.clearlist.core.platform

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/** An item's link opens in a Custom Tab (iOS `SafariView`), falling back to a plain browser, then to nothing. */
@RunWith(AndroidJUnit4::class)
class LinkOpenerTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun `an https link opens in a Custom Tab with its title and sharing`() {
        assertTrue(app.openLink("https://example.com/kettle"))
        val started = checkNotNull(shadowOf(app).nextStartedActivity)
        assertEquals(Intent.ACTION_VIEW, started.action)
        assertEquals(Uri.parse("https://example.com/kettle"), started.data)
        assertEquals(CustomTabsIntent.SHARE_STATE_ON, started.getIntExtra(CustomTabsIntent.EXTRA_SHARE_STATE, -1))
        assertEquals(CustomTabsIntent.SHOW_PAGE_TITLE, started.getIntExtra(CustomTabsIntent.EXTRA_TITLE_VISIBILITY_STATE, -1))
        assertTrue(started.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }

    @Test
    fun `only https opens`() {
        assertFalse(app.openLink("http://example.com/"))
        assertFalse(app.openLink("javascript:alert(1)"))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `with no browser at all nothing opens and nothing crashes`() {
        shadowOf(app).checkActivities(true)
        assertFalse(app.openLink("https://example.com/kettle"))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun `a browser without Custom Tabs gets a plain view of the page`() {
        shadowOf(app).checkActivities(true)
        shadowOf(app.packageManager).addActivityIfNotPresent(android.content.ComponentName("com.example.browser", "Main"))
        val filter =
            android.content.IntentFilter(Intent.ACTION_VIEW).apply {
                addCategory(Intent.CATEGORY_DEFAULT)
                addCategory(Intent.CATEGORY_BROWSABLE)
                addDataScheme("https")
            }
        shadowOf(app.packageManager).addIntentFilterForActivity(android.content.ComponentName("com.example.browser", "Main"), filter)
        assertTrue(app.openLink("https://example.com/kettle"))
        assertEquals(Uri.parse("https://example.com/kettle"), checkNotNull(shadowOf(app).nextStartedActivity).data)
    }
}
