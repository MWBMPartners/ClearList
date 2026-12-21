//
//  ServicesBookingImportService.swift
//  Clearlist
//
//  Import bookings with AI (holiday plan M9b, docs/plans/designs/M9b-bookings-ics-offline.md §1.3, §1.8, §1.10): the
//  service that prepares a source, asks parse-receipt `mode: "booking"` and turns its errors into messages for
//  people; the model behind the Import and Review screens (phases, the chosen trip, the Add button's guard); and the
//  writer that applies a reviewed import to a trip. The pure mapping is `UtilitiesBookingImport.swift`. Booking text
//  is untrusted: nothing here fetches, follows or links anything in it.
//  Android: `core/data` `BookingImporter.kt` and `feature/trip` `BookingImportViewModel.kt`.
//

import Combine
import CoreGraphics
import Foundation
import SwiftData

// MARK: - Errors and sources

/// The server has no booking mode yet (422 `Unsupported mode`, or a 200 without a `booking`).
enum BookingImportError: LocalizedError, Equatable {
    case unavailable

    static let unsupportedModeMessage = "Unsupported mode"
    static let unavailableMessage = "Booking import isn't available yet."
    var errorDescription: String? { Self.unavailableMessage }
}

/// What the request carries (exactly one is sent; §1.4).
nonisolated enum BookingScanSource: Equatable, Sendable {
    case text(String)
    case imageBase64(String)
    case pdfBase64(String)
}

/// What the person chose, before the device prepares it (§1.3).
nonisolated enum BookingSource: Equatable, Sendable {
    /// Typed, pasted or shared text, as it came (`BookingInbox.prepare` cleans it).
    case text(String)
    /// A JPEG (already at most 2000 px and 4 MiB).
    case image(Data)
    /// A PDF file's bytes.
    case pdf(Data)
}

/// The PDF rule (D4): the PDF itself when it has at most 10 pages and 4,500,000 bytes; otherwise page 1 as a JPEG;
/// a locked or damaged one never leaves the device.
nonisolated enum BookingPDF {
    static let maxPages = 10
    static let maxBytes = 4_500_000

    enum Inspection: Equatable, Sendable {
        case sendWhole
        case firstPageOnly
        case unreadable
    }

    static func decide(pageCount: Int, byteCount: Int) -> Inspection {
        pageCount <= maxPages && byteCount <= maxBytes ? .sendWhole : .firstPageOnly
    }

    /// `CGPDFDocument == nil || isEncrypted` (or no pages) is unreadable.
    static func inspect(_ data: Data) -> Inspection {
        guard let provider = CGDataProvider(data: data as CFData), let document = CGPDFDocument(provider),
              !document.isEncrypted, document.numberOfPages > 0 else { return .unreadable }
        return decide(pageCount: document.numberOfPages, byteCount: data.count)
    }
}

/// What a read produced: the entries (bounded again) and why the person should be told things.
nonisolated struct BookingRead: Equatable, Sendable {
    var entries: [BookingEntry]
    /// The text was cut to 20,000 units.
    var wasCut = false
    /// A long PDF was read from its first page only.
    var firstPageOnly = false
    /// The server read only the first 20 bookings.
    var truncated = false
}

nonisolated enum BookingReadOutcome: Equatable, Sendable {
    case read(BookingRead)
    /// `refunded`: the server counted no scan ("This didn't use one of your free AI scans.").
    case failed(message: String, refunded: Bool)
}

// MARK: - The backend (what tests and the UI-test seed replace)

/// Everything the service reaches outside the app: the account, the parse-receipt call, MapKit and the PDF renderer.
/// Tests pass stubs; the UI-test seed (`UtilitiesBookingUITestSeed.swift`) answers fixtures.
@MainActor
struct BookingBackend {
    var isSignedIn: @MainActor () -> Bool
    var parse: @MainActor ([String: Any]) async throws -> SupabaseBookingResponse
    var resolvePlace: @MainActor (String) async -> Place?
    /// A PDF's first page as a JPEG, nil when it can't be rendered.
    var firstPageJPEG: @MainActor (Data) async -> Data?
    /// A PDF's text, page by page (at most `BookingPDF.maxPages` pages), read on the phone (DV-03). Empty when it has none.
    var pdfPageTexts: @MainActor (Data) -> [String]
    var now: @MainActor () -> Date
    /// Paints a photo over on the phone and hands the upload to the scan (GDPR sweep DV-02). Nil sends the photo as
    /// it is: only for tests and the UI-test seed, whose parse is a fixture. The app's `live` always sets it.
    var redactPhoto: (@MainActor (Data, @MainActor (RedactedUpload) async throws -> SupabaseBookingResponse) async throws -> SupabaseBookingResponse)?

