package com.mwbm.clearlist.feature.trip

import com.mwbm.clearlist.testing.iossources.IosSources
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Import Booking's screens against the Swift they port (holiday plan M9b: ViewsBookingImportView.swift, ViewsBookingReviewView.swift,
 * ServicesBookingImportService.swift), so a change on iOS fails here until Android follows: every accessibility identifier is in the
 * Swift and in a testTag here (the numbered ones as their pattern), and, because a booking's words are a stranger's, no screen shows
 * them as anything but plain text.
 */
class BookingSourcesTest {
    private val ios: File get() = IosSources.clearlist

    private fun swift(file: String): String = File(ios, file).readText()

    private val screens = listOf("BookingImportScreen.kt", "BookingReviewScreen.kt", "BookingRowText.kt", "BookingImportViewModel.kt")

    private fun kotlin(vararg files: String): String =
        files.joinToString("\n") { File("src/main/kotlin/com/mwbm/clearlist/feature/trip/$it").readText() }

    private val identifier = Regex("""accessibilityIdentifier\("([a-z-]+?)(?:-\\\(\w+\))?"\)""")

    /** The identifiers iOS's two screens and the menu name, the numbered ones without their number. */
    private val iosIdentifiers: Set<String> by lazy {
        (swift("ViewsBookingImportView.swift") + swift("ViewsBookingReviewView.swift") + swift("ViewsTripRootView.swift"))
            .let { source -> identifier.findAll(source).map { it.groupValues[1] }.toSet() }
            .filter { it.startsWith("booking") || it == "trip-import-booking" }
            .toSet()
    }

    @Test
    fun `every identifier iOS's booking screens name is a testTag here`() {
        assertTrue("found only $iosIdentifiers", iosIdentifiers.size > 25)
        val code = kotlin(*screens.toTypedArray()) + File("src/main/kotlin/com/mwbm/clearlist/feature/trip/TripScreen.kt").readText()
        // iOS's `booking-error` is an alert, which can't carry an identifier (the notes say so); Android's prompt does.
        val missing =
            iosIdentifiers.filter { id ->
                // A tag is written whole ("booking-text"), or as the start of a numbered one ("booking-row-$index").
                !code.contains("\"$id\"") && !code.contains("\"$id-$")
            }
        assertEquals(emptyList<String>(), missing.sorted())
    }

    @Test
    fun `the identifiers iOS lists for the screens are all there`() {
        val design =
            listOf(
                "trip-import-booking",
                "booking-import",
                "booking-text",
                "booking-paste",
                "booking-scan",
                "booking-photo",
                "booking-pdf",
                "booking-file",
                "booking-file-remove",
                "booking-read",
                "booking-allowance",
                "booking-progress",
                "booking-error",
                "booking-review",
                "booking-note",
                "booking-truncated",
                "booking-target",
                "booking-trip-dates",
                "booking-add",
                "booking-cancel",
                "booking-added",
                "booking-intro",
                "booking-footnote",
                "booking-signed-out",
                "booking-pdf-locked",
                "booking-pdf-first-page",
                "booking-text-cut",
                "booking-edit-name",
                "booking-edit-stop",
                "booking-edit-include",
                "booking-edit-done",
                // F8 §2: a hotel near another stop than its dates.
                "booking-edit-near-stop",
            )
        val code = kotlin(*screens.toTypedArray()) + File("src/main/kotlin/com/mwbm/clearlist/feature/trip/TripScreen.kt").readText()
        assertEquals(emptyList<String>(), design.filter { !code.contains("\"$it\"") })
        val numberedTags =
            listOf("booking-stop-", "booking-row-", "booking-row-toggle-", "booking-row-edit-", "booking-duplicate-", "booking-near-stop-")
        for (numbered in numberedTags) {
            assertTrue(numbered, code.contains("\"$numbered$"))
        }
    }

    /**
     * F8 §2 (docs/plans/designs/F8-suggestions-you-can-trust.md): a hotel near another stop than its dates says so on its row and
     * aloud, TalkBack offers the move, and the editor has it one tap away with a note, in iOS's words.
     */
    @Test
    fun `a hotel near another stop is pointed out in iOS's words`() {
        val review = swift("ViewsBookingReviewView.swift")
        val service = swift("ServicesBookingImportService.swift")
        val strings = File("src/main/res/values/strings.xml").readText()
        for ((swiftText, file, xml) in listOf(
            Triple("Text(verbatim: \"Near \\(nearStop): check the stop\")", review, "Near %1\$s: check the stop"),
            // iOS appends to the label; Android's one string takes the label too, so a translation can order it.
            Triple("text += \", near \\(nearStop): check the stop\"", service, "%1\$s, near %2\$s: check the stop"),
            Triple("Text(verbatim: \"Move to \\(near.name)\")", review, "Move to %1\$s"),
            Triple(
                "Text(verbatim: \"The hotel is near \\(near.name), not the stop its dates are in.\")",
                review,
                "The hotel is near %1\$s, not the stop its dates are in.",
            ),
        )) {
            assertTrue("$swiftText isn't in the Swift", file.contains(swiftText))
            assertTrue("$xml isn't a string", strings.contains(">$xml</string>"))
        }
        // The row's action and the editor's button do the same: the rule's move, check-in and check-out together.
        assertEquals(2, Regex("""model\.mutate \{ \$0\.moveToNearStop\(""").findAll(review).count())
        val code = kotlin(*screens.toTypedArray())
        assertEquals(2, Regex("""actions\.moveToNearStop\(""").findAll(code).count())
        assertTrue(code.contains("public fun moveToNearStop(key: String): Unit = change { it.moveToNearStop(key) }"))
        assertTrue(code.contains("BookingRowText.spokenLabel(resources, draft, target, locale, near?.name)"))
    }

