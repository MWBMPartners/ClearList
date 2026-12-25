//
//  UtilitiesAppGroup.swift
//  Clearlist
//
//  Shared between the main app target and the ClearlistShare extension target.
//  Contains only Foundation types — no SwiftData or UIKit imports.
//

import Foundation
#if canImport(Darwin)
import Darwin
#elseif canImport(Glibc)
import Glibc
#endif

// MARK: - Quantity formatting

/// The one quantity/unit display rule shared by the app, widget, Watch and exports.
/// Pure, so models and exports call it from any isolation.
nonisolated enum QuantityFormat {
    /// "" for the default single item, otherwise e.g. "2 kg" or "0.5 L" (up to 2 decimals).
    static func text(_ quantity: Double, unit: String) -> String {
        if quantity == 1 && unit == "each" { return "" }
        return "\(number(quantity)) \(unit)"
    }

    /// Locale-aware number with at most two fraction digits; never traps on huge or non-finite values.
    static func number(_ quantity: Double) -> String {
        quantity.formatted(.number.precision(.fractionLength(0...2)))
    }
}

// MARK: - App Group

/// Shared App Group identifier.
/// Must match the "App Groups" capability in BOTH the main app AND the Share Extension targets.
/// To set up: Xcode → target → Signing & Capabilities → + Capability → App Groups → add "group.com.mwbm.Clearlist"
nonisolated enum AppGroup {
    static let identifier = "group.com.mwbm.Clearlist"
    /// The one store of the shared settings: read and write them only through it. A screen hears a setting change only when
    /// it is written through the store the screen reads (Home once missed Smart Filing being turned on in Settings). And a
    /// view that makes a store of its own makes a new one each time it is made again, which SwiftUI takes for a changed
    /// setting: the whole screen is then drawn a second time.
    nonisolated(unsafe) static let defaults = UserDefaults(suiteName: identifier)
}

extension Notification.Name {
    /// Posted in the app process whenever a companion (Watch, Siri/App Intent, widget or
    /// Live Activity intent) has written to the App Group inbox; ContentView applies the queues.
    /// Extensions may post it too — it only reaches observers in the posting process.
    nonisolated static let companionInboxChanged = Notification.Name("clearlist.companionInboxChanged")
}

// MARK: - Shared Types

/// Lightweight list descriptor written by the main app and read by the Share Extension.
struct ListSummary: Codable, Identifiable {
    let id: String          // ClearList.id.uuidString
    let name: String
    let emoji: String
    let accentColorHex: String
    var accountScope: String? = nil
    var isProject: Bool? = nil

    /// The share sheet's preselected list: the app's primary grocery list when it is
    /// listed, else the first list; "" when there are none.
    static func defaultDestinationID(in lists: [ListSummary], groceryID: String?) -> String {
        lists.first { $0.id == groceryID }?.id ?? lists.first { $0.isProject != true }?.id ?? ""
    }
}

// MARK: - Item names from free text

/// The one rule for turning spoken or typed text into item names, shared by in-app
/// voice input and the Siri / Shortcuts intents: commas, semicolons, new lines and the
/// words "and" / "also" separate items; names are trimmed and blanks dropped.
nonisolated enum ItemNameSplitting {
    static func names(in text: String) -> [String] {
        text.replacingOccurrences(of: #"\s+(?:and|also)\s+"#, with: ",",
                                  options: [.regularExpression, .caseInsensitive])
            .components(separatedBy: CharacterSet(charactersIn: ",;\n\r"))
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
    }
}

/// One pending import written by the Share Extension / AppIntent, consumed by the main app.
nonisolated struct ImportQueueItem: Codable {
    let listID: String      // ListSummary.id (UUID string)
    let items: [ImportItem]
    let recipeSource: String?
    let addedAt: Date
}

/// A single item to be imported.
nonisolated struct ImportItem: Codable {
    let name: String
    let quantity: Double
    let unit: String

    init(name: String, quantity: Double = 1, unit: String = "each") {
        self.name = name
        self.quantity = quantity
        self.unit = unit
    }
}

// MARK: - Travel Import Types

/// A detected travel booking shared from the Share Extension.
nonisolated struct TravelImportItem: Codable {
    var destination: String
    var startDate: Date?
    var endDate: Date?
    var tripTypeRaw: String
    var weatherCategoryRaw: String
    var rawText: String
}

// MARK: - Booking Import Types

/// A booking shared from the Share Extension (M9b §1.12): the prepared text and/or a PDF copied into
/// `AppGroupService.bookingInboxDirectory`. Nothing is written to a trip until the person reviews and adds it.
nonisolated struct BookingImportItem: Codable, Equatable {
    var text: String?        // BookingInbox.prepare'd, ≤ 20,000 UTF-16 units
    var pdfFile: String?     // "<uuid>.pdf" in AppGroupService.bookingInboxDirectory; read only when it passes `BookingInbox.isValidPDFFileName`
    var pdfName: String?     // the shared file's name, for display (≤ 200)
    var sharedAt: Date
}

/// The pure rules for a shared booking (compiled into the share extension too, so Foundation only).
/// Android: `core/features-logic` `BookingText.prepare`, on the same `BookingVectors.json` cases.
nonisolated enum BookingInbox {
    /// The text the server accepts (`validateBookingBody`): at most 20,000 UTF-16 units, so 60,000 UTF-8 bytes at most,
    /// which fits the inbox's 64 KiB payload cap.
    static let maxTextUnits = 20_000
    /// A shared file over this isn't copied (the share view says so).
    static let maxPDFBytes = 10_000_000
    /// `pdfName` is cut to this many characters.
    static let maxPDFNameLength = 200
    /// Queued PDFs older than this are swept.
    static let sweepAge: TimeInterval = 7 * 86_400

    /// Scalars removed before sending: hidden text can't smuggle instructions past the person reading the review.
    /// ZWJ and ZWNJ (U+200D, U+200C) stay, TAB and LF are handled by the later steps.
    static func isHidden(_ value: UInt32) -> Bool {
        switch value {
        case 0x00...0x08, 0x0B...0x1F, 0x7F, 0x80...0x9F, 0xAD, 0x200B, 0x200E, 0x200F, 0x202A...0x202E,
             0x2060...0x2064, 0x2066...0x206F, 0xFEFF, 0xE0000...0xE007F:
            return true
        default:
            return false
        }
    }

    /// Steps (M9b §1.3), in order: CRLF and CR become LF; hidden scalars go; TAB becomes a space and runs of
    /// spaces one; each line is trimmed of U+0020 and runs of two or more empty lines become one; the whole text
    /// is trimmed of U+0020 and LF; then it is cut to `maxTextUnits` UTF-16 units at a grapheme boundary
    /// (`wasCut`; nothing is trimmed after the cut).
    static func prepare(_ raw: String) -> (text: String, wasCut: Bool) {
        // 1-3 on scalars.
        var scalars: [Unicode.Scalar] = []
        scalars.reserveCapacity(raw.unicodeScalars.count)
        var previousWasCR = false
        for scalar in raw.unicodeScalars {
            if scalar == "\r" {
                scalars.append("\n")
                previousWasCR = true
                continue
            }
            defer { previousWasCR = false }
            if scalar == "\n" {
                if !previousWasCR { scalars.append("\n") }
                continue
            }
            if scalar == "\t" { scalars.append(" "); continue }
            if isHidden(scalar.value) { continue }
            scalars.append(scalar)
        }
        // Lines: collapse spaces, trim, collapse empty lines.
        var lines: [[Unicode.Scalar]] = [[]]
        for scalar in scalars {
            if scalar == "\n" {
                lines.append([])
            } else if scalar == " ", lines[lines.count - 1].last == " " {
                continue
            } else {
                lines[lines.count - 1].append(scalar)
            }
        }
        var kept: [[Unicode.Scalar]] = []
        for var line in lines {
            if line.first == " " { line.removeFirst() }
            if line.last == " " { line.removeLast() }
            if line.isEmpty, kept.last?.isEmpty == true { continue }
            kept.append(line)
        }
        // Whole text trimmed of LF (empty lines at either end).
        while kept.first?.isEmpty == true { kept.removeFirst() }
        while kept.last?.isEmpty == true { kept.removeLast() }
        var view = String.UnicodeScalarView()
        for (index, line) in kept.enumerated() {
            if index > 0 { view.append("\n") }
            view.append(contentsOf: line)
        }
        let text = String(view)
        guard text.utf16.count > maxTextUnits else { return (text, false) }
        var units = 0
        var end = text.startIndex
        for character in text {
            units += character.utf16.count
            guard units <= maxTextUnits else { break }
            end = text.index(after: end)
        }
        return (String(text[..<end]), true)
    }

    /// `^[0-9a-f-]{36}\.pdf$`, checked by character: the only file names the app reads from the inbox folder, so a
    /// queued path can never leave it.
    static func isValidPDFFileName(_ name: String) -> Bool {
        let scalars = Array(name.unicodeScalars)
        guard scalars.count == 40, String(String.UnicodeScalarView(scalars[36...])) == ".pdf" else { return false }
        return scalars[..<36].allSatisfy { ("0"..."9").contains($0) || ("a"..."f").contains($0) || $0 == "-" }
    }

    /// The PDF a queued item points at, inside `directory`, or nil (no file named, or a name outside the folder).
    static func pdfURL(for item: BookingImportItem, in directory: URL) -> URL? {
        guard let name = item.pdfFile, isValidPDFFileName(name) else { return nil }
        return directory.appendingPathComponent(name, isDirectory: false)
    }

    /// An item bounded for queueing: the text prepared (and cut), the name cut to 200 characters, an invalid file
    /// name dropped.
    static func bounded(_ item: BookingImportItem) -> BookingImportItem {
        var result = item
        result.text = item.text.map { prepare($0).text }
        if let name = item.pdfName {
            result.pdfName = String(name.prefix(maxPDFNameLength))
        }
        if let file = item.pdfFile, !isValidPDFFileName(file) { result.pdfFile = nil }
        return result
    }

    /// What copying a shared PDF into the inbox folder did.
    enum PDFCopy: Equatable {
        /// The copy's file name (`<uuid>.pdf`).
        case copied(String)
        /// Over `maxPDFBytes`: nothing was copied (the share view says "This PDF is too large to import (over 10 MB).").
        case tooLarge
        case failed
    }

    /// Copies a shared PDF (a temporary file the share sheet lends the extension) into `directory` as
    /// `<uuid lowercase>.pdf` with `completeFileProtectionUntilFirstUserAuthentication`. Over `maxBytes` it isn't copied.
    /// The copy is dated `now`: `copyItem` keeps the source's modification date, and the launch sweep ages files by it,
    /// so a ticket saved weeks before it was shared would otherwise be swept before the app could read it.
    static func copyPDF(from source: URL, into directory: URL, id: UUID = UUID(), maxBytes: Int = maxPDFBytes,
                        now: Date = Date()) -> PDFCopy {
        let size = (try? source.resourceValues(forKeys: [.fileSizeKey]))?.fileSize
            ?? (try? FileManager.default.attributesOfItem(atPath: source.path)[.size] as? Int) ?? nil
        guard let size else { return .failed }
        guard size <= maxBytes else { return .tooLarge }
        let name = id.uuidString.lowercased() + ".pdf"
        let target = directory.appendingPathComponent(name, isDirectory: false)
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            if FileManager.default.fileExists(atPath: target.path) { try FileManager.default.removeItem(at: target) }
            try FileManager.default.copyItem(at: source, to: target)
            try FileManager.default.setAttributes([.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication,
                                                   .modificationDate: now],
                                                  ofItemAtPath: target.path)
            return .copied(name)
        } catch {
            return .failed
        }
    }

    /// The queue item for "Import into a Trip" in the share extension: the text prepared (hidden characters out, cut),
    /// the PDF's inbox file and its display name. Nil when there is neither text nor a PDF.
    static func shareItem(text: String?, pdfFile: String?, pdfName: String?, now: Date = Date()) -> BookingImportItem? {
        let prepared = text.map { prepare($0).text }.flatMap { $0.isEmpty ? nil : $0 }
        guard prepared != nil || pdfFile != nil else { return nil }
        return bounded(BookingImportItem(text: prepared, pdfFile: pdfFile, pdfName: pdfName, sharedAt: now))
    }

    /// Deletes files in `directory` last modified more than `age` before `now`. Returns how many went.
    @discardableResult
    static func sweep(directory: URL, olderThan age: TimeInterval = sweepAge, now: Date = Date()) -> Int {
        let keys: [URLResourceKey] = [.contentModificationDateKey]
        guard let urls = try? FileManager.default.contentsOfDirectory(at: directory, includingPropertiesForKeys: keys)
        else { return 0 }
        var removed = 0
        for url in urls {
            let modified = (try? url.resourceValues(forKeys: Set(keys)))?.contentModificationDate ?? now
            if now.timeIntervalSince(modified) > age, (try? FileManager.default.removeItem(at: url)) != nil {
                removed += 1
            }
        }
        return removed
    }
}