    init(isSignedIn: @escaping @MainActor () -> Bool,
         parse: @escaping @MainActor ([String: Any]) async throws -> SupabaseBookingResponse,
         resolvePlace: @escaping @MainActor (String) async -> Place? = { _ in nil },
         firstPageJPEG: @escaping @MainActor (Data) async -> Data? = { _ in nil },
         pdfPageTexts: @escaping @MainActor (Data) -> [String] = { _ in [] },
         now: @escaping @MainActor () -> Date = { Date() },
         redactPhoto: (@MainActor (Data, @MainActor (RedactedUpload) async throws -> SupabaseBookingResponse) async throws -> SupabaseBookingResponse)? = nil) {
        self.isSignedIn = isSignedIn
        self.parse = parse
        self.resolvePlace = resolvePlace
        self.firstPageJPEG = firstPageJPEG
        self.pdfPageTexts = pdfPageTexts
        self.now = now
        self.redactPhoto = redactPhoto
    }
}

#if canImport(UIKit)
import UIKit

extension BookingBackend {
    /// The app: the signed-in account's parse-receipt (recording the allowance it reports, as the bill scan does),
    /// MapKit for places and the receipt PDF renderer.
    static var live: BookingBackend {
        BookingBackend(
            isSignedIn: { SupabaseManager.shared.isAuthenticated },
            parse: liveParse(manager: .shared,
                             record: { ScanAllowance.shared.record($0, lease: $1) },
                             refresh: { Task { await ScanAllowance.shared.refresh() } }),
            resolvePlace: { await PlanPlaceResolver.resolve($0, near: nil) },
            firstPageJPEG: { data in await ReceiptPDF.firstPage(data: data)?.receiptUploadJPEG() },
            pdfPageTexts: { BookingPDFText.pageTexts(of: $0, maxPages: BookingPDF.maxPages) },
            redactPhoto: { jpeg, send in try await PhotoRedaction.scan(jpeg: jpeg, send: send) })
    }

    /// `live`'s parse step, with the manager and the allowance it reports to passed in (so a test can give both).
    static func liveParse(manager: SupabaseManager,
                          record: @escaping @MainActor (ScanBalance?, AccountLease) -> Void,
                          refresh: @escaping @MainActor () -> Void)
        -> @MainActor ([String: Any]) async throws -> SupabaseBookingResponse {
        { body in
            let lease = manager.accountLease
            do {
                let response = try await manager.parseBooking(body)
                if let balance = response.balance {
                    record(balance, lease)
                } else {
                    refresh()
                }
                return response
            } catch let limit as ScanLimitError {
                record(limit.balance, lease)
                throw limit
            }
        }
    }

    /// `live`, or the UI-test seed's fixtures (`-clearlist.uiTestSeedBooking`).
    static var current: BookingBackend {
        #if DEBUG
        if let seeded = UITestBookingSeed.backend { return seeded }
        #endif
        return live
    }

    static var cameraAvailable: Bool { UIImagePickerController.isSourceTypeAvailable(.camera) }
}
#endif

// MARK: - The service

@MainActor
enum BookingImportService {
    static let tooShortMessage = "Paste the whole confirmation email."
    static let lockedPDFMessage = "This PDF is locked or damaged, so it can't be read."
    static let offlineMessage = "Couldn't reach ClearList. Check your connection and try again."
    static let noBookingMessage = "Couldn't find a booking in this."
    static let pdfTooLongMessage = "This PDF is too long to read in one scan."

    /// Steps 1-3 of §1.8: prepare the source, call `parseBooking` once (twice when a PDF is "too long to read in
    /// one scan": then page 1 is sent as a photo), and bound each entry again. Places are resolved by the caller
    /// (`BookingImportModel`), because which ones are asked depends on the trip the entries go to.
    static func read(_ source: BookingSource, trip: (start: String, end: String)?, backend: BookingBackend,
                     zone: TimeZone = .autoupdatingCurrent, locale: Locale = .current) async -> BookingReadOutcome {
        var wasCut = false
        var firstPageOnly = false
        var scan: BookingScanSource
        var photoJPEG: Data?
        switch source {
        case .text(let raw):
            let prepared = BookingInbox.prepare(raw)
            guard prepared.text.utf16.count >= 20 else { return .failed(message: tooShortMessage, refunded: false) }
            wasCut = prepared.wasCut
            scan = .text(prepared.text)
        case .image(let jpeg):
            photoJPEG = jpeg
            scan = .imageBase64(jpeg.base64EncodedString())
        case .pdf(let data):
            // DV-03: the PDF's bytes never leave the phone. Its text layer goes as booking text (the server placeholders
            // it); a PDF with no usable text goes as a painted photo of page 1.
            if BookingPDF.inspect(data) == .unreadable { return .failed(message: lockedPDFMessage, refunded: false) }
            switch BookingPDFText.route(pageTexts: backend.pdfPageTexts(data)) {
            case .text(let text):
                let prepared = BookingInbox.prepare(text)
                guard prepared.text.utf16.count >= 20 else { return .failed(message: tooShortMessage, refunded: false) }
                wasCut = prepared.wasCut
                scan = .text(prepared.text)
            case .firstPagePhoto:
                guard let jpeg = await backend.firstPageJPEG(data) else { return .failed(message: lockedPDFMessage, refunded: false) }
                firstPageOnly = true
                photoJPEG = jpeg
                scan = .imageBase64(jpeg.base64EncodedString())
            }
        }
        let today = TripTime.localDate(backend.now(), zone: zone)
        func body(_ scan: BookingScanSource) -> [String: Any] {
            SupabaseManager.bookingScanBody(source: scan, today: today, locale: locale, trip: trip)
        }
        /// A photo goes painted, with its OCR text and the plan's digest; text and PDFs as before.
        func send(_ scan: BookingScanSource, photo: Data?) async throws -> SupabaseBookingResponse {
            guard let photo, let redact = backend.redactPhoto else { return try await backend.parse(body(scan)) }
            return try await redact(photo) { upload in
                let painted = BookingScanSource.imageBase64(upload.jpeg.base64EncodedString())
                return try await backend.parse(SupabaseManager.bookingScanBody(source: painted, today: today, locale: locale,
                                                                               trip: trip, redaction: upload))
            }
        }
        do {
            let response = try await send(scan, photo: photoJPEG)
            guard let booking = response.booking else { return .failed(message: BookingImportError.unavailableMessage, refunded: false) }
            let entries = booking.entries.map(BookingSanitizer.entry).compactMap { $0.bounded() }
            guard !entries.isEmpty else { return .failed(message: noBookingMessage, refunded: false) }
            return .read(BookingRead(entries: entries, wasCut: wasCut, firstPageOnly: firstPageOnly, truncated: booking.truncated))
        } catch {
            return failure(for: error)
        }
    }