    @Test
    fun `iOS shows booking words as plain text, and so does Android`() {
        // iOS: `Text("...")` reads markdown and makes links tappable, so the screens use `Text(verbatim:)`.
        val review = swift("ViewsBookingReviewView.swift")
        assertTrue(review.contains("Text(verbatim: draft.name)"))
        // The toast inflects its count alone ("1 plan", "3 plans"): the trip's name stays out of the Markdown around it.
        val service = swift("ServicesBookingImportService.swift")
        assertTrue(service.contains("AttributedString(localized: \"^[\\(count) plan](inflect: true)\")"))
        assertTrue(service.contains("return \"Added \\(plans) to \\(trip)\""))
        // Android: nothing in the booking screens builds styled, linked or HTML text, or lets the system find links in it.
        val banned =
            listOf(
                "AnnotatedString",
                "LinkAnnotation",
                "ClickableText",
                "Linkify",
                "fromHtml",
                "HtmlCompat",
                "autoLink",
                "buildAnnotatedString",
                "Markdown",
            )
        val code =
            kotlin(*screens.toTypedArray())
                .lines()
                .filterNot {
                    it.trimStart().startsWith("//") || it.trimStart().startsWith("*")
                }.joinToString("\n")
        for (word in banned) assertTrue("$word must not show booking text", !code.contains(word))
        // Every string the screens draw from the booking goes to BasicText, Prompt's Text or a text field as a String.
        assertTrue(File("src/main/kotlin/com/mwbm/clearlist/feature/trip/BookingReviewScreen.kt").readText().contains("draft.name,"))
    }

    @Test
    fun `the service's words are the strings Android shows`() {
        val service = swift("ServicesBookingImportService.swift")
        for (
        message in
        listOf(
            "Paste the whole confirmation email.",
            "This PDF is locked or damaged, so it can't be read.",
            "Couldn't reach ClearList. Check your connection and try again.",
            "Couldn't find a booking in this.",
            "This PDF is too long to read in one scan.",
            "Booking import isn't available yet.",
        )
        ) {
            assertTrue(message, service.contains("\"$message\""))
        }
        val kotlin = File("../../core/data/src/main/kotlin/com/mwbm/clearlist/core/data/BookingImporter.kt").readText()
        for (
        message in
        listOf(
            "Paste the whole confirmation email.",
            "This PDF is locked or damaged, so it can't be read.",
            "Couldn't reach ClearList. Check your connection and try again.",
            "Couldn't find a booking in this.",
            "This PDF is too long to read in one scan.",
        )
        ) {
            assertTrue(message, kotlin.contains("\"$message\""))
        }
    }

    /** The "Add to" section's row says "Trip", so the header isn't said twice (UI clean-up pass 2). */
    @Test
    fun `the trip row under Add to says Trip, as on iOS`() {
        val review = swift("ViewsBookingReviewView.swift")
        assertTrue(review.contains("Section(\"Add to\") {"))
        assertTrue(review.contains("Picker(\"Trip\", selection:"))
        val strings = File("src/main/res/values/strings.xml").readText()
        assertTrue(strings.contains("<string name=\"booking_add_to\">Add to</string>"))
        assertTrue(strings.contains("<string name=\"booking_target_row\">Trip</string>"))
        assertTrue(kotlin("BookingReviewScreen.kt").contains("stringResource(R.string.booking_target_row)"))
    }

    /** Booking import waits for the same AI notice as a receipt, with Cancel because there is no on-device reader. */
    @Test
    fun `the booking notice and footnote match iOS`() {
        val notice = swift("ServicesAIScanNotice.swift")
        val view = swift("ViewsBookingImportView.swift")
        val strings = File("src/main/res/values/strings.xml").readText()
        assertTrue(notice.contains("static let title = \"Read with AI\""))
        assertTrue(notice.contains("static let cancelButton = \"Cancel\""))
        assertTrue(view.contains("ClearList does not keep the booking text or photo."))
        assertTrue(!view.contains("isn't kept"))
        assertTrue(strings.contains(">Read with AI</string>"))
        assertTrue(strings.contains("ClearList does not keep the booking text or photo."))
        assertTrue(!strings.contains("isn't kept"))
        val bookingMessage =
            "ClearList sends this booking\\'s text, or its photo and extracted text, to Anthropic, our AI provider, to read it. We remove the personal details we can, but some may still be shared. By continuing, you agree to this. You can change this in Settings."
        assertTrue(strings.contains(bookingMessage))
        assertTrue(notice.contains("booking's text, or its photo and extracted text"))
    }
}