// MARK: - Event Phase

/// Where a list's event stands: still ahead, just reached (the hour after, while
/// the countdown reads "It's time!"), or over. Shared by the app's countdown pill
/// and the widget so both start and stop celebrating together.
nonisolated enum EventPhase: Equatable {
    case upcoming, celebrating, over

    static let celebrationWindow: TimeInterval = 3_600

    init(date: Date, now: Date = .now) {
        if now < date { self = .upcoming }
        else if now < date.addingTimeInterval(Self.celebrationWindow) { self = .celebrating }
        else { self = .over }
    }

    /// When the event countdown changes shape: into its final day (a ticking
    /// timer), at the event ("It's time!") and when the celebration ends. All of
    /// them, not just those before `now`, as the system may reload late.
    static func boundaries(of eventDate: Date?, after now: Date) -> [Date] {
        guard let eventDate else { return [] }
        return [eventDate.addingTimeInterval(-86_400), eventDate,
                eventDate.addingTimeInterval(celebrationWindow)]
            .filter { $0 > now }
    }
}

extension WidgetListSnapshot {
    /// The configured list; if none is set, or it was deleted or archived, the primary list.
    static func resolve(configuredID: String?, in all: [WidgetListSnapshot], groceryID: String?) -> WidgetListSnapshot? {
        all.first { $0.id == configuredID } ?? primary(in: all, groceryID: groceryID)
    }

    /// Deep link for tapping the widget — opens the list in the app.
    var deepLink: URL {
        URL(string: "clearlist://list?id=\(id)") ?? URL(string: "clearlist://")!
    }

    /// The list's event date while its countdown still shows (until the celebration ends).
    func liveEvent(at now: Date) -> Date? {
        eventDate.flatMap { EventPhase(date: $0, now: now) == .over ? nil : $0 }
    }
}

/// The share sheet's starting rows: the page's title split on commas and newlines.
enum ShareSeed {
    /// The title, else the URL's last path component with dashes as spaces.
    static func text(pageTitle: String, pageURL: URL?) -> String {
        pageTitle.isEmpty ? (pageURL?.lastPathComponent.replacingOccurrences(of: "-", with: " ") ?? "") : pageTitle
    }

    /// The non-blank pieces, at most `maxItems`, each cut to `maxNameLength`. Capped: a long
    /// article must not become thousands of rows in a memory-limited extension.
    static func names(from seed: String, maxItems: Int, maxNameLength: Int) -> [String] {
        Array(seed
            .components(separatedBy: CharacterSet(charactersIn: ",\n"))
            .lazy
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
            .prefix(maxItems))
            .map { String($0.prefix(maxNameLength)) }
    }
}

// MARK: - Now and next (holiday plan M9a)

/// One upcoming plan for the Now and Next widget, pre-formatted by the app (the extension has no trip code).
/// The cooking step in hand, for the Watch and the Live Activity (ClearList V2 G9): the step's text and its timer, and
/// nothing else of the recipe. Words are OWNER REVIEW.
nonisolated struct CookingGlance: Codable, Hashable, Sendable {
    nonisolated enum Status: String, Codable, Sendable { case waiting, ready, running, paused }

    var stepID: String
    var text: String
    /// "Step 3 of 8".
    var number: Int
    var total: Int
    var status: Status
    /// Seconds left when last worked out; nil for a step with no timer.
    var remaining: Int?
    /// While running.
    var endsAt: Date?
    /// The session is over by itself after this.
    var expiresAt: Date
    var canTap: Bool

    var position: String { "Step \(number) of \(total)" }

    func isTimeUp(at date: Date) -> Bool { status == .running && endsAt.map { $0 <= date } == true }

    func statusText(at date: Date) -> String {
        if isTimeUp(at: date) { return "Time's up. Check the food." }
        switch status {
        case .waiting: return "Waits for an earlier step"
        case .ready: return "Can start"
        case .running: return "Timer running"
        case .paused: return "Paused"
        }
    }

    /// "4:05", "1:02:00".
    static func clock(_ seconds: Int) -> String {
        let s = max(0, seconds)
        let tail = String(format: "%02d", s % 60)
        return s >= 3600 ? "\(s / 3600):\(String(format: "%02d", s / 60 % 60)):\(tail)" : "\(s / 60):\(tail)"
    }
}

nonisolated struct NowNextEntry: Codable, Equatable {
    let tripID: String, tripName: String, tripEmoji: String, accentColorHex: String
    let stopID: String, day: String, planID: String, planName: String
    let start: Date
    let leaveBy: Date?
    /// "Next · Tower of London · 11:00".
    let caption: String
    /// "11:00", in the stop's zone.
    let startText: String
    /// "14 min walking".
    let journey: String?
    let modeSymbol: String?
    /// `clearlist://directions?trip=<id>&plan=<id>`, when the plan has a place with coordinates (§4.5). Older
    /// snapshots have none.
    var directionsLink: String? = nil

    /// clearlist://list?id=<tripID>&stop=<stopID>&day=<day>
    var link: URL? {
        var components = URLComponents()
        components.scheme = "clearlist"
        components.host = "list"
        components.queryItems = [URLQueryItem(name: "id", value: tripID), URLQueryItem(name: "stop", value: stopID),
                                 URLQueryItem(name: "day", value: day)]
        return components.url
    }
}

