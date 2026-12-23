//
//  ServicesInboxApplier.swift
//  Clearlist
//
//  Applies the Smart Inbox actions the server approved, once, on this device (PLAN decision 4: the server never
//  writes personal data; the device does, under ids the server allocated). The trip-ai local-apply is the
//  precedent (`ServicesTripAILocalApply.swift`).
//
//  Exactly once:
//    1. `claim` takes a 24-hour single-device lease and answers the payload to apply.
//    2. The records and the `AppliedInboxOperation` marker (the action id, per account) are saved in ONE save.
//       A crash before it leaves nothing; a crash after it leaves the marker.
//    3. `ack` sends `{new_id: fingerprint}` for each record this device inserted. If the ack can't be sent, the
//       map is kept (per account) and sent later; the marker alone stops a second apply, and a device that
//       finds the marker claims the action again and acknowledges (`{}` when it has no map).
//  A second `apply` of the same action is a no-op: no new records, no second claim for the data.
//
//  Kinds (CONTRACT section 8): `trip.add_plans`, `receipt.create`, `recipe.create`, `list.add_link`, and the
//  reconciling `trip.update_plans`, `trip.cancel_plans`, `receipt.refund` (`ServicesInboxReconcile.swift`: guarded
//  field changes, cancelled = crossed out, a refund line), and the remaining domains `expense.create`,
//  `bill.draft_split` and `list.add_items` (`ServicesInboxApplierMore.swift`: the bills module and the lists). Typed
//  drafts (`budget.expense`, `place.save`, `reminder.suggest`) are never applied here.
//
//  Personal targets (PLAN decision 5, deterministic, nothing guessed):
//    • An exact booking reference that is already on a personal trip's plan is a duplicate: no new record.
//    • Else the one personal trip whose days overlap the booking's days and whose place or name holds the
//      destination. Several fit: `decide(needs_review)` and nothing is written. None fits: a private trip.
//
//  Undo (CONTRACT 11.5): the server records intent. `compensate` removes only the records whose fingerprint
//  is unchanged since insert and keeps edited ones, then marks the compensation under `undo_id`.
//
//  Logs hold no names, URLs or text.
//  Android: `core/data` (S1-11 twin).
//

import CryptoKit
import Foundation
import SwiftData

// MARK: - Payloads (CONTRACT section 8, read by the device before it applies)

nonisolated enum InboxActionKind: String, Sendable {
    case tripAddPlans = "trip.add_plans"
    case receiptCreate = "receipt.create"
    case recipeCreate = "recipe.create"
    case listAddLink = "list.add_link"
    case tripUpdatePlans = "trip.update_plans"
    case tripCancelPlans = "trip.cancel_plans"
    case receiptRefund = "receipt.refund"
    // The remaining domains (S2-09, S2-11; `ServicesInboxApplierMore.swift`).
    case expenseCreate = "expense.create"
    case billDraftSplit = "bill.draft_split"
    case listAddItems = "list.add_items"
    // A thing of any kind (§19.5, §19.6; `ServicesInboxItemActions.swift`). Filed by choice only.
    case itemSave = "item.save"
    case itemSetDetails = "item.set_details"

    /// The kinds that change what an earlier action made (CONTRACT section 8; `ServicesInboxReconcile.swift`).
    var isReconciling: Bool { self == .tripUpdatePlans || self == .tripCancelPlans || self == .receiptRefund }

    /// An expense and a draft split of one receipt: two ways to record one payment (CONTRACT section 8).
    var isBillAlternative: Bool { self == .expenseCreate || self == .billDraftSplit }

    /// What the server stores for later and never writes as an action (CONTRACT section 17.3).
    static let typedDraftKinds: Set<String> = ["budget.expense", "place.save", "reminder.suggest"]
    static func isTypedDraft(_ raw: String) -> Bool { typedDraftKinds.contains(raw) }
}

nonisolated struct InboxPayloadError: Error, Equatable, Sendable { let reason: String }

nonisolated struct InboxTripPlan: Equatable, Sendable {
    var kind: String
    var title: String
    var startsAt: Date?
    var endsAt: Date?
    /// The day as the booking prints it (the first 10 characters of `starts_at`).
    var startsOn: String?
    var endsOn: String?
    var startDate: String?
    var endDate: String?
    var place: String?
    var reference: String?
    /// The UTC offset the booking prints for its start, in seconds (`starts_at`'s `+hh:mm` or `Z`), so the plan keeps
    /// the printed local day when the trip's own zone differs (S2-11).
    var startOffset: Int? = nil
}

nonisolated struct InboxTripPayload: Equatable, Sendable {
    struct NewTrip: Equatable, Sendable { var title: String; var destination: String?; var startDate: String?; var endDate: String? }
    var tripID: UUID?
    var planIDs: [UUID]
    var newTrip: NewTrip?
    var plans: [InboxTripPlan]
}

nonisolated struct InboxReceiptPayload: Equatable, Sendable {
    struct Line: Equatable, Sendable { var name: String; var quantity: Double?; var totalMinor: Int }
    var receiptID: UUID
    var lineIDs: [UUID]
    var merchant: String
    var purchasedOn: String
    var currency: String
    var totalMinor: Int
    var lines: [Line]
}

nonisolated struct InboxRecipePayload: Equatable, Sendable {
    var recipeID: UUID
    var title: String
    var sourceURL: String?
    var servings: Int?
    var ingredients: [String]
    var steps: [String]
    var suggested: [String]
}

nonisolated struct InboxLinkPayload: Equatable, Sendable {
    var itemID: UUID
    var url: String
    var title: String?
    var listHint: String?
}

