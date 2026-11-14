package com.mwbm.clearlist.feature.analytics

import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.net.Uri
import androidx.core.content.IntentCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import java.io.File

/**
 * The app's export folder and the provider that shares it, for the calendar files of M9b's Export to Calendar (iOS writes
 * `<tmp>/Calendar/<name>`): a `.ics` is typed `text/calendar`, its name (spaces, a middle dot, accents) survives the content Uri, the
 * bytes read back as written, and a second export of the same name replaces the first.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ExportFilesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun attachProvider() {
        val info =
            ProviderInfo().apply {
                authority = ExportFileProvider.authority(context)
                grantUriPermissions = true
                exported = false
            }
        Robolectric.buildContentProvider(ExportFileProvider::class.java).create(info)
    }

    @Test
    fun `an ics file is typed text slash calendar, keeps its name and reads back the same`() =
        runTest {
            attachProvider()
            val files = CacheExportFiles(context, StandardTestDispatcher(testScheduler))
            val text = "BEGIN:VCALENDAR\r\nX-WR-CALNAME:Café trip · Day 2\r\nEND:VCALENDAR\r\n"
            val bytes = text.toByteArray(Charsets.UTF_8)
            val file = files.write("Café trip - Day 2.ics", bytes, "text/calendar")
            testScheduler.advanceUntilIdle()
            assertEquals("text/calendar", file.mimeType)
            assertEquals("text/calendar", context.contentResolver.getType(file.uri))
            assertEquals("Café trip - Day 2.ics", file.name)
            val read = context.contentResolver.openInputStream(file.uri)!!.use { it.readBytes() }
            assertArrayEquals(bytes, read)
            assertFalse("no byte-order mark", read.size >= 3 && read[0] == 0xEF.toByte())
        }

    @Test
    fun `a second export of the same name replaces the first`() =
        runTest {
            attachProvider()
            val files = CacheExportFiles(context, StandardTestDispatcher(testScheduler))
            files.write("Trip.ics", "one".toByteArray(), "text/calendar")
            val second = files.write("Trip.ics", "two".toByteArray(), "text/calendar")
            assertEquals("two", context.contentResolver.openInputStream(second.uri)!!.use { String(it.readBytes()) })
            assertEquals(listOf("Trip.ics"), File(context.cacheDir, ExportFileProvider.DIRECTORY).list()!!.toList())
        }

    @Test
    fun `the share sheet offers the file as text slash calendar`() {
        attachProvider()
        val uri = Uri.parse("content://${context.packageName}.exports/exports/Trip.ics")
        val chooser = shareIntent(ExportedFile(uri, "text/calendar", "Trip.ics"))
        val send = IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)!!
        assertEquals("text/calendar", send.type)
        assertEquals(uri, IntentCompat.getParcelableExtra(send, Intent.EXTRA_STREAM, Uri::class.java))
        assertEquals(Intent.ACTION_SEND, send.action)
    }
}
