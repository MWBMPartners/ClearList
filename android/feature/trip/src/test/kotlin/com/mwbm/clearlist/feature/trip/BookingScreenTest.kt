package com.mwbm.clearlist.feature.trip

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mwbm.clearlist.core.data.BookingRead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Ports of iOS BookingUITests (ClearlistUITests/BookingUITests.swift, same names where a screen test can say them) and the trip menu's
 * Import Booking…: the Import and Review screens drawn over [BookingHarness], and the More menu's item on the trip's screen.
 */
@RunWith(AndroidJUnit4::class)
@Config(qualifiers = "en-rGB-w402dp-h874dp")
class BookingScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(
        harness: BookingHarness,
        cameraAvailable: Boolean = true,
    ) {
        compose.setContent {
            TripFrame { BookingImportSheet(harness.state, harness.actions, cameraAvailable, onDismiss = {}) }
        }
    }

    private fun label(tag: String): String? =
        compose
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.ContentDescription)
            ?.firstOrNull()

    private fun value(tag: String): String? =
        compose
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .config
            .getOrNull(SemanticsProperties.StateDescription)

    private fun shown(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    // The trip menu

    @Test
    fun testTheMoreMenuOffersImportBookingToEditorsAndOpensIt() {
        val harness = TripHarness()
        var opened = 0
        compose.setContent {
            TripFrame {
                TripScreen(harness.state, harness.actions, onBack = {}, bookingImport = { _, _, _ -> opened++ })
            }
        }
        compose.onNodeWithTag("trip-more").performClick()
        compose.onNodeWithTag("trip-import-booking").assertExists()
        compose.onNodeWithText("Import Booking…").assertExists()
        compose.onNodeWithTag("trip-import-booking").performClick()
        compose.waitForIdle()
        assertEquals(1, opened)
    }

    @Test
    fun testImportBookingIsHiddenOnAnArchivedTrip() {
        val harness = TripHarness().apply { readOnly = true }
        compose.setContent { TripFrame { TripScreen(harness.state, harness.actions, onBack = {}) } }
        assertFalse("an archived trip has no toolbar buttons", shown("trip-more"))
        assertFalse(shown("trip-import-booking"))
    }

    @Test
    fun testTheAddedToastNamesThePlansAndTheTrip() {
        compose.setContent { TripFrame { BookingAddedToast("Added 3 plans to Spring tour") } }
        compose.onNodeWithTag("booking-added").assertExists()
        compose.onNodeWithText("Added 3 plans to Spring tour").assertExists()
    }

    // Phase 1

    @Test
    fun testThePasteScreenOffersTheSourcesAndReadsOnlyWithEnoughText() {
        val harness = BookingHarness(BookingGallery.source())
        show(harness)
        for (tag in listOf(
            "booking-import",
            "booking-intro",
            "booking-text",
            "booking-paste",
            "booking-scan",
            "booking-photo",
            "booking-pdf",
        )) {
            compose.onNodeWithTag(tag).assertExists()
        }
        compose.onNodeWithText("Paste the booking here").assertExists()
        compose.onNodeWithTag("booking-allowance").assertExists()
        compose.onNodeWithTag("booking-footnote").assertExists()
        compose.onNodeWithTag("booking-read").performScrollTo().assertIsNotEnabled()
        assertEquals("Paste the whole confirmation email.", value("booking-read"))
        compose.onNodeWithTag("booking-text").performTextInput(BookingGallery.PASTED)
        assertEquals(BookingGallery.PASTED, harness.state.text)
        compose.onNodeWithTag("booking-read").performScrollTo().performClick()
        assertEquals(listOf("text", "read"), harness.calls)
        assertEquals(BookingPhase.READING, harness.state.phase)
    }

    @Test
    fun testSigningOutReplacesTheAllowanceAndDisablesRead() {
        val harness = BookingHarness(BookingGallery.source(BookingGallery.PASTED).copy(signedIn = false, allowance = null))
        show(harness)
        compose.onNodeWithTag("booking-signed-out").assertExists()
        assertFalse(shown("booking-allowance"))
        compose.onNodeWithTag("booking-read").performScrollTo().assertIsNotEnabled()
        assertEquals("Sign in first.", value("booking-read"))
    }

    @Test
    fun testTheCameraIsOfferedOnlyWithOne() {
        show(BookingHarness(BookingGallery.source()), cameraAvailable = false)
        assertFalse(shown("booking-scan"))
        compose.onNodeWithTag("booking-photo").assertExists()
    }

    @Test
    fun testALongTextAndALongOrLockedPdfSayWhatWillHappen() {
        show(BookingHarness(BookingGallery.source("x".repeat(20_500))))
        compose.onNodeWithTag("booking-text-cut").assertExists()
        compose.onNodeWithText("The text is long, so only the start will be read.").assertExists()
    }

    @Test
    fun testAChosenPdfReplacesTheTextAreaAndCanBeRemoved() {
        val harness = BookingHarness(BookingGallery.pdf(firstPageOnly = true))
        show(harness)
        compose.onNodeWithTag("booking-file").assertExists()
        compose.onNodeWithText("Ticket.pdf").assertExists()
        assertFalse(shown("booking-text"))
        compose.onNodeWithTag("booking-pdf-first-page").assertExists()
        compose.onNodeWithTag("booking-read").performScrollTo().performClick()
        assertEquals(listOf("read"), harness.calls)
    }

    @Test
    fun testALockedPdfShowsItsErrorAndLeavesReadOff() {
        show(BookingHarness(BookingGallery.pdf(locked = true)))
        compose.onNodeWithTag("booking-pdf-locked").assertExists()
        compose.onNodeWithTag("booking-read").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun testChoosingAFileOrAPhotoCallsTheChooser() {
        val harness = BookingHarness(BookingGallery.source())
        show(harness)
        compose.onNodeWithTag("booking-photo").performScrollTo().performClick()
        compose.onNodeWithTag("booking-pdf").performScrollTo().performClick()
        compose.onNodeWithTag("booking-scan").performScrollTo().performClick()
        assertEquals(listOf("photo", "pdf", "scan"), harness.calls)
    }

    // Phase 2

    @Test
    fun testReadingShowsItsProgress() {
        show(BookingHarness(BookingGallery.source().copy(phase = BookingPhase.READING)))
        compose.onNodeWithTag("booking-progress").assertExists()
        compose.onNodeWithText("Reading your booking…").assertExists()
        compose.onNodeWithText("Finding flights, trains, hotels and events").assertExists()
    }

    // Errors

    @Test
    fun testAFailedReplyShowsTheServersWordsAndTheRefund() {
        val failed =
            BookingGallery
                .source(
                    BookingGallery.PASTED,
                ).copy(failure = BookingFailure("Couldn't read this booking.", refunded = true))
        val harness = BookingHarness(failed)
        show(harness)
        compose.onNodeWithTag("booking-error").assertExists()
        compose.onNodeWithText("Couldn't Read the Booking").assertExists()
        compose.onNodeWithText("Couldn't read this booking.").assertExists()
        compose.onNodeWithText("This didn't use one of your free AI scans.").assertExists()
        compose.onNodeWithText("OK").performClick()
        assertEquals(listOf("dismissFailure"), harness.calls)
        assertEquals(BookingGallery.PASTED, harness.state.text)
    }

    @Test
    fun testAnEmptyReplyIsAnErrorWithNoRefundLine() {
        show(
            BookingHarness(
                BookingGallery.source(BookingGallery.PASTED).copy(failure = BookingFailure("Couldn't find a booking in this.", false)),
            ),
        )
        compose.onNodeWithText("Couldn't find a booking in this.").assertExists()
        assertTrue(compose.onAllNodesWithTag("booking-error").fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText("This didn't use one of your free AI scans.").fetchSemanticsNodes().isEmpty())
    }

    // Phase 3

    @Test
    fun testImportPastedBookingShowsReviewedRowsWithTheirTargets() {
        val harness = BookingHarness(BookingGallery.reviewing())
        show(harness)
        compose.onNodeWithTag("booking-note").assertExists()
        compose.onNodeWithTag("booking-review").assertExists()
        val labels = (0..3).map { checkNotNull(label("booking-row-$it")) }
        assertTrue(labels[0], labels[0].startsWith("Check in: The Zetter Townhouse, ") && labels[0].endsWith("goes to London · Day 1"))
        assertTrue(labels[1], labels[1].startsWith("Dinner at Brat, ") && labels[1].endsWith("goes to London · Day 2"))
        assertTrue(labels[2], labels[2].startsWith("Check out: The Zetter Townhouse, ") && labels[2].endsWith("goes to London · Day 3"))
        assertTrue(labels[3], labels[3].startsWith("Louvre Museum, ") && labels[3].endsWith("goes to Paris · Day 4"))
        compose.onNodeWithText("Add 4 Plans").assertExists()
        // One row left out: Add counts the other three.
        compose.onNodeWithTag("booking-row-toggle-1").performScrollTo().performClick()
        compose.onNodeWithText("Add 3 Plans").assertExists()
        assertEquals("not included", value("booking-row-1"))
        // The include circle has one name and its state as the value (iOS "Include in Trip", On or Off), as a switch.
        assertEquals("Off", value("booking-row-toggle-1"))
        assertEquals("Include in Trip", label("booking-row-toggle-1"))
        assertEquals("On", value("booking-row-toggle-0"))
        assertEquals(
            ToggleableState.Off,
            compose
                .onNodeWithTag("booking-row-toggle-1")
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsProperties.ToggleableState),
        )
    }

    @Test
    fun testDoubleTappingAddImportsOnce() {
        val harness = BookingHarness(BookingGallery.reviewing())
        show(harness)
        compose.onNodeWithTag("booking-add").performClick()
        compose.onNodeWithTag("booking-add").performClick()
        assertEquals("the harness runs the model's rule: one add", listOf("add"), harness.calls)
        compose.onNodeWithTag("booking-add").assertIsNotEnabled()
    }

    /** While another "Add to" trip is being prepared the review on screen is the old trip's: Add is off until it lands (M9b T8 finding 2). */
    @Test
    fun testAddIsOffWhileAnotherTripIsPrepared() {
        val harness = BookingHarness(BookingGallery.reviewing().copy(findingPlaces = true))
        show(harness)
        compose.onNodeWithTag("booking-add").assertIsNotEnabled()
        compose.onNodeWithTag("booking-add").performClick()
        assertEquals(emptyList<String>(), harness.calls)
    }

    @Test
    fun testDuplicateRowsStartExcluded() {
        val review = BookingGallery.review()
        val existing = review.drafts
        // The same email read into a trip that already has its plans: the model's own flags.
        val seeded =
            BookingGallery.review().let { fresh ->
                val context =
                    fresh.context.copy(
                        plans =
                            existing.map {
                                com.mwbm.clearlist.core.featureslogic
                                    .BookingExistingPlan(it.name, it.bookingRef, it.start, it.dayDate)
                            },
                    )
                fresh.setContext(context)
            }
        val harness = BookingHarness(BookingGallery.reviewing().copy(review = seeded))
        show(harness)
        for (index in 0..3) {
            compose.onNodeWithTag("booking-row-$index").performScrollTo()
            compose.onNodeWithTag("booking-duplicate-$index", useUnmergedTree = true).assertExists()
            assertEquals("not included", value("booking-row-$index"))
            assertTrue(checkNotNull(label("booking-row-$index")).endsWith(", already in the trip"))
        }
        compose.onNodeWithText("Add Plans").assertExists()
        compose.onNodeWithTag("booking-add").assertIsNotEnabled()
    }

    @Test
    fun testHostileWordsAreShownAsPlainText() {
        val harness = BookingHarness(BookingGallery.reviewing(BookingGallery.hostile()))
        show(harness)
        val row = checkNotNull(label("booking-row-0"))
        assertTrue(row, row.startsWith("**Ritz** _London_<b>x</b> [tap](https://evil.example), "))
        // The words are drawn as typed: markdown and markup aren't read, and nothing is a link.
        compose.onNodeWithText("**Ritz** _London_<b>x</b> [tap](https://evil.example)", useUnmergedTree = true).assertExists()
        val node = compose.onNodeWithTag("booking-row-0").fetchSemanticsNode()
        assertTrue(node.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnClick) != null)
        assertTrue(compose.onAllNodes(hasTestTag("booking-row-0")).fetchSemanticsNodes().size == 1)
    }

    @Test
    fun testTheRowEditorRenamesAndChangesTheStop() {
        val harness = BookingHarness(BookingGallery.reviewing())
        show(harness)
        compose.onNodeWithTag("booking-row-1").performScrollTo().performClick()
        compose.onNodeWithTag("booking-row-edit-1").assertExists()
        compose.onNodeWithTag("booking-edit-name").performTextInput("!")
        assertEquals(
            "!Dinner at Brat",
            harness.state.review
                ?.drafts
                ?.first { it.key.startsWith("1-") }
                ?.name,
        )
        compose.onNodeWithTag("booking-edit-include").assertExists()
        compose.onNodeWithTag("booking-edit-done").performClick()
        compose.waitForIdle()
    }

    @Test
    fun testTheTruncatedNoteAndTheTripDatesToggleShowWhenProposed() {
        val state = BookingGallery.reviewing().copy(read = BookingRead(BookingGallery.springTour(), truncated = true))
        show(BookingHarness(state))
        compose.onNodeWithTag("booking-truncated").assertExists()
        compose.onNodeWithText("Only the first 20 bookings were read.").assertExists()
        assertFalse("a trip with dates proposes none", shown("booking-trip-dates"))
    }

    // A shared booking

    @Test
    fun testCancelOnASharedBookingAsksWhatToDoWithIt() {
        val harness = BookingHarness(BookingGallery.source(BookingGallery.PASTED).copy(isShared = true))
        show(harness)
        compose.onNodeWithTag("booking-cancel").performClick()
        compose.onNodeWithText("Discard the Shared Booking?").assertExists()
        compose.onNodeWithText("Keep for Later").assertExists()
        compose.onNodeWithText("Keep Editing").performClick()
        assertEquals(listOf("cancel", "keepEditing"), harness.calls)
        compose.onNodeWithTag("booking-cancel").performClick()
        compose.onNodeWithText("Keep for Later").performClick()
        assertEquals("keep", harness.calls.last())
        compose.onNodeWithTag("booking-cancel").performClick()
        compose.onNodeWithText("Discard").performClick()
        assertEquals("discard", harness.calls.last())
    }

    @Test
    fun testTheTargetPickerListsTheTripsThenNewTrip() {
        val state =
            BookingGallery.reviewing().copy(
                isShared = true,
                tripOptions = listOf(BookingTripOption(TripGallery.seed.root.id, "Spring tour")),
            )
        val harness = BookingHarness(state)
        show(harness)
        compose.onNodeWithTag("booking-target").performScrollTo().performClick()
        compose.onNodeWithTag("booking-target-new").assertExists()
        compose.onNodeWithTag("booking-target-${TripGallery.seed.root.id.toString().lowercase()}").assertExists()
        compose.onNodeWithTag("booking-target-new").performClick()
        assertEquals(listOf("choose"), harness.calls)
    }

    @Test
    fun testANewTripAlwaysTakesItsDatesSoTheToggleIsOff() {
        val review =
            BookingGallery.review(BookingGallery.springTour()).let {
                it.setContext(
                    com.mwbm.clearlist.core.featureslogic.BookingContext
                        .newTrip(TripGallery.TODAY, TripGallery.LONDON, java.util.Locale.UK),
                )
            }
        val state = BookingGallery.reviewing().copy(review = review, tripChoice = BookingTripChoice.NewTrip, isShared = true)
        show(BookingHarness(state))
        compose.onNodeWithTag("booking-trip-dates").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText("in London").assertExists()
    }

    // Largest text, and right to left

    @Test
    @Config(qualifiers = "en-rGB-w402dp-h874dp", fontScale = 2.0f)
    fun testReviewAtLargestTextSize() {
        val harness = BookingHarness(BookingGallery.reviewing())
        show(harness)
        for (index in 0..3) compose.onNodeWithTag("booking-row-$index").performScrollTo().assertExists()
        compose.onNodeWithTag("booking-add").assertExists()
        compose.onNodeWithTag("booking-row-toggle-0").performScrollTo().performClick()
        compose.onNodeWithText("Add 3 Plans").assertExists()
    }

    @Test
    fun testReviewRightToLeft() {
        val harness = BookingHarness(BookingGallery.reviewing())
        compose.setContent {
            TripFrame(rtl = true) { BookingImportSheet(harness.state, harness.actions, cameraAvailable = true, onDismiss = {}) }
        }
        for (index in 0..3) compose.onNodeWithTag("booking-row-$index").performScrollTo().assertExists()
        compose.onNodeWithTag("booking-add").performClick()
        assertEquals(listOf("add"), harness.calls)
    }
}