extension NowNextEntry {
    /// What the widget gallery and the previews show.
    nonisolated static var sample: NowNextEntry {
        let start = Date.now.addingTimeInterval(3_600)
        return NowNextEntry(tripID: "00000000-0000-0000-0000-000000000000", tripName: "Spring tour", tripEmoji: "🧭",
                            accentColorHex: "#2DD4BF", stopID: "00000000-0000-0000-0000-000000000001", day: "2026-06-02",
                            planID: "00000000-0000-0000-0000-000000000002", planName: "Tower of London", start: start,
                            leaveBy: start.addingTimeInterval(-840), caption: "Next · Tower of London · 11:00",
                            startText: "11:00", journey: "14 min walking", modeSymbol: "figure.walk")
    }
}

/// Where the next plan stands, read from dates (the rule of `NowNext.phase`, on `Date`s).
nonisolated enum NowNextPhase: Equatable {
    case leaveIn(Date), timeToLeave(Date), startsIn(Date), startingNow

    /// With travel: before leaveBy "leave in", before the start "time to leave", then "starting now". Without:
    /// before the start "starts in", then "starting now".
    init(start: Date, leaveBy: Date?, now: Date) {
        if let leaveBy {
            if now < leaveBy { self = .leaveIn(leaveBy) } else if now < start { self = .timeToLeave(start) } else { self = .startingNow }
        } else {
            self = now < start ? .startsIn(start) : .startingNow
        }
    }

    /// The entry to show at `date`: the first whose start is after it.
    static func current(_ entries: [NowNextEntry], at date: Date) -> NowNextEntry? {
        entries.first { $0.start > date }
    }

    /// The one after `current` (the medium widget's "Then" line).
    static func following(_ entries: [NowNextEntry], at date: Date) -> NowNextEntry? {
        guard let index = entries.firstIndex(where: { $0.start > date }), entries.indices.contains(index + 1) else { return nil }
        return entries[index + 1]
    }

    /// Every leaveBy and start after `now`, sorted, without repeats, at most 16.
    static func boundaries(_ entries: [NowNextEntry], after now: Date) -> [Date] {
        var seen = Set<Date>()
        let all = entries.flatMap { [$0.leaveBy, $0.start] }.compactMap { $0 }.filter { $0 > now }.sorted()
        return Array(all.filter { seen.insert($0).inserted }.prefix(16))
    }
}

nonisolated extension NowNextPhase {
    /// The words before a countdown ("Leave in 12:00") or alone ("Time to leave"); the Live Activity and the widget share them.
    var words: String {
        switch self {
        case .leaveIn: "Leave in "
        case .timeToLeave: "Time to leave"
        case .startsIn: "Starts in "
        case .startingNow: "Starting now"
        }
    }

    /// The moment a timer counts down to; nil when the phase has no timer ("Time to leave" and "Starting now").
    var countdownTo: Date? {
        switch self {
        case .leaveIn(let date), .startsIn(let date): date
        case .timeToLeave, .startingNow: nil
        }
    }
}

/// The Now and Next widget's timeline, decided without WidgetKit: one slot at `now` and one at each leave-by and start
/// after it, so the phase changes on time even if the app never runs.
nonisolated enum NowNextTimeline {
    struct Slot: Equatable {
        let date: Date
        let entry: NowNextEntry?
        let following: NowNextEntry?
    }

    static let emptyRefresh: TimeInterval = 6 * 3_600
    static let idleRefresh: TimeInterval = 3_600

    /// - Slots: `now`, then every `NowNextPhase.boundaries`, each showing `current` at its date.
    /// - Reload: after the last boundary, else an hour on; with no entries at all, 6 hours on.
    static func slots(_ entries: [NowNextEntry], now: Date) -> (slots: [Slot], reloadAt: Date) {
        let dates = [now] + NowNextPhase.boundaries(entries, after: now)
        let slots = dates.map {
            Slot(date: $0, entry: NowNextPhase.current(entries, at: $0), following: NowNextPhase.following(entries, at: $0))
        }
        if entries.isEmpty { return (slots, now.addingTimeInterval(emptyRefresh)) }
        return (slots, dates.last == now ? now.addingTimeInterval(idleRefresh) : dates.last ?? now)
    }

    /// A tap on the widget: the entry's day link, else the app.
    static func link(_ entry: NowNextEntry?) -> URL {
        entry?.link ?? URL(string: "clearlist://")!
    }
}

// MARK: - Widget Snapshot Types

/// Full list snapshot written by the main app and read by the widget extension.
nonisolated struct WidgetListSnapshot: Codable, Equatable {
    let id:             String
    let name:           String
    let emoji:          String
    let accentColorHex: String
    let isPinned:       Bool
    var budget:         Double? = nil
    var estimatedSpend: Double? = nil
    /// The list's event (the flight out, the party); the widget counts down to it.
    var eventDate:      Date? = nil
    var items:          [WidgetItemSnapshot]   // var — optimistic companion check-offs
    var accountScope: String? = nil
    var isReadOnly: Bool? = nil
    /// The group the list is in ("in {group}" under its name in pickers; docs/groups/DESIGN.md D40); nil outside one. Older
    /// snapshots and builds carry none.
    var groupName: String? = nil

    // Snapshot v2 (docs/widgets/DESIGN.md §4.2). All optional: a missing field means "not offered" (W10), and builds
    // from before v2 ignore the keys they don't know.
    /// The group's id, lowercase; written only with `groupName` (W13).
    var groupID: String? = nil
    /// `ListType` raw value.
    var listType: String? = nil
    /// `isSharedRemotely`.
    var isShared: Bool? = nil
    /// `ItemRules.canAdd` for this person; nil hides "+" (W10).
    var canAdd: Bool? = nil
    /// `ItemRules.canReview`; personal lists are true. Nil hides approvals.
    var isAdmin: Bool? = nil
    /// A shared list whose rules hold ticks for approval.
    var needsApproval: Bool? = nil
    /// A project; written only when true. Widgets, Siri and the Watch never choose one by themselves.
    var isProject: Bool? = nil
    /// Old snapshots carry no permissions; wait for a fresh phone snapshot.
    var allowsChanges: Bool { isReadOnly == false }

    var checkedCount: Int  { items.filter { $0.isChecked }.count }
    var totalCount:   Int  { items.count }
    var progress:     Double {
        guard totalCount > 0 else { return 0 }
        return Double(checkedCount) / Double(totalCount)
    }

    /// Estimated spend divided by the list budget. Nil when either is missing or not a
    /// finite amount, so widgets never turn NaN or infinity into an Int.
    var budgetUsageRatio: Double? {
        guard let budget, budget > 0, budget.isFinite, let estimatedSpend, estimatedSpend.isFinite else { return nil }
        let ratio = estimatedSpend / budget
        return ratio.isFinite ? ratio : nil
    }

    /// What a screen reader says for the widget's header: "Groceries, 3 of 8 collected", or, on a list with a
    /// budget, "Groceries, 45 percent of budget used".
    var spokenSummary: String {
        if let ratio = budgetUsageRatio {
            let percent = Int((min(max(ratio, 0), 9.99) * 100).rounded())
            return "\(name), \(percent) percent of budget used"
        }
        return "\(name), \(checkedCount) of \(totalCount) collected"
    }

    /// The list Siri, the widget and the Watch treat as "my list": the app's grocery list,
    /// else the first pinned list, else the first list. `writable` skips lists the user
    /// can't change, so a write never targets a view-only list.
    static func primary(in snapshots: [WidgetListSnapshot], groceryID: String?, writable: Bool = false) -> WidgetListSnapshot? {
        let candidates = writable ? snapshots.filter(\.allowsChanges) : snapshots
        let others = candidates.filter { $0.isProject != true }
        return candidates.first { $0.id == groceryID } ?? others.first { $0.isPinned } ?? others.first
    }

    /// `snapshots` with one item checked or unchecked; nil when no listed item changes.
    static func mirroring(checked: Bool, itemID: String, listID: String,
                          in snapshots: [WidgetListSnapshot]) -> [WidgetListSnapshot]? {
        guard let li = snapshots.firstIndex(where: { $0.id == listID }),
              let ii = snapshots[li].items.firstIndex(where: { $0.id == itemID }),
              snapshots[li].items[ii].isChecked != checked else { return nil }
        var updated = snapshots
        updated[li].items[ii].isChecked = checked
        return updated
    }

    /// JSONEncoder throws on NaN or infinity, which would leave the widget, Siri and the
    /// Watch on an old snapshot for good: a non-finite amount is written as absent.
    func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(id, forKey: .id)
        try container.encode(name, forKey: .name)
        try container.encode(emoji, forKey: .emoji)
        try container.encode(accentColorHex, forKey: .accentColorHex)
        try container.encode(isPinned, forKey: .isPinned)
        try container.encodeIfPresent(budget.flatMap { $0.isFinite ? $0 : nil }, forKey: .budget)
        try container.encodeIfPresent(estimatedSpend.flatMap { $0.isFinite ? $0 : nil }, forKey: .estimatedSpend)
        try container.encodeIfPresent(eventDate, forKey: .eventDate)
        try container.encode(items, forKey: .items)
        try container.encodeIfPresent(accountScope, forKey: .accountScope)
        try container.encodeIfPresent(isReadOnly, forKey: .isReadOnly)
        // The group name was never written before v2, so "in {group}" never showed (iOS bug 1.53).
        try container.encodeIfPresent(groupName, forKey: .groupName)
        try container.encodeIfPresent(groupID, forKey: .groupID)
        try container.encodeIfPresent(listType, forKey: .listType)
        try container.encodeIfPresent(isShared, forKey: .isShared)
        try container.encodeIfPresent(canAdd, forKey: .canAdd)
        try container.encodeIfPresent(isAdmin, forKey: .isAdmin)
        try container.encodeIfPresent(needsApproval, forKey: .needsApproval)
        try container.encodeIfPresent(isProject, forKey: .isProject)
    }
}