nonisolated enum InboxPayloads {
    static func isValidDay(_ value: String) -> Bool {
        let parts = value.split(separator: "-", omittingEmptySubsequences: false)
        guard value.count == 10, parts.count == 3, parts[0].count == 4, parts[1].count == 2, parts[2].count == 2,
              let year = Int(parts[0]), let month = Int(parts[1]), let day = Int(parts[2]), year >= 1 else { return false }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        guard let date = calendar.date(from: DateComponents(year: year, month: month, day: day)) else { return false }
        let back = calendar.dateComponents([.year, .month, .day], from: date)
        return back.year == year && back.month == month && back.day == day
    }

    /// A timestamp with an offset (`Z` or `+hh:mm`), fractional seconds optional.
    static func timestamp(_ value: String) -> Date? {
        let plain = ISO8601DateFormatter()
        plain.formatOptions = [.withInternetDateTime]
        let fractional = ISO8601DateFormatter()
        fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return plain.date(from: value) ?? fractional.date(from: value)
    }

    /// A payload timestamp: the contract's shape exactly (CONTRACT section 8): at most three fraction digits, a
    /// colon in the offset. Server-side times (`captured_at`) have more digits and use `timestamp`.
    static func payloadTimestamp(_ value: String) -> Date? {
        guard value.range(of: #"^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,3})?(Z|[+-]\d{2}:\d{2})$"#, options: .regularExpression) != nil
        else { return nil }
        return timestamp(value)
    }

    static func validURL(_ value: String) -> Bool {
        guard value.unicodeScalars.count <= 2048, let url = URL(string: value), let scheme = url.scheme?.lowercased(),
              scheme == "http" || scheme == "https", let host = url.host, !host.isEmpty else { return false }
        return !value.contains(" ") && !value.contains("\t")
    }


    // MARK: Strict shape (the device's twin of `validateActionPayload`, S1-L6)

    private static let ownerKeys: Set<String> = ["owner", "ownerid", "ownerref", "userid", "user", "uid", "accountid", "account",
                                                 "createdby", "sub", "tenant", "tenantid"]

    private static func hasOwnerField(_ json: InboxJSON, depth: Int = 0) -> Bool {
        guard depth <= 8 else { return false }
        switch json {
        case .array(let items): return items.contains { hasOwnerField($0, depth: depth + 1) }
        case .object(let object):
            return object.contains { key, value in
                ownerKeys.contains(key.lowercased().replacingOccurrences(of: "_", with: "").replacingOccurrences(of: "-", with: ""))
                    || hasOwnerField(value, depth: depth + 1)
            }
        default: return false
        }
    }

    static func only(_ json: InboxJSON?, _ allowed: [String]) -> Bool {
        guard let object = json?.object else { return false }
        return object.keys.allSatisfy(allowed.contains)
    }

    /// Objects, owner fields and unknown keys: what the server refuses before it looks at a value. Run first by every
    /// parser, so a payload with a field this build ignores is refused, not applied with the field dropped.
    static func checkShape(_ kind: InboxActionKind, _ payload: InboxJSON) throws {
        guard payload.object != nil else { throw InboxPayloadError(reason: "an action payload must be an object") }
        guard !hasOwnerField(payload) else { throw InboxPayloadError(reason: "an action payload must not name an owner") }
        guard let ids = payload["new_ids"], ids.object != nil else { throw InboxPayloadError(reason: "new_ids is required") }
        let unknown = InboxPayloadError(reason: "unknown field in \(kind.rawValue)")
        switch kind {
        case .tripAddPlans:
            guard only(payload, ["new_ids", "new_trip", "plans"]), only(ids, ["trip", "plans"]) else { throw unknown }
            if let trip = payload["new_trip"] {
                guard only(trip, ["title", "destination", "start_date", "end_date"]) else { throw InboxPayloadError(reason: "new_trip is not valid") }
            }
            for plan in payload["plans"]?.array ?? [] {
                guard only(plan, ["kind", "title", "starts_at", "ends_at", "start_date", "end_date", "place", "reference"])
                else { throw InboxPayloadError(reason: "a plan is not valid") }
            }
        case .receiptCreate:
            guard only(payload, ["new_ids", "merchant", "purchased_on", "currency", "total_minor", "items"]), only(ids, ["receipt", "items"])
            else { throw unknown }
            for row in payload["items"]?.array ?? [] {
                guard only(row, ["name", "quantity", "total_minor"]) else { throw InboxPayloadError(reason: "a receipt line is not valid") }
            }
        case .recipeCreate:
            guard only(payload, ["new_ids", "title", "source_url", "servings", "ingredients", "steps", "suggested_items"]), only(ids, ["recipe"])
            else { throw unknown }
            for row in payload["suggested_items"]?.array ?? [] {
                guard only(row, ["name", "status"]) else { throw InboxPayloadError(reason: "suggested_items is not valid") }
            }
        case .listAddLink:
            guard only(payload, ["new_ids", "url", "title", "list_hint"]), only(ids, ["item"]) else { throw unknown }
        case .tripUpdatePlans, .tripCancelPlans, .receiptRefund:
            break // `InboxReconcilePayloads.parse` checks its own shape.
        case .expenseCreate:
            guard only(payload, ["new_ids", "title", "spent_on", "currency", "amount_minor"]), only(ids, ["bill", "line"]) else { throw unknown }
        case .billDraftSplit:
            guard only(payload, ["new_ids", "merchant", "billed_on", "currency", "lines"] + billExtraKeys), only(ids, ["bill", "lines"])
            else { throw unknown }
            for row in payload["lines"]?.array ?? [] {
                guard only(row, ["name", "quantity", "total_minor"]) else { throw InboxPayloadError(reason: "a bill line is not valid") }
            }
        case .itemSave:
            guard only(payload, ["new_ids", "title", "note", "facts"]), only(ids, ["item"]) else { throw unknown }
        case .itemSetDetails:
            guard only(payload, ["new_ids", "target", "parts"]), only(ids, []), only(payload["target"], ["item", "checked"])
            else { throw unknown }
        case .listAddItems:
            guard only(payload, ["new_ids", "items", "list_hint"]), only(ids, ["items"]) else { throw unknown }
            for row in payload["items"]?.array ?? [] {
                guard only(row, ["name", "quantity", "unit"]) else { throw InboxPayloadError(reason: "an item is not valid") }
            }
        }
    }

    /// The whole of CONTRACT section 8 for any kind a payload names, as the server's `validateActionPayload`: the
    /// error, or nil. A kind outside Actions v1 is an error.
    static func validate(kind rawKind: String, payload: InboxJSON) -> InboxPayloadError? {
        guard let kind = InboxActionKind(rawValue: rawKind) else { return InboxPayloadError(reason: "unknown action kind") }
        do {
            switch kind {
            case .tripAddPlans: _ = try trip(payload)
            case .receiptCreate: _ = try receipt(payload)
            case .recipeCreate: _ = try recipe(payload)
            case .listAddLink: _ = try link(payload)
            case .tripUpdatePlans, .tripCancelPlans, .receiptRefund: _ = try InboxReconcilePayloads.parse(kind, payload)
            case .expenseCreate: _ = try expense(payload)
            case .billDraftSplit: _ = try draftSplit(payload)
            case .listAddItems: _ = try items(payload)
            case .itemSave: _ = try itemSave(payload)
            case .itemSetDetails: _ = try setDetails(payload)
            }
            return nil
        } catch let error as InboxPayloadError { return error }
        catch { return InboxPayloadError(reason: "not valid") }
    }

    /// A receipt line's count: a whole number from 1 to 99,999, whatever the payload says (S1-L4). The server may
    /// send any positive number; the device never traps on one.
    static func clampedQuantity(_ value: Double?) -> Int {
        guard let value, value.isFinite else { return 1 }
        return Int(min(max(value.rounded(), 1), 99_999))
    }

    static func uuid(_ json: InboxJSON?) -> UUID? { json?.string.flatMap { UUID(uuidString: $0) } }

    static func uuids(_ json: InboxJSON?) -> [UUID]? {
        guard let items = json?.array else { return nil }
        let ids = items.compactMap(uuid)
        return ids.count == items.count && Set(ids).count == ids.count ? ids : nil
    }

    static func text(_ json: InboxJSON?, max: Int, min: Int = 1) -> String? {
        guard let value = json?.string else { return nil }
        let length = value.unicodeScalars.count
        guard length >= min, length <= max else { return nil }
        return value
    }

    static func optionalText(_ json: InboxJSON?, max: Int) throws -> String? {
        guard let json else { return nil }
        guard let value = text(json, max: max) else { throw InboxPayloadError(reason: "text is not valid") }
        return value
    }

    static func optionalDay(_ json: InboxJSON?) throws -> String? {
        guard let json else { return nil }
        guard let value = json.string, isValidDay(value) else { throw InboxPayloadError(reason: "a date must be YYYY-MM-DD") }
        return value
    }

    private static func optionalStamp(_ json: InboxJSON?) throws -> (Date, String, Int)? {
        guard let json else { return nil }
        guard let value = json.string, let date = payloadTimestamp(value) else { throw InboxPayloadError(reason: "a time needs an offset") }
        return (date, String(value.prefix(10)), printedOffset(value))
    }

    /// The offset a payload timestamp prints, in seconds: `Z` is 0, `+09:00` is 32,400, `-03:30` is -12,600.
    static func printedOffset(_ value: String) -> Int {
        guard !value.hasSuffix("Z"), value.count >= 6 else { return 0 }
        let tail = value.suffix(6)
        let sign = tail.first == "-" ? -1 : 1
        let parts = tail.dropFirst().split(separator: ":")
        guard parts.count == 2, let hours = Int(parts[0]), let minutes = Int(parts[1]) else { return 0 }
        return sign * (hours * 3600 + minutes * 60)
    }

    static func trip(_ payload: InboxJSON) throws -> InboxTripPayload {
        try checkShape(.tripAddPlans, payload)
        guard let ids = payload["new_ids"], let planIDs = uuids(ids["plans"]), let planList = payload["plans"]?.array,
              (1...20).contains(planList.count), planIDs.count == planList.count
        else { throw InboxPayloadError(reason: "trip.add_plans needs one id per plan") }
        let tripID = uuid(ids["trip"])
        guard (ids["trip"] == nil) == (payload["new_trip"] == nil), ids["trip"] == nil || tripID != nil
        else { throw InboxPayloadError(reason: "new_trip and new_ids.trip go together") }
        var newTrip: InboxTripPayload.NewTrip?
        if let object = payload["new_trip"] {
            guard let title = text(object["title"], max: 200) else { throw InboxPayloadError(reason: "new_trip needs a title") }
            newTrip = .init(title: title, destination: try optionalText(object["destination"], max: 200),
                            startDate: try optionalDay(object["start_date"]), endDate: try optionalDay(object["end_date"]))
        }
        var plans: [InboxTripPlan] = []
        for item in planList {
            guard let kind = item["kind"]?.string, ["flight", "hotel", "train", "event", "other"].contains(kind),
                  let title = text(item["title"], max: 200) else { throw InboxPayloadError(reason: "a plan needs a kind and a title") }
            let starts = try optionalStamp(item["starts_at"]), ends = try optionalStamp(item["ends_at"])
            let startDate = try optionalDay(item["start_date"]), endDate = try optionalDay(item["end_date"])
            guard !(starts != nil && startDate != nil), !(ends != nil && endDate != nil)
            else { throw InboxPayloadError(reason: "a plan has a time or a date, not both") }
            plans.append(InboxTripPlan(kind: kind, title: title, startsAt: starts?.0, endsAt: ends?.0, startsOn: starts?.1,
                                       endsOn: ends?.1, startDate: startDate, endDate: endDate,
                                       place: try optionalText(item["place"], max: 300),
                                       reference: try optionalText(item["reference"], max: 100),
                                       startOffset: starts?.2))
        }
        return InboxTripPayload(tripID: tripID, planIDs: planIDs, newTrip: newTrip, plans: plans)
    }

    static func receipt(_ payload: InboxJSON) throws -> InboxReceiptPayload {
        try checkShape(.receiptCreate, payload)
        guard let ids = payload["new_ids"], let receiptID = uuid(ids["receipt"]), let lineIDs = uuids(ids["items"]),
              let rows = payload["items"]?.array, rows.count <= 200, rows.count == lineIDs.count,
              let merchant = text(payload["merchant"], max: 200), let day = payload["purchased_on"]?.string, isValidDay(day),
              let currency = payload["currency"]?.string, currency.unicodeScalars.count == 3, currency.allSatisfy({ $0.isASCII && $0.isUppercase }),
              let total = payload["total_minor"]?.int, total >= 0
        else { throw InboxPayloadError(reason: "receipt.create is not valid") }
        var lines: [InboxReceiptPayload.Line] = []
        for row in rows {
            guard let name = text(row["name"], max: 300), let minor = row["total_minor"]?.int, minor >= 0
            else { throw InboxPayloadError(reason: "a receipt line is not valid") }
            var quantity: Double?
            if let q = row["quantity"] {
                guard let whole = q.int, (1...999).contains(whole) else {
                    throw InboxPayloadError(reason: "quantity must be a whole number from 1 to 999")
                }
                quantity = Double(whole)
            }
            lines.append(.init(name: name, quantity: quantity, totalMinor: minor))
        }
        return InboxReceiptPayload(receiptID: receiptID, lineIDs: lineIDs, merchant: merchant, purchasedOn: day,
                                   currency: currency, totalMinor: total, lines: lines)
    }

    static func recipe(_ payload: InboxJSON) throws -> InboxRecipePayload {
        try checkShape(.recipeCreate, payload)
        guard let id = uuid(payload["new_ids"]?["recipe"]), let title = text(payload["title"], max: 300)
        else { throw InboxPayloadError(reason: "recipe.create is not valid") }
        var source: String?
        if let value = payload["source_url"] {
            guard let url = value.string, validURL(url) else { throw InboxPayloadError(reason: "source_url must be http or https") }
            source = url
        }
        var servings: Int?
        if let value = payload["servings"] {
            guard let n = value.int, (1...1000).contains(n) else { throw InboxPayloadError(reason: "servings is not valid") }
            servings = n
        }
        func lines(_ key: String) throws -> [String] {
            guard let list = payload[key]?.array, list.count <= 200 else { throw InboxPayloadError(reason: "\(key) must be text lines") }
            let strings = list.compactMap { text($0, max: 2000) }
            guard strings.count == list.count else { throw InboxPayloadError(reason: "\(key) must be text lines") }
            return strings
        }
        var suggested: [String] = []
        if let list = payload["suggested_items"] {
            guard let rows = list.array, rows.count <= 200 else { throw InboxPayloadError(reason: "suggested_items is not valid") }
            for row in rows {
                guard let name = text(row["name"], max: 200), ["on_list", "not_on_list"].contains(row["status"]?.string ?? "")
                else { throw InboxPayloadError(reason: "suggested_items is not valid") }
                suggested.append(name)
            }
        }
        return InboxRecipePayload(recipeID: id, title: title, sourceURL: source, servings: servings,
                                  ingredients: try lines("ingredients"), steps: try lines("steps"), suggested: suggested)
    }

    static func link(_ payload: InboxJSON) throws -> InboxLinkPayload {
        try checkShape(.listAddLink, payload)
        guard let id = uuid(payload["new_ids"]?["item"]), let url = payload["url"]?.string, validURL(url)
        else { throw InboxPayloadError(reason: "list.add_link is not valid") }
        return InboxLinkPayload(itemID: id, url: url, title: try optionalText(payload["title"], max: 500),
                                listHint: try optionalText(payload["list_hint"], max: 200))
    }
}

// MARK: - Fingerprints

/// A short hash of the fields a person can edit, taken when a record is inserted. Undo removes a record only if
/// its fingerprint still matches. A value from another platform (a different prefix) never matches here, so
/// that record is kept: the safe way round.
nonisolated enum InboxFingerprint {
    static let prefix = "i1:"

    static func make(_ parts: [String]) -> String {
        let data = Data(parts.joined(separator: "\u{1F}").utf8)
        let hex = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
        return prefix + String(hex.prefix(40))
    }

    private static func stamp(_ date: Date?) -> String { date.map { String(Int($0.timeIntervalSince1970)) } ?? "-" }
    private static func opt(_ value: String?) -> String { value ?? "-" }

    @MainActor static func plan(_ item: ListItem) -> String {
        make(["plan", item.name, stamp(item.startAt), stamp(item.endAt), opt(item.dayDate), opt(item.placeName),
              opt(item.bookingRef), opt(item.notes), item.costMinor.map(String.init) ?? "-", opt(item.currency)])
    }

    @MainActor static func trip(_ list: ClearList) -> String {
        make(["trip", list.name, stamp(list.eventDate), stamp(list.eventEndDate), opt(list.eventPlace)])
    }

    @MainActor static func line(_ item: ReceiptItem) -> String {
        make(["line", item.name, String(item.quantity), String(item.unitPrice), String(item.totalPrice)])
    }

    @MainActor static func receipt(_ receipt: Receipt) -> String {
        let lines = receipt.uniqueItems.sorted { $0.id.uuidString < $1.id.uuidString }
            .map { "\($0.id.uuidString.lowercased())=\(line($0))" }
        return make(["receipt", receipt.storeName, stamp(receipt.receiptDate), String(receipt.total), receipt.currency] + lines)
    }

    @MainActor static func recipe(_ recipe: Recipe) -> String {
        make(["recipe", recipe.name, opt(recipe.sourceURL), opt(recipe.servings), recipe.ingredientsJSON, recipe.instructionsJSON])
    }

    @MainActor static func savedItem(_ item: ListItem) -> String {
        make(["item", item.name, opt(item.notes), opt(item.factsJSON), item.estimatedPrice.map { String($0) } ?? "-", opt(item.link)])
    }

    @MainActor static func link(_ item: ListItem) -> String {
        make(["link", item.name, opt(item.link), opt(item.notes)])
    }
}

// MARK: - Results

nonisolated struct InboxSuggestedItem: Equatable, Sendable {
    enum Status: String, Sendable { case onList = "on_list", notOnList = "not_on_list" }
    var name: String
    var status: Status
}

nonisolated enum InboxIgnoreReason: Equatable, Sendable {
    /// The row was fetched under another account's session (or the user is signed out).
    case otherAccount
    /// A typed draft or a kind this build doesn't know: never applied.
    case notApplicable
    /// Not approved (still a proposal, or already finished).
    case notApproved
    /// A reconciling action whose target action isn't applied on this device: left unclaimed until it is.
    case targetNotApplied
}

nonisolated enum InboxApplyOutcome: Equatable, Sendable {
    /// Records written. `duplicatesSkipped` counts plans (or a recipe) that were already here.
    case applied(created: Int, duplicatesSkipped: Int, acknowledged: Bool, suggestions: [InboxSuggestedItem])
    /// The marker was already here: nothing written; the server was told (again).
    case alreadyApplied
    /// Several local trips fit: `needs_review` was sent and nothing was written.
    case sentToReview
    /// The other way to record the same payment was applied here first (an expense or a draft split of one
    /// receipt): this action was dismissed, nothing was written and it was never acknowledged as applied.
    case dismissedAlternative
    case ignored(InboxIgnoreReason)
    case failed(InboxAPIError)
    case invalidPayload(String)
}

@MainActor
struct InboxApplyResult {
    let actionID: UUID
    let outcome: InboxApplyOutcome
    /// The server's latest answer for the action, for the store to keep.
    var reply: InboxActionReply?
}

nonisolated struct InboxUndoReport: Equatable, Sendable {
    var removed: [UUID] = []
    /// Records edited since insert: "You've changed this since; it was kept."
    var kept: [UUID] = []
}

// MARK: - Pending acknowledgements

/// What an applied action must still tell the server, per account (the apply succeeded; the ack didn't).
nonisolated struct InboxPendingAcks: @unchecked Sendable {
    let defaults: UserDefaults
    let scope: String

    private var key: String { "clearlist.inbox.pendingAcks.\(scope)" }
    private func load() -> [String: [String: String]] { defaults.dictionary(forKey: key) as? [String: [String: String]] ?? [:] }

    func applied(for action: UUID) -> [String: String]? { load()[action.uuidString.lowercased()] }

    func set(_ applied: [String: String], for action: UUID) {
        var all = load()
        all[action.uuidString.lowercased()] = applied
        defaults.set(all, forKey: key)
    }

    func clear(_ action: UUID) {
        var all = load()
        all[action.uuidString.lowercased()] = nil
        defaults.set(all, forKey: key)
    }

    static func removeAll(scope: String, defaults: UserDefaults) { defaults.removeObject(forKey: "clearlist.inbox.pendingAcks.\(scope)") }
}

// MARK: - What this device applied

/// The records this device itself inserted for each action, with their fingerprints, per account. Undo removes
/// only these (S1-L5): the server's `applied_ids` is a claim by another party and is only ever intersected with
/// this. Kept after the acknowledgement; dropped with the account.
nonisolated struct InboxAppliedLedger: @unchecked Sendable {
    let defaults: UserDefaults
    let scope: String

    private var key: String { "clearlist.inbox.appliedLedger.\(scope)" }
    private func load() -> [String: [String: String]] { defaults.dictionary(forKey: key) as? [String: [String: String]] ?? [:] }

    /// nil when this device never recorded the action (an earlier build, or applied elsewhere).
    func recorded(for action: UUID) -> [String: String]? { load()[action.uuidString.lowercased()] }

    func set(_ applied: [String: String], for action: UUID) {
        var all = load()
        all[action.uuidString.lowercased()] = applied
        defaults.set(all, forKey: key)
    }

    func clear(_ action: UUID) {
        var all = load()
        all[action.uuidString.lowercased()] = nil
        defaults.set(all, forKey: key)
    }

    static func removeAll(scope: String, defaults: UserDefaults) { defaults.removeObject(forKey: "clearlist.inbox.appliedLedger.\(scope)") }
}

// MARK: - The person's trip choice

/// Where the person said an ambiguous booking belongs (the review sheet's question): one of this device's trips, or
/// a new one. Kept on this device against the action id; the applier reads it only when the trips alone can't decide.
nonisolated enum InboxTripChoice: Equatable, Sendable {
    case trip(UUID)
    case newTrip

    fileprivate var stored: String {
        switch self {
        case .trip(let id): return id.uuidString.lowercased()
        case .newTrip: return "new"
        }
    }

    fileprivate init?(stored: String) {
        if stored == "new" { self = .newTrip }
        else if let id = UUID(uuidString: stored) { self = .trip(id) }
        else { return nil }
    }
}

nonisolated struct InboxTripChoices: @unchecked Sendable {
    static let defaultsKey = "clearlist.inbox.tripChoices"
    let defaults: UserDefaults

    private func load() -> [String: String] { defaults.dictionary(forKey: Self.defaultsKey) as? [String: String] ?? [:] }

    func choice(for action: UUID) -> InboxTripChoice? { load()[action.uuidString.lowercased()].flatMap(InboxTripChoice.init(stored:)) }

    func set(_ choice: InboxTripChoice, for action: UUID) {
        var all = load()
        all[action.uuidString.lowercased()] = choice.stored
        defaults.set(all, forKey: Self.defaultsKey)
    }

    func clear(_ action: UUID) {
        var all = load()
        all[action.uuidString.lowercased()] = nil
        defaults.set(all, forKey: Self.defaultsKey)
    }
}

// MARK: - Local trip matching

/// Which local trip an action's plans belong to (PLAN decision 5). Deterministic; never a guess.
@MainActor
enum InboxTripMatcher {
    enum Resolution {
        /// File into `trip`; plans at `skip` are already on this device.
        case existing(ClearList, skip: Set<Int>)
        case createNew(skip: Set<Int>)
        case ambiguous([UUID])
        /// Every plan is already here.
        case nothingToAdd
    }

    static func normalizedReference(_ value: String) -> String { value.uppercased().filter { $0.isLetter || $0.isNumber } }

    static func normalizedWords(_ value: String) -> String {
        value.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: nil)
            .lowercased().split { !$0.isLetter && !$0.isNumber }.joined(separator: " ")
    }

    /// Personal trips this account can match: top-level itineraries on this device, not shared, archived, a
    /// template or deleted, and not another account's backup.
    static func personalTrips(in lists: [ClearList], scope: String) -> [ClearList] {
        TripTree.uniqueLists(lists.filter { list in
            !list.isDeleted && list.parentListID == nil && list.isItinerary && !list.isArchived && !list.isTemplate
                && !list.isSharedRemotely
                && (list.backupAccountScope == nil || list.backupAccountScope == AccountDataMigration.unassignedBackup
                    || list.backupAccountScope == scope)
        })
    }

    static func resolve(_ payload: InboxTripPayload, lists: [ClearList], scope: String, existingItemIDs: Set<UUID>,
                        choice: InboxTripChoice? = nil, skipsSameReference: Bool = true) -> Resolution {
        let trips = personalTrips(in: lists, scope: scope)
        let rootIDs = Set(trips.map(\.id))
        // References already on a personal trip's plans, by root.
        var referenceRoots: [String: Set<UUID>] = [:]
        for list in lists where !list.isDeleted && list.isTripNode && !list.isSharedRemotely && rootIDs.contains(list.treeRootID) {
            for item in list.items where !item.isDeleted {
                guard let ref = item.bookingRef, !ref.isEmpty else { continue }
                referenceRoots[normalizedReference(ref), default: []].insert(list.treeRootID)
            }
        }
        var skip: Set<Int> = []
        var referenceTrips: Set<UUID> = []
        for (index, plan) in payload.plans.enumerated() {
            if existingItemIDs.contains(payload.planIDs[index]) { skip.insert(index); continue }
            guard let ref = plan.reference.map(normalizedReference), !ref.isEmpty, let roots = referenceRoots[ref] else { continue }
            if skipsSameReference { skip.insert(index) }
            referenceTrips.formUnion(roots)
        }
        if skip.count == payload.plans.count { return .nothingToAdd }
        let byID = Dictionary(trips.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        // The server reuses an earlier import's trip id for a related booking (S1-M4): that trip, when it is
        // a live personal one here, is where the plans go. Never a second trip under the same id.
        if let reused = payload.tripID, let trip = byID[reused] { return .existing(trip, skip: skip) }
        if !referenceTrips.isEmpty {
            // An exact reference beats dates: the trip that already holds it.
            let found = referenceTrips.sorted { $0.uuidString < $1.uuidString }
            if found.count == 1, let trip = byID[found[0]] { return .existing(trip, skip: skip) }
            guard found.count > 1 else { return .createNew(skip: skip) }
            return chosen(choice, among: found, byID: byID, skip: skip) ?? .ambiguous(found)
        }
        let matches = trips.filter { overlapsDates($0, payload: payload, lists: lists) && namesDestination($0, payload: payload) }
        if matches.count == 1 { return .existing(matches[0], skip: skip) }
        if matches.count > 1 {
            let found = matches.map(\.id).sorted { $0.uuidString < $1.uuidString }
            return chosen(choice, among: found, byID: byID, skip: skip) ?? .ambiguous(found)
        }
        return .createNew(skip: skip)
    }

    /// The person's answer to an ambiguity, when it names one of the trips in question (or a new one).
    private static func chosen(_ choice: InboxTripChoice?, among found: [UUID], byID: [UUID: ClearList], skip: Set<Int>) -> Resolution? {
        switch choice {
        case .trip(let id)?:
            guard found.contains(id), let trip = byID[id] else { return nil }
            return .existing(trip, skip: skip)
        case .newTrip?: return .createNew(skip: skip)
        case nil: return nil
        }
    }

    /// The booking's first and last day: the new trip's range, else the plans' days.
    static func span(of payload: InboxTripPayload) -> (first: String, last: String)? {
        var days: [String] = []
        if let trip = payload.newTrip { days += [trip.startDate, trip.endDate].compactMap { $0 } }
        for plan in payload.plans { days += [plan.startsOn, plan.endsOn, plan.startDate, plan.endDate].compactMap { $0 } }
        guard let first = days.min(), let last = days.max() else { return nil }
        return (first, last)
    }

    private static func overlapsDates(_ trip: ClearList, payload: InboxTripPayload, lists: [ClearList]) -> Bool {
        guard let span = span(of: payload) else { return false }
        let days = TripTree.tripDays(rootID: trip.id, in: lists)
        guard let first = days.first, let last = days.last else { return false }
        return first <= span.last && span.first <= last
    }

    private static func namesDestination(_ trip: ClearList, payload: InboxTripPayload) -> Bool {
        guard let destination = payload.newTrip?.destination.map(normalizedWords), destination.count >= 3 else { return false }
        let haystacks = [trip.eventPlace, trip.name, trip.placeName].compactMap { $0 }.map(normalizedWords)
        return haystacks.contains { $0.contains(destination) || (!$0.isEmpty && $0.count >= 3 && destination.contains($0)) }
    }
}

// MARK: - The applier

@MainActor
final class InboxApplier {
    let api: InboxAPI
    let scope: () -> String
    let deviceID: () -> UUID
    let contextProvider: @MainActor () -> ModelContext
    let defaults: UserDefaults
    /// Whether the List Rules let this account add to a list (a chosen destination may be a shared one).
    var canAdd: (ClearList) -> Bool = { SharedListSyncEngine.shared.canAdd(to: $0) }
    /// ClearList V2: the cancel-by date and what the message said, for the plan about to be made under this id.
    var bookingStamp: (UUID) -> InboxBooking.Stamp? = { _ in nil }
    /// True when the action adds only the plans left once those already on a trip were reviewed (V2 G1): sharing their
    /// booking reference doesn't make them repeats.
    var keepsSameReference: (UUID) -> Bool = { _ in false }
    /// What each compensation removed and kept, by action id (this process).
    private(set) var undoReports: [UUID: InboxUndoReport] = [:]

    init(api: InboxAPI, scope: @escaping () -> String, deviceID: @escaping () -> UUID = { InboxDeviceID.current() },
         context: @escaping @MainActor () -> ModelContext = { ClearlistApp.sharedModelContainer.mainContext },
         defaults: UserDefaults = .standard) {
        self.api = api
        self.scope = scope
        self.deviceID = deviceID
        self.contextProvider = context
        self.defaults = defaults
    }

    // MARK: Markers

    /// Smart Inbox markers live under their own scope key, so the companion queue's launch prune
    /// (`pruneAppliedMarkers`, which compares scopes exactly) never reaches them: an Undo still works after a
    /// relaunch (S1-M3). They go with the account (`removeDeletedAccountData`).
    nonisolated static let markerScopePrefix = "inbox:"
    nonisolated static func markerScope(_ scope: String) -> String { markerScopePrefix + scope }

    func hasMarker(_ id: UUID, scope logicalScope: String) -> Bool {
        let scope = Self.markerScope(logicalScope)
        let context = contextProvider()
        let descriptor = FetchDescriptor<AppliedInboxOperation>(predicate: #Predicate { $0.operationID == id && $0.accountScope == scope })
        return ((try? context.fetchCount(descriptor)) ?? 0) > 0
    }

    func addMarker(_ id: UUID, scope: String, in context: ModelContext) {
        context.insert(AppliedInboxOperation(operationID: id, accountScope: Self.markerScope(scope)))
    }

    // MARK: Process

    /// Handles every action the store holds for the current account: applies approved ones, compensates undone
    /// ones, and sends pending acknowledgements. Rows stamped with another account are ignored without a call.
    func process(_ actions: [InboxActionRow]) async -> [InboxApplyResult] {
        let current = scope()
        var results: [InboxApplyResult] = []
        var dismissedHere: Set<UUID> = []
        let ordered = actions.sorted { ($0.ordinal ?? 0, $0.createdAt ?? "") < ($1.ordinal ?? 0, $1.createdAt ?? "") }
        let choices = InboxChoiceJournal(defaults: defaults, scope: current)
        for row in ordered {
            // A chosen destination is filed by `fileChoice` only (API_CONTRACT §15.1), never as its kind says.
            if (row.state == "approved" || row.state == "applying") && row.destination?.object != nil { continue }
            if let choice = choices.entry(row.id), row.state == "approved" || row.state == "applying" {
                // The server never holds a choice as `approved`: this one didn't land, and the item was approved some
                // other way meanwhile. With nothing filed and nothing to send, it is filed as usual.
                guard row.state == "approved", choice.applied == nil, choice.calendar == nil, !choice.unsent else { continue }
                choices.clear(row.id)
            }
            guard row.accountScope == current, current != "guest" else {
                if row.state == "approved" || row.state == "applying" {
                    results.append(InboxApplyResult(actionID: row.id, outcome: .ignored(.otherAccount)))
                }
                continue
            }
            switch row.state {
            case "approved", "applying":
                if dismissedHere.contains(row.id) { break }
                let result = await apply(row)
                results.append(result)
                if case .applied = result.outcome, let kind = InboxActionKind(rawValue: row.kind), kind.isBillAlternative {
                    for other in await dismissAlternatives(of: row, among: ordered) {
                        dismissedHere.insert(other.actionID)
                        results.append(other)
                    }
                }
            case "undone":
                if row.undoID != nil { _ = compensate(row) }
            case "applied":
                InboxPendingAcks(defaults: defaults, scope: current).clear(row.id)
            default:
                break
            }
            if scope() != current { break }
        }
        return results
    }

    // MARK: Apply

    func apply(_ row: InboxActionRow) async -> InboxApplyResult {
        func done(_ outcome: InboxApplyOutcome, _ reply: InboxActionReply? = nil) -> InboxApplyResult {
            InboxApplyResult(actionID: row.id, outcome: outcome, reply: reply)
        }
        let account = scope()
        guard account != "guest", row.accountScope == account else { return done(.ignored(.otherAccount)) }
        guard row.destination?.object == nil else { return done(.ignored(.notApproved)) }
        guard let kind = InboxActionKind(rawValue: row.kind) else { return done(.ignored(.notApplicable)) }
        let device = deviceID()
        guard row.state == "approved" || (row.state == "applying" && row.claimDevice == device) else { return done(.ignored(.notApproved)) }
        let pending = InboxPendingAcks(defaults: defaults, scope: account)

        // Applied here already (a crash or a lost ack): tell the server, write nothing.
        if hasMarker(row.id, scope: account) {
            do {
                let claim = try await api.claim(action: row.id, device: device)
                guard scope() == account else { return done(.ignored(.otherAccount)) }
                let reply = try await api.ack(action: row.id, device: device, applied: pending.applied(for: row.id) ?? [:])
                pending.clear(row.id)
                return done(.alreadyApplied, reply)
                    .withReplyIfNil(claim)
            } catch let error as InboxAPIError {
                // Applied elsewhere, or reclaimed by another device after the lease ran out: nothing left to say.
                if case .refused(let hint, _) = error, [.alreadyApplied, .claimed, .invalidState, .notFound].contains(hint) {
                    pending.clear(row.id)
                    return done(.alreadyApplied)
                }
                return done(.failed(error))
            } catch { return done(.failed(InboxAPIError.from(thrown: error))) }
        }

        // Look before claiming: an ambiguous trip goes to review, and nothing is claimed.
        let context = contextProvider()
        do {
            if kind == .tripAddPlans, row.state == "approved" {
                let payload = try InboxPayloads.trip(row.payload)
                let lists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
                if case .ambiguous = InboxTripMatcher.resolve(payload, lists: lists, scope: account,
                                                              existingItemIDs: existingItemIDs(payload.planIDs, in: context),
                                                              choice: InboxTripChoices(defaults: defaults).choice(for: row.id)) {
                    return await sendToReview(row, done: done)
                }
            } else if kind == .listAddLink, row.state == "approved" {
                let payload = try InboxPayloads.link(row.payload)
                if case .ambiguous = chooseList(for: payload, in: context) { return await sendToReview(row, done: done) }
            } else if kind == .listAddItems {
                let payload = try InboxPayloads.items(row.payload)
                // No list is named and none was picked: the person is asked (the row's question), nothing is written.
                if row.state == "approved",
                   case .needsAnswer = InboxListMatcher.resolve(payload, lists: (try? context.fetch(FetchDescriptor<ClearList>())) ?? [],
                                                                scope: account,
                                                                choice: InboxListChoices(defaults: defaults).choice(for: row.id)) {
                    return await sendToReview(row, done: done)
                }
            } else if kind.isBillAlternative {
                try validate(kind, row.payload)
                // The other way to record this payment made the bill first: this one is dismissed, never applied.
                if Self.alternativeExists(for: kind, payload: row.payload, in: context) {
                    return await dismissAlternative(row.id, version: row.version, done: done)
                }
            } else if kind.isReconciling {
                let payload = try InboxReconcilePayloads.parse(kind, row.payload)
                if row.state == "approved" {
                    let applied = hasMarker(payload.targetAction, scope: account)
                    let allowed = InboxReconcileWriter.allowedIDs(payload, defaults: defaults, scope: account)
                    switch InboxReconcileWriter.readiness(payload, targetApplied: applied, allowed: allowed, scope: account, in: context) {
                    case .ready: break
                    case .waiting: return done(.ignored(.targetNotApplied))
                    case .review(let note):
                        var report = InboxReconcileReport()
                        report.review = note
                        InboxReconcileReports(defaults: defaults, scope: account).set(report, for: row.id)
                        return await sendToReview(row, done: done)
                    }
                }
            } else {
                try validate(kind, row.payload)
            }
        } catch let error as InboxPayloadError {
            return done(.invalidPayload(error.reason))
        } catch { return done(.invalidPayload("not valid")) }

        // Claim: the answer's payload is the one to apply.
        let claimed: InboxActionReply
        do { claimed = try await api.claim(action: row.id, device: device) }
        catch { return done(.failed(InboxAPIError.from(thrown: error))) }
        guard scope() == account else { return done(.ignored(.otherAccount), claimed) }
        // The claim's answer must be this action, leased to this device, and of a kind this build applies (S1-L6).
        guard claimed.action.id == row.id, claimed.action.state == "applying", claimed.action.claimDevice == device,
              let claimedKind = InboxActionKind(rawValue: claimed.action.kind), claimedKind == kind
        else { return done(.failed(.malformed), claimed) }

        let written: Written
        do { written = try write(claimedKind, payload: claimed.action.payload, actionID: row.id, scope: account, in: context) }
        catch let error as InboxPayloadError { return done(.invalidPayload(error.reason), claimed) }
        catch let failure as WriteFailure {
            context.undoUnsaved()
            switch failure {
            case .ambiguous: return done(.failed(.refused(.invalidState, details: nil)), claimed)
            case .save: return done(.failed(.offline), claimed)
            case .alternative: return await dismissAlternative(row.id, version: claimed.action.version, done: done)
            }
        } catch { context.undoUnsaved(); return done(.failed(.offline), claimed) }

        // Saved with the marker. Now say so.
        pending.set(written.fingerprints, for: row.id)
        do {
            let acked = try await api.ack(action: row.id, device: device, applied: written.fingerprints)
            pending.clear(row.id)
            return done(.applied(created: written.created, duplicatesSkipped: written.duplicates, acknowledged: true,
                                 suggestions: written.suggestions), acked)
        } catch let error as InboxAPIError {
            if case .refused(let hint, _) = error, [.claimed, .alreadyApplied, .invalidState, .notFound].contains(hint) { pending.clear(row.id) }
            return done(.applied(created: written.created, duplicatesSkipped: written.duplicates, acknowledged: false,
                                 suggestions: written.suggestions), nil)
        } catch {
            return done(.applied(created: written.created, duplicatesSkipped: written.duplicates, acknowledged: false,
                                 suggestions: written.suggestions), nil)
        }
    }

    func sendToReview(_ row: InboxActionRow, done: (InboxApplyOutcome, InboxActionReply?) -> InboxApplyResult) async -> InboxApplyResult {
        do {
            let reply = try await api.decide(action: row.id, .needsReview, version: row.version)
            return done(.sentToReview, reply)
        } catch { return done(.failed(InboxAPIError.from(thrown: error)), nil) }
    }

    private func validate(_ kind: InboxActionKind, _ payload: InboxJSON) throws {
        switch kind {
        case .tripAddPlans: _ = try InboxPayloads.trip(payload)
        case .receiptCreate: _ = try InboxPayloads.receipt(payload)
        case .recipeCreate: _ = try InboxPayloads.recipe(payload)
        case .listAddLink: _ = try InboxPayloads.link(payload)
        case .tripUpdatePlans, .tripCancelPlans, .receiptRefund: _ = try InboxReconcilePayloads.parse(kind, payload)
        case .expenseCreate: _ = try InboxPayloads.expense(payload)
        case .billDraftSplit: _ = try InboxPayloads.draftSplit(payload)
        case .listAddItems: _ = try InboxPayloads.items(payload)
        case .itemSave: _ = try InboxPayloads.itemSave(payload)
        case .itemSetDetails: _ = try InboxPayloads.setDetails(payload)
        }
    }

    // MARK: Writing

    struct Written {
        var fingerprints: [String: String] = [:]
        var created = 0
        var duplicates = 0
        var suggestions: [InboxSuggestedItem] = []
        var report: InboxReconcileReport?
    }

    enum WriteFailure: Error { case ambiguous, save, alternative }

    /// All the records and the marker, in one save.
    private func write(_ kind: InboxActionKind, payload: InboxJSON, actionID: UUID, scope: String, in context: ModelContext) throws -> Written {
        var written = Written()
        switch kind {
        case .tripAddPlans: written = try writeTrip(try InboxPayloads.trip(payload), scope: scope, actionID: actionID, in: context)
        case .receiptCreate: written = try writeReceipt(try InboxPayloads.receipt(payload), in: context)
        case .recipeCreate: written = try writeRecipe(try InboxPayloads.recipe(payload), in: context)
        case .listAddLink: written = try writeLink(try InboxPayloads.link(payload), in: context)
        case .expenseCreate: written = try writeExpense(try InboxPayloads.expense(payload), in: context)
        case .billDraftSplit: written = try writeDraftSplit(try InboxPayloads.draftSplit(payload), in: context)
        case .listAddItems: written = try writeItems(try InboxPayloads.items(payload), actionID: actionID, scope: scope, in: context)
        case .itemSave, .itemSetDetails: throw WriteFailure.ambiguous   // chosen by the person, never applied as they stand
        case .tripUpdatePlans, .tripCancelPlans, .receiptRefund:
            let parsed = try InboxReconcilePayloads.parse(kind, payload)
            // Only ids the target action's own apply recorded here (P1-L1); without a record, nothing is touched.
            let allowed = InboxReconcileWriter.allowedIDs(parsed, defaults: defaults, scope: scope) ?? []
            let outcome = InboxReconcileWriter.write(parsed, allowed: allowed, scope: scope, in: context)
            written.fingerprints = outcome.fingerprints
            written.created = outcome.created
            written.duplicates = outcome.already
            written.report = outcome.report
        }
        addMarker(actionID, scope: scope, in: context)
        let reports = InboxReconcileReports(defaults: defaults, scope: scope)
        let ledger = InboxAppliedLedger(defaults: defaults, scope: scope)
        if let report = written.report { reports.set(report, for: actionID) }
        ledger.set(written.fingerprints, for: actionID)
        do { try context.save() } catch {
            if written.report != nil { reports.clear(actionID) }
            ledger.clear(actionID)
            throw WriteFailure.save
        }
        return written
    }

    func existingItemIDs(_ ids: [UUID], in context: ModelContext) -> Set<UUID> {
        var found: Set<UUID> = []
        for id in ids {
            let descriptor = FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == id })
            if ((try? context.fetchCount(descriptor)) ?? 0) > 0 { found.insert(id) }
        }
        return found
    }

    // trip.add_plans

    private func writeTrip(_ payload: InboxTripPayload, scope: String, actionID: UUID, in context: ModelContext) throws -> Written {
        var written = Written()
        let lists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        let resolution = InboxTripMatcher.resolve(payload, lists: lists, scope: scope,
                                                  existingItemIDs: existingItemIDs(payload.planIDs, in: context),
                                                  choice: InboxTripChoices(defaults: defaults).choice(for: actionID),
                                                  skipsSameReference: !keepsSameReference(actionID))
        let root: ClearList
        let skip: Set<Int>
        switch resolution {
        case .nothingToAdd:
            written.duplicates = payload.plans.count
            return written
        case .ambiguous:
            throw WriteFailure.ambiguous
        case .existing(let trip, let skipped):
            root = trip
            skip = skipped
        case .createNew(let skipped):
            skip = skipped
            root = makeTrip(payload, in: context, idTaken: lists.contains { $0.id == payload.tripID })
            written.created += 1
            // Only an id the server allocated is acknowledged; a trip made under a fresh id (the reused one
            // belongs to a shared, archived or other record) has none, so Undo leaves it alone.
            if let id = payload.tripID, root.id == id { written.fingerprints[id.uuidString.lowercased()] = InboxFingerprint.trip(root) }
        }
        addPlans(payload, to: root, skip: skip, lists: lists, written: &written, in: context)
        return written
    }

    /// The payload's plans, but those in `skip`, on the trip `root`.
    func addPlans(_ payload: InboxTripPayload, to root: ClearList, skip: Set<Int>, lists: [ClearList],
                  written: inout Written, in context: ModelContext) {
        let tree = TripTree.tree(rootID: root.id, in: lists + [root])
        let zone = TripTree.zone(of: root, in: tree)
        var days: Set<String> = []
        var added: [(UUID, ListItem)] = []
        for (index, plan) in payload.plans.enumerated() {
            if skip.contains(index) { written.duplicates += 1; continue }
            guard let item = makePlan(plan, id: payload.planIDs[index], in: root, zone: zone, context: context) else { continue }
            if let day = item.dayDate { days.insert(day) }
            added.append((payload.planIDs[index], item))
        }
        for day in days { TripPlanEdits.normalize(day: day, in: root) }
        root.markAsUpdated()
        for (id, item) in added {
            written.fingerprints[id.uuidString.lowercased()] = InboxFingerprint.plan(item)
            written.created += 1
        }
    }

    func makeTrip(_ payload: InboxTripPayload, in context: ModelContext, idTaken: Bool = false) -> ClearList {
        let draft = payload.newTrip
        let title = ServerBounds.text((draft?.title ?? "Imported plans").trimmingCharacters(in: .whitespacesAndNewlines),
                                      limit: ServerBounds.nameLength)
        let trip = TripTreeEdits.newTrip(named: title.isEmpty ? "Imported plans" : title, in: context)
        if let id = payload.tripID, !idTaken { trip.id = id }
        let span = InboxTripMatcher.span(of: payload)
        let first = draft?.startDate ?? span?.first, last = draft?.endDate ?? span?.last
        let zone = TimeZone.autoupdatingCurrent
        if let first, let start = TripTime.noon(day: first, zone: zone) {
            trip.eventDate = start
            if let last, last > first { trip.eventEndDate = TripTime.noon(day: last, zone: zone) }
        }
        if let destination = draft?.destination.map({ ServerBounds.text($0, limit: ServerBounds.nameLength) }), !destination.isEmpty {
            trip.eventPlace = destination
        }
        return trip
    }

    /// One plan. A time prints a time; a date alone makes an untimed plan on that day: no midnight is invented.
    func makePlan(_ plan: InboxTripPlan, id: UUID, in stop: ClearList, zone: TimeZone, context: ModelContext) -> ListItem? {
        let name = ServerBounds.text(plan.title.trimmingCharacters(in: .whitespacesAndNewlines), limit: ServerBounds.nameLength)
            .trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else { return nil }
        let item = ListItem(id: id, name: name, emoji: "", quantity: 1, unit: "each", category: .other, sortOrder: stop.nextSortOrder)
        if plan.startsAt != nil {
            let times = ServerBounds.planTimes(start: plan.startsAt.flatMap(ServerBounds.epochSeconds),
                                               end: plan.endsAt.flatMap(ServerBounds.epochSeconds), duration: nil)
            item.startAt = times.start.map { Date(timeIntervalSince1970: TimeInterval($0)) }
            item.endAt = times.end.map { Date(timeIntervalSince1970: TimeInterval($0)) }
            item.dayDate = item.startAt.flatMap { ServerBounds.dayDate(TripTime.localDate($0, zone: zone)) }
                ?? ServerBounds.dayDate(plan.startsOn)
            // A booking in another zone than the trip's: the plan keeps the day it prints (its `starts_at` carries the
            // offset), not the day the same instant falls on in the trip's zone (S2-11).
            if let printed = plan.startOffset, let epoch = item.startAt.map(TripTime.epoch),
               printed != TripTime.offset(zone, at: epoch), let day = ServerBounds.dayDate(plan.startsOn) {
                item.dayDate = day
            }
        } else {
            item.dayDate = ServerBounds.dayDate(plan.startDate ?? plan.endDate)
            if let end = plan.endDate, let start = plan.startDate, end > start {
                item.notes = "Until \(end)"
            }
        }
        if let place = plan.place { item.placeName = ServerBounds.text(place, limit: ServerBounds.nameLength) }
        item.bookingRef = ServerBounds.bookingRef(plan.reference)
        if let stamp = bookingStamp(id) {
            if let cancelBy = stamp.cancelBy { item.cancelByText = cancelBy }
            // The price the confirmation printed (§15.1). The item is new, so there is none of the person's to keep.
            if let minor = stamp.said?.facts.costMinor, let code = stamp.said?.facts.currency, !code.isEmpty, item.costMinor == nil {
                (item.costMinor, item.currency) = (minor, code)
            }
            item.bookingSaid = stamp.said
        }
        if let day = item.dayDate {
            let others = TripPlanEdits.plans(of: stop).filter { $0.dayDate == day }
            item.sortOrder = (others.map(\.sortOrder).max() ?? -1) + 1
        }
        context.insert(item)
        stop.items.append(item)
        return item
    }

    // receipt.create

    private func writeReceipt(_ payload: InboxReceiptPayload, in context: ModelContext) throws -> Written {
        var written = Written()
        let receiptID = payload.receiptID
        let existing = FetchDescriptor<Receipt>(predicate: #Predicate { $0.id == receiptID })
        if ((try? context.fetchCount(existing)) ?? 0) > 0 { written.duplicates = 1; return written }
        let digits = CurrencyFormat.fractionDigits(for: payload.currency)
        let scale = pow(10.0, Double(digits))
        let date = TripTime.noon(day: payload.purchasedOn, zone: .autoupdatingCurrent) ?? Date()
        let receipt = Receipt(storeName: ServerBounds.text(payload.merchant, limit: ServerBounds.billMerchantLength),
                              receiptDate: date, total: Double(payload.totalMinor) / scale, currency: payload.currency)
        receipt.id = receiptID
        context.insert(receipt)
        for (index, line) in payload.lines.enumerated() {
            let quantity = InboxPayloads.clampedQuantity(line.quantity)
            let total = Double(line.totalMinor) / scale
            let item = ReceiptItem(name: ServerBounds.text(line.name, limit: ServerBounds.nameLength),
                                   quantity: quantity, unitPrice: total / Double(quantity), totalPrice: total)
            item.id = payload.lineIDs[index]
            context.insert(item)
            receipt.items.append(item)
        }
        written.created = 1
        written.fingerprints[receiptID.uuidString.lowercased()] = InboxFingerprint.receipt(receipt)
        for item in receipt.uniqueItems { written.fingerprints[item.id.uuidString.lowercased()] = InboxFingerprint.line(item) }
        return written
    }

    // recipe.create

    private func writeRecipe(_ payload: InboxRecipePayload, in context: ModelContext) throws -> Written {
        var written = Written()
        let recipeID = payload.recipeID
        let byID = FetchDescriptor<Recipe>(predicate: #Predicate { $0.id == recipeID })
        if ((try? context.fetchCount(byID)) ?? 0) > 0 { written.duplicates = 1; return written }
        // A recipe with the same source link is already here.
        if let source = payload.sourceURL.map(Self.normalizedURL) {
            let all = (try? context.fetch(FetchDescriptor<Recipe>())) ?? []
            if all.contains(where: { !$0.isDeleted && $0.sourceURL.map(Self.normalizedURL) == source }) {
                written.duplicates = 1
                written.suggestions = Self.markSuggestions(payload.suggested, lists: (try? context.fetch(FetchDescriptor<ClearList>())) ?? [])
                return written
            }
        }
        let recipe = Recipe(name: ServerBounds.text(payload.title, limit: ServerBounds.nameLength), sourceURL: payload.sourceURL,
                            servings: payload.servings.map(String.init), ingredients: payload.ingredients, instructions: payload.steps)
        recipe.id = recipeID
        context.insert(recipe)
        written.created = 1
        written.fingerprints[recipeID.uuidString.lowercased()] = InboxFingerprint.recipe(recipe)
        written.suggestions = Self.markSuggestions(payload.suggested, lists: (try? context.fetch(FetchDescriptor<ClearList>())) ?? [])
        return written
    }

    static func normalizedURL(_ value: String) -> String {
        var text = value.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        while text.hasSuffix("/") { text.removeLast() }
        return text
    }

    /// Each suggested name, marked against the lists as they are now: on a list (an unchecked item of an
    /// everyday personal or shared list, by canonical name) or not. The server's marks are only a hint, and
    /// nothing is ever "in the pantry".
    static func markSuggestions(_ names: [String], lists: [ClearList]) -> [InboxSuggestedItem] {
        var onList: Set<String> = []
        for list in lists where !list.isDeleted && list.isEverydayList && !list.isGroup && !list.isTemplate {
            for item in list.items where !item.isDeleted && !item.isChecked { onList.insert(ProductName.canonical(item.name)) }
        }
        return names.map { name in
            InboxSuggestedItem(name: name, status: onList.contains(ProductName.canonical(name)) ? .onList : .notOnList)
        }
    }

    // list.add_link

    private enum ListChoice { case list(ClearList), none, ambiguous }

    /// The list named by the hint (exactly one personal everyday list), else none. Several is ambiguous.
    private func chooseList(for payload: InboxLinkPayload, in context: ModelContext) -> ListChoice {
        let lists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
        guard let hint = payload.listHint.map(InboxTripMatcher.normalizedWords), !hint.isEmpty else { return .none }
        let matches = lists.filter {
            !$0.isDeleted && $0.isEverydayList && !$0.isGroup && !$0.isTemplate && !$0.isSharedRemotely && !$0.isItinerary
                && InboxTripMatcher.normalizedWords($0.name) == hint
        }
        if matches.count == 1 { return .list(matches[0]) }
        return matches.isEmpty ? .none : .ambiguous
    }

    static let savedLinksName = "Saved Links"

    private func writeLink(_ payload: InboxLinkPayload, in context: ModelContext) throws -> Written {
        var written = Written()
        let itemID = payload.itemID
        if ((try? context.fetchCount(FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == itemID }))) ?? 0) > 0 {
            written.duplicates = 1
            return written
        }
        let target: ClearList
        switch chooseList(for: payload, in: context) {
        case .list(let list): target = list
        case .ambiguous: throw WriteFailure.ambiguous
        case .none:
            let lists = (try? context.fetch(FetchDescriptor<ClearList>())) ?? []
            if let saved = lists.first(where: {
                !$0.isDeleted && $0.isEverydayList && !$0.isSharedRemotely && !$0.isItinerary && $0.name == Self.savedLinksName
            }) {
                target = saved
            } else {
                let list = ClearList(name: Self.savedLinksName, emoji: "🔗", listType: .general)
                AccountDataMigration.bindNewPersonalList(list)
                context.insert(list)
                target = list
            }
        }
        return writeLink(payload, to: target, in: context)
    }

    /// The link as an item on `target`.
    func writeLink(_ payload: InboxLinkPayload, to target: ClearList, in context: ModelContext) -> Written {
        var written = Written()
        let itemID = payload.itemID
        let link = ServerBounds.link(payload.url)
        if let link, target.items.contains(where: { !$0.isDeleted && $0.link.map(Self.normalizedURL) == Self.normalizedURL(link) }) {
            written.duplicates = 1
            return written
        }
        let host = URL(string: payload.url)?.host ?? payload.url
        let name = ServerBounds.text((payload.title ?? host).trimmingCharacters(in: .whitespacesAndNewlines), limit: ServerBounds.nameLength)
        let item = ListItem(id: itemID, name: name.isEmpty ? host : name, emoji: "", quantity: 1, unit: "each",
                            category: .other, sortOrder: target.nextSortOrder)
        item.link = link
        context.insert(item)
        target.items.append(item)
        target.markAsUpdated()
        written.created = 1
        written.fingerprints[itemID.uuidString.lowercased()] = InboxFingerprint.link(item)
        return written
    }

    // MARK: Undo (compensation)

    /// The ids a creating action's payload allocates (`new_ids`); nil when the payload doesn't parse.
    private static func createdIDs(of kind: InboxActionKind, _ payload: InboxJSON) -> Set<UUID>? {
        switch kind {
        case .tripAddPlans: return (try? InboxPayloads.trip(payload)).map { Set($0.planIDs + [$0.tripID].compactMap { $0 }) }
        case .receiptCreate: return (try? InboxPayloads.receipt(payload)).map { Set([$0.receiptID] + $0.lineIDs) }
        case .recipeCreate: return (try? InboxPayloads.recipe(payload)).map { [$0.recipeID] }
        case .listAddLink: return (try? InboxPayloads.link(payload)).map { [$0.itemID] }
        case .itemSave: return (try? InboxPayloads.itemSave(payload)).map { [$0.itemID] }
        case .itemSetDetails: return []
        case .expenseCreate: return (try? InboxPayloads.expense(payload)).map { [$0.billID, $0.lineID] }
        case .billDraftSplit: return (try? InboxPayloads.draftSplit(payload)).map { Set([$0.billID] + $0.lineIDs) }
        case .listAddItems: return (try? InboxPayloads.items(payload)).map { Set($0.itemIDs) }
        case .tripUpdatePlans, .tripCancelPlans: return []
        case .receiptRefund:
            guard let parsed = try? InboxReconcilePayloads.parse(kind, payload), case .refund(let refund) = parsed.detail else { return nil }
            return [refund.line]
        }
    }

    /// Removes what an undone action's apply inserted on this device, only where the fingerprint still matches,
    /// and marks the compensation under `undo_id`. nil when this device never applied the action, or already
    /// compensated it.
    @discardableResult
    func compensate(_ row: InboxActionRow) -> InboxUndoReport? {
        let account = scope()
        guard account != "guest", row.accountScope == account, let undoID = row.undoID, row.state == "undone",
              hasMarker(row.id, scope: account), !hasMarker(undoID, scope: account) else { return nil }
        let context = contextProvider()
        var report = InboxUndoReport()
        let kind = InboxActionKind(rawValue: row.kind)
        // Only what this device recorded for this action, and only ids the payload names (S1-L5). The server's
        // `applied_ids` is read for its fingerprints but never widens the set. Without a local record (an earlier
        // build), the payload's `new_ids` is the bound.
        let ledger = InboxAppliedLedger(defaults: defaults, scope: account).recorded(for: row.id)
        let named = kind.flatMap { Self.createdIDs(of: $0, row.payload) }
        let serverApplied = row.appliedIDs ?? [:]
        let recorded: [(id: UUID, fingerprint: String)] = serverApplied.compactMap { key, value in
            guard let id = UUID(uuidString: key), let value, named?.contains(id) == true else { return nil }
            guard let ledger else { return (id, value) }
            guard let mine = ledger[id.uuidString.lowercased()] else { return nil }
            return (id, mine)
        }.sorted { $0.id.uuidString < $1.id.uuidString }

        func fetch<T: PersistentModel>(_ descriptor: FetchDescriptor<T>) -> T? { (try? context.fetch(descriptor))?.first }
        // A reconciling action changed existing records: put back only what its apply wrote, under the guards.
        if let kind = InboxActionKind(rawValue: row.kind), kind.isReconciling {
            guard let payload = try? InboxReconcilePayloads.parse(kind, row.payload) else { return nil }
            let reports = InboxReconcileReports(defaults: defaults, scope: account)
            let fingerprints = Dictionary(uniqueKeysWithValues: recorded.map { ($0.id.uuidString.lowercased(), $0.fingerprint) })
            report = InboxReconcileWriter.compensate(payload, report: reports.report(for: row.id), recorded: fingerprints, in: context)
            addMarker(undoID, scope: account, in: context)
            do { try context.save() } catch { context.undoUnsaved(); return nil }
            undoReports[row.id] = report
            return report
        }
        // Plans, links, receipts and recipes first; a trip last, and only if nothing else is left in it. Each kind
        // removes only the model types it creates.
        if kind == .itemSetDetails {
            guard takeBackDetails(row, scope: account, in: context) else { return nil }
            addMarker(undoID, scope: account, in: context)
            do { try context.save() } catch { context.undoUnsaved(); return nil }
            undoReports[row.id] = report
            return report
        }
        let mayItem = kind == .tripAddPlans || kind == .listAddLink || kind == .listAddItems || kind == .itemSave
        let mayTrip = kind == .tripAddPlans
        var trips: [(UUID, String, ClearList)] = []
        for (id, fingerprint) in recorded {
            if mayItem, let item = fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == id })) {
                let current: String
                if kind == .listAddItems { current = InboxFingerprint.shoppingItem(item) }
                else if kind == .itemSave { current = InboxFingerprint.savedItem(item) }
                else { current = (item.link != nil && item.list?.isTripNode != true) ? InboxFingerprint.link(item) : InboxFingerprint.plan(item) }
                if current == fingerprint { context.delete(item); report.removed.append(id) } else { report.kept.append(id) }
            } else if kind == .receiptCreate, let receipt = fetch(FetchDescriptor<Receipt>(predicate: #Predicate { $0.id == id })) {
                if InboxFingerprint.receipt(receipt) == fingerprint { context.delete(receipt); report.removed.append(id) }
                else { report.kept.append(id) }
            } else if kind == .recipeCreate, let recipe = fetch(FetchDescriptor<Recipe>(predicate: #Predicate { $0.id == id })) {
                if InboxFingerprint.recipe(recipe) == fingerprint { context.delete(recipe); report.removed.append(id) }
                else { report.kept.append(id) }
            } else if kind?.isBillAlternative == true, let bill = fetch(FetchDescriptor<Bill>(predicate: #Predicate { $0.id == id })) {
                if InboxFingerprint.bill(bill) == fingerprint, !Self.hasSettlements(billID: id, in: context) { context.delete(bill); report.removed.append(id) }
                else { report.kept.append(id) }
            } else if mayTrip, let list = fetch(FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == id })) {
                trips.append((id, fingerprint, list))
            }
        }
        for (id, fingerprint, trip) in trips {
            let remaining = trip.items.contains { !$0.isDeleted } || !TripTree.children(of: trip.id, in: (try? context.fetch(FetchDescriptor<ClearList>())) ?? []).isEmpty
            if InboxFingerprint.trip(trip) == fingerprint, !remaining { context.delete(trip); report.removed.append(id) }
            else { report.kept.append(id) }
        }
        addMarker(undoID, scope: account, in: context)
        do { try context.save() } catch { context.undoUnsaved(); return nil }
        undoReports[row.id] = report
        return report
    }
}

private extension InboxApplyResult {
    /// Keeps the claim's reply when an ack gave none.
    func withReplyIfNil(_ claim: InboxActionReply) -> InboxApplyResult {
        InboxApplyResult(actionID: actionID, outcome: outcome, reply: reply ?? claim)
    }
}