    /// The message people see, and whether the server gave the scan back: any HTTP 413, 422, 502 or 504 reply other
    /// than `Unsupported mode` (the server refunds every failure after it reserves a scan, and refuses bad requests
    /// before). No reply at all (a transport error) reserved nothing.
    static func failure(for error: Error) -> BookingReadOutcome {
        switch error {
        case let limit as ScanLimitError:
            return .failed(message: limit.errorDescription ?? limit.message, refunded: false)
        case let error as BookingImportError:
            return .failed(message: error.errorDescription ?? BookingImportError.unavailableMessage, refunded: false)
        case let failure as PhotoRedactionFailure:
            // The photo stayed on the phone: no scan was reserved.
            return .failed(message: failure.errorDescription ?? PhotoRedactionFailure.message, refunded: false)
        case SupabaseError.rateLimited(let message):
            return .failed(message: message, refunded: false)
        case SupabaseError.httpError(let status, let message):
            if message == SupabaseError.accountUnavailable {
                return .failed(message: SupabaseError.accountUnavailableMessage, refunded: false)
            }
            let shown = message.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? "HTTP \(status)" : message
            return .failed(message: shown, refunded: [413, 422, 502, 504].contains(status))
        case is URLError:
            return .failed(message: offlineMessage, refunded: false)
        case let error as SupabaseError:
            return .failed(message: error.errorDescription ?? error.localizedDescription, refunded: false)
        default:
            return .failed(message: error.localizedDescription, refunded: false)
        }
    }

    // MARK: Places

    /// Resolves the places the entries need within the import's budget of 8 distinct lookups (`BookingPlaces`), four
    /// at a time. `resolved` and `attempted` carry what earlier calls (another trip chosen in the review) did, so a
    /// query is asked once and the budget is per import.
    static func resolvePlaces(for entries: [BookingEntry], context: BookingContext, resolved: inout [String: Place],
                              attempted: inout Set<String>, backend: BookingBackend) async {
        var bare = context
        bare.resolved = resolved
        let wanted = BookingPlaces.queries(for: entries, context: bare)
        let room = max(0, BookingPlaces.maxQueries - attempted.count)
        let fresh = Array(wanted.filter { !attempted.contains($0) }.prefix(room))
        attempted.formUnion(fresh)
        var index = 0
        while index < fresh.count {
            let batch = Array(fresh[index..<min(index + 4, fresh.count)])
            index += batch.count
            let found = await withTaskGroup(of: (String, Place?).self) { group in
                for query in batch { group.addTask { (query, await backend.resolvePlace(query)) } }
                var all: [(String, Place?)] = []
                for await pair in group { all.append(pair) }
                return all
            }
            for (query, place) in found { if let place { resolved[query] = place } }
        }
    }
}

// MARK: - Text for the screens

extension BookingText {
    /// "Added 3 plans to Spring tour" / "Added 1 plan to Spring tour". Only the count is inflected: the trip's name
    /// stays out of the Markdown, which would eat a name's `*`, `_` or `[…](…)`.
    static func addedMessage(count: Int, trip: String) -> String {
        let plans = String(AttributedString(localized: "^[\(count) plan](inflect: true)").characters)
        return "Added \(plans) to \(trip)"
    }
}

// MARK: - The trip, as values

@MainActor
enum BookingTripContext {
    /// The trip's first and last day, for the request's `tripStart`/`tripEnd`; nil for a trip without days.
    static func window(root: ClearList, lists: [ClearList]) -> (start: String, end: String)? {
        let days = TripTree.tripDays(rootID: root.id, in: lists)
        guard let first = days.first, let last = days.last else { return nil }
        return (first, last)
    }