nonisolated struct WidgetItemSnapshot: Codable, Equatable, Identifiable {
    let id:       String
    let name:     String
    let emoji:    String
    let quantity: Double
    let unit:     String
    var isChecked: Bool     // var — optimistic companion check-offs
    var category: String?   // optional — backward-compatible addition for AI export
    /// This person's tick is waiting for an admin's approval (list groups, docs/groups/DESIGN.md D33). Optional: older
    /// builds and snapshots have none.
    var isPending: Bool? = nil
    /// `ListItem.sameItemID`: the item this row shows, so it is counted once across lists. Older snapshots have none.
    var sameItemID: String? = nil

    // Snapshot v2 (docs/widgets/DESIGN.md §4.2).
    /// What a tap does now: "allowed", "pending" or "refused" (W10). Nil means not offered.
    var tick: String? = nil
    /// The pending tick is this person's own; encoded only when true.
    var pendingMine: Bool? = nil
    /// Who ticked it; written only for admins or the ticker (W12).
    var pendingBy: String? = nil
    var pendingAt: Date? = nil
    /// Shared lists, when the adder isn't this person: their display name.
    var addedBy: String? = nil
    /// `assignedTo`, as a display name.
    var assignee: String? = nil
    /// The item is assigned to this person; encoded only when true.
    var assignedToMe: Bool? = nil
    var dueAt: Date? = nil
    /// The item's drawing (`ItemIcon.drawing`) where it has no emoji. It goes to the phone's widgets, not to the Watch.
    var drawing: String? = nil

    var quantityText: String { QuantityFormat.text(quantity, unit: unit) }

    /// A non-finite quantity is written as 1 (see `WidgetListSnapshot.encode(to:)`).
    func encode(to encoder: Encoder) throws {
        var container = encoder.container(keyedBy: CodingKeys.self)
        try container.encode(id, forKey: .id)
        try container.encode(name, forKey: .name)
        try container.encode(emoji, forKey: .emoji)
        try container.encode(quantity.isFinite ? quantity : 1, forKey: .quantity)
        try container.encode(unit, forKey: .unit)
        try container.encode(isChecked, forKey: .isChecked)
        try container.encodeIfPresent(category, forKey: .category)
        try container.encodeIfPresent(isPending == true ? true : nil, forKey: .isPending)
        try container.encodeIfPresent(tick, forKey: .tick)
        try container.encodeIfPresent(pendingMine == true ? true : nil, forKey: .pendingMine)
        try container.encodeIfPresent(pendingBy, forKey: .pendingBy)
        try container.encodeIfPresent(pendingAt, forKey: .pendingAt)
        try container.encodeIfPresent(addedBy, forKey: .addedBy)
        try container.encodeIfPresent(assignee, forKey: .assignee)
        try container.encodeIfPresent(assignedToMe == true ? true : nil, forKey: .assignedToMe)
        try container.encodeIfPresent(dueAt, forKey: .dueAt)
        try container.encodeIfPresent(drawing, forKey: .drawing)
    }
}

extension WidgetListSnapshot {
    /// Realistic sample data used by widget previews and the placeholder timeline entry. It offers everything (`canAdd`,
    /// and `tick: "allowed"` on every row), as a personal list does.
    static var sampleData: WidgetListSnapshot {
        var list = WidgetListSnapshot(
            id: "preview", name: "Groceries", emoji: "🛒",
            accentColorHex: "#34C759", isPinned: true,
            items: [
                WidgetItemSnapshot(id: "1", name: "Milk",         emoji: "", quantity: 2,   unit: "L",    isChecked: false, category: "dairy"),
                WidgetItemSnapshot(id: "2", name: "Eggs",         emoji: "", quantity: 12,  unit: "each", isChecked: true,  category: "dairy"),
                WidgetItemSnapshot(id: "3", name: "Broccoli",     emoji: "", quantity: 1,   unit: "each", isChecked: false, category: "produce"),
                WidgetItemSnapshot(id: "4", name: "Cheddar",      emoji: "", quantity: 200, unit: "g",    isChecked: false, category: "dairy"),
                WidgetItemSnapshot(id: "5", name: "Sourdough",    emoji: "", quantity: 1,   unit: "each", isChecked: true,  category: "bakery"),
                WidgetItemSnapshot(id: "6", name: "Orange Juice", emoji: "", quantity: 1,   unit: "L",    isChecked: false, category: "beverages"),
                WidgetItemSnapshot(id: "7", name: "Pasta",        emoji: "", quantity: 500, unit: "g",    isChecked: false, category: "cannedPantry"),
                WidgetItemSnapshot(id: "8", name: "Tomatoes",     emoji: "", quantity: 4,   unit: "each", isChecked: false, category: "produce"),
            ]
        )
        list.canAdd = true; list.isAdmin = true; list.isShared = false; list.needsApproval = false; list.listType = "grocery"
        list.items = list.items.map { var item = $0; item.tick = "allowed"; item.drawing = WidgetItemSnapshot.sampleDrawings[item.name]; return item }
        return list
    }
}

nonisolated extension WidgetItemSnapshot {
    /// The samples' pictures, for a phone without a list yet and the widget picker: each its line in item-icons.txt, which
    /// widgets don't carry (`ItemIconTests` compares them).
    static let sampleDrawings = [
        "Milk": "M12 20 17 11H31L36 20V41c0 1.5-1 2.5-2.5 2.5h-19C13 43.5 12 42.5 12 41Z|M16 4.5H32V11H16ZM12 28.5c4-3 8 3 12 0s8 3 12 0V37H12Z|M12 20H36|",
        "Eggs": "M17.5 28V24.5C17.5 18 20 10.5 24 10.5S30.5 18 30.5 24.5V28ZM7 28V24.5C7 18.5 9.5 12 13.5 12S20 18.5 20 24.5V28ZM28 28V24.5C28 18.5 30.5 12 34.5 12S41 18.5 41 24.5V28Z|M4.5 27H43.5L40.5 40c-.3 1.2-1.2 2-2.5 2H10c-1.3 0-2.2-.8-2.5-2Z|M17.5 33V37M30.5 33V37|",
        "Broccoli": "M11 29C5 29.500 2 23 6 19C4 13 10 9 15 11C16 4 27 2 30.500 8C36 5 43 9 41.500 15C47 18 46 27 39 28C37 32 31 32 28.500 29C26 32 21 32 19 29C17 31.500 13 31.500 11 29Z|M18.500 33 21 34.500 24 33.500 27 34.500 30 33 29 43C29 44 28 44.500 27 44.500H21.500C20.500 44.500 19.500 44 19.500 43Z|M12 19C13 17 15 16 17 16.500M24 13C26 12 28 12.500 29 14M32 21C34 20 36 20.500 37 22M19 24C21 23 23 23.500 24 24.500|",
        "Cheddar": "M3 21l13-10h20L25 21zM3 21h22v20H3zM25 21l11-10v19L25 41zM40 23l5-3v18l-5 4z||M8 28h1M17 34h1M16 26h1|",
        "Sourdough": "M3 34C3 20 12 9 24 9S45 20 45 34C45 39 42 41 38 41H10C6 41 3 39 3 34Z|M11 30C14 18 26 12 37 17C28 19 20 24 11 30Z|M22 31C27 27 32 25 39 25M10 35H11M17 36H18|",
        "Orange Juice": "M11 16 16 9H32L37 16V41C37 42.500 36 43.500 34.500 43.500H13.500C12 43.500 11 42.500 11 41Z|M20 4H28V9H20ZM34 30.5a10 10 0 1 1 -20 0 10 10 0 1 1 20 0ZM31 30.5a7 7 0 1 0 -14 0 7 7 0 1 0 14 0Z|M11 16H37M24 25V36M19 28 29 33M29 28 19 33|",
        "Pasta": "M5 10 8.5 12.5 11 9.5 19 18C21 17 27 17 29 18L37 9.5 39.5 12.5 43 10V38L39.5 35.5 37 38.5 29 30C27 31 21 31 19 30L11 38.5 8.5 35.5 5 38Z||M11 17 17 22M11 31 17 26M37 17 31 22M37 31 31 26|",
        "Tomatoes": "M24 11C35 9 44 15 44 27S35 44 24 44 4 39 4 27 13 9 24 11Z|M24 8 27 12 35 9.500 31 14.500 36 19 28 17.500 24 22 20 17.500 12 19 17 14.500 13 9.500 21 12Z|M10 27C10 23.500 11.500 21 14 19.500|M24 10V3.500",
        "Take out bins": "M11 16H37L34.500 41C34.300 43 33 44 31 44H17C15 44 13.700 43 13.500 41Z|M8 9H40V15H8ZM18 4H30V9H18Z|M18 22 19 37M24 22V37M30 22 29 37|M31 44H40",
        "Empty dishwasher": "M3 4H33V27H3Z M3 27H33L36 37H2Z|M39 19Q40 25 46 26Q40 27 39 33Q38 27 32 26Q38 25 39 19Z|M7 9H29 M8 24V19 M14 24V17 M20 24V17 M26 24V19 M5 23H31 M5 37V44 M31 37V44 M36 14Q36 5 45 6 M41 3L45.5 6.5L41 10|",
        "Water plants": "M12 19H27V35H12Z M31 34H43L41 44H33Z|M37 31Q29 30 30 23Q37 23 37 31Q37 24 44 23Q45 30 37 31Z|M12 22Q3 22 4 28Q5 33 12 32M15 19Q15 10 22 11M27 27L37 16M34 13L40 19M42 21v1M44 17v1|",
        "Hoover stairs": "M14 14H26V33H14Z M9 33H31L34 42H6Z|M17 18H23V28H17Z|M20 14V7C20 3 26 2 29 5M31 42H45M38 33h1M42 36h1M37 38h1|",
        "Fold washing": "M16 4H20C21 9 27 9 28 4H32L43 11L39 18L35 16V26H13V16L9 18L5 11Z M7 30H41V36H7Z M5 38H43V44H5Z|||",
        "Feed the cat": "M9 34H39L43 43H5Z M12 22L14 6L20 11H28L34 6L36 22Q35 30 24 30Q13 30 12 22Z|M22 22H26L24 25Z|M19 18v1M29 18v1M4 20H12M4 25L12 23M44 20H36M44 25L36 23|",
        "Post parcel": "M27 14C27 3 45 3 45 14Z M29 14H43V40H29Z M26 40H45V45H26Z M3 24H22V42H3Z|M32 19H40V23H32Z|M12.5 24V42M3 32H22M5 13H18M14 8L19 13L14 18|",
        "Wipe the table": "M5 27L29 27L32 35L3 35Z|M11 26C11 21 16 20 19 20L23 14C25 11 29 12 28 15L27 18L32 14L45 4V16L32 24C29 27 20 27 11 26Z M38 27C39 32 40 33 45 34C40 35 39 36 38 41C37 36 36 35 31 34C36 33 37 32 38 27Z|M3 43H45M4 13H11M3 19H9|",
    ]
}

