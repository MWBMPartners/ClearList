package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.catalog.UnicodeRegex
import com.mwbm.clearlist.core.common.SwiftText
import com.mwbm.clearlist.core.featureslogic.BookingContext
import com.mwbm.clearlist.core.featureslogic.BookingEndpoint
import com.mwbm.clearlist.core.featureslogic.BookingEntry
import com.mwbm.clearlist.core.featureslogic.BookingExistingPlan
import com.mwbm.clearlist.core.featureslogic.BookingInbox
import com.mwbm.clearlist.core.featureslogic.BookingNode
import com.mwbm.clearlist.core.featureslogic.BookingPlace
import com.mwbm.clearlist.core.featureslogic.BookingPlaces
import com.mwbm.clearlist.core.featureslogic.EventPlace
import com.mwbm.clearlist.core.featureslogic.PhotoRedaction
import com.mwbm.clearlist.core.featureslogic.RedactablePhoto
import com.mwbm.clearlist.core.featureslogic.RedactedUpload
import com.mwbm.clearlist.core.featureslogic.TripAccess
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.featureslogic.TripTree
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.ListItem
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.core.network.BookingImportError
import com.mwbm.clearlist.core.network.BookingResponse
import com.mwbm.clearlist.core.network.BookingScanSource
import com.mwbm.clearlist.core.network.ScanLimitError
import com.mwbm.clearlist.core.network.SupabaseError
import com.mwbm.clearlist.core.network.SupabaseRpc
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import java.util.Locale
import java.util.UUID

// Import bookings with AI (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.3, §1.8): the service that
// prepares a source, asks `parse-receipt` `mode: "booking"` and turns its errors into messages for people (iOS
// ServicesBookingImportService.swift `BookingImportService`). The pure mapping is `:core:features-logic`'s BookingImport.kt.
// Booking text is untrusted: nothing here fetches, follows or links anything in it.

/** What the person chose, before the device prepares it (§1.3; iOS `BookingSource`). */
public sealed interface BookingSource {
    /** Typed, pasted or shared text, as it came ([BookingInbox.prepare] cleans it). */
    public data class Text(
        val text: String,
    ) : BookingSource

    /** A JPEG (already at most 2000 px and 4 MiB). */
    public class Image(
        public val jpeg: ByteArray,
    ) : BookingSource

    /** A PDF file's bytes. */
    public class Pdf(
        public val bytes: ByteArray,
    ) : BookingSource
}

/**
 * The PDF rule (D4; iOS `BookingPDF`): the PDF itself when it has at most [MAX_PAGES] pages and [MAX_BYTES] bytes; otherwise
 * page 1 as a JPEG; a locked or damaged one never leaves the device.
 */
public object BookingPdf {
    public const val MAX_PAGES: Int = 10
    public const val MAX_BYTES: Int = 4_500_000

    public enum class Inspection { SEND_WHOLE, FIRST_PAGE_ONLY, UNREADABLE }

    public fun decide(
        pageCount: Int,
        byteCount: Int,
    ): Inspection = if (pageCount <= MAX_PAGES && byteCount <= MAX_BYTES) Inspection.SEND_WHOLE else Inspection.FIRST_PAGE_ONLY

    /** [pages] null (the file would not open, or is locked) or under one page is unreadable. */
    public fun inspect(
        pages: Int?,
        byteCount: Int,
    ): Inspection = if (pages == null || pages < 1) Inspection.UNREADABLE else decide(pages, byteCount)
}

/**
 * GDPR sweep DV-03 (DEV-14; iOS `BookingPDFText`): a booking PDF is read on the phone and its bytes are never sent. Its text goes
 * through the pasted-text path (the server placeholders and restores it); a PDF with no usable text goes as a painted photo of
 * page 1. On Android the text is the device's OCR of the first pages (`InboxSidecarReader`): `PdfRenderer` has no text layer.
 */
public object BookingPdfText {
    /** Fewest non-blank characters a reading needs to count as text. Equal to iOS. */
    public const val MIN_CHARACTERS: Int = 60

    /** Share of the non-blank characters that must be letters or digits. Equal to iOS. */
    public const val MIN_LETTER_SHARE: Double = 0.7

    public fun isUsable(text: String?): Boolean {
        if (text == null) return false
        var total = 0
        var wanted = 0
        var index = 0
        while (index < text.length) {
            val cp = text.codePointAt(index)
            index += Character.charCount(cp)
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) continue
            total++
            if (Character.isLetterOrDigit(cp)) wanted++
        }
        return total >= MIN_CHARACTERS && wanted.toDouble() / total >= MIN_LETTER_SHARE
    }
}