    /// The trip's nodes and live plans as the pure mapping reads them.
    static func context(root: ClearList, lists: [ClearList], today: String, deviceZone: TimeZone = .autoupdatingCurrent,
                        locale: Locale = .current, resolved: [String: Place] = [:]) -> BookingContext {
        let tree = TripTree.tree(rootID: root.id, in: lists)
        let access = TripAccess(isShared: root.isSharedRemotely, role: root.shareRole)
        var nodes: [BookingNode] = []
        var plans: [BookingExistingPlan] = []
        for (order, node) in tree.enumerated() {
            let days = TripTree.days(of: node, in: lists)
            let place = node.effectivePlace
            nodes.append(BookingNode(id: node.id.uuidString.lowercased(),
                                     parent: node.id == root.id ? nil : node.parentListID?.uuidString.lowercased(),
                                     name: node.name, zoneID: TripTree.ownZone(of: node)?.identifier,
                                     firstDay: days.first, lastDay: days.last,
                                     latitude: place?.latitude, longitude: place?.longitude, order: order))
            for item in TripPlanEdits.plans(of: node) {
                plans.append(BookingExistingPlan(name: item.name, bookingRef: item.bookingRef,
                                                 startAt: item.startAt.map(TripTime.epoch), dayDate: item.dayDate))
            }
        }
        return BookingContext(today: today, deviceZone: deviceZone, locale: locale, canEdit: access.canEdit,
                              canShape: access.canShape && root.canShapeTree, nodes: nodes, plans: plans, resolved: resolved)
    }

    /// The trips a shared booking can go to (§1.11): trips that aren't archived or templates and that the person
    /// may edit, in the order given.
    static func importableTrips(in lists: [ClearList]) -> [ClearList] {
        TripTree.uniqueLists(lists.filter { list in
            !list.isDeleted && list.parentListID == nil && list.isItinerary && !list.isArchived && !list.isTemplate
                && list.isVisibleToCurrentAccount
                && TripAccess(isShared: list.isSharedRemotely, role: list.shareRole).canEdit
        })
    }

    /// The trip whose days contain the most dated endpoints (ties: the soonest upcoming first day); nil when none
    /// does, which is "New Trip".
    static func defaultTrip(entries: [BookingEntry], trips: [(id: UUID, days: [String])], today: String) -> UUID? {
        let dates = entries.flatMap { [$0.start?.date, $0.end?.date] }.compactMap { $0 }
        let scored = trips.map { trip -> (id: UUID, count: Int, first: String) in
            let set = Set(trip.days)
            return (trip.id, dates.filter { set.contains($0) }.count, trip.days.first ?? "")
        }
        guard let best = scored.map(\.count).max(), best > 0 else { return nil }
        let tied = scored.filter { $0.count == best }
        let upcoming = tied.filter { $0.first >= today }.sorted { $0.first < $1.first }
        return (upcoming.first ?? tied.sorted { $0.first < $1.first }.first)?.id
    }
}

// MARK: - Writing

/// What Add did.
struct BookingAddResult: Equatable {
    var added: Int
    var tripName: String
    var rootID: UUID
}

@MainActor
enum BookingWriter {
    /// Applies a reviewed import in one `ModelContext` save (§1.10): the accepted trip dates (exactly the Stop Details
    /// save), the accepted new stops in order of first day (each announced to the sync engine after the save), then
    /// each included plan through `TripPlanEdits.addImported`. `root` is nil for "New Trip", which is created here
    /// (named for the trip-dates city, else "Trip") and always takes the trip dates.
    static func apply(_ review: BookingReview, root existing: ClearList?, lists existingLists: [ClearList],
                      in context: ModelContext) -> BookingAddResult? {
        let drafts = review.drafts.filter(\.included)
        guard review.canAdd else { return nil }
        let root: ClearList
        var lists: [ClearList]
        if let existing {
            root = existing
            lists = TripTree.tree(rootID: existing.id, in: existingLists)
        } else {
            root = TripTreeEdits.newTrip(named: review.newTripName, in: context)
            lists = [root]
        }
        // Trip dates.
        if let dates = review.tripDates, existing == nil || review.acceptsTripDates {
            TripPlanEdits.saveDetails(root, name: root.name, place: dates.place ?? root.effectivePlace, firstDay: dates.firstDay,
                                      lastDay: dates.lastDay, lists: lists, in: context)
        }
        // New stops, in order of first day.
        var created: [Int: ClearList] = [:]
        let accepted = review.stops.indices.filter { review.acceptsStop($0) }
            .sorted { (review.stops[$0].firstDay, $0) < (review.stops[$1].firstDay, $1) }
        for index in accepted {
            let proposal = review.stops[index]
            if let stop = TripTreeEdits.addStop(named: proposal.name, place: proposal.place, firstDay: proposal.firstDay,
                                                lastDay: proposal.lastDay, under: root, lists: lists, in: context) {
                created[index] = stop
                lists.append(stop)
            }
        }
        if !created.isEmpty {
            try? context.save()
            for index in created.keys.sorted() { if let stop = created[index] { SharedListSyncEngine.shared.treeListAdded(stop) } }
        }
        // Plans.
        var added = 0
        for draft in drafts {
            let stop: ClearList
            switch draft.target {
            case .node(let id): stop = lists.first { $0.id.uuidString.lowercased() == id } ?? root
            case .newStop(let index): stop = created[index] ?? root
            case .notInStop: stop = root
            }
            let zone = TimeZone(identifier: draft.zoneID) ?? TripTree.zone(of: stop, in: lists)
            if TripPlanEdits.addImported(draft, to: stop, zone: zone, in: context) != nil { added += 1 }
        }
        root.markAsUpdated()
        try? context.save()
        return BookingAddResult(added: added, tripName: root.name, rootID: root.id)
    }
}

