//
//  ServicesSharedListItemMerge.swift
//  Clearlist
//
//  The replicated fields of a shared ListItem, and the three-way merge used
//  when a collaborator's change arrives while local edits are still unsent.
//

import Foundation

/// What the server's columns accept: CHECK constraints on text and
/// numeric(10,2) money. Values are brought into range at the sync boundary,
/// so local == server and a push can never be rejected (and retried) forever.
// Pure value/string utilities with no actor state: callable from any context
// (incl. the nonisolated Codable/value members below), not main-actor-bound.
nonisolated enum ServerBounds {
    static let nameLength = 1000
    static let notesLength = 10_000
    static let displayNameLength = 200
    static let maxAmount = 99_999_999.99
    /// `list_items.link`'s CHECK (20261107120000): at most 2048 characters.
    static let linkLength = 2048
    /// `grocery_lists.purpose`'s CHECK (20270101100000): 1-280 characters.
    static let purposeLength = 280

    /// A link the server's CHECK accepts, unchanged, else nil: it starts with
    /// "https://", has at most `linkLength` Unicode scalars (Postgres
    /// `char_length`), and no whitespace, control, zero-width character (set S,
    /// `LinkURL.isRefused`) or backslash. A link is dropped, never cut: a cut
    /// URL is a different, broken page.
    static func link(_ value: String?) -> String? {
        guard let value, value.unicodeScalars.starts(with: "https://".unicodeScalars) else { return nil }
        var count = 0
        for scalar in value.unicodeScalars {
            count += 1
            guard count <= linkLength, scalar != "\\", !LinkURL.isRefused(scalar) else { return nil }
        }
        return value
    }

    /// `list_items.meal` and `meal_shopping` (20261226100000): the text unchanged, whether or not this version can read
    /// it, or nil when it is empty or longer than the server's CHECK. Never cut: part of a JSON value is no value.
    static func stored(_ value: String?, limit: Int) -> String? {
        guard let value, (1...limit).contains(value.unicodeScalars.count) else { return nil }
        return value
    }

    /// `list_items.cancel_by` (20261228100000): the text unchanged when it has the shape the server's CHECK asks for, a
    /// zone this device doesn't know included; else nil.
    static func cancelBy(_ value: String?) -> String? {
        let shape = "^[0-9]{4}-[0-9]{2}-[0-9]{2}( [0-9]{2}:[0-9]{2})? [A-Za-z0-9_+/-]{1,64}( assumed)?\\z"
        return value?.range(of: shape, options: .regularExpression) == nil ? nil : value
    }

    // MARK: Link price (20261107200100, M9e §2.2)

    /// `list_items.link_price_key`'s CHECK: exactly 16 lowercase hex digits (`LinkPriceBaseline.key`).
    static let linkPriceKeyLength = 16

    /// The link price group the server's CHECKs accept, or nil: all four or none, never part of one. `minor` in
    /// 1…`LinkPreview.maxAmountMinor`; `currency` exactly three ASCII capitals (not uppercased: it only ever comes
    /// from a validated preview or the server); `at` a real instant within `epochSeconds`' range, kept in whole
    /// seconds (a non-finite date, or one before 1970 or after 9999, is nil rather than clamped); `key` exactly
    /// `linkPriceKeyLength` of `0-9a-f`.
    static func linkPrice(minor: Int64?, currency: String?, at: Date?, key: String?) -> LinkPriceBaseline? {
        guard let minor, let currency, let at, let key,
              (1...LinkPreview.maxAmountMinor).contains(minor),
              currency.unicodeScalars.count == 3, currency.unicodeScalars.allSatisfy({ ("A"..."Z").contains($0) }),
              let seconds = epochSeconds(at), Double(seconds) == at.timeIntervalSince1970.rounded(.down),
              key.unicodeScalars.count == linkPriceKeyLength,
              key.unicodeScalars.allSatisfy({ ("0"..."9").contains($0) || ("a"..."f").contains($0) }) else { return nil }
        return LinkPriceBaseline(amountMinor: minor, currency: currency, at: date(epochSeconds: seconds), key: key)
    }

    /// Finite and within 0…100 000; a non-finite quantity becomes 1.
    static func quantity(_ value: Double) -> Double {
        value.isFinite ? min(max(value, 0), 100_000) : 1
    }

    /// Prices and budgets: finite and within 0…maxAmount; non-finite becomes nil.
    static func amount(_ value: Double?) -> Double? {
        guard let value, value.isFinite else { return nil }
        return min(max(value, 0), maxAmount)
    }

    /// Latest instant stored as whole seconds: 9999-12-31T23:59:59Z, the last
    /// date an ISO 8601 four-digit year (and so the server's timestamp parser)
    /// accepts without ambiguity.
    static let latestEpochSecond: Int = 253_402_300_799

    /// Whole seconds since 1970 for a stored timestamp, or nil when the date is
    /// not a real instant. `Int(Double)` traps on NaN, infinity and values
    /// beyond Int's range, and a companion device or an older build can hand
    /// over any Date (e.g. `.distantFuture` or one decoded from a huge number),
    /// so clamp first: before 1970 becomes 0, after year 9999 the last second.
    static func epochSeconds(_ date: Date) -> Int? {
        let seconds = date.timeIntervalSince1970
        guard seconds.isFinite else { return nil }
        let clamped = min(max(seconds.rounded(.down), 0), Double(latestEpochSecond))
        return Int(exactly: clamped)
    }

    /// The Date for stored whole seconds, brought into the same range.
    static func date(epochSeconds: Int) -> Date {
        Date(timeIntervalSince1970: TimeInterval(min(max(epochSeconds, 0), latestEpochSecond)))
    }

    /// Postgres `char_length` counts Unicode scalars; cut at a Character
    /// boundary so an emoji or accented letter is never split.
    static func text(_ value: String, limit: Int) -> String {
        guard value.unicodeScalars.count > limit else { return value }
        var scalars = 0
        var end = value.startIndex
        for character in value {
            scalars += character.unicodeScalars.count
            guard scalars <= limit else { break }
            end = value.index(after: end)
        }
        return String(value[..<end])
    }

    // MARK: Bills (20261107160000, M7 §1.7; personal bills too, so a bill behaves the same anywhere)

    /// `bills.merchant`'s CHECK: 1-200 characters.
    static let billMerchantLength = 200
    /// `bill_lines.name`: 1-200 characters.
    static let billLineNameLength = 200
    /// A guest's name (`bill_participants.name`) and a settlement's guest names: 1-60 characters.
    static let billGuestNameLength = 60
    /// Each amount, and a bill's lines together: at most 1,000,000,000 minor units (`BillMath.maxMinor`).
    static let billMaxMinor: Int64 = 1_000_000_000
    /// `bill_lines.quantity`: 1-999 (`BillMath.maxQuantity`).
    static let billMaxQuantity: Int64 = 999
    /// The editor's limits, as `bill_lines_guard` and `bill_participants_guard` enforce them.
    static let billMaxLines = 300
    static let billMaxPeople = 50

    /// A bill's text (merchant, line name, guest name): trimmed, cut to `limit` scalars at a character
    /// boundary (`text`) and trimmed again; nil when nothing is left.
    static func billText(_ value: String?, limit: Int) -> String? {
        guard let value else { return nil }
        let cut = trimmed(text(trimmed(value), limit: limit))
        return cut.isEmpty ? nil : cut
    }

    /// An amount clamped to 0…`billMaxMinor`.
    static func billAmount(_ minor: Int64) -> Int64 { min(max(minor, 0), billMaxMinor) }

    /// A quantity clamped to 1…`billMaxQuantity`.
    static func billQuantity(_ quantity: Int64) -> Int64 { min(max(quantity, 1), billMaxQuantity) }

    // MARK: Balances (20261107170000, M8 §9.1)

    /// `clearlist_profiles.pay_<provider>`: the longest handle any provider's CHECK accepts (Monzo's 40).
    static let paymentHandleLength = 40
    /// A quick expense's shares per person (the editor's stepper).
    static let expenseMaxShares: Int64 = 99
    /// A recurring template's weight per share (`bill_recurrences_guard`).
    static let recurrenceMaxWeight: Int64 = 1000
    /// Live templates per list's tree (`bill_recurrences_guard`: "A list can have at most 20 recurring bills").
    static let recurrenceMaxPerList = 20
    /// Rows of one payment (a converted settle-up, or chunks of 10⁹): `bill_settlements_guard`'s group limit.
    static let settlementMaxRows = 20

    // MARK: Places and date ranges (20261107140000, 20261107140100)

    /// `grocery_lists.place_address`'s CHECK: 1-500 characters.
    static let addressLength = 500
    /// `place_maps_id`: 1-200 printable ASCII characters.
    static let mapsIDLength = 200
    /// `place_tz`: at most 64 characters.
    static let timeZoneIDLength = 64
    /// The longest event (`grocery_lists_event_consistency`, 20261107140100): an end
    /// more than 366 days after the start is dropped.
    static let maxEventSpanSeconds = 366 * 86_400

    /// A coordinate to 6 decimal places (about 11 cm), half away from zero, -0
    /// becoming 0. The same IEEE operations as Android's `ServerBounds.coordinate`,
    /// so both agree bit for bit.
    static func coordinate(_ v: Double) -> Double {
        let r = (v.sign == .minus ? -1.0 : 1.0) * (abs(v) * 1_000_000 + 0.5).rounded(.down) / 1_000_000
        return r == 0 ? 0 : r
    }

    /// The place the server's CHECKs accept, field by field (design §1.1), or nil:
    /// - the name trimmed, cut to `displayNameLength` and trimmed again (so the rule
    ///   is idempotent); empty means no place;
    /// - the address's lines (split at `\n`/`\r`) trimmed, empty ones dropped,
    ///   joined with ", ", cut to `addressLength` and trimmed; empty means none;
    /// - each coordinate finite and in range (else no place), then `coordinate`;
    /// - the Maps ID and the zone kept only when valid: **dropped**, never cut.
    /// `place(place(p)) == place(p)`.
    static func place(_ p: Place?) -> Place? {
        guard let p else { return nil }
        let name = trimmed(text(trimmed(p.name), limit: displayNameLength))
        guard !name.isEmpty,
              p.latitude.isFinite, (-90.0...90.0).contains(p.latitude),
              p.longitude.isFinite, (-180.0...180.0).contains(p.longitude) else { return nil }
        return Place(name: name, address: address(p.address),
                     latitude: coordinate(p.latitude), longitude: coordinate(p.longitude),
                     appleMapsID: mapsID(p.appleMapsID), timeZoneID: timeZoneID(p.timeZoneID))
    }

    /// The address on one line (see `place`), or nil when nothing is left.
    static func address(_ value: String?) -> String? {
        guard let value else { return nil }
        let lines = value.components(separatedBy: CharacterSet(charactersIn: "\n\r")).map(trimmed).filter { !$0.isEmpty }
        let joined = trimmed(text(lines.joined(separator: ", "), limit: addressLength))
        return joined.isEmpty ? nil : joined
    }

    /// An Apple Maps place ID: 1-`mapsIDLength` scalars, each U+0021...U+007E; else nil.
    static func mapsID(_ value: String?) -> String? {
        guard let value, !value.isEmpty else { return nil }
        var count = 0
        for scalar in value.unicodeScalars {
            count += 1
            guard count <= mapsIDLength, (0x21...0x7E).contains(scalar.value) else { return nil }
        }
        return value
    }

    /// An IANA zone name the server's pattern accepts
    /// (`^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}$`, at most `timeZoneIDLength`),
    /// checked by character as Android does; else nil.
    static func timeZoneID(_ value: String?) -> String? {
        guard let value, !value.isEmpty, value.unicodeScalars.count <= timeZoneIDLength else { return nil }
        let parts = value.unicodeScalars.split(separator: "/", omittingEmptySubsequences: false)
        guard (1...3).contains(parts.count) else { return nil }
        for (index, part) in parts.enumerated() {
            guard let first = part.first else { return nil }
            if index == 0, !isASCIILetter(first) { return nil }
            guard part.allSatisfy({ isASCIILetter($0) || ("0"..."9").contains($0) || "_+-".unicodeScalars.contains($0) }) else {
                return nil
            }
        }
        return value
    }

    /// The end when it counts: both set, the end not before the start, and at most
    /// 366 days after it, compared in whole seconds as they're stored. Otherwise nil.
    /// A kept end is returned unchanged.
    static func eventEnd(_ end: Date?, start: Date?) -> Date? {
        guard let end, let start,
              eventEndSeconds(epochSeconds(end), start: epochSeconds(start)) != nil else { return nil }
        return end
    }

    /// `eventEnd` in stored whole seconds.
    static func eventEndSeconds(_ end: Int?, start: Int?) -> Int? {
        guard let end, let start, end >= start, end - start <= maxEventSpanSeconds else { return nil }
        return end
    }

    // MARK: Trips and plans (20261107150000)

    /// `list_items.booking_ref`'s CHECK: 1-200 characters, no C0/C1 control.
    static let bookingRefLength = 200
    /// `list_items.cost_minor`'s CHECK: 0…1 000 000 000 minor units (M7 shares it).
    static let maxMinor = 1_000_000_000
    /// `list_items.duration_minutes`'s CHECK: 1…10 080 (a week).
    static let maxDurationMinutes = 10_080
    /// The longest plan (`list_items_plan_times`): an end more than 7 days after the start is dropped.
    static let maxPlanSpanSeconds = 7 * 86_400
    /// `grocery_lists.sort_order_in_parent`'s CHECK: −1 000 000…1 000 000.
    static let maxSortOrderInParent = 1_000_000

    /// A booking reference on one line: Unicode White_Space (line breaks included) collapses to single
    /// U+0020s, other C0 (U+0000-U+001F) and C1 (U+007F-U+009F) controls are removed (they don't break a
    /// run of spaces), leading and trailing spaces go, then `text(_, limit: 200)` and a trailing space
    /// left by the cut goes too. Empty → nil. Idempotent: `bookingRef(bookingRef(x)) == bookingRef(x)`.
    static func bookingRef(_ value: String?) -> String? {
        guard let value else { return nil }
        var scalars = String.UnicodeScalarView()
        var space = false
        for scalar in value.unicodeScalars {
            if scalar.properties.isWhitespace {
                space = true
            } else if scalar.value <= 0x1F || (0x7F...0x9F).contains(scalar.value) {
                continue
            } else {
                if space, !scalars.isEmpty { scalars.append(" ") }
                space = false
                scalars.append(scalar)
            }
        }
        var line = text(String(scalars), limit: bookingRefLength)
        while line.unicodeScalars.last == " " { line.unicodeScalars.removeLast() }
        return line.isEmpty ? nil : line
    }

    /// A cost the server's CHECKs accept, or nil: both parts set, `0 ≤ minor ≤ maxMinor`, and `currency`
    /// exactly 3 ASCII letters (uppercased). Never cut.
    static func cost(_ minor: Int?, _ currency: String?) -> (minor: Int, currency: String)? {
        guard let minor, let currency, (0...maxMinor).contains(minor) else { return nil }
        let scalars = Array(currency.unicodeScalars)
        guard scalars.count == 3, scalars.allSatisfy(isASCIILetter) else { return nil }
        var code = String.UnicodeScalarView()
        for scalar in scalars {
            code.append(("a"..."z").contains(scalar) ? Unicode.Scalar(scalar.value - 32)! : scalar)
        }
        return (minor, String(code))
    }

    /// A duration in minutes within 1…`maxDurationMinutes`, else nil.
    static func duration(_ minutes: Int?) -> Int? {
        guard let minutes, (1...maxDurationMinutes).contains(minutes) else { return nil }
        return minutes
    }

    /// A real Gregorian date "yyyy-MM-dd" in ASCII digits, years 1970…9999, unchanged; else nil.
    static func dayDate(_ value: String?) -> String? {
        guard let value else { return nil }
        let scalars = Array(value.unicodeScalars)
        guard scalars.count == 10, scalars[4] == "-", scalars[7] == "-" else { return nil }
        func number(_ range: Range<Int>) -> Int? {
            var result = 0
            for index in range {
                guard ("0"..."9").contains(scalars[index]) else { return nil }
                result = result * 10 + Int(scalars[index].value - 48)
            }
            return result
        }
        guard let year = number(0..<4), let month = number(5..<7), let day = number(8..<10),
              (1970...9999).contains(year), (1...12).contains(month) else { return nil }
        let leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
        let days = [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][month - 1]
        return (1...days).contains(day) ? value : nil
    }

    /// The times triple as the server stores it (`list_items_plan_times`), in whole seconds: the end is nil
    /// unless the start is set and `start ≤ end ≤ start + maxPlanSpanSeconds`; the duration goes through
    /// `duration(_:)`, then is nil whenever the end is kept.
    static func planTimes(start: Int?, end: Int?, duration minutes: Int?) -> (start: Int?, end: Int?, duration: Int?) {
        var kept: Int?
        if let start, let end, end >= start, end - start <= maxPlanSpanSeconds { kept = end }
        return (start, kept, kept == nil ? duration(minutes) : nil)
    }

    /// `grocery_lists.layout`: 1-32 ASCII lowercase letters, else nil.
    static func layout(_ value: String?) -> String? { lowercaseWord(value, limit: 32) }

    /// `list_items.travel_mode_to_next`: 1-16 ASCII lowercase letters, else nil.
    static func travelMode(_ value: String?) -> String? { lowercaseWord(value, limit: 16) }

    /// `sort_order_in_parent` clamped into its CHECK's range.
    static func sortOrderInParent(_ value: Int?) -> Int? {
        value.map { min(max($0, -maxSortOrderInParent), maxSortOrderInParent) }
    }

    private static func lowercaseWord(_ value: String?, limit: Int) -> String? {
        guard let value, !value.isEmpty, value.unicodeScalars.count <= limit,
              value.unicodeScalars.allSatisfy({ ("a"..."z").contains($0) }) else { return nil }
        return value
    }

    /// Trimmed of whitespace and newlines (Android `SwiftText.trimmed`).
    private static func trimmed(_ value: String) -> String {
        value.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func isASCIILetter(_ scalar: Unicode.Scalar) -> Bool {
        ("A"..."Z").contains(scalar) || ("a"..."z").contains(scalar)
    }
}

extension ListItem {
    /// Brings the synced fields within `ServerBounds`, writing only what changes.
    func fitServerBounds() {
        let name = ServerBounds.text(self.name, limit: ServerBounds.nameLength)
        if name != self.name { self.name = name }
        let notes = notes.map { ServerBounds.text($0, limit: ServerBounds.notesLength) }
        if notes != self.notes { self.notes = notes }
        let quantity = ServerBounds.quantity(self.quantity)
        if quantity != self.quantity { self.quantity = quantity }
        let price = ServerBounds.amount(estimatedPrice)
        if price != estimatedPrice { estimatedPrice = price }
        let assignee = assignedTo.map { ServerBounds.text($0, limit: ServerBounds.displayNameLength) }
        if assignee != assignedTo { assignedTo = assignee }
        let link = ServerBounds.link(self.link)
        if link != self.link { self.link = link }
        // The link price group, all four or none (M9e §3.1). A link dropped above leaves it stale, harmlessly:
        // with no link it can't apply (§2.6).
        let linkPrice = linkPriceBaseline
        linkPriceBaseline = linkPrice
        let crossedOutBy = crossedOutBy.map { ServerBounds.text($0, limit: ServerBounds.displayNameLength) }
        if crossedOutBy != self.crossedOutBy { self.crossedOutBy = crossedOutBy }
        // Plan fields (M5 design §1.6).
        let rawPlace = self.place
        let place = ServerBounds.place(rawPlace)
        if place != rawPlace { self.place = place }
        let bookingRef = ServerBounds.bookingRef(self.bookingRef)
        if bookingRef != self.bookingRef { self.bookingRef = bookingRef }
        let cost = ServerBounds.cost(costMinor, currency)
        if costMinor != cost?.minor { costMinor = cost?.minor }
        if currency != cost?.currency { currency = cost?.currency }
        let times = ServerBounds.planTimes(start: startAt.flatMap(ServerBounds.epochSeconds),
                                           end: endAt.flatMap(ServerBounds.epochSeconds), duration: durationMinutes)
        if startAt != nil, times.start == nil { startAt = nil }
        if endAt != nil, times.end == nil { endAt = nil }
        if durationMinutes != times.duration { durationMinutes = times.duration }
        let dayDate = ServerBounds.dayDate(self.dayDate)
        if dayDate != self.dayDate { self.dayDate = dayDate }
        let travelMode = ServerBounds.travelMode(travelModeToNext)
        if travelMode != travelModeToNext { travelModeToNext = travelMode }
    }
}

extension ClearList {
    /// Brings the synced list fields within `ServerBounds` (items separately).
    func fitServerBounds() {
        let name = ServerBounds.text(self.name, limit: ServerBounds.nameLength)
        if name != self.name { self.name = name }
        let budget = ServerBounds.amount(self.budget)
        if budget != self.budget { self.budget = budget }
        // The place and the text naming it are fitted as a pair: a text that named
        // the raw place names the bounded one, so fitting never makes it stale.
        let raw = self.place
        let place = ServerBounds.place(raw)
        let named = raw.map { ClearList.sameText(eventPlace, $0.name) } ?? false
        let text = named && place != nil ? place?.name : eventPlace.map { ServerBounds.text($0, limit: ServerBounds.displayNameLength) }
        if !ClearList.sameText(text, eventPlace) { eventPlace = text }
        if place != raw { self.place = place }
        let end = ServerBounds.eventEnd(eventEndDate, start: eventDate)
        if end != eventEndDate { eventEndDate = end }
        let layout = ServerBounds.layout(self.layout)
        if layout != self.layout { self.layout = layout }
        let order = ServerBounds.sortOrderInParent(sortOrderInParent)
        if order != sortOrderInParent { sortOrderInParent = order }
    }
}

struct SyncedItemFields: Equatable, Codable {
    var name: String
    var emoji: String
    var quantity: Double
    var unit: String
    var category: String
    var isChecked: Bool
    var sortOrder: Int
    var notes: String?
    var price: Double?
    var recipeSource: String?
    var checkedBy: String?
    /// Whole seconds: the server returns microseconds, so a round trip must
    /// not look like an edit.
    var checkedAt: Int?
    /// Who's getting it: a member's account (lowercased) and/or a name.
    var assigneeID: String?
    var assigneeName: String?
    /// Whole seconds, like `checkedAt`.
    var dueAt: Int?
    /// The item's https link (`list_items.link`), within `ServerBounds.link`.
    /// Journals written before links decode it as nil.
    var link: String?
    /// Crossed out (`list_items.crossed_out_at`, 20261107130000): whole seconds,
    /// like `checkedAt`. With `crossedOutBy`, one merge group, separate from the
    /// check group. The raw values travel even while the item is checked (a tick
    /// wins on display; the server's trigger clears the pair). Journals written
    /// before cross-outs decode both as nil.
    var crossedOutAt: Int?
    /// Who crossed it out: a display name, like `checkedBy`, within `displayNameLength`.
    var crossedOutBy: String?

    // Plan fields (20261107150000, M5 design §1.7), five merge groups: times (`startAt`, `endAt`,
    // `durationMinutes`, `dayDate`), place, cost (`costMinor`, `currency`), `bookingRef` and
    // `travelModeToNext`. Each within its `ServerBounds` rule; journals written before M5 decode them as nil.
    /// Whole seconds, like `checkedAt`.
    var startAt: Int? = nil
    var endAt: Int? = nil
    var durationMinutes: Int? = nil
    /// "yyyy-MM-dd".
    var dayDate: String? = nil
    var place: Place? = nil
    var bookingRef: String? = nil
    var costMinor: Int? = nil
    var currency: String? = nil
    var travelModeToNext: String? = nil

    // The link price (20261107200100, M9e §3.1): one merge group, flat like the cost pair (decision P7), all four or
    // none through `ServerBounds.linkPrice`. Journals written before M9e decode them as nil.
    var linkPriceMinor: Int64? = nil
    var linkPriceCurrency: String? = nil
    /// Whole seconds, like `checkedAt`.
    var linkPriceAt: Int? = nil
    var linkPriceKey: String? = nil

    // V2's meals (20261226100000): each one text that merges whole. Journals written before them decode them as nil.
    var meal: String? = nil
    var mealShopping: String? = nil

    /// A booking's cancel-by date (20261228100000), one text that merges whole. Nil in journals written before it.
    var cancelBy: String? = nil

    /// An item's details (20270101100000), one JSON value that merges whole (`ItemFactsWire.shared`). Nil in journals
    /// written before them.
    var facts: String? = nil

    init(_ item: ListItem) {
        name = item.name
        emoji = item.emoji
        quantity = ServerBounds.quantity(item.quantity)
        unit = item.unit
        category = item.category.rawValue
        // A tick waiting to be sent (shown as pending already) goes up as a tick.
        isChecked = item.isChecked || item.tickAsked == true
        sortOrder = item.sortOrder
        notes = item.notes
        price = ServerBounds.amount(item.estimatedPrice)
        recipeSource = item.recipeSource
        checkedBy = item.checkedBy
        checkedAt = item.checkedAt.flatMap(ServerBounds.epochSeconds)
        assigneeID = item.assignedToUserID?.lowercased()
        assigneeName = item.assignedTo.map { ServerBounds.text($0, limit: ServerBounds.displayNameLength) }
        dueAt = item.dueDate.flatMap(ServerBounds.epochSeconds)
        link = ServerBounds.link(item.link)
        crossedOutAt = item.crossedOutAt.flatMap(ServerBounds.epochSeconds)
        crossedOutBy = item.crossedOutBy.map { ServerBounds.text($0, limit: ServerBounds.displayNameLength) }
        setPlan(start: item.startAt, end: item.endAt, duration: item.durationMinutes, day: item.dayDate,
                place: item.place, bookingRef: item.bookingRef, costMinor: item.costMinor, currency: item.currency,
                travelMode: item.travelModeToNext)
        setLinkPrice(item.linkPriceBaseline)
        setMeals(item.mealJSON, item.mealShoppingJSON)
        cancelBy = ServerBounds.cancelBy(item.cancelByText)
        facts = ItemFactsWire.shared(item.factsJSON)
    }

    private mutating func setMeals(_ meal: String?, _ shopping: String?) {
        self.meal = ServerBounds.stored(meal, limit: PlannedMeal.maxLength)
        mealShopping = ServerBounds.stored(shopping, limit: MealShoppingRecord.maxLength)
    }

    /// The link price group from a bounded baseline (`ServerBounds.linkPrice`), or four nils.
    private mutating func setLinkPrice(_ baseline: LinkPriceBaseline?) {
        linkPriceMinor = baseline?.amountMinor
        linkPriceCurrency = baseline?.currency
        linkPriceAt = baseline.flatMap { ServerBounds.epochSeconds($0.at) }
        linkPriceKey = baseline?.key
    }

    /// The link price group as a baseline: all four within bounds, else nil.
    var linkPrice: LinkPriceBaseline? {
        ServerBounds.linkPrice(minor: linkPriceMinor, currency: linkPriceCurrency,
                               at: linkPriceAt.map(ServerBounds.date(epochSeconds:)), key: linkPriceKey)
    }

    /// The plan groups through their `ServerBounds` rules, from the model or a remote row alike: a remote
    /// value is re-bounded so another writer's value can't look like a local edit.
    private mutating func setPlan(start: Date?, end: Date?, duration: Int?, day: String?, place: Place?,
                                  bookingRef: String?, costMinor: Int?, currency: String?, travelMode: String?) {
        let times = ServerBounds.planTimes(start: start.flatMap(ServerBounds.epochSeconds),
                                           end: end.flatMap(ServerBounds.epochSeconds), duration: duration)
        startAt = times.start
        endAt = times.end
        durationMinutes = times.duration
        dayDate = ServerBounds.dayDate(day)
        self.place = ServerBounds.place(place)
        self.bookingRef = ServerBounds.bookingRef(bookingRef)
        let cost = ServerBounds.cost(costMinor, currency)
        self.costMinor = cost?.minor
        self.currency = cost?.currency
        travelModeToNext = ServerBounds.travelMode(travelMode)
    }

    /// Remote values, keeping the local emoji/category when the server's are
    /// missing or unknown to this app version. Numbers are clamped: another
    /// client (or the web) can store values this app would never produce.
    init(_ remote: RemoteListItem, fallback item: ListItem) {
        name = remote.name
        emoji = remote.emoji.flatMap { $0.isEmpty ? nil : $0 } ?? item.emoji
        quantity = ServerBounds.quantity(remote.quantity)
        unit = remote.unit
        category = AisleCategory(rawValue: remote.category) != nil ? remote.category : item.category.rawValue
        isChecked = remote.isChecked
        sortOrder = remote.sortOrder
        notes = remote.notes
        price = ServerBounds.amount(remote.price)
        recipeSource = remote.recipeSource
        checkedBy = remote.checkedBy
        checkedAt = SupabaseTimestamp.parse(remote.checkedAt).flatMap(ServerBounds.epochSeconds)
        assigneeID = remote.assigneeID?.lowercased()
        assigneeName = remote.assigneeName
        dueAt = SupabaseTimestamp.parse(remote.dueAt).flatMap(ServerBounds.epochSeconds)
        link = ServerBounds.link(remote.link)
        crossedOutAt = SupabaseTimestamp.parse(remote.crossedOutAt).flatMap(ServerBounds.epochSeconds)
        crossedOutBy = remote.crossedOutBy
        setPlan(start: SupabaseTimestamp.parse(remote.startAt), end: SupabaseTimestamp.parse(remote.endAt),
                duration: remote.durationMinutes, day: remote.dayDate,
                place: Place.complete(name: remote.placeName, address: remote.placeAddress, latitude: remote.placeLat,
                                      longitude: remote.placeLng, appleMapsID: remote.placeMapsID, timeZoneID: remote.placeTz),
                bookingRef: remote.bookingRef, costMinor: remote.costMinor, currency: remote.currency,
                travelMode: remote.travelModeToNext)
        // Re-bounded, so another writer's value can't look like a local edit.
        setLinkPrice(ServerBounds.linkPrice(minor: remote.linkPriceMinor, currency: remote.linkPriceCurrency,
                                            at: SupabaseTimestamp.parse(remote.linkPriceAt), key: remote.linkPriceKey))
        setMeals(remote.meal, remote.mealShopping)
        cancelBy = ServerBounds.cancelBy(remote.cancelBy)
        // A realtime row can leave out a long value that didn't change: not sent is never "taken away".
        facts = remote.sendsFacts ? ItemFactsWire.text(remote.facts) : ItemFactsWire.shared(item.factsJSON)
    }

    /// Remote state with every field the user changed locally since `base`
    /// kept. Without a base, remote wins outright.
    func merging(localEdits local: SyncedItemFields, since base: SyncedItemFields?) -> SyncedItemFields {
        guard let base else { return self }
        var result = self
        func keep<T: Equatable>(_ field: WritableKeyPath<SyncedItemFields, T>) {
            if local[keyPath: field] != base[keyPath: field] {
                result[keyPath: field] = local[keyPath: field]
            }
        }
        keep(\.name); keep(\.emoji); keep(\.quantity); keep(\.unit)
        keep(\.category); keep(\.sortOrder); keep(\.notes); keep(\.price)
        keep(\.recipeSource); keep(\.dueAt); keep(\.link); keep(\.meal); keep(\.mealShopping); keep(\.cancelBy); keep(\.facts)
        // Checked state, who and when travel together. The condition mirrors
        // `changes(since:)` so a local re-attribution (checkedBy/checkedAt changed
        // without isChecked flipping) is carried forward, not silently dropped.
        let localCheckEdit = local.isChecked != base.isChecked
            || local.checkedBy != base.checkedBy
            || local.checkedAt != base.checkedAt
        if localCheckEdit {
            result.isChecked = local.isChecked
            result.checkedBy = local.checkedBy
            result.checkedAt = local.checkedAt
        }
        // The assignee's account and name are one choice.
        if local.assigneeID != base.assigneeID || local.assigneeName != base.assigneeName {
            result.assigneeID = local.assigneeID
            result.assigneeName = local.assigneeName
        }
        // Crossed out, who and when: one group, independent of the check group,
        // except when the remote tick wins (the check group is the remote's, and
        // it ticked an item that was open at the base). Then the remote pair is
        // taken too: the server's trigger has cleared it, so a local cross-out
        // sent now would only be dropped, and that write would still restamp the
        // row's `last_modified_by` with this person, whose next "collected" batch
        // would then claim the other person's tick. A local tick still sends its
        // nulls (design §2.4 rule 1).
        let remoteTickWins = !localCheckEdit && result.isChecked && !base.isChecked
        if !remoteTickWins, local.crossedOutAt != base.crossedOutAt || local.crossedOutBy != base.crossedOutBy {
            result.crossedOutAt = local.crossedOutAt
            result.crossedOutBy = local.crossedOutBy
        }
        // Plan groups (M5 design §1.7, §4.8): each merges as a whole, so one member's day never lands with
        // another member's time, nor one's amount with another's currency.
        if local.hasTimesEdit(since: base) {
            result.startAt = local.startAt
            result.endAt = local.endAt
            result.durationMinutes = local.durationMinutes
            result.dayDate = local.dayDate
        }
        keep(\.place); keep(\.bookingRef); keep(\.travelModeToNext)
        if local.costMinor != base.costMinor || local.currency != base.currency {
            result.costMinor = local.costMinor
            result.currency = local.currency
        }
        // The link price merges whole (M9e §3.1): never one member's amount with another's currency or key.
        if local.hasLinkPriceEdit(since: base) {
            result.linkPriceMinor = local.linkPriceMinor
            result.linkPriceCurrency = local.linkPriceCurrency
            result.linkPriceAt = local.linkPriceAt
            result.linkPriceKey = local.linkPriceKey
        }
        return result
    }

    /// Any of the times group differs from `base`.
    private func hasTimesEdit(since base: SyncedItemFields) -> Bool {
        startAt != base.startAt || endAt != base.endAt || durationMinutes != base.durationMinutes || dayDate != base.dayDate
    }

    /// Any of the link price group differs from `base`.
    private func hasLinkPriceEdit(since base: SyncedItemFields) -> Bool {
        linkPriceMinor != base.linkPriceMinor || linkPriceCurrency != base.linkPriceCurrency
            || linkPriceAt != base.linkPriceAt || linkPriceKey != base.linkPriceKey
    }

    /// The four `link_price_*` columns, values or explicit nulls: `link_price_at` a whole-second UTC `Z` string, the
    /// amount a JSON integer.
    private var linkPriceColumns: [String: Any] {
        ["link_price_minor": linkPriceMinor.map { $0 as Any } ?? NSNull(),
         "link_price_currency": linkPriceCurrency.map { $0 as Any } ?? NSNull(),
         "link_price_at": linkPriceAt.map { SupabaseTimestamp.string(from: ServerBounds.date(epochSeconds: $0)) as Any } ?? NSNull(),
         "link_price_key": linkPriceKey.map { $0 as Any } ?? NSNull()]
    }

    /// The plan columns of a full row, group by group and only once set: the four times columns (values or
    /// null) when any is set, the six `place_*` with a place, the cost pair, `booking_ref`, `travel_mode_to_next`.
    private var planBodyFields: [String: Any] {
        var fields: [String: Any] = [:]
        if startAt != nil || endAt != nil || durationMinutes != nil || dayDate != nil { fields.merge(timesColumns) { _, new in new } }
        if let place { fields.merge(place.columns) { _, new in new } }
        if costMinor != nil || currency != nil { fields.merge(costColumns) { _, new in new } }
        if let bookingRef { fields["booking_ref"] = bookingRef }
        if let travelModeToNext { fields["travel_mode_to_next"] = travelModeToNext }
        return fields
    }

    private var timesColumns: [String: Any] {
        ["start_at": startAt.map { SupabaseTimestamp.string(from: ServerBounds.date(epochSeconds: $0)) as Any } ?? NSNull(),
         "end_at": endAt.map { SupabaseTimestamp.string(from: ServerBounds.date(epochSeconds: $0)) as Any } ?? NSNull(),
         "duration_minutes": durationMinutes.map { $0 as Any } ?? NSNull(),
         "day_date": dayDate.map { $0 as Any } ?? NSNull()]
    }

    private var costColumns: [String: Any] {
        ["cost_minor": costMinor.map { $0 as Any } ?? NSNull(), "currency": currency.map { $0 as Any } ?? NSNull()]
    }

    /// The optional item columns `fullBodyFields` leaves out until set, each with
    /// the migration that adds it. A full row with a single writer, the owner's
    /// own rows (the first share and the personal backup: API_CONTRACT §5.2, §8),
    /// sends every one of them, null when unset (`soleWriterBodyFields`): those
    /// rows have the same ids, so a value cleared after a backup must be cleared
    /// on the server before the list is shared, or the next pull brings it back.
    /// A server without a column answers PGRST204 to every such row, so a column
    /// joins this list only once its migration is live or ROLLOUT requires it
    /// before the apps ship. `meal`, `meal_shopping` (20261226100000) and `cancel_by` (20261228100000) aren't in it: V1
    /// must back up to a server without them, so `SupabaseRows.item` names them only for an item that had one. So too
    /// `facts` (20270101100000).
    static let optionalColumns = ["assignee_id", "assignee_name",       // 20261017120000 (live)
                                  "due_at",                            // 20261019120000 (live)
                                  "link",                              // 20261107120000
                                  "crossed_out_at", "crossed_out_by",  // 20261107130000
                                  // 20261107150000 (trips): ROLLOUT pushes it before either app ships trips.
                                  "start_at", "end_at", "duration_minutes", "day_date",
                                  "place_name", "place_address", "place_lat", "place_lng", "place_maps_id", "place_tz",
                                  "booking_ref", "cost_minor", "currency", "travel_mode_to_next",
                                  // 20261107200100 (link price): ROLLOUT pushes it before either app ships
                                  "link_price_minor", "link_price_currency", "link_price_at", "link_price_key"]

    /// Every replicated column → value, with explicit NULLs, for full-row upserts.
    /// The assignee columns only when set: a server without them (before
    /// 20261017120000) still accepts every unassigned item. Likewise `due_at`,
    /// `link` (20261107120000) and the cross-out pair (20261107130000), which
    /// goes as a pair with an explicit null for a missing half. Only once set,
    /// too, because a shared list's full row (an insert, or the fallback when a
    /// PATCH matched no live row) can land on a row other members write: a
    /// merge-duplicates upsert with nulls would erase what they set.
    var fullBodyFields: [String: Any] {
        var fields = baseBodyFields
        if assigneeID != nil || assigneeName != nil {
            fields["assignee_id"] = assigneeID.map { $0 as Any } ?? NSNull()
            fields["assignee_name"] = assigneeName.map { $0 as Any } ?? NSNull()
        }
        if let dueAt { fields["due_at"] = SupabaseTimestamp.string(from: ServerBounds.date(epochSeconds: dueAt)) }
        if let link { fields["link"] = link }
        if crossedOutAt != nil || crossedOutBy != nil {
            fields["crossed_out_at"] = crossedOutAtValue
            fields["crossed_out_by"] = crossedOutBy.map { $0 as Any } ?? NSNull()
        }
        fields.merge(planBodyFields) { _, new in new }
        // The link price group only once set (M9e §3.1), whole.
        if linkPriceMinor != nil || linkPriceCurrency != nil || linkPriceAt != nil || linkPriceKey != nil {
            fields.merge(linkPriceColumns) { _, new in new }
        }
        if let meal { fields["meal"] = meal }
        if let mealShopping { fields["meal_shopping"] = mealShopping }
        if let cancelBy { fields["cancel_by"] = cancelBy }
        if let facts { fields["facts"] = ItemFactsWire.column(facts) }
        return fields
    }

    /// `fullBodyFields` plus each of `optionalColumns` it left out, as an explicit
    /// null: for a row only its owner writes (`SupabaseRows.item(soleWriter:)`).
    /// Every such row has the same keys, so a bulk upsert is one column group.
    var soleWriterBodyFields: [String: Any] {
        var fields = fullBodyFields
        for column in Self.optionalColumns where fields[column] == nil { fields[column] = NSNull() }
        return fields
    }

    /// `crossed_out_at` on the wire: a whole-second UTC `Z` string, or NSNull.
    private var crossedOutAtValue: Any {
        crossedOutAt.map { SupabaseTimestamp.string(from: ServerBounds.date(epochSeconds: $0)) as Any } ?? NSNull()
    }

    private var baseBodyFields: [String: Any] {
        ["name": name, "emoji": emoji, "quantity": quantity, "unit": unit,
         "category": category, "is_checked": isChecked, "sort_order": sortOrder,
         "notes": notes.map { $0 as Any } ?? NSNull(),
         "price": price.map { $0 as Any } ?? NSNull(),
         "recipe_source": recipeSource.map { $0 as Any } ?? NSNull(),
         "checked_by": checkedBy.map { $0 as Any } ?? NSNull(),
         "checked_at": checkedAt.map { SupabaseTimestamp.string(from: ServerBounds.date(epochSeconds: $0)) as Any } ?? NSNull()]
    }

    func changes(since base: SyncedItemFields) -> [String: Any] {
        var patch: [String: Any] = [:]
        func add<T: Equatable>(_ column: String, _ field: KeyPath<SyncedItemFields, T>, _ value: (T) -> Any) {
            if self[keyPath: field] != base[keyPath: field] { patch[column] = value(self[keyPath: field]) }
        }
        add("name", \.name) { $0 }
        add("emoji", \.emoji) { $0 }
        add("quantity", \.quantity) { $0 }
        add("unit", \.unit) { $0 }
        add("category", \.category) { $0 }
        add("sort_order", \.sortOrder) { $0 }
        add("notes", \.notes) { $0.map { $0 as Any } ?? NSNull() }
        add("price", \.price) { $0.map { $0 as Any } ?? NSNull() }
        add("recipe_source", \.recipeSource) { $0.map { $0 as Any } ?? NSNull() }
        if isChecked != base.isChecked || checkedBy != base.checkedBy || checkedAt != base.checkedAt {
            patch["is_checked"] = isChecked
            patch["checked_by"] = checkedBy ?? NSNull()
            patch["checked_at"] = checkedAt.map {
                SupabaseTimestamp.string(from: ServerBounds.date(epochSeconds: $0))
            } ?? NSNull()
        }
        if assigneeID != base.assigneeID || assigneeName != base.assigneeName {
            patch["assignee_id"] = assigneeID ?? NSNull()
            patch["assignee_name"] = assigneeName ?? NSNull()
        }
        add("due_at", \.dueAt) { $0.map { SupabaseTimestamp.string(from: ServerBounds.date(epochSeconds: $0)) as Any } ?? NSNull() }
        add("link", \.link) { $0.map { $0 as Any } ?? NSNull() }
        // The cross-out pair always travels together; restoring sends both as null.
        if crossedOutAt != base.crossedOutAt || crossedOutBy != base.crossedOutBy {
            patch["crossed_out_at"] = crossedOutAtValue
            patch["crossed_out_by"] = crossedOutBy ?? NSNull()
        }
        // Plan groups, each whole when any of it differs (a difference always has a value on one side, so a
        // list that never planned never sends these keys); clearing sends explicit nulls.
        if hasTimesEdit(since: base) { patch.merge(timesColumns) { _, new in new } }
        if place != base.place { patch.merge(place?.columns ?? Place.clearedColumns) { _, new in new } }
        if costMinor != base.costMinor || currency != base.currency { patch.merge(costColumns) { _, new in new } }
        add("booking_ref", \.bookingRef) { $0.map { $0 as Any } ?? NSNull() }
        add("travel_mode_to_next", \.travelModeToNext) { $0.map { $0 as Any } ?? NSNull() }
        // The link price, the four together whenever the group differs; clearing sends four explicit nulls.
        if hasLinkPriceEdit(since: base) { patch.merge(linkPriceColumns) { _, new in new } }
        add("meal", \.meal) { $0.map { $0 as Any } ?? NSNull() }
        add("meal_shopping", \.mealShopping) { $0.map { $0 as Any } ?? NSNull() }
        add("cancel_by", \.cancelBy) { $0.map { $0 as Any } ?? NSNull() }
        add("facts", \.facts) { $0.map(ItemFactsWire.column) ?? NSNull() }
        return patch
    }

    func apply(to item: ListItem) {
        if item.name != name { item.name = name }
        if item.emoji != emoji { item.emoji = emoji }
        if item.quantity != quantity { item.quantity = quantity }
        if item.unit != unit { item.unit = unit }
        if let aisle = AisleCategory(rawValue: category), item.category != aisle { item.category = aisle }
        // A tick still asked for stays shown as waiting until the server answers (`takeStoredTick`).
        let shownChecked = isChecked && item.tickAsked != true
        if item.isChecked != shownChecked { item.isChecked = shownChecked }
        if item.sortOrder != sortOrder { item.sortOrder = sortOrder }
        if item.notes != notes { item.notes = notes }
        if item.estimatedPrice != price { item.estimatedPrice = price }
        if item.recipeSource != recipeSource { item.recipeSource = recipeSource }
        if item.checkedBy != checkedBy { item.checkedBy = checkedBy }
        let localSeconds = item.checkedAt.flatMap(ServerBounds.epochSeconds)
        if localSeconds != checkedAt || (item.checkedAt != nil && localSeconds == nil) {
            item.checkedAt = checkedAt.map(ServerBounds.date(epochSeconds:))
        }
        if item.assignedToUserID?.lowercased() != assigneeID { item.assignedToUserID = assigneeID }
        if item.assignedTo != assigneeName { item.assignedTo = assigneeName }
        if item.dueDate.flatMap(ServerBounds.epochSeconds) != dueAt { item.dueDate = dueAt.map(ServerBounds.date(epochSeconds:)) }
        if item.link != link { item.link = link }
        // Whole seconds, keeping the local sub-second instant (as `checkedAt`).
        let crossedOutSeconds = item.crossedOutAt.flatMap(ServerBounds.epochSeconds)
        if crossedOutSeconds != crossedOutAt || (item.crossedOutAt != nil && crossedOutSeconds == nil) {
            item.crossedOutAt = crossedOutAt.map(ServerBounds.date(epochSeconds:))
        }
        if item.crossedOutBy != crossedOutBy { item.crossedOutBy = crossedOutBy }
        // Plan fields; the instants in whole seconds, keeping a local sub-second one (as `checkedAt`).
        let startSeconds = item.startAt.flatMap(ServerBounds.epochSeconds)
        if startSeconds != startAt || (item.startAt != nil && startSeconds == nil) {
            item.startAt = startAt.map(ServerBounds.date(epochSeconds:))
        }
        let endSeconds = item.endAt.flatMap(ServerBounds.epochSeconds)
        if endSeconds != endAt || (item.endAt != nil && endSeconds == nil) {
            item.endAt = endAt.map(ServerBounds.date(epochSeconds:))
        }
        if item.durationMinutes != durationMinutes { item.durationMinutes = durationMinutes }
        if item.dayDate != dayDate { item.dayDate = dayDate }
        if item.place != place { item.place = place }
        if item.bookingRef != bookingRef { item.bookingRef = bookingRef }
        if item.costMinor != costMinor { item.costMinor = costMinor }
        if item.currency != currency { item.currency = currency }
        if item.travelModeToNext != travelModeToNext { item.travelModeToNext = travelModeToNext }
        // The link price group, each field only when it differs; the instant in whole seconds (as `checkedAt`).
        if item.linkPriceMinor != linkPriceMinor { item.linkPriceMinor = linkPriceMinor }
        if item.linkPriceCurrency != linkPriceCurrency { item.linkPriceCurrency = linkPriceCurrency }
        let linkPriceSeconds = item.linkPriceAt.flatMap(ServerBounds.epochSeconds)
        if linkPriceSeconds != linkPriceAt || (item.linkPriceAt != nil && linkPriceSeconds == nil) {
            item.linkPriceAt = linkPriceAt.map(ServerBounds.date(epochSeconds:))
        }
        if item.linkPriceKey != linkPriceKey { item.linkPriceKey = linkPriceKey }
        // Compared as sent, so one taken away here ("") stays marked.
        if ServerBounds.stored(item.mealJSON, limit: PlannedMeal.maxLength) != meal { item.mealJSON = meal }
        if ServerBounds.stored(item.mealShoppingJSON, limit: MealShoppingRecord.maxLength) != mealShopping {
            item.mealShoppingJSON = mealShopping
        }
        if ServerBounds.cancelBy(item.cancelByText) != cancelBy { item.cancelByText = cancelBy }
        // Likewise; this device's photo position and capture stay with the server's value.
        if ItemFactsWire.shared(item.factsJSON) != facts {
            item.factsJSON = facts.map { ItemFactsWire.keepingLocal($0, from: item.factsJSON) }
        }
    }
}

/// Who added a shared item and when, as every member reads it ("Added 2 min
/// ago by Sam"). Neither field is replicated by `SyncedItemFields`: each is
/// written once, on insert, and the server freezes `added_by` afterwards.
enum ItemAttribution {
    /// The row for an item the server hasn't seen yet. Every shared-list
    /// insert, including the existing items of a list being shared, is built
    /// here, so this is where the item is attributed to the person adding it:
    /// once, and only to a real display name, never a placeholder. `soleWriter`
    /// is for the first share, whose rows are still the owner's alone
    /// (`SupabaseRows.item(soleWriter:)`).
    static func firstPushRow(_ item: ListItem, listID: UUID, userID: String?, adderName: String?,
                             soleWriter: Bool = false) -> [String: Any] {
        if item.addedBy == nil, let name = displayName(adderName) { item.addedBy = name }
        return SupabaseRows.item(item, listID: listID, userID: userID, soleWriter: soleWriter)
    }

    /// A remote row applied locally: its name fills a missing local one, and
    /// a copy inserted just now takes the server's creation time.
    static func receive(_ remote: RemoteListItem, into item: ListItem, isNew: Bool, insertedAt: Date = Date()) {
        if item.addedBy == nil, let name = displayName(remote.addedBy) { item.addedBy = name }
        if isNew, let server = SupabaseTimestamp.parse(remote.createdAt) {
            item.createdAt = createdAt(server: server, insertedAt: insertedAt)
        }
        receiveRuleFields(remote, into: item)
    }

    /// The columns only the server writes (docs/groups/DESIGN.md D25, D33): who added it, who ticked it, and a tick
    /// waiting for an admin. Always the server's, each written only when it changes. Servers before 20261219100100
    /// send none of them, which leaves the item as it was.
    static func receiveRuleFields(_ remote: RemoteListItem, into item: ListItem) {
        if let added = remote.userId?.lowercased(), item.addedByUserID != added { item.addedByUserID = added }
        let ticker = remote.isChecked ? remote.checkedById?.lowercased() : nil
        if item.checkedByUserID != ticker, remote.isChecked || item.checkedByUserID != nil { item.checkedByUserID = ticker }
        // My own tick, asked for and not yet answered, is waiting locally: the server hasn't heard of it.
        if item.tickAsked == true, !remote.isChecked, remote.tickPendingBy == nil { return }
        let pendingBy = remote.isChecked ? nil : remote.tickPendingBy?.lowercased()
        if item.tickPendingBy != pendingBy { item.tickPendingBy = pendingBy }
        let pendingAt = pendingBy == nil ? nil : SupabaseTimestamp.parse(remote.tickPendingAt)
        if item.tickPendingAt != pendingAt { item.tickPendingAt = pendingAt }
        let pendingName = pendingBy == nil ? nil : remote.tickPendingName
        if item.tickPendingName != pendingName { item.tickPendingName = pendingName }
    }

    /// The server's creation time to the second, so every member reads the
    /// same "Added …", with this device's own sub-second instant. Each of a
    /// user's devices inserts its own copy of a remote row and CloudKit mirrors
    /// them all: identical timestamps would tie `SharedCopyDeduplicator`'s
    /// earliest-created rule, and two devices could each delete the other's copy.
    static func createdAt(server: Date, insertedAt: Date) -> Date {
        let second = server.timeIntervalSinceReferenceDate.rounded(.down)
        let local = insertedAt.timeIntervalSinceReferenceDate
        let fraction = local - local.rounded(.down)
        guard second.isFinite, fraction.isFinite else { return server }
        return Date(timeIntervalSinceReferenceDate: second + fraction)
    }

    /// "Crossed out by Sam" for a trimmed, non-empty name (only shared lists
    /// sign a cross-out), else nil: the row keeps its usual second line.
    /// Pass the name only while the item `isCrossedOut`.
    static func crossedOutText(by name: String?) -> String? {
        guard let name = name?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty else { return nil }
        return "Crossed out by \(name)"
    }

    /// "Added 2 min ago", plus "by Sam" on a shared list that knows who added it.
    static func addedText(relative: String, addedBy: String?, isShared: Bool) -> String {
        guard isShared, let name = addedBy?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty else {
            return "Added \(relative)"
        }
        return "Added \(relative) by \(name)"
    }

    private static func displayName(_ raw: String?) -> String? {
        guard let name = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty else { return nil }
        return ServerBounds.text(name, limit: ServerBounds.displayNameLength)
    }
}