// MARK: - Snapshot v2 types (docs/widgets/DESIGN.md §4.3)

/// A group the account can read, and its lists (`clearlist.widgetGroups`). Built only from group roots in the local
/// store that are visible to the account, so a list-only member's device has none (W13).
nonisolated struct WidgetGroupSnapshot: Codable, Equatable {
    let id: String, name: String, emoji: String, accentColorHex: String
    /// The group's visible lists in Home order; ids present in `widgetData`.
    let listIDs: [String]
}

/// The Smart Inbox's count and nothing else (W26).
nonisolated struct WidgetInboxSnapshot: Codable, Equatable {
    let count: Int
    let enabled: Bool
}

/// A short failure line a widget shows until `until` (W18).
nonisolated struct WidgetNotice: Codable, Equatable {
    let kind: String
    let text: String
    let until: Date
}

/// An approval that couldn't reach the server yet (W18, W19).
nonisolated struct ReviewQueueItem: Codable, Equatable {
    let listID: String, itemIDs: [String]
    /// "confirm" or "reject".
    let action: String
    let requestedAt: Date
}

/// An item the Watch asked the phone to add (docs/widgets/DESIGN.md W32). One name per operation; the phone splits
/// `text` again, so a name that holds a separator can never turn into more than the Watch showed.
nonisolated struct WatchAddQueueItem: Codable, Equatable {
    let listID: String
    let text: String
    let requestedAt: Date
}

// MARK: - Toggle Queue Type

/// A widget-initiated toggle request consumed by the main app on next foreground.
nonisolated struct ToggleQueueItem: Codable {
    let listID:        String
    let itemID:        String
    let targetChecked: Bool
    let requestedAt:   Date
    var sourceID: String? = nil
    var sourceSequence: Int64? = nil
}

// MARK: - Spending Summary

/// Pre-computed spending data synced by the main app so Siri intents can respond without SwiftData.
nonisolated struct SpendingSummary: Codable {
    let thisMonthTotal:    Double
    let lastMonthTotal:    Double
    let thisWeekTotal:     Double
    let thisMonthTripCount: Int
    let currency:          String   // e.g. "GBP"
    let syncedAt:          Date
}

// MARK: - Create List Queue

/// A Siri intent / Shortcuts request to create a new list, consumed by the main app.
nonisolated struct CreateListQueueItem: Codable {
    let name: String
    let listTypeRaw: String
    let emoji: String?
    let itemNames: [String]
    let requestedAt: Date
}

// MARK: - AI Export Types

/// Full structured data blob synced by the main app for AI intents to read.
struct AIExportBlob: Codable {
    let lists: [AIExportList]?
    let spending: AIExportSpending?
    let nutrition: AIExportNutrition?
    let recentPurchases: [AIExportPurchase]?
    let itemPriceHistories: [String: [AIExportPricePoint]]?
    let exportedAt: Date
}

struct AIExportList: Codable, Equatable {
    let id: String
    let name: String
    let emoji: String
    let type: String
    let totalItems: Int
    let checkedItems: Int
    let items: [AIExportItem]
}

struct AIExportItem: Codable, Equatable {
    let name: String
    let emoji: String
    let quantity: Double
    let unit: String
    let isChecked: Bool
    let category: String
}

struct AIExportCategorySpend: Codable {
    let category: String
    let amount: Double
    let percentage: Double
}

struct AIExportStoreSpend: Codable {
    let store: String
    let totalSpend: Double
    let tripCount: Int
    let averageSpend: Double
}

struct AIExportSpending: Codable {
    let thisMonthTotal: Double
    let lastMonthTotal: Double
    let thisWeekTotal: Double
    let tripCount: Int
    let currency: String
    let categoryBreakdown: [AIExportCategorySpend]?
    let storeBreakdown: [AIExportStoreSpend]?
}

struct AIExportNutrition: Codable {
    let avgCaloriesPerShop: Double
    let totalProtein: Double
    let totalCarbs: Double
    let totalFat: Double
    let nutriScoreDistribution: [String: Int]
    let receiptCount: Int
}

struct AIExportPricePoint: Codable {
    let date: Date
    let price: Double
}

struct AIExportPurchase: Codable {
    let date: Date
    let store: String
    let total: Double
    let itemCount: Int
}

// MARK: - Transactional mutation inbox

nonisolated struct InboxEntry<Payload: Codable>: Codable, Identifiable {
    let id: UUID
    let accountScope: String
    let payload: Payload
}

nonisolated enum AppGroupInboxError: LocalizedError {
    case unavailable, accountChanged, readOnly, corrupt, unsupportedVersion
    var errorDescription: String? {
        switch self {
        case .unavailable: return "Open ClearList before adding changes from another app."
        case .accountChanged: return "Your ClearList account changed. Reopen this action and try again."
        case .readOnly: return "This list is read-only. Open ClearList to refresh your access."
        case .corrupt: return "ClearList could not read its pending changes. The saved inbox has been preserved."
        case .unsupportedVersion: return "Update ClearList to read these pending changes."
        }
    }
}

