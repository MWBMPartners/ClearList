package com.mwbm.clearlist.core.platform

import android.app.Application
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf

/**
 * The phone's zone changing (iOS `NSSystemTimeZoneDidChange`; holiday plan M9b §3.3): each `ACTION_TIMEZONE_CHANGED` is one change for
 * whoever is collecting, and the receiver goes when the collection does.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class DeviceZoneChangesTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun changed() {
        context.sendBroadcast(Intent(Intent.ACTION_TIMEZONE_CHANGED))
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun listeners() = shadowOf(context).registeredReceivers.count { it.intentFilter.hasAction(Intent.ACTION_TIMEZONE_CHANGED) }

    @Test
    fun `each time zone change is one change, and the receiver goes with the collector`() =
        runTest {
            val seen = mutableListOf<Unit>()
            changed()
            assertEquals("nobody is listening yet", 0, seen.size)
            val job = launch(UnconfinedTestDispatcher(testScheduler)) { DeviceZoneChanges.of(context).changes().collect { seen += it } }
            assertEquals(1, listeners())
            changed()
            assertEquals(1, seen.size)
            changed()
            assertEquals(2, seen.size)
            job.cancel()
            job.join()
            assertEquals("the receiver is unregistered", 0, listeners())
            changed()
            assertEquals(2, seen.size)
            assertTrue(seen.all { it == Unit })
        }
}