/** What a read produced: the entries (bounded again) and what the person should be told (iOS `BookingRead`). */
public data class BookingRead(
    val entries: List<BookingEntry>,
    /** The text was cut to 20,000 units. */
    val wasCut: Boolean = false,
    /** A long PDF was read from its first page only. */
    val firstPageOnly: Boolean = false,
    /** The server read only the first 20 bookings. */
    val truncated: Boolean = false,
)

public sealed interface BookingReadOutcome {
    public data class Read(
        val read: BookingRead,
    ) : BookingReadOutcome

    /** [refunded]: the server counted no scan ("This didn't use one of your free AI scans."). */
    public data class Failed(
        val message: String,
        val refunded: Boolean,
    ) : BookingReadOutcome
}

/**
 * Everything the importer reaches outside the app: the account, the `parse-receipt` call, the places lookup and the PDF
 * reader. Tests pass stubs (iOS `BookingBackend`).
 */
public class BookingBackend(
    public val isSignedIn: () -> Boolean,
    public val parse: suspend (JsonObject) -> BookingResponse,
    public val resolvePlace: suspend (String) -> Place? = { null },
    /** A PDF's page count, or null when it can't be opened or is locked. */
    public val pdfPages: suspend (ByteArray) -> Int? = { null },
    /** A PDF's first page as a JPEG, null when it can't be rendered. */
    public val firstPageJpeg: suspend (ByteArray) -> ByteArray? = { null },
    /** A PDF's text read on the device (DV-03), or null when none could be read. */
    public val pdfText: suspend (ByteArray) -> String? = { null },
    public val now: () -> Instant = Instant::now,
    /**
     * Plans and paints a photo's personal details out before it is sent (GDPR sweep DV-02); a PDF read whole and pasted
     * text are not photos and don't go through it. The default refuses every photo, so one built without it sends none.
     */
    public val redaction: PhotoRedaction = PhotoRedaction { throw IOException("No redaction") },
    /** A photo's JPEG read for painting: its text on the device (null when none was found). */
    public val redactable: suspend (jpeg: ByteArray) -> RedactablePhoto? = { null },
) {
    public companion object {
        /**
         * The app's: the signed-in account's `parse-receipt` (recording the allowance it reports, as the bill scan does), the
         * `places` function's `geocode` by `q`, and the platform's PDF reader and renderer.
         */
        public fun live(
            auth: com.mwbm.clearlist.core.network.AuthClient,
            rpc: SupabaseRpc,
            allowance: ScanAllowance,
            places: PlaceSearch,
            pdfPages: suspend (ByteArray) -> Int?,
            firstPageJpeg: suspend (ByteArray) -> ByteArray?,
            now: () -> Instant = Instant::now,
            redaction: PhotoRedaction = PhotoRedaction(rpc::redactPlan),
            redactable: suspend (ByteArray) -> RedactablePhoto? = { null },
            pdfText: suspend (ByteArray) -> String? = { null },
        ): BookingBackend =
            BookingBackend(
                isSignedIn = { auth.isAuthenticated },
                parse = { body ->
                    val lease = auth.accountLease
                    try {
                        rpc.parseBooking(body).also { response ->
                            if (response.balance != null) allowance.record(response.balance, lease) else allowance.refreshLater()
                        }
                    } catch (limit: ScanLimitError) {
                        allowance.record(limit.balance, lease)
                        throw limit
                    }
                },
                redaction = redaction,
                redactable = redactable,
                resolvePlace = { places.geocodeQuery(it) },
                pdfPages = pdfPages,
                firstPageJpeg = firstPageJpeg,
                pdfText = pdfText,
                now = now,
            )
    }
}

