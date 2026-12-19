package com.mwbm.clearlist.widget

import android.content.Context
import android.content.Intent
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.glance.appwidget.testing.unit.assertHasStartActivityClickAction
import androidx.glance.appwidget.testing.unit.runGlanceAppWidgetUnitTest
import androidx.glance.testing.unit.hasTestTag
import androidx.glance.testing.unit.hasText
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.featureslogic.WidgetInboxSnapshot
import com.mwbm.clearlist.widget.inbox.INBOX_COUNT_TAG
import com.mwbm.clearlist.widget.inbox.INBOX_REVIEW_TAG
import com.mwbm.clearlist.widget.inbox.INBOX_SENTENCE_TAG
import com.mwbm.clearlist.widget.inbox.INBOX_TAG
import com.mwbm.clearlist.widget.inbox.InboxBody
import org.junit.Test
import org.junit.runner.RunWith

/** What the Smart Inbox widget draws (docs/widgets/DESIGN.md §5.5, W26): a count and one sentence, "Review", and nothing else. */
@RunWith(AndroidJUnit4::class)
class InboxWidgetTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val small = DpSize(170.dp, 170.dp)
    private val inbox = Intent(Intent.ACTION_VIEW, "clearlist://inbox".toUri()).setPackage(context.packageName)

    private fun draw(
        snapshot: WidgetInboxSnapshot?,
        block: androidx.glance.appwidget.testing.unit.GlanceAppWidgetUnitTest.() -> Unit,
    ) = runGlanceAppWidgetUnitTest {
        setContext(context)
        setAppWidgetSize(small)
        provideComposable { InboxBody(snapshot) }
        block()
    }

    @Test
    fun `it says how many items need the person, and Review opens the inbox`() =
        draw(WidgetInboxSnapshot(count = 3, enabled = true)) {
            onNode(hasText("Smart Inbox")).assertExists()
            onNode(hasTestTag(INBOX_COUNT_TAG)).assert(hasText("3"))
            onNode(hasTestTag(INBOX_SENTENCE_TAG)).assert(hasText("3 items need you"))
            onNode(hasTestTag(INBOX_REVIEW_TAG)).assertHasStartActivityClickAction(inbox)
            onNode(hasTestTag(INBOX_TAG)).assertHasStartActivityClickAction(inbox)
        }

    @Test
    fun `one item is singular`() =
        draw(WidgetInboxSnapshot(count = 1, enabled = true)) {
            onNode(hasTestTag(INBOX_SENTENCE_TAG)).assert(hasText("1 item needs you"))
        }

    @Test
    fun `with nothing waiting it says so and offers no Review`() =
        draw(WidgetInboxSnapshot(count = 0, enabled = true)) {
            onNode(hasTestTag(INBOX_COUNT_TAG)).assert(hasText("0"))
            onNode(hasTestTag(INBOX_SENTENCE_TAG)).assert(hasText("Nothing needs you"))
            onNode(hasTestTag(INBOX_REVIEW_TAG)).assertDoesNotExist()
        }

    @Test
    fun `an account without the inbox says it's off, whatever the count`() =
        draw(WidgetInboxSnapshot(count = 5, enabled = false)) {
            onNode(hasTestTag(INBOX_SENTENCE_TAG)).assert(hasText("Smart Inbox is off"))
            onNode(hasTestTag(INBOX_COUNT_TAG)).assert(hasText("0"))
            onNode(hasTestTag(INBOX_REVIEW_TAG)).assertDoesNotExist()
        }

    @Test
    fun `nothing read yet is the same as nothing waiting`() =
        draw(null) {
            onNode(hasTestTag(INBOX_SENTENCE_TAG)).assert(hasText("Nothing needs you"))
        }

    @Test
    fun `its words are only the label, the count and the sentence, never content`() =
        draw(WidgetInboxSnapshot(count = 12, enabled = true)) {
            // The one fact the widget has is the count: the sentence names no sender, subject, merchant or item.
            onNode(hasTestTag(INBOX_SENTENCE_TAG)).assert(hasText("12 items need you"))
        }
}
