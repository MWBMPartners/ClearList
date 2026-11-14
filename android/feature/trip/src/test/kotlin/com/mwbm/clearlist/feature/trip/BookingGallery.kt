package com.mwbm.clearlist.feature.trip

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mwbm.clearlist.core.data.BookingRead
import com.mwbm.clearlist.core.data.BookingSource
import com.mwbm.clearlist.core.data.BookingTripContext
import com.mwbm.clearlist.core.featureslogic.BookingEndpoint
import com.mwbm.clearlist.core.featureslogic.BookingEntry
import com.mwbm.clearlist.core.featureslogic.BookingKind
import com.mwbm.clearlist.core.featureslogic.BookingPlace
import com.mwbm.clearlist.core.featureslogic.BookingReview
import com.mwbm.clearlist.core.network.ScanBalance
import java.util.Locale

/** The booking screens' data (iOS UITestBookingSeed "spring-tour" and "hostile") on the seeded "Spring tour", for tests and screenshots. */
internal object BookingGallery {
    const val PASTED: String = "Booking confirmation: The Zetter Townhouse, London. Check-in 15:00, check-out 11:00, reference ZT4821."

    private fun place(
        name: String,
        city: String,
        country: String,
        zone: String,
    ) = BookingPlace(name = name, city = city, country = country, timeZone = zone)

    /** A hotel stay in London (two plans), a dinner in London and an event in Paris, on the trip seed's days. */
    fun springTour(): List<BookingEntry> {
        val zetter = place("The Zetter Townhouse", "London", "United Kingdom", "Europe/London")
        return listOf(
            BookingEntry(
                BookingKind.HOTEL,
                "The Zetter Townhouse",
                reference = "ZT4821",
                start = BookingEndpoint(TripGallery.day(0), "15:00", zetter),
                end = BookingEndpoint(TripGallery.day(2), "11:00", zetter),
            ),
            BookingEntry(
                BookingKind.RESTAURANT,
                "Dinner at Brat",
                start = BookingEndpoint(TripGallery.day(1), "20:00", place("Brat", "London", "United Kingdom", "Europe/London")),
            ),
            BookingEntry(
                BookingKind.EVENT,
                "Louvre Museum",
                start = BookingEndpoint(TripGallery.day(3), "10:00", place("Louvre Museum", "Paris", "France", "Europe/Paris")),
            ),
        )
    }

    /** One event whose words hide characters, markdown and a link: what the review must show as plain text. */
    fun hostile(): List<BookingEntry> =
        listOf(
            BookingEntry(
                BookingKind.EVENT,
                "**Ritz** _London_<b>x</b> [tap](https://evil.example)",
                reference = "XK42",
                start = BookingEndpoint(TripGallery.day(0), "19:00", place("Ritz", "London", "United Kingdom", "Europe/London")),
            ),
        )

    fun review(
        entries: List<BookingEntry> = springTour(),
        locale: Locale = Locale.UK,
    ): BookingReview {
        val seed = TripGallery.seed
        val context =
            BookingTripContext.context(
                seed.root,
                seed.lists,
                seed.items,
                TripGallery.TODAY,
                TripGallery.LONDON,
                locale,
            )
        return BookingReview(entries, context)
    }

    fun reviewing(entries: List<BookingEntry> = springTour()): BookingImportState =
        BookingImportState(
            phase = BookingPhase.REVIEW,
            text = PASTED,
            read = BookingRead(entries),
            review = review(entries),
            tripChoice = BookingTripChoice.Existing(TripGallery.seed.root.id),
            tripName = TripSeed.TRIP_NAME,
            signedIn = true,
            allowance = ScanBalance.of(3),
        )

    fun source(text: String = ""): BookingImportState =
        BookingImportState(
            text = text,
            tripChoice = BookingTripChoice.Existing(TripGallery.seed.root.id),
            signedIn = true,
            allowance = ScanBalance.of(3),
        )

    fun pdf(
        name: String = "Ticket.pdf",
        firstPageOnly: Boolean = false,
        locked: Boolean = false,
    ): BookingImportState =
        source().copy(
            file = BookingFile(BookingSource.Pdf(ByteArray(1)), name, isPdf = true, firstPageOnly = firstPageOnly, locked = locked),
        )
}

/** The Import sheet over values held in memory: its actions are the model's, run on the state, so a Compose test drives the screens. */
internal class BookingHarness(
    initial: BookingImportState,
) {
    var state by mutableStateOf(initial)
    val calls = mutableListOf<String>()

    private fun change(edit: (BookingReview) -> BookingReview) {
        state.review?.let { state = state.copy(review = edit(it)) }
    }

    val actions =
        BookingImportActions(
            setText = {
                calls += "text"
                state = state.copy(text = it)
            },
            paste = { calls += "paste" },
            scanTicket = { calls += "scan" },
            choosePhoto = { calls += "photo" },
            choosePdf = { calls += "pdf" },
            removeFile = {
                calls += "remove"
                state = state.copy(file = null)
            },
            read = {
                calls += "read"
                state = state.copy(phase = BookingPhase.READING)
            },
            cancel = {
                calls += "cancel"
                if (state.isShared) state = state.copy(showDiscardDialog = true)
            },
            dismissFailure = {
                calls += "dismissFailure"
                state = state.copy(failure = null)
            },
            discard = { calls += "discard" },
            keepForLater = { calls += "keep" },
            keepEditing = {
                calls += "keepEditing"
                state = state.copy(showDiscardDialog = false)
            },
            add = {
                // As the model: once.
                if (!state.adding) {
                    calls += "add"
                    state = state.copy(adding = true)
                }
            },
            review =
                BookingReviewActions(
                    choose = { calls += "choose" },
                    setTripDates = { on -> change { it.setTripDates(on) } },
                    setStop = { index, on -> change { it.setStop(index, on) } },
                    setIncluded = { key, on -> change { it.setIncluded(key, on) } },
                    rename = { key, name -> change { it.rename(key, name) } },
                    retarget = { key, target -> change { it.retarget(key, target) } },
                ),
        )
}