/** The service (iOS `BookingImportService`): prepare, one scan, bound again, the words for a failure, and the places. */
public class BookingImporter(
    private val backend: BookingBackend,
) {
    /**
     * Steps 1-3 of §1.8: prepare the source, call `parseBooking` once (twice when a PDF is "too long to read in one scan":
     * then page 1 is sent as a photo), sanitise and bound each entry again. Places are resolved by the caller, because
     * which ones are asked depends on the trip the entries go to. [trip] is the target trip's first and last day.
     */
    public suspend fun read(
        source: BookingSource,
        trip: Pair<String, String>?,
        zone: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(Locale.Category.FORMAT),
    ): BookingReadOutcome {
        var wasCut = false
        var firstPageOnly = false
        val scan: BookingScanSource
        // A photo (or a long PDF's first page) as the JPEG that is painted over before it leaves the phone (DV-02).
        var photo: ByteArray? = null
        when (source) {
            is BookingSource.Text -> {
                val prepared = BookingInbox.prepare(source.text)
                if (prepared.text.length < MINIMUM_TEXT_UNITS) return BookingReadOutcome.Failed(TOO_SHORT_MESSAGE, refunded = false)
                wasCut = prepared.wasCut
                scan = BookingScanSource.Text(prepared.text)
            }
            is BookingSource.Image -> {
                photo = source.jpeg
                scan = BookingScanSource.Image(base64(source.jpeg))
            }
            is BookingSource.Pdf -> {
                // DV-03: the PDF's bytes never leave the phone. Usable text goes as booking text; otherwise page 1 goes painted.
                if (BookingPdf.inspect(backend.pdfPages(source.bytes), source.bytes.size) == BookingPdf.Inspection.UNREADABLE) {
                    return BookingReadOutcome.Failed(LOCKED_PDF_MESSAGE, refunded = false)
                }
                val text = backend.pdfText(source.bytes)?.trim()
                if (BookingPdfText.isUsable(text)) {
                    val prepared = BookingInbox.prepare(text.orEmpty())
                    if (prepared.text.length < MINIMUM_TEXT_UNITS) return BookingReadOutcome.Failed(TOO_SHORT_MESSAGE, refunded = false)
                    wasCut = prepared.wasCut
                    scan = BookingScanSource.Text(prepared.text)
                } else {
                    val jpeg =
                        backend.firstPageJpeg(source.bytes)
                            ?: return BookingReadOutcome.Failed(LOCKED_PDF_MESSAGE, refunded = false)
                    firstPageOnly = true
                    photo = jpeg
                    scan = BookingScanSource.Image(base64(jpeg))
                }
            }
        }
        val today = TripTime.localDate(backend.now(), zone)

        fun body(
            scan: BookingScanSource,
            upload: RedactedUpload? = null,
        ): JsonObject = SupabaseRpc.bookingScanBody(scan, today, locale, trip?.first, trip?.second, upload?.attachment)

        // A photo goes painted, with its OCR text and the plan's digest; nothing else is a photo.
        suspend fun parse(
            scan: BookingScanSource,
            jpeg: ByteArray?,
        ): BookingResponse =
            if (jpeg == null) {
                backend.parse(body(scan))
            } else {
                backend.redaction.scan({ backend.redactable(jpeg) }) { upload ->
                    backend.parse(body(BookingScanSource.Image(base64(upload.jpeg)), upload))
                }
            }
        return try {
            val response = parse(scan, photo)
            val entries = BookingEntry.listFromJson(response.entries).map(BookingSanitizer::entry).mapNotNull { it.bounded() }
            if (entries.isEmpty()) return BookingReadOutcome.Failed(NO_BOOKING_MESSAGE, refunded = false)
            BookingReadOutcome.Read(BookingRead(entries, wasCut, firstPageOnly, response.truncated))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure(e)
        }
    }

    /**
     * Resolves the places the entries need within the import's budget of [BookingPlaces.MAX_QUERIES] distinct lookups, one at
     * a time. [resolved] and [attempted] carry what earlier calls (another trip chosen in the review) did, so a query is asked
     * once and the budget is per import.
     */
    public suspend fun resolvePlaces(
        entries: List<BookingEntry>,
        context: BookingContext,
        resolved: MutableMap<String, Place>,
        attempted: MutableSet<String>,
    ) {
        val wanted = BookingPlaces.queries(entries, context.copy(resolved = resolved.toMap()))
        val room = maxOf(0, BookingPlaces.MAX_QUERIES - attempted.size)
        val fresh = wanted.filter { it !in attempted }.take(room)
        attempted += fresh
        for (query in fresh) backend.resolvePlace(query)?.let { resolved[query] = it }
    }

    public companion object {
        public const val TOO_SHORT_MESSAGE: String = "Paste the whole confirmation email."
        public const val LOCKED_PDF_MESSAGE: String = "This PDF is locked or damaged, so it can't be read."
        public const val OFFLINE_MESSAGE: String = "Couldn't reach ClearList. Check your connection and try again."
        public const val NO_BOOKING_MESSAGE: String = "Couldn't find a booking in this."
        public const val PDF_TOO_LONG_MESSAGE: String = "This PDF is too long to read in one scan."

        /** The prepared text must be at least this many UTF-16 units (the server's own minimum). */
        public const val MINIMUM_TEXT_UNITS: Int = 20

        private val REFUNDED_STATUSES = setOf(413, 422, 502, 504)

        private fun base64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

        /**
         * The message people see, and whether the server gave the scan back: any HTTP 413, 422, 502 or 504 reply other than
         * `Unsupported mode` (the server refunds every failure after it reserves a scan, and refuses bad requests before).
         * No reply at all (a transport error) reserved nothing.
         */
        public fun failure(error: Throwable): BookingReadOutcome.Failed =
            when (error) {
                is ScanLimitError -> BookingReadOutcome.Failed(error.message ?: "", refunded = false)
                is BookingImportError ->
                    BookingReadOutcome.Failed(
                        error.message ?: BookingImportError.UNAVAILABLE_MESSAGE,
                        refunded = false,
                    )
                is SupabaseError.RateLimited -> BookingReadOutcome.Failed(error.message ?: "", refunded = false)
                is SupabaseError.Http ->
                    if (error.status == 403 && error.serverMessage == SupabaseError.ACCOUNT_UNAVAILABLE) {
                        BookingReadOutcome.Failed(SupabaseError.ACCOUNT_UNAVAILABLE_MESSAGE, refunded = false)
                    } else {
                        val shown = error.serverMessage.trim().ifEmpty { "HTTP ${error.status}" }
                        BookingReadOutcome.Failed(shown, refunded = error.status in REFUNDED_STATUSES)
                    }
                is IOException -> BookingReadOutcome.Failed(OFFLINE_MESSAGE, refunded = false)
                else -> BookingReadOutcome.Failed(error.message ?: error.toString(), refunded = false)
            }
    }
}

