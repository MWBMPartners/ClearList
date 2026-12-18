package com.mwbm.clearlist.feature.inbox

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.inbox.InboxApplier
import com.mwbm.clearlist.core.data.inbox.InboxStoreState
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/**
 * The Smart Inbox sheet in place over the screen, light, dark and right to left (src/test/screenshots/inbox/<state>-<mode>.png): a
 * question about where a booking goes, what needs the person (a receipt, a hold), what is on its way, and what is organised with
 * Undo and its kept note; the editing state; and "Nothing to Review". There is no iOS capture of the sheet to lay beside them (the
 * simulator can't run, B1), so these are the Android reference; `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class InboxScreenshotTest(
    private val mode: String,
) {
    @get:Rule
    val compose = createComposeRule()

    private val dark get() = mode == "dark"
    private val rtl get() = mode == "rtl"

    private fun shoot(
        name: String,
        state: InboxStoreState,
        host: FakeInboxHost = FakeInboxHost(),
        editing: (RowUi) -> Unit = {},
    ) {
        compose.setContentForCapture {
            ClearlistTheme(style = ClearlistStyle.NATIVE, darkMode = dark) {
                CompositionLocalProvider(
                    LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp),
                    LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
                ) {
                    Box(Modifier.fillMaxSize()) {
                        val sheet = rememberClearlistSheetState(InboxDetents, SheetDetent.Large)
                        androidx.compose.runtime.LaunchedEffect(Unit) { editing(RowUi()) }
                        InboxSheet(state, host, InboxOpeners(), onDismiss = {}, sheetState = sheet)
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/inbox/$name-$mode.png")
    }

    /** A booking that fits two trips: the question, one button per trip and "Make a New Trip"; nothing is filed until it's answered. */
    @Test
    fun questions() =
        shoot(
            "questions",
            InboxSamples.state(InboxSamples.asking),
            FakeInboxHost(
                candidates =
                    mapOf(
                        InboxSamples.asking.actions
                            .first()
                            .id to listOf(InboxSamples.lisbonWeekend, InboxSamples.lisbonFamily),
                    ),
            ),
        )

    /** A receipt to confirm, edit or dismiss, and a link held for the month's allowance. */
    @Test
    fun needsYou() = shoot("needs-you", InboxSamples.state(InboxSamples.needsYou, InboxSamples.held))

    /** What is on its way: received, and saved on this device. */
    @Test
    fun onItsWay() = shoot("on-its-way", InboxSamples.state(InboxSamples.onItsWay, InboxSamples.saved))

    /** Organised: applied, with Open and Undo, and the note when an undo kept an edited record. */
    @Test
    fun organised() {
        val applied = InboxSamples.organised.actions.first()
        shoot(
            "organised",
            InboxSamples.state(InboxSamples.organised, kept = mapOf(applied.id to listOf(UUID.randomUUID()))),
            FakeInboxHost(destinations = mapOf(applied.id to InboxApplier.Destination.ListOrTrip(UUID.randomUUID()))),
        )
    }

    /** Every group at once, as a signed-in person with a busy week sees it. */
    @Test
    fun everyGroup() =
        shoot(
            "every-group",
            InboxSamples.state(
                InboxSamples.asking,
                InboxSamples.needsYou,
                InboxSamples.held,
                InboxSamples.onItsWay,
                InboxSamples.saved,
                InboxSamples.organised,
            ),
            FakeInboxHost(
                candidates =
                    mapOf(
                        InboxSamples.asking.actions
                            .first()
                            .id to listOf(InboxSamples.lisbonWeekend, InboxSamples.lisbonFamily),
                    ),
            ),
        )

    @Test
    fun nothingToReview() = shoot("empty", InboxSamples.state())

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun modes(): List<Array<Any>> = listOf(arrayOf("light"), arrayOf("dark"), arrayOf("rtl"))
    }
}