/// Every process opens the SAME lock file; the inbox is replaced atomically
/// while that independent lock remains held. Acknowledgments match immutable
/// IDs, never positions, so arrivals after a read cannot be erased by its ack.
/// Thread- and process-agnostic, hence nonisolated.
nonisolated struct AppGroupInbox {
    struct Operation: Codable {
        let id: UUID
        let accountScope: String
        let kind: String
        let payload: Data
        /// The sender chose the ID and may deliver it again (WatchConnectivity retries).
        var isRedeliverable: Bool? = nil
    }
    struct State: Codable {
        var version = 1
        var activeScope: String?
        var legacyMigrated = false
        var operations: [Operation] = []
        /// Acknowledged redeliverable IDs per scope, oldest first, capped at
        /// `completedIDLimit`: retries arrive long before 1000 later check-offs,
        /// and per-source toggle sequences still reject anything older.
        var completedIDs: [String: [UUID]] = [:]
        var toggleSourceID: String?
        var lastToggleSequence: Int64?
    }
    static let completedIDLimit = 1000
    /// Bounds on what any app-group process can queue, so a buggy or hostile
    /// sibling extension can't bloat the inbox the main app rewrites under lock.
    static let maxPayloadBytes = 64 * 1024
    static let maxQueuedOperations = 5_000
    let directory: URL
    private var inboxURL: URL { directory.appendingPathComponent("inbox.json") }

    /// Readers share the lock; writers hold it exclusively and skip the disk
    /// write when the transaction left the inbox unchanged.
    private func access<T>(write: Bool, _ action: (inout State) throws -> T) throws -> T {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
                                               attributes: [.posixPermissions: 0o700])
        let descriptor = open(directory.appendingPathComponent("inbox.lock").path, O_CREAT | O_RDWR, 0o600)
        guard descriptor >= 0 else { throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO) }
        defer { close(descriptor) }
        while flock(descriptor, write ? LOCK_EX : LOCK_SH) != 0 {
            if errno == EINTR { continue }
            throw POSIXError(POSIXErrorCode(rawValue: errno) ?? .EIO)
        }
        defer { flock(descriptor, LOCK_UN) }
        var state: State
        var stored: Data?
        if FileManager.default.fileExists(atPath: inboxURL.path) {
            let data = try Data(contentsOf: inboxURL)
            do { state = try JSONDecoder().decode(State.self, from: data) }
            catch { throw AppGroupInboxError.corrupt }
            guard state.version == 1 else { throw AppGroupInboxError.unsupportedVersion }
            stored = data
        } else { state = State() }
        let result = try action(&state)
        if write {
            let encoder = JSONEncoder()
            encoder.outputFormatting = .sortedKeys
            let data = try encoder.encode(state)
            guard data != stored else { return result }
            #if os(iOS) || os(watchOS)
            try data.write(to: inboxURL, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            #else
            try data.write(to: inboxURL, options: .atomic)
            #endif
        }
        return result
    }

    func activate(scope: String, legacy: () throws -> [Operation] = { [] }) throws {
        try access(write: true) { state in
            if !state.legacyMigrated {
                state.operations.append(contentsOf: try legacy())
                state.legacyMigrated = true
            }
            state.activeScope = scope
        }
    }

    func deactivate() throws { try access(write: true) { $0.activeScope = nil } }

    func quarantinedOperations() throws -> [Operation] {
        try access(write: false) { state in
            state.operations.filter { $0.accountScope == "legacy-unassigned" }
        }
    }

    func pendingOperations(scope: String) throws -> [Operation] {
        try access(write: false) { state in
            guard state.activeScope == scope else { throw AppGroupInboxError.accountChanged }
            return state.operations.filter { $0.accountScope == scope }
        }
    }

    func removeAccountData(scope: String) throws {
        try access(write: true) { state in
            state.operations.removeAll { $0.accountScope == scope }
            state.completedIDs.removeValue(forKey: scope)
            if state.activeScope == scope { state.activeScope = nil }
        }
    }

    func activeScope() throws -> String {
        try access(write: false) { state in
            guard let scope = state.activeScope else { throw AppGroupInboxError.unavailable }
            return scope
        }
    }

    /// Drops `kind` operations queued for any account but `scope` and returns how many.
    /// For the Watch's outbox only: once the phone has moved to another account, toggles
    /// for the old one can never be accepted. (The phone keeps other accounts' and
    /// quarantined operations for recovery, so it never calls this.)
    @discardableResult
    func discardOperations(kind: String, exceptScope scope: String) throws -> Int {
        try access(write: true) { state in
            let before = state.operations.count
            state.operations.removeAll { $0.kind == kind && $0.accountScope != scope }
            return before - state.operations.count
        }
    }

    /// Returns false when a sender-chosen `id` is already queued or was applied,
    /// so a redelivery (for example over WatchConnectivity) is never repeated.
    @discardableResult
    func enqueue<T: Codable>(_ payload: T, kind: String, scope: String, id: UUID? = nil) throws -> Bool {
        let data = try JSONEncoder().encode(payload)
        guard data.count <= Self.maxPayloadBytes else { throw AppGroupInboxError.corrupt }
        return try access(write: true) { state in
            guard state.activeScope == scope else { throw AppGroupInboxError.accountChanged }
            guard state.operations.count < Self.maxQueuedOperations else { throw AppGroupInboxError.unavailable }
            if let id, state.completedIDs[scope]?.contains(id) == true || state.operations.contains(where: { $0.id == id }) {
                return false
            }
            state.operations.append(Operation(id: id ?? UUID(), accountScope: scope, kind: kind, payload: data,
                                              isRedeliverable: id == nil ? nil : true))
            return true
        }
    }

    /// Allocate sequence and payload in one locked durable transaction. Clock
    /// changes and switching between WatchConnectivity delivery modes cannot
    /// reverse one Watch's intent. Existing queued legacy toggles go first.
    func enqueueOrderedToggle(_ toggle: ToggleQueueItem, kind: String, scope: String) throws {
        try access(write: true) { state in
            guard state.activeScope == scope else { throw AppGroupInboxError.accountChanged }
            guard state.operations.count < Self.maxQueuedOperations else { throw AppGroupInboxError.unavailable }
            try orderPendingToggles(&state, kind: kind, scope: scope)
            let ordered = try assignOrder(toggle, state: &state)
            state.operations.append(Operation(id: UUID(), accountScope: scope, kind: kind,
                                              payload: try JSONEncoder().encode(ordered)))
        }
    }

    func orderedToggles(kind: String, scope: String) throws -> [InboxEntry<ToggleQueueItem>] {
        try access(write: true) { state in
            guard state.activeScope == scope else { throw AppGroupInboxError.accountChanged }
            try orderPendingToggles(&state, kind: kind, scope: scope)
            return try state.operations.filter { $0.kind == kind && $0.accountScope == scope }.map {
                InboxEntry(id: $0.id, accountScope: $0.accountScope,
                           payload: try JSONDecoder().decode(ToggleQueueItem.self, from: $0.payload))
            }
        }
    }

    private func orderPendingToggles(_ state: inout State, kind: String, scope: String) throws {
        for index in state.operations.indices {
            let operation = state.operations[index]
            guard operation.kind == kind, operation.accountScope == scope else { continue }
            let toggle = try JSONDecoder().decode(ToggleQueueItem.self, from: operation.payload)
            guard toggle.sourceID == nil || toggle.sourceSequence == nil else { continue }
            let ordered = try assignOrder(toggle, state: &state)
            state.operations[index] = Operation(id: operation.id, accountScope: scope, kind: kind,
                                                 payload: try JSONEncoder().encode(ordered))
        }
    }

    private func assignOrder(_ toggle: ToggleQueueItem, state: inout State) throws -> ToggleQueueItem {
        let previous = state.lastToggleSequence ?? 0
        guard previous < Int64.max else { throw AppGroupInboxError.corrupt }
        if state.toggleSourceID == nil { state.toggleSourceID = UUID().uuidString }
        state.lastToggleSequence = previous + 1
        var ordered = toggle
        ordered.sourceID = state.toggleSourceID
        ordered.sourceSequence = state.lastToggleSequence
        return ordered
    }

    func read<T: Codable>(_ type: T.Type, kind: String, scope: String) throws -> [InboxEntry<T>] {
        try access(write: false) { state in
            guard state.activeScope == scope else { throw AppGroupInboxError.accountChanged }
            return try state.operations.filter { $0.kind == kind && $0.accountScope == scope }.map {
                InboxEntry(id: $0.id, accountScope: $0.accountScope,
                           payload: try JSONDecoder().decode(T.self, from: $0.payload))
            }
        }
    }

    func acknowledge(ids: Set<UUID>, kind: String, scope: String) throws {
        try access(write: true) { state in
            guard state.activeScope == scope else { throw AppGroupInboxError.accountChanged }
            let isAcknowledged = { (operation: Operation) in
                operation.kind == kind && operation.accountScope == scope && ids.contains(operation.id)
            }
            let redeliverable = state.operations.filter { isAcknowledged($0) && $0.isRedeliverable == true }.map(\.id)
            state.operations.removeAll(where: isAcknowledged)
            if !redeliverable.isEmpty { state.completedIDs[scope, default: []].append(contentsOf: redeliverable) }
            state.completedIDs = state.completedIDs.mapValues { Array($0.suffix(Self.completedIDLimit)) }
        }
    }
}

// MARK: - App Group Service