/**
 * A booking's words come from a stranger's email: the device removes what hides, and what could be followed. The server
 * already does (`cleanText`, link and phone scrubs), so this is the second layer (design §1.6 layer 5): hidden scalars go,
 * one-line fields lose their line breaks, and a value holding a link or a "+" phone number becomes null (a title then falls
 * back to the number or the place, as the server's does). Screens show every such string as plain `Text`, so nothing in it
 * is read as markup or made tappable (iOS `BookingSanitizer`, ServicesBookingImportService.swift).
 */
public object BookingSanitizer {
    /**
     * Scalars [BookingInbox.isHidden] lists, plus the invisible ones the server's review found (N2): CGJ, Khmer inherent
     * vowels, Mongolian variation selectors, variation selectors 1-15 and 17-256, and the musical and shorthand format
     * controls. VS16 (U+FE0F) stays, because emoji need it.
     */
    public fun isHidden(value: Int): Boolean =
        BookingInbox.isHidden(value) ||
            when (value) {
                0x034F, 0x17B4, 0x17B5, in 0x180B..0x180D, 0x180F, in 0xFE00..0xFE0E, in 0x1BCA0..0x1BCA3, in 0x1D173..0x1D17A,
                in 0xE0100..0xE01EF,
                -> true
                else -> false
            }

    /** [value] without hidden scalars; [oneLine] also turns line breaks and tabs into spaces. */
    public fun clean(
        value: String,
        oneLine: Boolean,
    ): String {
        val out = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val scalar = value.codePointAt(index)
            index += Character.charCount(scalar)
            if (oneLine && (scalar == 0x0A || scalar == 0x0D || scalar == 0x09)) {
                out.append(' ')
            } else if (scalar == 0x0A || scalar == 0x09 || !isHidden(scalar)) {
                out.appendCodePoint(scalar)
            }
        }
        return SwiftText.trimmed(out.toString())
    }

    private val link =
        UnicodeRegex.compile(
            """\b[a-z][a-z0-9+.-]*://|\bwww\.|\b[a-z0-9-]+(?:\.[a-z0-9-]+)+/\S|\b(?:javascript|vbscript|data|tel|sms|mailto):\S""",
            ignoreCase = true,
        )
    private val phone = UnicodeRegex.compile("""\+\d[\d ().-]{6,}\d""")

    /** Whether [value] holds a link or an international phone number. */
    public fun looksActionable(value: String): Boolean = link.containsMatchIn(value) || phone.containsMatchIn(value)

    /** The text a screen or a plan may keep: cleaned, and null when empty or actionable. */
    public fun text(
        value: String?,
        oneLine: Boolean = true,
    ): String? {
        value ?: return null
        val cleaned = clean(value, oneLine)
        return if (cleaned.isEmpty() || looksActionable(cleaned)) null else cleaned
    }

    public fun entry(entry: BookingEntry): BookingEntry {
        fun place(p: BookingPlace?): BookingPlace? {
            p ?: return null
            val name = text(p.name)
            val city = text(p.city)
            if (name == null && city == null) return null
            return BookingPlace(
                name = name ?: city,
                address = text(p.address),
                city = city,
                country = text(p.country),
                code = p.code,
                timeZone = p.timeZone,
            )
        }

        fun endpoint(e: BookingEndpoint?): BookingEndpoint? = e?.let { BookingEndpoint(it.date, it.time, place(it.place)) }
        return entry.copy(
            title = text(entry.title) ?: text(entry.number) ?: "",
            number = text(entry.number),
            reference = text(entry.reference),
            details = text(entry.details, oneLine = false),
            start = endpoint(entry.start),
            end = endpoint(entry.end),
        )
    }
}