// MARK: - The model behind the screens

/// Where an import came from (§1.11): a trip's More menu, or the share extension's inbox.
enum BookingImportTarget: Identifiable {
    case trip(UUID)
    case shared(InboxEntry<BookingImportItem>)

    var id: String {
        switch self {
        case .trip(let id): "trip-\(id.uuidString)"
        case .shared(let entry): "shared-\(entry.id.uuidString)"
        }
    }
}

enum BookingTripChoice: Hashable {
    case newTrip
    case trip(UUID)
}

@MainActor
final class BookingImportModel: ObservableObject {
    enum Phase: Equatable {
        /// Phase 1: choose a source.
        case source
        /// Phase 2: the request is out (`findingPlaces` once the reply is in).
        case reading
        /// Phase 3: Review Booking.
        case review
    }

    struct File: Equatable {
        var source: BookingSource
        /// The file's name, or "Photo".
        var name: String
        var isPDF: Bool
        /// Page 1 will be read alone (a long PDF).
        var firstPageOnly = false
        /// Locked or damaged: Read stays disabled.
        var locked = false
        var thumbnail: Data?
    }

    struct Failure: Equatable {
        var message: String
        var refunded: Bool
    }

    let target: BookingImportTarget
    private let backend: BookingBackend
    private let acknowledge: @MainActor (InboxEntry<BookingImportItem>) -> Void
    private let discardFile: @MainActor (BookingImportItem) -> Void
    private let zone: TimeZone
    private let locale: Locale
    /// The signed-in account, for the AI notice. Tests pass a fixed id; the app uses `SupabaseManager`.
    private let accountID: @MainActor () -> String?
    private let noticeDefaults: UserDefaults
    private let now: @MainActor () -> Date

    @Published var text = ""
    @Published private(set) var file: File?
    @Published private(set) var phase: Phase = .source
    @Published private(set) var findingPlaces = false
    @Published var failure: Failure?
    @Published private(set) var read: BookingRead?
    @Published private(set) var review: BookingReview?
    @Published private(set) var tripChoice: BookingTripChoice = .newTrip
    /// Add has run (or is running): it never runs twice.
    @Published private(set) var adding = false
    @Published var showDiscardDialog = false
    /// The source is held until the person answers the AI notice. Nothing is uploaded while this is true.
    @Published private(set) var noticePending = false
    /// The lists captured for the notice, so Continue still has them after the dialog dismisses.
    @Published private(set) var pendingNoticeLists: [ClearList]? = nil

    private var resolved: [String: Place] = [:]
    private var attempted: Set<String> = []
    private var readTask: Task<Void, Never>?
    private var abandoned = false

    init(target: BookingImportTarget, backend: BookingBackend, zone: TimeZone = .autoupdatingCurrent,
         locale: Locale = .current, inboxDirectory: URL? = nil,
         acknowledge: @escaping @MainActor (InboxEntry<BookingImportItem>) -> Void = BookingImportModel.acknowledgeInQueue,
         discardFile: @escaping @MainActor (BookingImportItem) -> Void = BookingImportModel.deleteQueuedFile,
         accountID: @escaping @MainActor () -> String? = { SupabaseManager.shared.currentUserId },
         noticeDefaults: UserDefaults = .standard,
         now: @escaping @MainActor () -> Date = { Date() }) {
        self.target = target
        self.backend = backend
        self.zone = zone
        self.locale = locale
        self.acknowledge = acknowledge
        self.discardFile = discardFile
        self.accountID = accountID
        self.noticeDefaults = noticeDefaults
        self.now = now
        if case .trip(let id) = target { tripChoice = .trip(id) }
        if case .shared(let entry) = target {
            text = entry.payload.text ?? ""
            let directory = inboxDirectory ?? AppGroupService.bookingInboxDirectory
            if let directory, let url = BookingInbox.pdfURL(for: entry.payload, in: directory),
               let data = try? Data(contentsOf: url) {
                setPDF(data, name: entry.payload.pdfName ?? "Booking.pdf")
            }
        }
    }

    // MARK: Source

    var isSignedIn: Bool { backend.isSignedIn() }

    /// What would be read: a chosen file or photo, else the text.
    var source: BookingSource? {
        if let file { return file.source }
        return text.isEmpty ? nil : .text(text)
    }

    var preparedText: (text: String, wasCut: Bool) { BookingInbox.prepare(text) }
    var textIsCut: Bool { file == nil && preparedText.wasCut }

    /// Signed in and a valid source: a file that isn't locked, or text of at least 20 UTF-16 units once prepared.
    var canRead: Bool {
        guard isSignedIn, phase == .source else { return false }
        if let file { return !file.locked }
        return preparedText.text.utf16.count >= 20
    }

    func setPhoto(_ jpeg: Data, thumbnail: Data?) {
        file = File(source: .image(jpeg), name: "Photo", isPDF: false, thumbnail: thumbnail)
    }

