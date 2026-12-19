package com.mwbm.clearlist.widget

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.WidgetNotice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant

/**
 * The Chores widget's failure lines in the widget module's DataStore (iOS `clearlist.widgetNotices`, docs/widgets/DESIGN.md W18): by
 * account, one for an hour, replaced by a newer, cleared by a success, and never shown to another account.
 */
@RunWith(AndroidJUnit4::class)
class WidgetNoticesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val now = Instant.parse("2026-12-19T10:00:00Z")
    private val scope = "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e"

    private fun notices(): WidgetNotices {
        val file = File.createTempFile("notices", ".preferences_pb").also { it.delete() }
        return WidgetNotices(context, PreferenceDataStoreFactory.create(scope = CoroutineScope(Dispatchers.IO)) { file })
    }

    @Test
    fun `a notice lasts an hour and is the account's own`() =
        runBlocking {
            val notices = notices()
            notices.write(scope, "Sign in to ClearList to approve.", now)
            val kept = notices.current(scope)
            assertEquals(listOf(WidgetNotice("chores", "Sign in to ClearList to approve.", now.plusSeconds(3_600))), kept)
            assertEquals("Sign in to ClearList to approve.", WidgetNotice.live(kept, WidgetNotice.CHORES, now.plusSeconds(3_599))?.text)
            assertNull(WidgetNotice.live(kept, WidgetNotice.CHORES, now.plusSeconds(3_600)))
            assertEquals(emptyList<WidgetNotice>(), notices.current("someone-else"))
        }

    @Test
    fun `a newer notice replaces the older, and a success clears it`() =
        runBlocking {
            val notices = notices()
            notices.write(scope, "Couldn't approve. Open ClearList to try again.", now)
            notices.write(scope, "Sign in to ClearList to approve.", now.plusSeconds(60))
            assertEquals(listOf("Sign in to ClearList to approve."), notices.flow(scope).first().map { it.text })
            notices.clear(scope)
            assertEquals(emptyList<WidgetNotice>(), notices.flow(scope).first())
        }

    @Test
    fun `the newest live notice is the one shown`() {
        val old = WidgetNotice("chores", "old", now.plusSeconds(10))
        val new = WidgetNotice("chores", "new", now.plusSeconds(100))
        val other = WidgetNotice("other", "other", now.plusSeconds(500))
        assertEquals("new", WidgetNotice.live(listOf(old, new, other), "chores", now)?.text)
        assertNull(WidgetNotice.live(listOf(old), "chores", now.plusSeconds(10)))
    }

    @Test
    fun `a line the store can't read is dropped`() {
        assertEquals(emptyList<WidgetNotice>(), WidgetNotices.decode("junk\nchores\u001Fnot-a-number\u001Ftext"))
        assertEquals(
            listOf(WidgetNotice("chores", "a b", Instant.ofEpochMilli(5))),
            WidgetNotices.decode(WidgetNotices.encode(listOf(WidgetNotice("chores", "a\nb", Instant.ofEpochMilli(5))))),
        )
    }
}
