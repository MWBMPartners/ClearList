package com.mwbm.clearlist.feature.inbox

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.inbox.FileByHandActions
import com.mwbm.clearlist.core.data.inbox.FileByHandDraft
import com.mwbm.clearlist.core.data.inbox.FileByHandOutcome
import com.mwbm.clearlist.core.data.inbox.InboxBookingRequest
import com.mwbm.clearlist.core.data.inbox.InboxBookingReview
import com.mwbm.clearlist.core.data.inbox.InboxFiledNotice
import com.mwbm.clearlist.core.data.inbox.InboxFiledPlace
import com.mwbm.clearlist.core.data.inbox.InboxFinding
import com.mwbm.clearlist.core.data.inbox.InboxReconcileReport
import com.mwbm.clearlist.core.data.inbox.InboxRow
import com.mwbm.clearlist.core.data.inbox.InboxStatus
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.SheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.featureslogic.BookingFacts
import com.mwbm.clearlist.core.featureslogic.Destination
import com.mwbm.clearlist.core.featureslogic.DestinationRule
import com.mwbm.clearlist.core.featureslogic.InboxBooking
import com.mwbm.clearlist.core.network.inbox.InboxActionRow
import com.mwbm.clearlist.testing.screenshot.captureRoot
import com.mwbm.clearlist.testing.screenshot.setContentForCapture
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.util.UUID

