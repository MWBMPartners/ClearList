package com.mwbm.clearlist.feature.trip

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.common.DeviceZone
import com.mwbm.clearlist.core.data.AiScanNotice
import com.mwbm.clearlist.core.data.AiScanNoticeStore
import com.mwbm.clearlist.core.data.BookingAddResult
import com.mwbm.clearlist.core.data.BookingBackend
import com.mwbm.clearlist.core.data.BookingImporter
import com.mwbm.clearlist.core.data.BookingInboxStore
import com.mwbm.clearlist.core.data.BookingPdf
import com.mwbm.clearlist.core.data.BookingRead
import com.mwbm.clearlist.core.data.BookingReadOutcome
import com.mwbm.clearlist.core.data.BookingSource
import com.mwbm.clearlist.core.data.BookingTripContext
import com.mwbm.clearlist.core.data.BookingWriter
import com.mwbm.clearlist.core.data.ListStore
import com.mwbm.clearlist.core.data.ScanAllowance
import com.mwbm.clearlist.core.data.SharedBooking
import com.mwbm.clearlist.core.data.TripRepository
import com.mwbm.clearlist.core.featureslogic.BookingContext
import com.mwbm.clearlist.core.featureslogic.BookingInbox
import com.mwbm.clearlist.core.featureslogic.BookingReview
import com.mwbm.clearlist.core.featureslogic.BookingTarget
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.ScanBalance
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.ZoneId
import java.util.Locale
import java.util.UUID

// Import bookings with AI (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.11; iOS `BookingImportModel`,
// ServicesBookingImportService.swift): the model behind the Import and Review screens.

/** Where an import came from (§1.11; iOS `BookingImportTarget`): a trip's More menu, or the share target's inbox. */
public sealed interface BookingImportTarget {
    public data class Trip(
        val rootId: UUID,
    ) : BookingImportTarget

    /** A shared booking waiting in [BookingInboxStore] under this id. */
    public data class Shared(
        val id: String,
    ) : BookingImportTarget
}

/** "Add to": a new trip, or one of the person's (iOS `BookingTripChoice`). */
public sealed interface BookingTripChoice {
    public data object NewTrip : BookingTripChoice

    public data class Existing(
        val rootId: UUID,
    ) : BookingTripChoice
}

/** A trip the "Add to" picker offers. */
public data class BookingTripOption(
    val id: UUID,
    val name: String,
)

public enum class BookingPhase {
    /** Phase 1: choose a source. */
    SOURCE,

    /** Phase 2: the request is out. */
    READING,

    /** Phase 3: Review Booking. */
    REVIEW,
}

/** A chosen file or photo (iOS `BookingImportModel.File`). */
public class BookingFile(
    public val source: BookingSource,
    /** The file's name, or "Photo". */
    public val name: String,
    public val isPdf: Boolean,
    /** Page 1 will be read alone (a long PDF). */
    public val firstPageOnly: Boolean = false,
    /** Locked or damaged: Read stays disabled. */
    public val locked: Boolean = false,
    public val thumbnail: ByteArray? = null,
)

public data class BookingFailure(
    val message: String,
    val refunded: Boolean,
)

/** What the Import and Review screens read. */
public data class BookingImportState(
    val phase: BookingPhase = BookingPhase.SOURCE,
    val text: String = "",
    val file: BookingFile? = null,
    val findingPlaces: Boolean = false,
    val failure: BookingFailure? = null,
    val read: BookingRead? = null,
    val review: BookingReview? = null,
    val tripChoice: BookingTripChoice = BookingTripChoice.NewTrip,
    /** The trips "Add to" offers (a shared booking's), then "New Trip". */
    val tripOptions: List<BookingTripOption> = emptyList(),
    /** The trip the booking is read into, for the review's row words ("Spring tour · not in a stop"). */
    val tripName: String = "",
    /** Add has run (or is running): it never runs twice. */
    val adding: Boolean = false,
    val showDiscardDialog: Boolean = false,
    val signedIn: Boolean = false,
    val allowance: ScanBalance? = null,
    val isShared: Boolean = false,
    /** A shared booking that is gone (added, discarded or swept): the screen closes. */
    val gone: Boolean = false,
    /** The source is held until the person answers the AI notice. Nothing is uploaded while this is true. */
    val noticePending: Boolean = false,
) {
    /** The text as the device prepares it (`BookingInbox.prepare`), and whether it was cut. */
    public val prepared: BookingInbox.Prepared get() = BookingInbox.prepare(text)
    public val textIsCut: Boolean get() = file == null && prepared.wasCut

    /** Signed in and a valid source: a file that isn't locked, or text of at least 20 UTF-16 units once prepared. */
    public val canRead: Boolean
        get() {
            if (!signedIn || phase != BookingPhase.SOURCE) return false
            file?.let { return !it.locked }
            return prepared.text.length >= BookingImporter.MINIMUM_TEXT_UNITS
        }
}