    func setPDF(_ data: Data, name: String) {
        let inspection = BookingPDF.inspect(data)
        file = File(source: .pdf(data), name: String(name.prefix(BookingInbox.maxPDFNameLength)), isPDF: true,
                    firstPageOnly: inspection == .firstPageOnly, locked: inspection == .unreadable)
    }

    func removeFile() { file = nil }

    // MARK: Reading

    /// Phases 2 and 3: the request, then the places, then the review. `lists` are the app's lists.
    /// The first send on this account waits for the AI notice; nothing is uploaded until Continue.
    func startReading(lists: [ClearList]) {
        guard canRead, readTask == nil, !noticePending else { return }
        if AIScanNotice.needed(accountID: accountID(), defaults: noticeDefaults) {
            pendingNoticeLists = lists
            noticePending = true
            return
        }
        beginRead(lists: lists)
    }

    /// "Continue" on the booking AI notice: remembered for this account, then the held source is sent.
    /// `lists` is the value SwiftUI captured with `presenting:`, so dismissal cannot clear it first.
    func continueNotice(lists: [ClearList]) {
        guard canRead, readTask == nil else { return }
        noticePending = false
        pendingNoticeLists = nil
        if let id = accountID() { AIScanNotice.accept(accountID: id, defaults: noticeDefaults, now: now()) }
        beginRead(lists: lists)
    }

    /// Cancel or dismiss on the booking AI notice: the source stays, and nothing is sent.
    func cancelNotice() {
        noticePending = false
        pendingNoticeLists = nil
    }

    private func beginRead(lists: [ClearList]) {
        guard canRead, readTask == nil else { return }
        readTask = Task { [weak self] in
            await self?.read(lists: lists)
            self?.readTask = nil
        }
    }

    func read(lists: [ClearList]) async {
        guard canRead, let source else { return }
        if AIScanNotice.needed(accountID: accountID(), defaults: noticeDefaults) {
            pendingNoticeLists = lists
            noticePending = true
            return
        }
        phase = .reading
        failure = nil
        let root = rootList(lists)
        let window = root.flatMap { BookingTripContext.window(root: $0, lists: lists) }
        let outcome = await BookingImportService.read(source, trip: window, backend: backend, zone: zone, locale: locale)
        guard !abandoned else { return }
        switch outcome {
        case .failed(let message, let refunded):
            failure = Failure(message: message, refunded: refunded)
            phase = .source
        case .read(let result):
            read = result
            findingPlaces = true
            if root == nil, case .shared = target {
                let trips = BookingTripContext.importableTrips(in: lists).map { (id: $0.id, days: TripTree.tripDays(rootID: $0.id, in: lists)) }
                let today = TripTime.localDate(backend.now(), zone: zone)
                tripChoice = BookingTripContext.defaultTrip(entries: result.entries, trips: trips, today: today).map { .trip($0) } ?? .newTrip
            }
            var context = makeContext(lists: lists)
            var found = resolved, tried = attempted
            await BookingImportService.resolvePlaces(for: result.entries, context: context, resolved: &found,
                                                     attempted: &tried, backend: backend)
            resolved = found
            attempted = tried
            guard !abandoned else { return }
            context.resolved = resolved
            var built = BookingReview(entries: result.entries, context: context)
            if tripChoice == .newTrip { built.setTripDates(true) }
            review = built
            findingPlaces = false
            phase = .review
        }
    }

    /// Stops waiting for a request that is out: its result is dropped (the server still counts the scan).
    func abandon() {
        abandoned = true
        readTask?.cancel()
        readTask = nil
    }

    // MARK: Review

    /// "Add to" (shared imports): another trip, or a new one. Rebuilds without a new scan. Until the rebuild lands,
    /// `findingPlaces` holds Add off (the review on screen is still the old trip's); a choice overtaken by a later one
    /// while its places were looked up is dropped, so the review always matches `tripChoice`.
    func choose(_ choice: BookingTripChoice, lists: [ClearList]) async {
        guard case .shared = target, choice != tripChoice, !adding, let read, review != nil else { return }
        tripChoice = choice
        var context = makeContext(lists: lists)
        findingPlaces = true
        var found = resolved, tried = attempted
        await BookingImportService.resolvePlaces(for: read.entries, context: context, resolved: &found,
                                                 attempted: &tried, backend: backend)
        resolved.merge(found) { _, new in new }
        attempted.formUnion(tried)
        guard tripChoice == choice, !adding else { return }
        findingPlaces = false
        context.resolved = resolved
        review?.setContext(context)
        if choice == .newTrip { review?.setTripDates(true) }
    }

    func mutate(_ change: (inout BookingReview) -> Void) {
        guard var current = review else { return }
        change(&current)
        review = current
    }

    private func rootList(_ lists: [ClearList]) -> ClearList? {
        guard case .trip(let id) = tripChoice else { return nil }
        return lists.first { $0.id == id && !$0.isDeleted }
    }