/**
 * The Smart Inbox in each of the five styles, light and dark (src/test/screenshots/inbox-styles/<screen>-<style>-<mode>.png): the sheet
 * with every group (question, receipt to confirm, held link, on its way, organised), "Nothing to Review", the Heads Up group, and an
 * applied update with its kept edit (a reconcile card). The Native ones match the screens in [InboxScreenshotTest]'s layout; the
 * others show the style's card radius and hairline, which Ledger's and Tint's flat surfaces need (docs/STYLE_COVERAGE.md).
 * `check` compares them pixel for pixel.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en-rGB-w402dp-h874dp-hdpi")
class InboxStylesScreenshotTest(
    private val style: ClearlistStyle,
    private val dark: Boolean,
) {
    @get:Rule
    val compose = createComposeRule()

    private val mode get() = if (dark) "dark" else "light"

    private fun shoot(
        name: String,
        content: @Composable () -> Unit,
    ) {
        compose.setContentForCapture {
            ClearlistTheme(style = style, darkMode = dark) {
                CompositionLocalProvider(LocalSheetsInPlace provides SheetsInPlace(topInset = 62.dp, bottomInset = 34.dp)) {
                    Box(Modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) { content() }
                }
            }
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.captureRoot("src/test/screenshots/inbox-styles/$name-${style.raw}-$mode.png")
    }

    private fun sheet(
        state: com.mwbm.clearlist.core.data.inbox.InboxStoreState,
        host: InboxHost = FakeInboxHost(),
    ): @Composable () -> Unit =
        {
            val sheetState = rememberClearlistSheetState(InboxDetents, SheetDetent.Large)
            InboxSheet(state, host, InboxOpeners(), onDismiss = {}, sheetState = sheetState)
        }

    @Test
    fun everyGroup() =
        shoot(
            "every-group",
            sheet(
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
            ),
        )

    @Test
    fun nothingFound() = shoot("nothing-found", sheet(InboxSamples.state(InboxSamples.nothingFound, InboxSamples.held)))

    @Test
    fun nothingToReview() = shoot("empty", sheet(InboxSamples.state()))

    /** ClearList V2: a capture that never reached the server offers "File by Hand". */
    @Test
    fun byHandRow() = shoot("by-hand-row", byHandSheet())

    /** The same at the largest text, once each style. */
    @Test
    fun byHandRowLarge() {
        assumeFalse(dark)
        shoot("by-hand-row-large") {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) { byHandSheet()() }
        }
    }

    private fun byHandSheet(): @Composable () -> Unit {
        val item = UUID(0, 7).toString()
        val row = InboxSamples.nothingFound.copy(id = item, importId = null, outboxItemId = item)
        val actions =
            object : FileByHandActions {
                override suspend fun draft(itemId: UUID): FileByHandDraft? = null

                override suspend fun save(
                    itemId: UUID,
                    name: String,
                    listId: UUID?,
                ) = FileByHandOutcome.SAVED
            }
        val host =
            object : InboxHost by FakeInboxHost() {
                override val byHand: FileByHandActions = actions
            }
        return sheet(InboxSamples.state(row), host)
    }

    @Test
    fun headsUp() =
        shoot("heads-up") {
            InboxHeadsUpGroup(
                listOf(
                    finding(
                        "overlap:t1",
                        "urgent",
                        "trip",
                        "Walking tour and Lunch at Time Out overlap by 30 minutes on Lisbon. Check the times.",
                    ),
                    finding(
                        "duplicate_receipt:r1+r2",
                        "digest",
                        "receipt",
                        "Pret on 9 Mar looks recorded twice for £8.45. Delete the extra if it's a repeat.",
                    ),
                    finding("recipe_suggestion:c1", "digest", "recipe", "Dal: 1 of 3 ingredients seems to be on a shopping list already."),
                ),
                canOpen = { it.link.kind != "recipe" },
                onOpen = {},
                onDismiss = {},
            )
        }

    /** A reconcile card: an applied update whose kept edit is named. */
    @Test
    fun reconcileUpdate() {
        val flight = InboxSamples.id(301)
        val update =
            InboxActionRow(
                id = InboxSamples.id(11),
                importId = InboxSamples.id(1011),
                ordinal = 0,
                kind = "trip.update_plans",
                payload =
                    obj(
                        "new_ids" to obj(),
                        "target" to obj("action" to text(InboxSamples.id(1))),
                        "plans" to
                            array(
                                obj(
                                    "id" to text(flight),
                                    "changes" to
                                        array(
                                            obj(
                                                "field" to text("title"),
                                                "from" to text("BA 501 to Lisbon"),
                                                "to" to text("BA 501 (gate B7)"),
                                            ),
                                            obj("field" to text("place"), "from" to text("Heathrow"), "to" to text("Heathrow T5")),
                                        ),
                                ),
                            ),
                    ),
                state = "applied",
                version = 1,
                accountScope = "alice",
            )
        val row =
            InboxRow(
                id = InboxSamples.id(1011),
                importId = InboxSamples.id(1011),
                kind = "text",
                channel = "ios_share",
                serverStatus = "needs_review",
                status = InboxStatus.FILED,
                title = "BA 501 changed",
                capturedAt = "2026-12-18T09:25:00Z",
                actions = listOf(update),
            )
        val host =
            object : InboxHost by FakeInboxHost() {
                override suspend fun planNames(action: InboxActionRow): Map<String, String> = mapOf(flight to "BA 501 to Lisbon")

                override suspend fun reconcileReport(action: InboxActionRow): InboxReconcileReport? =
                    InboxReconcileReport(kept = mapOf(flight to listOf("place")))
            }
        shoot("reconcile-update", sheet(InboxSamples.state(row), host))
    }

    /** ClearList V2: "What I learned", a changed booking and "Added to … · Undo". */
    @Test
    fun learnedBookingAndFiled() {
        val action = InboxSamples.needsYou.actions.first()
        val host =
            object : InboxHost by FakeInboxHost() {
                override fun learnedNews() = listOf(DestinationRule("type:event", "type", Destination(true), 3))

                override suspend fun bookingReview(action: InboxActionRow) =
                    InboxBookingReview(
                        InboxBooking.Review(next = 0, holdsConfirm = true),
                        InboxBookingRequest(UUID(0, 1), UUID(0, 2), BookingFacts(), null, null, cancels = false, zoneAssumed = false),
                    )
            }
        val state =
            InboxSamples.state(InboxSamples.needsYou).copy(
                filed = InboxFiledNotice(action.id, InboxFiledPlace.Named("Lisbon"), 1, canUndo = true),
            )
        shoot("learned-booking-filed") {
            val sheetState = rememberClearlistSheetState(InboxDetents, SheetDetent.Large)
            InboxSheet(state, host, InboxOpeners(bookingSheet = { _, _, _ -> }, learnedRules = {}), onDismiss = {}, sheetState = sheetState)
        }
    }

    /** ClearList V2: "File These by Itself?" at the top, and what was filed after a yes. */
    @Test
    fun filingOffer() = shoot("filing-offer", offerSheet())

    /** The same at the largest text, once each style. */
    @Test
    fun filingOfferLarge() {
        assumeFalse(dark)
        shoot("filing-offer-large") {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) { offerSheet()() }
        }
    }

    private fun offerSheet(): @Composable () -> Unit {
        val saved = InboxSamples.organised
        // Filed within the week, which "Filed by Itself This Week" counts from now.
        val now = Instant.now().toString()
        val row = saved.copy(actions = saved.actions.map { it.copy(policy = JsonPrimitive("auto"), updatedAt = now) })
        val host =
            object : InboxHost by FakeInboxHost() {
                override fun filedAbout(row: InboxRow) = InboxSamples.offer.about
            }
        return sheet(InboxSamples.state(row).copy(canChoose = true, offer = InboxSamples.offer.copy(shared = true)), host)
    }

    private fun finding(
        id: String,
        severity: String,
        kind: String,
        message: String,
    ) = InboxFinding(
        id,
        id.substringBefore(':'),
        severity,
        message,
        InboxFinding.Link(kind, id.substringAfter(':')),
        listOf(id.substringAfter(':')),
    )

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}-{1}")
        fun cases(): List<Array<Any>> = ClearlistStyle.entries.flatMap { style -> listOf(false, true).map { arrayOf(style, it) } }
    }
}