@HiltViewModel(assistedFactory = BookingImportViewModel.Factory::class)
public class BookingImportViewModel
    @AssistedInject
    constructor(
        @Assisted public val target: BookingImportTarget,
        public val files: BookingFiles,
        private val store: ListStore,
        private val trips: TripRepository,
        private val backend: BookingBackend,
        private val inbox: BookingInboxStore,
        private val writer: BookingWriter,
        private val allowance: ScanAllowance,
        private val auth: AuthClient,
        private val notice: AiScanNoticeStore,
        private val clock: Clock,
        /** The phone's zone (not the clock's: the app's clock is UTC). */
        private val deviceZone: DeviceZone,
    ) : ViewModel() {
        @AssistedFactory
        public interface Factory {
            public fun create(target: BookingImportTarget): BookingImportViewModel
        }

        private val scope: String = auth.account.value.lease.scope
        private val importer = BookingImporter(backend)
        private val mutable =
            MutableStateFlow(
                BookingImportState(
                    isShared = target is BookingImportTarget.Shared,
                    tripChoice =
                        (target as? BookingImportTarget.Trip)?.let { BookingTripChoice.Existing(it.rootId) } ?: BookingTripChoice.NewTrip,
                    signedIn = backend.isSignedIn(),
                    allowance = allowance.current,
                ),
            )
        public val state: StateFlow<BookingImportState> = mutable.asStateFlow()

        private var resolved = HashMap<String, Place>()
        private var attempted = HashSet<String>()
        private var readJob: Job? = null
        private var abandoned = false

        /** Add has started: set before anything is written, so a second tap in the same frame does nothing. */
        private var addStarted = false

        /** The shared entry this screen reads, once loaded. */
        private var entry: SharedBooking? = null

        private val zone: ZoneId get() = deviceZone.current()
        private val locale: Locale get() = Locale.getDefault(Locale.Category.FORMAT)

        init {
            viewModelScope.launch { allowance.refresh() }
            viewModelScope.launch {
                combine(allowance.balance, auth.account) { balance, _ -> balance }.collect { balance ->
                    mutable.update { it.copy(allowance = balance, signedIn = backend.isSignedIn()) }
                }
            }
            if (target is BookingImportTarget.Shared) {
                val shared = inbox.entry(target.id, scope)
                entry = shared
                if (shared == null) {
                    mutable.update { it.copy(gone = true) }
                } else {
                    mutable.update { it.copy(text = shared.text.orEmpty()) }
                    viewModelScope.launch {
                        val bytes = inbox.pdf(shared)
                        if (bytes != null) setPdf(bytes, shared.pdfName ?: BookingFiles.DEFAULT_PDF_NAME)
                    }
                }
            }
            viewModelScope.launch {
                if (target is BookingImportTarget.Trip) {
                    val tree = trips.tree(target.rootId)
                    mutable.update { it.copy(tripName = tree.firstOrNull { list -> list.id == target.rootId }?.name.orEmpty()) }
                } else {
                    mutable.update {
                        it.copy(
                            tripOptions =
                                importableTrips(allLists()).map { trip ->
                                    BookingTripOption(trip.id, trip.name)
                                },
                        )
                    }
                }
            }
        }

        // Source

        public fun setText(text: String) {
            if (mutable.value.phase == BookingPhase.SOURCE) mutable.update { it.copy(text = text) }
        }

        /** A photo or scan; one the person picked is read at once ([read]), as Scan Receipt reads its photo (signed out, it waits). */
        public fun setPhoto(
            jpeg: ByteArray,
            thumbnail: ByteArray?,
            read: Boolean = false,
        ) {
            mutable.update { it.copy(file = BookingFile(BookingSource.Image(jpeg), PHOTO_NAME, isPdf = false, thumbnail = thumbnail)) }
            if (read) startReading()
        }

        /**
         * A PDF chosen or shared: opened to count its pages (a locked or damaged one never leaves the device). One the person picked
         * is read at once ([read]) unless it is locked; a shared one waits for Read Booking.
         */
        public fun setPdf(
            bytes: ByteArray,
            name: String,
            read: Boolean = false,
        ) {
            viewModelScope.launch {
                val inspection = BookingPdf.inspect(backend.pdfPages(bytes), bytes.size)
                mutable.update {
                    it.copy(
                        file =
                            BookingFile(
                                BookingSource.Pdf(bytes),
                                name.take(BookingInbox.MAX_PDF_NAME_LENGTH),
                                isPdf = true,
                                firstPageOnly = inspection == BookingPdf.Inspection.FIRST_PAGE_ONLY,
                                locked = inspection == BookingPdf.Inspection.UNREADABLE,
                            ),
                    )
                }
                if (read) startReading()
            }
        }

        public fun removeFile() {
            mutable.update { it.copy(file = null) }
        }

        /** A message for a source that couldn't be read at all (a photo, a PDF too large), shown like a failed read. */
        public fun fail(
            message: String,
            refunded: Boolean = false,
        ) {
            mutable.update { it.copy(failure = BookingFailure(message, refunded)) }
        }

        public fun dismissFailure() {
            mutable.update { it.copy(failure = null) }
        }

        // Reading

        /** Phases 2 and 3: the request, then the places, then the review. The first send waits for the AI notice. */
        public fun startReading() {
            if (!mutable.value.canRead || readJob != null || mutable.value.noticePending) return
            if (AiScanNotice.needed(if (auth.isAuthenticated) auth.accountScope else null, notice)) {
                mutable.update { it.copy(noticePending = true) }
                return
            }
            beginRead()
        }

        /** "Continue": remembered for this account, then the held source is sent. */
        public fun continueNotice() {
            if (!mutable.value.noticePending) return
            if (auth.isAuthenticated) AiScanNotice.accept(auth.accountScope, notice)
            mutable.update { it.copy(noticePending = false) }
            beginRead()
        }

        /** Cancel or dismiss: the source stays, and nothing is sent. */
        public fun cancelNotice() {
            mutable.update { it.copy(noticePending = false) }
        }

        private fun beginRead() {
            if (!mutable.value.canRead || readJob != null) return
            readJob =
                viewModelScope.launch {
                    try {
                        readNow()
                    } finally {
                        readJob = null
                    }
                }
        }

        private suspend fun readNow() {
            val current = mutable.value
            val source = current.file?.source ?: current.text.takeIf { it.isNotEmpty() }?.let { BookingSource.Text(it) } ?: return
            if (AiScanNotice.needed(if (auth.isAuthenticated) auth.accountScope else null, notice)) {
                mutable.update { it.copy(noticePending = true, phase = BookingPhase.SOURCE) }
                return
            }
            mutable.update { it.copy(phase = BookingPhase.READING, failure = null) }
            val all = allLists()
            val root = rootList(all, current.tripChoice)
            val window = root?.let { BookingTripContext.window(it.id, all, zone) }
            when (val outcome = importer.read(source, window, zone, locale)) {
                is BookingReadOutcome.Failed -> {
                    if (abandoned) return
                    mutable.update { it.copy(failure = BookingFailure(outcome.message, outcome.refunded), phase = BookingPhase.SOURCE) }
                }
                is BookingReadOutcome.Read -> {
                    val result = outcome.read
                    if (abandoned) return
                    mutable.update { it.copy(read = result, findingPlaces = true) }
                    var choice = current.tripChoice
                    if (target is BookingImportTarget.Shared) {
                        val candidates =
                            importableTrips(all).map { trip ->
                                BookingTripContext.Candidate(trip.id, TripTree.tripDays(trip.id, all, zone))
                            }
                        val today = TripTime.localDate(clock.instant(), zone)
                        choice =
                            BookingTripContext.defaultTrip(result.entries, candidates, today)?.let { BookingTripChoice.Existing(it) }
                                ?: BookingTripChoice.NewTrip
                        mutable.update { it.copy(tripChoice = choice) }
                    }
                    val context = makeContext(all, choice)
                    importer.resolvePlaces(result.entries, context, resolved, attempted)
                    if (abandoned) return
                    var built = BookingReview(result.entries, context.copy(resolved = resolved.toMap()))
                    if (choice == BookingTripChoice.NewTrip) built = built.setTripDates(true)
                    mutable.update {
                        it.copy(review = built, findingPlaces = false, phase = BookingPhase.REVIEW, tripName = tripNameOf(all, choice))
                    }
                }
            }
        }

        /** Stops waiting for a request that is out: its result is dropped (the server still counts the scan). */
        public fun abandon() {
            abandoned = true
            readJob?.cancel()
            readJob = null
        }

        // Review

        /**
         * "Add to" (shared imports): another trip, or a new one. Rebuilds without a new scan. Until the rebuild lands,
         * [BookingImportState.findingPlaces] holds Add off (the review on screen is still the old trip's); a choice overtaken by a
         * later one while its places were looked up is dropped, so the review always matches the trip chosen (iOS `choose`,
         * ServicesBookingImportService.swift:599-617, M9b T8 finding 2).
         */
        public fun choose(choice: BookingTripChoice) {
            val now = mutable.value
            if (target !is BookingImportTarget.Shared || choice == now.tripChoice || now.adding || now.review == null) return
            val read = now.read ?: return
            mutable.update { it.copy(tripChoice = choice, findingPlaces = true) }
            viewModelScope.launch {
                val all = allLists()
                val context = makeContext(all, choice)
                importer.resolvePlaces(read.entries, context, resolved, attempted)
                // Another trip was chosen while these places were looked up, or Add began: this rebuild is stale.
                if (mutable.value.tripChoice != choice || mutable.value.adding) return@launch
                var rebuilt = mutable.value.review?.setContext(context.copy(resolved = resolved.toMap())) ?: return@launch
                if (choice == BookingTripChoice.NewTrip) rebuilt = rebuilt.setTripDates(true)
                mutable.update { it.copy(review = rebuilt, findingPlaces = false, tripName = tripNameOf(all, choice)) }
            }
        }

        private fun change(edit: (BookingReview) -> BookingReview) {
            mutable.update { state -> state.review?.let { state.copy(review = edit(it)) } ?: state }
        }

        public fun setIncluded(
            key: String,
            included: Boolean,
        ): Unit = change { it.setIncluded(key, included) }

        public fun rename(
            key: String,
            name: String,
        ): Unit = change { it.rename(key, name) }

        public fun retarget(
            key: String,
            target: BookingTarget,
        ): Unit = change { it.retarget(key, target) }

        /** F8 §2: a hotel row's check-in and check-out to the stop the hotel is near (iOS `moveToNearStop`). */
        public fun moveToNearStop(key: String): Unit = change { it.moveToNearStop(key) }

        public fun setTripDates(on: Boolean): Unit = change { it.setTripDates(on) }

        public fun setStop(
            index: Int,
            on: Boolean,
        ): Unit = change { it.setStop(index, on) }

        // Add

        /**
         * Add. It runs once: a second tap (or a double tap) while the first is being written, or after it, does nothing. The
         * guard is a field set before anything is written, never view state, so two taps in one frame add once. It also waits
         * while a trip chosen with "Add to" is being prepared.
         * [onAdded] gets the result when it was written, on the main thread.
         */
        public fun add(onAdded: (BookingAddResult) -> Unit) {
            val now = mutable.value
            val review = now.review ?: return
            // It waits while another trip is being prepared: the review then still belongs to the old trip, and writing it into the
            // new one would put plans in the wrong place or overwrite that trip's dates.
            if (addStarted || now.findingPlaces || now.phase != BookingPhase.REVIEW || !review.canAdd) return
            addStarted = true
            mutable.update { it.copy(adding = true) }
            val rootId = (now.tripChoice as? BookingTripChoice.Existing)?.rootId
            viewModelScope.launch {
                val result =
                    try {
                        writer.apply(review, rootId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                if (result == null) {
                    addStarted = false
                    mutable.update { it.copy(adding = false) }
                    return@launch
                }
                acknowledge()
                onAdded(result)
            }
        }

        // The shared inbox

        /** "Discard" in the dialog: the entry is acknowledged and its PDF deleted. */
        public fun discardShared() {
            acknowledge()
        }

        public fun showDiscardDialog(show: Boolean) {
            mutable.update { it.copy(showDiscardDialog = show) }
        }

        private fun acknowledge() {
            (target as? BookingImportTarget.Shared)?.let { inbox.acknowledge(it.id) }
        }

        // The trip, as values

        /** The trip's own lists for a trip's menu; every list the person sees for a shared booking, which may go to any trip. */
        private suspend fun allLists(): List<ClearList> =
            (target as? BookingImportTarget.Trip)?.let { trips.tree(it.rootId) } ?: store.activeLists(scope).first()

        private fun importableTrips(all: List<ClearList>): List<ClearList> = BookingTripContext.importableTrips(all)

        private fun rootList(
            all: List<ClearList>,
            choice: BookingTripChoice,
        ): ClearList? = (choice as? BookingTripChoice.Existing)?.let { existing -> all.firstOrNull { it.id == existing.rootId } }

        private fun tripNameOf(
            all: List<ClearList>,
            choice: BookingTripChoice,
        ): String = rootList(all, choice)?.name.orEmpty()

        private suspend fun makeContext(
            all: List<ClearList>,
            choice: BookingTripChoice,
        ): BookingContext {
            val today = TripTime.localDate(clock.instant(), zone)
            val root = rootList(all, choice) ?: return BookingContext.newTrip(today, zone, locale, resolved.toMap())
            val tree = TripTree.tree(root.id, all)
            val items = HashMap<UUID, List<ListItem>>()
            for (list in tree) items[list.id] = store.items(list.key)
            return BookingTripContext.context(root, all, items, today, zone, locale, resolved.toMap())
        }

        public companion object {
            /** The row's name for a chosen photo (iOS `name: "Photo"`); the screen shows the resource. */
            public const val PHOTO_NAME: String = "Photo"
        }
    }