    private func makeContext(lists: [ClearList]) -> BookingContext {
        let today = TripTime.localDate(backend.now(), zone: zone)
        if let root = rootList(lists) {
            return BookingTripContext.context(root: root, lists: lists, today: today, deviceZone: zone, locale: locale, resolved: resolved)
        }
        return BookingContext.newTrip(today: today, deviceZone: zone, locale: locale, resolved: resolved)
    }

    // MARK: Add

    /// Add. It runs once: a second tap (or a double tap) while the first is being written, or after it, does nothing.
    /// It waits while another trip is being prepared (`findingPlaces`): the review then still belongs to the old trip,
    /// and writing it into the new one would put plans in the wrong place or overwrite that trip's dates.
    @discardableResult
    func add(lists: [ClearList], in context: ModelContext) -> BookingAddResult? {
        guard !adding, !findingPlaces, phase == .review, let review, review.canAdd else { return nil }
        adding = true
        let root = rootList(lists)
        guard let result = BookingWriter.apply(review, root: root, lists: lists, in: context) else {
            adding = false
            return nil
        }
        if case .shared(let entry) = target {
            acknowledge(entry)
            discardFile(entry.payload)
        }
        return result
    }

    // MARK: The shared inbox

    /// "Discard" in the dialog: the entry is acknowledged and its PDF deleted.
    func discardShared() {
        guard case .shared(let entry) = target else { return }
        acknowledge(entry)
        discardFile(entry.payload)
    }

    static func acknowledgeInQueue(_ entry: InboxEntry<BookingImportItem>) {
        try? AppGroupService.clearBookingQueue(processedIDs: [entry.id], accountScope: entry.accountScope)
    }

    static func deleteQueuedFile(_ item: BookingImportItem) {
        guard let directory = AppGroupService.bookingInboxDirectory, let url = BookingInbox.pdfURL(for: item, in: directory) else { return }
        try? FileManager.default.removeItem(at: url)
    }
}

// MARK: - Untrusted text