/// Reads and writes the shared UserDefaults suite.
/// Both the main app and the Share Extension use this to exchange data.
nonisolated enum AppGroupService {

    private static let listsKey          = "clearlist.sharedLists"
    private static let queueKey          = "clearlist.importQueue"
    private static let widgetDataKey     = "clearlist.widgetData"
    private static let toggleQueueKey    = "clearlist.toggleQueue"
    private static let travelQueueKey    = "clearlist.travelImportQueue"
    private static let bookingQueueKey   = "clearlist.bookingImportQueue"
    private static let spendingKey       = "clearlist.spendingSummary"
    private static let groceryListIDKey  = "clearlist.groceryListID"
    private static let createListQueueKey = "clearlist.createListQueue"
    private static let aiExportKey       = "clearlist.aiExport"
    private static let tripNowNextKey    = "clearlist.tripNowNext"
    /// The chosen app style's raw value. A device setting, so it is not scoped to an account and account
    /// removal leaves it alone (docs/widgets/DESIGN.md W2).
    private static let widgetStyleKey    = "clearlist.widgetStyle"
    private static let cookingGlanceKey  = "clearlist.cookingGlance"
    private static let widgetGroupsKey   = "clearlist.widgetGroups"
    private static let widgetInboxKey    = "clearlist.widgetInbox"
    private static let widgetNoticesKey  = "clearlist.widgetNotices"
    private static let reviewQueueKey    = "clearlist.reviewQueue"
    /// The Watch's own outbox kinds (docs/widgets/DESIGN.md W32). Used on the Watch only; the phone queues what it
    /// accepts in `importQueue` and `reviewQueue`.
    private static let watchAddQueueKey    = "clearlist.watchAddQueue"
    private static let watchReviewQueueKey = "clearlist.watchReviewQueue"
    /// The scoped keys `removeAccountData` and `deactivateAccountScope` clear. `widgetStyle` is a device setting and
    /// stays (W2).
    private static let scopedSnapshotKeys = [listsKey, widgetDataKey, spendingKey, groceryListIDKey, aiExportKey,
                                             tripNowNextKey, widgetGroupsKey, widgetInboxKey, widgetNoticesKey,
                                             cookingGlanceKey]

    // MARK: List sync (main app → shared store)

    /// Called by the main app whenever its list of ClearLists changes.
    static func syncLists(_ summaries: [ListSummary], accountScope: String? = nil) {
        writeSnapshot(summaries, key: listsKey, accountScope: accountScope ?? summaries.first?.accountScope)
    }

    static func readLists() -> [ListSummary] {
        readSnapshot([ListSummary].self, key: listsKey) ?? []
    }

    // MARK: Import queue (Share Extension / AppIntent → main app)

    /// `operationID` is the sender's own ID when it may redeliver (the Watch's `add`); returns false for a repeat.
    @discardableResult
    static func enqueue(_ item: ImportQueueItem, accountScope: String, operationID: UUID? = nil) throws -> Bool {
        try inbox.enqueue(item, kind: queueKey, scope: accountScope, id: operationID)
    }

    static func readQueue(accountScope: String) throws -> [InboxEntry<ImportQueueItem>] {
        try inbox.read(ImportQueueItem.self, kind: queueKey, scope: accountScope)
    }

    // MARK: Widget data (main app → widget extension)

    /// Writes full list+item snapshots so the widget can render without SwiftData.
    /// Returns whether the stored snapshot changed (callers reload widgets only then).
    @discardableResult
    static func writeWidgetData(_ snapshots: [WidgetListSnapshot], accountScope: String? = nil) -> Bool {
        writeSnapshot(snapshots, key: widgetDataKey, accountScope: accountScope ?? snapshots.first?.accountScope)
    }

    static func readWidgetData() -> [WidgetListSnapshot] {
        readSnapshot([WidgetListSnapshot].self, key: widgetDataKey) ?? []
    }

    // MARK: Toggle queue (widget extension → main app)

    /// `operationID` is the sender's own ID when it may redeliver; returns false for a repeat.
    @discardableResult
    static func enqueueToggle(_ item: ToggleQueueItem, accountScope: String, operationID: UUID? = nil) throws -> Bool {
        try inbox.enqueue(item, kind: toggleQueueKey, scope: accountScope, id: operationID)
    }

    static func readToggleQueue(accountScope: String) throws -> [InboxEntry<ToggleQueueItem>] {
        try inbox.read(ToggleQueueItem.self, kind: toggleQueueKey, scope: accountScope)
    }

    static func enqueueOrderedToggle(_ item: ToggleQueueItem, accountScope: String) throws {
        try inbox.enqueueOrderedToggle(item, kind: toggleQueueKey, scope: accountScope)
    }

    static func readOrderedToggleQueue(accountScope: String) throws -> [InboxEntry<ToggleQueueItem>] {
        try inbox.orderedToggles(kind: toggleQueueKey, scope: accountScope)
    }

    /// Watch only: forgets queued toggles for every account but `scope` (see
    /// `AppGroupInbox.discardOperations`). Returns how many were dropped.
    @discardableResult
    static func discardToggles(exceptScope scope: String) throws -> Int {
        try inbox.discardOperations(kind: toggleQueueKey, exceptScope: scope)
    }

    static func enqueueTravelImport(_ item: TravelImportItem, accountScope: String) throws {
        try inbox.enqueue(item, kind: travelQueueKey, scope: accountScope)
    }

    static func readTravelQueue(accountScope: String) throws -> [InboxEntry<TravelImportItem>] {
        try inbox.read(TravelImportItem.self, kind: travelQueueKey, scope: accountScope)
    }

    // MARK: Booking import queue (Share Extension → main app, M9b §1.12)

    /// Queues a shared booking (bounded by `BookingInbox.bounded`).
    static func enqueueBookingImport(_ item: BookingImportItem, accountScope: String) throws {
        try inbox.enqueue(BookingInbox.bounded(item), kind: bookingQueueKey, scope: accountScope)
    }

    /// The queued bookings, oldest first.
    static func readBookingQueue(accountScope: String) throws -> [InboxEntry<BookingImportItem>] {
        try inbox.read(BookingImportItem.self, kind: bookingQueueKey, scope: accountScope)
    }

    static func clearBookingQueue(processedIDs: Set<UUID>, accountScope: String) throws {
        try inbox.acknowledge(ids: processedIDs, kind: bookingQueueKey, scope: accountScope)
    }

    /// Where shared PDFs wait (`<uuid>.pdf`); nil without the app group container. The folder is created on demand.
    static var bookingInboxDirectory: URL? {
        guard let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: AppGroup.identifier)
        else { return nil }
        let directory = container.appendingPathComponent("BookingInbox", isDirectory: true)
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
                                                 attributes: [.posixPermissions: 0o700])
        return directory
    }

    /// Deletes queued PDFs older than 7 days (the app calls it at launch).
    @discardableResult
    static func sweepBookingFiles(olderThan age: TimeInterval = BookingInbox.sweepAge) -> Int {
        guard let directory = bookingInboxDirectory else { return 0 }
        return BookingInbox.sweep(directory: directory, olderThan: age)
    }

    // MARK: Spending summary (main app → Siri intents)

    static func writeSpendingSummary(_ summary: SpendingSummary, accountScope: String? = nil) {
        writeSnapshot(summary, key: spendingKey, accountScope: accountScope)
    }

    static func readSpendingSummary() -> SpendingSummary? {
        readSnapshot(SpendingSummary.self, key: spendingKey)
    }

    // MARK: Grocery list ID (main app → Siri intents / Watch)

    @discardableResult
    static func writeGroceryListID(_ id: String, accountScope: String? = nil) -> Bool {
        writeSnapshot(id, key: groceryListIDKey, accountScope: accountScope)
    }

    static func readGroceryListID() -> String? {
        readSnapshot(String.self, key: groceryListIDKey)
    }

    // MARK: Create list queue (AppIntent → main app)

    static func enqueueCreateList(_ item: CreateListQueueItem, accountScope: String) throws {
        try inbox.enqueue(item, kind: createListQueueKey, scope: accountScope)
    }

    static func readCreateListQueue(accountScope: String) throws -> [InboxEntry<CreateListQueueItem>] {
        try inbox.read(CreateListQueueItem.self, kind: createListQueueKey, scope: accountScope)
    }

    // MARK: AI export (main app → Siri intents)

    static func writeAIExport(_ data: Data, accountScope: String? = nil) {
        writeSnapshot(data, key: aiExportKey, accountScope: accountScope)
    }

    static func readAIExport() -> Data? {
        readSnapshot(Data.self, key: aiExportKey)
    }

    // MARK: Now and next (main app → widget)

    /// The next plans of the account's trips, pre-formatted. Returns whether anything changed (the caller then
    /// reloads the widget's timelines).
    @discardableResult
    static func writeNowNext(_ entries: [NowNextEntry], accountScope: String? = nil) -> Bool {
        writeSnapshot(entries, key: tripNowNextKey, accountScope: accountScope)
    }

    static func readNowNext() -> [NowNextEntry] {
        readSnapshot([NowNextEntry].self, key: tripNowNextKey) ?? []
    }

    // MARK: Cooking glance (main app → Watch)

    /// nil removes it. Returns whether it changed.
    @discardableResult
    static func writeCookingGlance(_ glance: CookingGlance?, accountScope: String? = nil) -> Bool {
        guard let glance else {
            guard let defaults = sharedDefaults, defaults.data(forKey: cookingGlanceKey) != nil else { return false }
            defaults.removeObject(forKey: cookingGlanceKey)
            return true
        }
        return writeSnapshot(glance, key: cookingGlanceKey, accountScope: accountScope)
    }

    static func readCookingGlance() -> CookingGlance? {
        readSnapshot(CookingGlance.self, key: cookingGlanceKey)
    }

    // MARK: Widget style mirror (main app → widgets, Live Activities, Watch)

    /// Stores the app style's raw value for the extensions. Returns whether it changed. Raw strings, since the
    /// share and Safari extensions compile this file without the style tokens; `WidgetStyleResolver` reads it.
    @discardableResult
    static func writeWidgetStyle(_ raw: String) -> Bool {
        guard let defaults = sharedDefaults, defaults.string(forKey: widgetStyleKey) != raw else { return false }
        defaults.set(raw, forKey: widgetStyleKey)
        return true
    }

    static func readWidgetStyleRaw() -> String? {
        sharedDefaults?.string(forKey: widgetStyleKey)
    }

    // MARK: Groups, inbox count and notices (docs/widgets/DESIGN.md §4.1)

    @discardableResult
    static func writeWidgetGroups(_ groups: [WidgetGroupSnapshot], accountScope: String? = nil) -> Bool {
        writeSnapshot(groups, key: widgetGroupsKey, accountScope: accountScope)
    }

    static func readWidgetGroups() -> [WidgetGroupSnapshot] {
        readSnapshot([WidgetGroupSnapshot].self, key: widgetGroupsKey) ?? []
    }

    @discardableResult
    static func writeWidgetInbox(_ snapshot: WidgetInboxSnapshot, accountScope: String? = nil) -> Bool {
        writeSnapshot(snapshot, key: widgetInboxKey, accountScope: accountScope)
    }

    static func readWidgetInbox() -> WidgetInboxSnapshot? {
        readSnapshot(WidgetInboxSnapshot.self, key: widgetInboxKey)
    }

    /// At most 5, the oldest dropped.
    @discardableResult
    static func writeWidgetNotices(_ notices: [WidgetNotice], accountScope: String? = nil) -> Bool {
        writeSnapshot(Array(notices.suffix(5)), key: widgetNoticesKey, accountScope: accountScope)
    }

    static func readWidgetNotices() -> [WidgetNotice] {
        readSnapshot([WidgetNotice].self, key: widgetNoticesKey) ?? []
    }

    // MARK: Review queue (CompanionReview, docs/widgets/DESIGN.md W19)

    @discardableResult
    static func enqueueReview(_ item: ReviewQueueItem, accountScope: String, operationID: UUID? = nil) throws -> Bool {
        try inbox.enqueue(item, kind: reviewQueueKey, scope: accountScope, id: operationID)
    }

    static func readReviewQueue(accountScope: String) throws -> [InboxEntry<ReviewQueueItem>] {
        try inbox.read(ReviewQueueItem.self, kind: reviewQueueKey, scope: accountScope)
    }

    static func clearReviewQueue(processedIDs: Set<UUID>, accountScope: String) throws {
        try inbox.acknowledge(ids: processedIDs, kind: reviewQueueKey, scope: accountScope)
    }

    // MARK: Watch outbox: adds and reviews (docs/widgets/DESIGN.md W32)

    @discardableResult
    static func enqueueWatchAdd(_ item: WatchAddQueueItem, accountScope: String, operationID: UUID = UUID()) throws -> Bool {
        try inbox.enqueue(item, kind: watchAddQueueKey, scope: accountScope, id: operationID)
    }

    static func readWatchAddQueue(accountScope: String) throws -> [InboxEntry<WatchAddQueueItem>] {
        try inbox.read(WatchAddQueueItem.self, kind: watchAddQueueKey, scope: accountScope)
    }

    static func clearWatchAddQueue(processedIDs: Set<UUID>, accountScope: String) throws {
        try inbox.acknowledge(ids: processedIDs, kind: watchAddQueueKey, scope: accountScope)
    }

    @discardableResult
    static func enqueueWatchReview(_ item: ReviewQueueItem, accountScope: String, operationID: UUID = UUID()) throws -> Bool {
        try inbox.enqueue(item, kind: watchReviewQueueKey, scope: accountScope, id: operationID)
    }

    static func readWatchReviewQueue(accountScope: String) throws -> [InboxEntry<ReviewQueueItem>] {
        try inbox.read(ReviewQueueItem.self, kind: watchReviewQueueKey, scope: accountScope)
    }

    static func clearWatchReviewQueue(processedIDs: Set<UUID>, accountScope: String) throws {
        try inbox.acknowledge(ids: processedIDs, kind: watchReviewQueueKey, scope: accountScope)
    }

    /// Watch only: forgets the add and review outbox kinds for every account but `scope`, as `discardToggles` does.
    @discardableResult
    static func discardWatchOutbox(exceptScope scope: String) throws -> Int {
        try inbox.discardOperations(kind: watchAddQueueKey, exceptScope: scope)
            + inbox.discardOperations(kind: watchReviewQueueKey, exceptScope: scope)
    }

    // MARK: Queue draining (main app)

    static func clearQueue(processedIDs: Set<UUID>, accountScope: String) throws {
        try inbox.acknowledge(ids: processedIDs, kind: queueKey, scope: accountScope)
    }
    static func clearToggleQueue(processedIDs: Set<UUID>, accountScope: String) throws {
        try inbox.acknowledge(ids: processedIDs, kind: toggleQueueKey, scope: accountScope)
    }
    static func clearTravelQueue(processedIDs: Set<UUID>, accountScope: String) throws {
        try inbox.acknowledge(ids: processedIDs, kind: travelQueueKey, scope: accountScope)
    }
    static func clearCreateListQueue(processedIDs: Set<UUID>, accountScope: String) throws {
        try inbox.acknowledge(ids: processedIDs, kind: createListQueueKey, scope: accountScope)
    }

    static func activeAccountScope() throws -> String { try inbox.activeScope() }

    /// Only the main app activates a scope after its matching store is mounted.
    /// The owner of pre-upgrade operations must be captured BEFORE auth changes.
    static func activateAccountScope(_ scope: String, legacyOwnerScope: String? = nil) throws {
        // Read before the inbox transaction: its migration closure runs outside the main actor's view.
        let defaults = sharedDefaults
        try inbox.activate(scope: scope) {
            let owner = legacyOwnerScope ?? "legacy-unassigned"
            var operations: [AppGroupInbox.Operation] = []
            func migrate<T: Codable>(_ key: String, _ type: T.Type) throws {
                guard let data = defaults?.data(forKey: key) else { return }
                // An unreadable pre-upgrade queue can never be applied; throwing here
                // would fail account activation (and every companion) on each launch.
                guard let values = try? JSONDecoder().decode([T].self, from: data) else { return }
                for value in values {
                    operations.append(.init(id: UUID(), accountScope: owner, kind: key,
                                            payload: try JSONEncoder().encode(value)))
                }
            }
            try migrate(queueKey, ImportQueueItem.self)
            try migrate(toggleQueueKey, ToggleQueueItem.self)
            try migrate(travelQueueKey, TravelImportItem.self)
            try migrate(createListQueueKey, CreateListQueueItem.self)
            return operations
        }
        // The committed migration flag makes a crash before cleanup harmless.
        for key in [queueKey, toggleQueueKey, travelQueueKey, createListQueueKey] {
            sharedDefaults?.removeObject(forKey: key)
        }
    }

    static func quarantinedOperationCount() throws -> Int { try inbox.quarantinedOperations().count }

    /// Explicit Settings export preserves the original target IDs and every
    /// payload without guessing an account or silently replaying old toggles.
    static func exportQuarantinedOperationsData() throws -> Data {
        try exportOperations(try inbox.quarantinedOperations())
    }

    static func pendingOperationCount(accountScope: String) throws -> Int {
        try inbox.pendingOperations(scope: accountScope).count
    }

    static func pendingOperationIDs(accountScope: String) throws -> Set<UUID> {
        Set(try inbox.pendingOperations(scope: accountScope).map(\.id))
    }

    static func exportPendingOperationsData(accountScope: String) throws -> Data {
        try exportOperations(try inbox.pendingOperations(scope: accountScope))
    }

    private static func exportOperations(_ pending: [AppGroupInbox.Operation]) throws -> Data {
        let operations = try pending.map { operation -> [String: Any] in
            ["id": operation.id.uuidString, "accountScope": operation.accountScope,
             "kind": operation.kind,
             "payload": try JSONSerialization.jsonObject(with: operation.payload)]
        }
        return try JSONSerialization.data(withJSONObject: ["format": "clearlist-pending-recovery-v1", "operations": operations],
                                          options: [.prettyPrinted, .sortedKeys])
    }

    static func removeAccountData(scope: String) throws {
        let wasActive = (try? activeAccountScope()) == scope
        try inbox.removeAccountData(scope: scope)
        if wasActive {
            for key in scopedSnapshotKeys { sharedDefaults?.removeObject(forKey: key) }
        }
    }

    static func deactivateAccountScope() throws {
        try inbox.deactivate()
        for key in scopedSnapshotKeys { sharedDefaults?.removeObject(forKey: key) }
    }

    /// Tests point the queues at a folder of their own; nil (always, in the app) means the App Group container.
    nonisolated(unsafe) static var inboxDirectoryForTesting: URL?

    private static var inbox: AppGroupInbox {
        get throws {
            if let directory = inboxDirectoryForTesting { return AppGroupInbox(directory: directory) }
            guard let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: AppGroup.identifier)
            else { throw AppGroupInboxError.unavailable }
            return AppGroupInbox(directory: container.appendingPathComponent("MutationInbox", isDirectory: true))
        }
    }

    private struct Snapshot<Value: Codable>: Codable {
        let accountScope: String
        let value: Value
    }

    /// Sorted keys keep equal snapshots byte-identical, so an unchanged one is not rewritten.
    @discardableResult
    private static func writeSnapshot<T: Codable>(_ value: T, key: String, accountScope: String?) -> Bool {
        let encoder = JSONEncoder()
        encoder.outputFormatting = .sortedKeys
        guard let active = try? activeAccountScope(), accountScope == nil || accountScope == active,
              let defaults = sharedDefaults,
              let data = try? encoder.encode(Snapshot(accountScope: accountScope ?? active, value: value)) else { return false }
        return replace(key, with: data, in: defaults)
    }

    /// Stores `data` unless those exact bytes are already stored; returns whether it wrote.
    static func replace(_ key: String, with data: Data, in defaults: UserDefaults) -> Bool {
        guard defaults.data(forKey: key) != data else { return false }
        defaults.set(data, forKey: key)
        return true
    }

    private static func readSnapshot<T: Codable>(_ type: T.Type, key: String) -> T? {
        guard let active = try? activeAccountScope(), let data = sharedDefaults?.data(forKey: key),
              let snapshot = try? JSONDecoder().decode(Snapshot<T>.self, from: data),
              snapshot.accountScope == active else { return nil }
        return snapshot.value
    }

    // MARK: Private

    private static var sharedDefaults: UserDefaults? {
        AppGroup.defaults
    }
}