// The trip, as values

/** The trip a booking goes to, as values for the pure mapping (iOS `BookingTripContext`). */
public object BookingTripContext {
    /** The trip's first and last day, for the request's `tripStart`/`tripEnd`; null for a trip without days. */
    public fun window(
        rootId: UUID,
        lists: List<ClearList>,
        deviceZone: ZoneId,
    ): Pair<String, String>? {
        val days = TripTree.tripDays(rootId, lists, deviceZone)
        val first = days.firstOrNull() ?: return null
        return first to days.last()
    }

    /** The trip's nodes (in tree order) and live plans as the pure mapping reads them. */
    public fun context(
        root: ClearList,
        lists: List<ClearList>,
        items: Map<UUID, List<ListItem>>,
        today: String,
        deviceZone: ZoneId,
        locale: Locale = Locale.forLanguageTag("en-GB"),
        resolved: Map<String, Place> = emptyMap(),
    ): BookingContext {
        val access = TripAccess(root.isSharedRemotely, root.shareRole?.raw)
        val nodes = ArrayList<BookingNode>()
        val plans = ArrayList<BookingExistingPlan>()
        for ((order, node) in TripTree.tree(root.id, lists).withIndex()) {
            val days = TripTree.days(node, lists, deviceZone)
            val place = EventPlace.effective(node)
            nodes +=
                BookingNode(
                    id = node.id.toString().lowercase(Locale.ROOT),
                    parent = if (node.id == root.id) null else node.parentListId?.toString()?.lowercase(Locale.ROOT),
                    name = node.name,
                    zoneId = TripTree.ownZone(node)?.id,
                    firstDay = days.firstOrNull(),
                    lastDay = days.lastOrNull(),
                    latitude = place?.latitude,
                    longitude = place?.longitude,
                    order = order,
                )
            for (item in items[node.id].orEmpty().distinctBy { it.id }) {
                plans += BookingExistingPlan(item.name, item.bookingRef, item.startAt?.epochSecond, item.dayDate)
            }
        }
        return BookingContext(
            today = today,
            deviceZone = deviceZone,
            locale = locale,
            canEdit = access.canEdit,
            canShape = access.canShape && root.canShapeTree,
            nodes = nodes,
            plans = plans,
            resolved = resolved,
        )
    }

    /** The trips a shared booking can go to (§1.11): trips that aren't archived or templates and that the person may edit. */
    public fun importableTrips(lists: List<ClearList>): List<ClearList> =
        lists.filter { list ->
            list.parentListId == null &&
                list.isItinerary &&
                !list.isArchived &&
                !list.isTemplate &&
                TripAccess(list.isSharedRemotely, list.shareRole?.raw).canEdit
        }

    /** A trip with its days, for [defaultTrip]. */
    public data class Candidate(
        val id: UUID,
        val days: List<String>,
    )

    /**
     * The trip whose days contain the most dated endpoints (ties: the soonest upcoming first day); null when none does,
     * which is "New Trip".
     */
    public fun defaultTrip(
        entries: List<BookingEntry>,
        trips: List<Candidate>,
        today: String,
    ): UUID? {
        val dates = entries.flatMap { listOf(it.start?.date, it.end?.date) }.filterNotNull()
        val scored =
            trips.map { trip ->
                val days = trip.days.toSet()
                Triple(trip.id, dates.count { date -> date in days }, trip.days.firstOrNull().orEmpty())
            }
        val best = scored.maxOfOrNull { it.second } ?: return null
        if (best <= 0) return null
        val tied = scored.filter { it.second == best }
        val upcoming = tied.filter { it.third >= today }.sortedBy { it.third }
        return (upcoming.firstOrNull() ?: tied.minByOrNull { it.third })?.first
    }
}