/// A booking's words come from a stranger's email: the device removes what hides, and what could be followed. The
/// server already does (`cleanText`, link and phone scrubs), so this is the second layer (design §1.6 layer 5):
/// hidden scalars go, one-line fields lose their line breaks, and a value holding a link or a "+" phone number
/// becomes nil (a title then falls back to the number or the place, as the server's does). Screens show every such
/// string with `Text(verbatim:)`, so nothing in it is read as markdown or made tappable.
nonisolated enum BookingSanitizer {
    /// Scalars `BookingInbox.isHidden` lists, plus the invisible ones the server's review found (N2): CGJ, Khmer
    /// inherent vowels, Mongolian variation selectors, variation selectors 1-15 and 17-256, and the musical and
    /// shorthand format controls. VS16 (U+FE0F) stays, because emoji need it.
    static func isHidden(_ value: UInt32) -> Bool {
        if BookingInbox.isHidden(value) { return true }
        switch value {
        case 0x034F, 0x17B4, 0x17B5, 0x180B...0x180D, 0x180F, 0xFE00...0xFE0E, 0x1BCA0...0x1BCA3, 0x1D173...0x1D17A,
             0xE0100...0xE01EF:
            return true
        default:
            return false
        }
    }

    /// `value` without hidden scalars; `oneLine` also turns line breaks and tabs into spaces.
    static func clean(_ value: String, oneLine: Bool) -> String {
        var scalars = String.UnicodeScalarView()
        for scalar in value.unicodeScalars {
            if oneLine, scalar == "\n" || scalar == "\r" || scalar == "\t" { scalars.append(" "); continue }
            if scalar == "\n" || scalar == "\t" || !isHidden(scalar.value) { scalars.append(scalar) }
        }
        return String(scalars).trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static let link = try! NSRegularExpression(
        pattern: #"\b[a-z][a-z0-9+.-]*:\/\/|\bwww\.|\b[a-z0-9-]+(?:\.[a-z0-9-]+)+\/\S|\b(?:javascript|vbscript|data|tel|sms|mailto):\S"#,
        options: [.caseInsensitive])
    private static let phone = try! NSRegularExpression(pattern: #"\+\d[\d ().-]{6,}\d"#)

    /// Whether `value` holds a link or an international phone number.
    static func looksActionable(_ value: String) -> Bool {
        let range = NSRange(value.startIndex..., in: value)
        return link.firstMatch(in: value, range: range) != nil || phone.firstMatch(in: value, range: range) != nil
    }

    /// The text a screen or a plan may keep: cleaned, and nil when empty or actionable.
    static func text(_ value: String?, oneLine: Bool = true) -> String? {
        guard let value else { return nil }
        let cleaned = clean(value, oneLine: oneLine)
        return cleaned.isEmpty || looksActionable(cleaned) ? nil : cleaned
    }

    static func entry(_ entry: BookingEntry) -> BookingEntry {
        func place(_ p: BookingPlace?) -> BookingPlace? {
            guard let p else { return nil }
            let name = text(p.name), city = text(p.city)
            if name == nil, city == nil { return nil }
            return BookingPlace(name: name ?? city, address: text(p.address), city: city, country: text(p.country),
                                code: p.code, timeZone: p.timeZone)
        }
        func endpoint(_ e: BookingEndpoint?) -> BookingEndpoint? {
            guard let e else { return nil }
            return BookingEndpoint(date: e.date, time: e.time, place: place(e.place))
        }
        var result = entry
        result.title = text(entry.title) ?? text(entry.number) ?? ""
        result.number = text(entry.number)
        result.reference = text(entry.reference)
        result.details = text(entry.details, oneLine: false)
        result.start = endpoint(entry.start)
        result.end = endpoint(entry.end)
        return result
    }
}

// MARK: - Row text (pure, so the words are tested)

nonisolated enum BookingRowText {
    /// The days of the trip as the review shows it: every choice's range, sorted (for "Day n").
    static func tripDays(choices: [BookingChoice]) -> [String] {
        var days: Set<String> = []
        for choice in choices {
            guard let first = choice.firstDay else { continue }
            let last = choice.lastDay ?? first
            var day = first
            var count = 0
            while day <= last, count < TripTime.dayLimit {
                days.insert(day)
                guard let next = TripTime.addingDays(1, to: day) else { break }
                day = next
                count += 1
            }
        }
        return days.sorted()
    }

    /// "London · Day 2", "London · Ideas" or "Spring tour · not in a stop".
    static func targetLine(_ draft: BookingDraft, choices: [BookingChoice], tripName: String) -> String {
        if draft.target == .notInStop { return "\(choices.first { $0.target == .notInStop }?.name ?? tripName) · not in a stop" }
        let name = choices.first { $0.target == draft.target }?.name ?? tripName
        guard let day = draft.dayDate, let number = TripTime.dayNumber(day, in: tripDays(choices: choices)) else {
            return "\(name) · Ideas"
        }
        return "\(name) · Day \(number)"
    }

    /// Line 2: the date, the time in the target's zone, the place, and the endpoint's own clock when it differs.
    static func detailLine(_ draft: BookingDraft, locale: Locale = .current) -> String {
        var parts: [String] = []
        guard let day = draft.dayDate else {
            parts.append("No date")
            if let place = placeName(draft) { parts.append(place) }
            return parts.joined(separator: " · ")
        }
        parts.append(TripText.headerDate(day, locale: locale))
        let zone = TimeZone(identifier: draft.zoneID) ?? .autoupdatingCurrent
        if let start = draft.start {
            let startDate = Date(timeIntervalSince1970: TimeInterval(start))
            let end = draft.end.map { Date(timeIntervalSince1970: TimeInterval($0)) }
            if let time = TripText.planTime(start: startDate, end: end, durationMinutes: nil, zone: zone, locale: locale) {
                parts.append(time)
            }
        }
        if let place = placeName(draft) { parts.append(place) }
        if let local = localTime(draft, zone: zone, locale: locale) { parts.append("\(local) local time") }
        return parts.joined(separator: " · ")
    }

    static func placeName(_ draft: BookingDraft) -> String? {
        let name = draft.place?.name ?? draft.placeLabel
        return name?.isEmpty == false ? name : nil
    }

    /// The clock time as printed, when it isn't the target zone's time of the start (the endpoint is in another zone).
    static func localTime(_ draft: BookingDraft, zone: TimeZone, locale: Locale = .current) -> String? {
        guard draft.zoneKnown, let start = draft.start, let minute = draft.minute, let date = draft.date,
              TripTime.minuteOfDay(epoch: start, zone: zone) != minute,
              let printed = TripTime.instant(day: date, minute: minute, zone: .gmt) else { return nil }
        return TripText.time(printed, zone: .gmt, locale: locale)
    }

    /// The row read aloud: "name, Sunday 2 June, 10:30 to 12:00, place, goes to London · Day 2".
    static func label(_ draft: BookingDraft, targetLine: String, locale: Locale = .current) -> String {
        var parts = [draft.name]
        if let day = draft.dayDate { parts.append(TripText.longDate(day, locale: locale)) }
        if let start = draft.start, draft.dayDate != nil {
            let zone = TimeZone(identifier: draft.zoneID) ?? .autoupdatingCurrent
            let from = TripText.time(Date(timeIntervalSince1970: TimeInterval(start)), zone: zone, locale: locale)
            if let end = draft.end {
                parts.append("\(from) to \(TripText.time(Date(timeIntervalSince1970: TimeInterval(end)), zone: zone, locale: locale))")
            } else {
                parts.append(from)
            }
        }
        if let place = placeName(draft), place != draft.name { parts.append(place) }
        parts.append("goes to \(targetLine)")
        return parts.joined(separator: ", ")
    }

    /// What VoiceOver reads for the row: `label`, then the row's badges, which are only drawn (the row ignores its
    /// children): ", already in the trip" and ", check the time: the time zone was guessed". F8 §2: ", near Cape Town:
    /// check the stop" for a hotel near another stop than its dates (`BookingReview.nearStop`).
    static func spokenLabel(_ draft: BookingDraft, targetLine: String, nearStop: String? = nil,
                            locale: Locale = .current) -> String {
        var text = label(draft, targetLine: targetLine, locale: locale)
        if draft.flags.duplicate { text += ", already in the trip" }
        if draft.flags.zoneGuessed { text += ", check the time: the time zone was guessed" }
        if let nearStop { text += ", near \(nearStop): check the stop" }
        return text
    }
}
