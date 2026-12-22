package com.mwbm.clearlist.feature.inbox

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.inbox.InboxBookingRequest
import com.mwbm.clearlist.core.data.inbox.InboxBookingReview
import com.mwbm.clearlist.core.data.inbox.InboxFiledNotice
import com.mwbm.clearlist.core.data.inbox.InboxFiledPlace
import com.mwbm.clearlist.core.data.inbox.InboxStoreState
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.featureslogic.BookingFacts
import com.mwbm.clearlist.core.featureslogic.DestinationRule
import com.mwbm.clearlist.core.featureslogic.InboxBooking
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/** ClearList V2 G8 and G1 on the inbox sheet: the filed notice, Booking Changes in place of Confirm, and no card without news. */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class InboxLearnedAndFiledTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private class Host(
        private val booking: InboxBookingRequest? = null,
        private val news: List<DestinationRule> = emptyList(),
    ) : InboxHost by FakeInboxHost() {
        var undone = 0
        var dismissed = 0

        override suspend fun bookingReview(action: InboxActionRow) =
            booking?.let { InboxBookingReview(InboxBooking.Review(next = 0, holdsConfirm = true), it) }

        override suspend fun undoFiled() {
            undone++
        }

        override fun learnedNews() = news

        override fun dismissLearned() {
            dismissed++
        }
    }

    private fun show(
        state: InboxStoreState,
        host: InboxHost,
        openers: InboxOpeners = InboxOpeners(),
    ) {
        compose.setContentForCapture {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = false) {
                CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
                    Box(Modifier.fillMaxSize()) {
                        val sheet = rememberClearlistSheetState(InboxDetents, SheetDetent.Large)
                        InboxSheet(state, host, openers, onDismiss = {}, sheetState = sheet)
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
    }

    private fun count(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().size

    @Test
    fun `the filed notice offers undo`() {
        val host = Host()
        val notice = InboxFiledNotice("a", InboxFiledPlace.Named("Lisbon"), 1, canUndo = true)
        show(InboxSamples.state().copy(filed = notice), host)
        compose.onNodeWithTag("inbox-filed-undo").performClick()
        compose.waitForIdle()
        assertEquals(1, host.undone)
    }

    @Test
    fun `the learned card shows only with news and can be dismissed`() {
        val host = Host(news = listOf(LEARNED))
        show(InboxSamples.state(), host)
        compose.onNodeWithTag("inbox-learned-card-dismiss").performClick()
        compose.mainClock.advanceTimeBy(500)
        assertEquals(1, host.dismissed)
        assertEquals(0, count("inbox-learned-card"))
    }

    @Test
    fun `a changed booking is reviewed instead of confirmed`() {
        val action = InboxSamples.needsYou.actions.first()
        val request =
            InboxBookingRequest(
                UUID.randomUUID(),
                UUID.randomUUID(),
                BookingFacts(),
                null,
                null,
                cancels = false,
                zoneAssumed = false,
            )
        val openers = InboxOpeners(bookingSheet = { _, _, _ -> })
        show(InboxSamples.state(InboxSamples.needsYou), Host(booking = request), openers)
        assertEquals(1, count("inbox-review-booking-${action.id.lowercase()}"))
        assertEquals(0, count(inboxConfirmTag(action.id.lowercase())))
    }

    private companion object {
        val LEARNED =
            DestinationRule(
                "type:event",
                "type",
                com.mwbm.clearlist.core.featureslogic
                    .Destination(true),
                3,
            )
    }
}
