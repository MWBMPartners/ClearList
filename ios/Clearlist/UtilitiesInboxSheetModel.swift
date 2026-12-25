//
//  UtilitiesInboxSheetModel.swift
//  Clearlist
//
//  What the Smart Inbox sheet says, with no views in it (S1-12), so it can be tested: whether the toolbar icon
//  shows, its badge, how a row groups, how its status reads, the one-line notes for holds, the destination and the
//  fields of each proposed action, and how a person's edits become a corrected payload (CONTRACT section 8).
//
//  • The badge is the unresolved count and nothing else; 0 shows no number.
//  • Statuses are honest: "Saved on Device" is not "Received" is not "Organised".
//  • An edit is checked the way the server checks a correction, so a refusal is rare and never a surprise.
//  Android: `feature/inbox` (S1-12 twin).
//

import Foundation

/// One line of a proposed action: a label, its value and (when the person can change it) the key an edit uses.
nonisolated struct InboxField: Identifiable, Equatable, Sendable {
    let id: String
    var label: String
    var value: String
    var isEditable: Bool
}

nonisolated enum InboxEditError: Error, Equatable, Sendable {
    case empty(String)
    case tooLong(String)
    case badDate
    case badNumber(String)

    /// A plain sentence, sentence case.
    var message: String {
        switch self {
        case .empty(let label): return "\(label) can't be empty."
        case .tooLong(let label): return "\(label) is too long."
        case .badDate: return "Use a date like 2026-12-17."
        case .badNumber(let label): return "\(label) needs a whole number."
        }
    }
}

/// How the sheet lays rows out.
nonisolated enum InboxRowGroup: Int, CaseIterable, Sendable {
    /// A question about where something goes, grouped so it doesn't interrupt.
    case questions
    case needsYou
    case onItsWay
    case organised

    var title: String {
        switch self {
        case .questions: return "Questions"
        case .needsYou: return "Needs You"
        case .onItsWay: return "On Its Way"
        case .organised: return "Organised"
        }
    }
}

nonisolated enum InboxSheetModel {
    // MARK: Toolbar

    /// The icon shows once smart filing is on, or once the inbox holds anything (a row that arrived on another
    /// device keeps it reachable). Someone who never turned it on sees today's toolbar.
    static func showsToolbarButton(smartFilingEnabled: Bool, rowCount: Int) -> Bool { smartFilingEnabled || rowCount > 0 }

    /// The number on the icon: nothing at 0, "99+" past 99.
    static func badge(_ unresolved: Int) -> String? {
        guard unresolved > 0 else { return nil }
        return unresolved > 99 ? "99+" : String(unresolved)
    }

    static let buttonLabel = "Inbox"

    /// What VoiceOver reads after the icon's name ("3 need you"), nil when nothing waits.
    static func buttonValue(unresolved: Int) -> String? {
        guard unresolved > 0 else { return nil }
        return "\(unresolved) need\(unresolved == 1 ? "s" : "") you"
    }

    // MARK: Source

    static func channelLabel(_ channel: String?) -> String {
        switch channel {
        case "ios_share": return "Share Sheet"
        case "ios_app": return "ClearList"
        case "ios_shortcut": return "Shortcut"
        case "ios_safari": return "Safari"
        case "android_share", "android_app": return "Android"
        case "email": return "Email"
        case "test_synthetic": return "Test"
        default: return "ClearList"
        }
    }

    static func capturedDate(_ row: InboxRow) -> Date? { row.capturedAt.flatMap(InboxPayloads.timestamp) }

    /// "Safari · 5 minutes ago", else just the channel.
    static func sourceLine(_ row: InboxRow, now: Date = Date()) -> String {
        let channel = channelLabel(row.channel)
        guard let date = capturedDate(row) else { return channel }
        let formatter = RelativeDateTimeFormatter()
        formatter.unitsStyle = .full
        return "\(channel) · \(formatter.localizedString(for: date, relativeTo: now))"
    }

    /// The item's own name: a title, else the address, else a text preview, else what kind it is.
    static func title(_ row: InboxRow) -> String {
        for candidate in [row.title, row.url, row.textPreview] {
            if let text = candidate?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty { return String(text.prefix(120)) }
        }
        switch row.kind {
        case "file": return "A document"
        case "url": return "A link"
        case "text": return "Some text"
        default: return "Something you sent"
        }
    }

    // MARK: Status

    /// The device and server statuses in one word each, never claiming more than is known.
    static func statusLabel(_ row: InboxRow) -> String {
        if let status = row.status {
            if row.serverStatus == "ready" { return "Organising" }
            // Reading is stopped for everyone just now (the server's `ai_paused`): it is kept and read when reading starts
            // again, with nothing for the person to do. OWNER REVIEW. Android: InboxSheetModel.statusLabel.
            if status == .queued, row.lastError == "ai_paused" { return "Waiting: Reading Is Paused" }
            return status.label
        }
        switch row.serverStatus {
        case "ready": return "Organising"
        case "duplicate": return "Already Have It"
        case "dismissed": return "Dismissed"
        case "undone": return "Undone"
        default: return "Received"
        }
    }

    /// One plain line for a hold, or for a capture with nothing to decide, or nil. Quota and consent say what to do about it.
    static func holdNote(_ row: InboxRow) -> String? {
        switch row.status {
        case .quotaHeld?: return "You've used this month's Smart Inbox reading. It'll carry on when your allowance renews."
        case .consentHeld?: return "ClearList needs your OK to read what you send. Turn it on in Settings under Smart Inbox."
        case .failed?: return row.isLocalOnly ? "This didn't reach ClearList. It'll try again when you're online." : "ClearList couldn't read this."
        case .localPending?: return "Saved on this device. It hasn't reached ClearList yet."
        // OWNER REVIEW: the words. Nothing was proposed, whatever the reason.
        case .needsReview? where row.canDismiss: return "Nothing to add was found."
        default: return nil
        }
    }

    // MARK: Grouping

    /// How long something decided stays in the inbox, with its Undo.
    static let decidedStays: TimeInterval = 24 * 3_600

    /// nil hides the row: a dismissed, undone or duplicate import has nothing left to review, nor has one decided a day ago.
    static func group(of row: InboxRow, now: Date = Date()) -> InboxRowGroup? {
        switch row.serverStatus {
        case "dismissed", "undone", "duplicate": return nil
        default: break
        }
        if row.actions.contains(where: { $0.state == "proposed" && (question(of: $0) != nil || reconcileQuestion(of: $0) != nil) }) { return .questions }
        // A choice of the calendar alone that was never saved waits for the person too.
        let awaitsCalendar = row.actions.contains { $0.state == "applying" && $0.chosen?.calendar == true && $0.chosen?.kind == nil }
        if row.hasProposal || row.isUnresolved || awaitsCalendar { return .needsYou }
        if row.status == .filed || row.actions.contains(where: { $0.state == "applied" }) {
            let decided = (row.resolvedAt ?? row.actions.filter { $0.state == "applied" }.compactMap(\.updatedAt).max()).flatMap(InboxPayloads.timestamp)
            let isOver = decided.map { now.timeIntervalSince($0) > decidedStays } ?? false
            // What was filed without asking can be undone here for the week it is listed.
            return isOver && filedByItself([row], now: now).isEmpty ? nil : .organised
        }
        return .onItsWay
    }

    static func grouped(_ rows: [InboxRow], now: Date = Date()) -> [(group: InboxRowGroup, rows: [InboxRow])] {
        InboxRowGroup.allCases.compactMap { group in
            let members = rows.filter { self.group(of: $0, now: now) == group }
            return members.isEmpty ? nil : (group, members)
        }
    }

    // MARK: Actions

    /// What VoiceOver reads for a whole capture's Dismiss, so two of them can be told apart. OWNER REVIEW: the words.
    static func dismissLabel(_ row: InboxRow) -> String { "Dismiss \(title(row))" }

    static func canUndo(_ action: InboxActionRow) -> Bool { action.state == "applied" }

    /// Rows with something filed without asking in the last seven days.
    static func filedByItself(_ rows: [InboxRow], now: Date) -> [InboxRow] {
        rows.filter { row in
            row.actions.contains { action in
                action.state == "applied" && action.policy?.string == "auto"
                    && (action.updatedAt ?? action.createdAt).flatMap(InboxPayloads.timestamp)
                        .map { now.timeIntervalSince($0) < 7 * 86_400 } == true
            }
        }
    }

    /// "You've changed 2 things since; they were kept."
    static func keptNote(count: Int) -> String {
        count == 1 ? "You've changed this since, so it was kept." : "You've changed \(count) things since, so they were kept."
    }

    /// A plain sentence for a decision that didn't finish; nil when it did.
    static func message(for outcome: InboxDecisionOutcome) -> String? {
        switch outcome {
        case .done, .dismissed: return nil
        case .stale: return "This changed somewhere else. It's up to date now."
        case .busy: return "Another device is adding this. Try again in a moment."
        case .failed(let error):
            switch error {
            case .offline: return "You're offline. Try again when you're connected."
            case .unauthorized: return "Sign in to ClearList to review this."
            // Only a whole capture's dismissal gets here: an action's `invalid_state` is `.stale`. OWNER REVIEW: the words.
            case .refused(.invalidState, _): return "ClearList can't dismiss this yet. Try again later."
            case .refused(.invalidPayload, _): return "That isn't something ClearList can add. Check the details."
            default: return "ClearList couldn't do that. Try again."
            }
        }
    }

    // MARK: Questions

    struct Question: Equatable, Sendable {
        var prompt: String
        var allowsNew: Bool
    }

    /// A `which_trip` question the server asked: its prompt, and whether a new trip is an answer.
    static func question(of action: InboxActionRow) -> Question? {
        guard let object = action.question?.object, object["kind"]?.string == "which_trip" else { return nil }
        let prompt = object["prompt"]?.string?.trimmingCharacters(in: .whitespacesAndNewlines)
        var allowsNew = true
        if case .bool(let value)? = object["allow_new"] { allowsNew = value }
        return Question(prompt: prompt.flatMap { $0.isEmpty ? nil : $0 } ?? "Which trip does this belong to?", allowsNew: allowsNew)
    }

    // MARK: Destination

    static func kindLabel(_ kind: String) -> String {
        switch kind {
        case "trip.add_plans": return "Trip"
        case "receipt.create": return "Receipt"
        case "recipe.create": return "Recipe"
        case "list.add_link": return "List"
        case "trip.update_plans", "trip.cancel_plans": return "Trip"
        case "receipt.refund": return "Receipt"
        case "expense.create": return "Expense"
        case "bill.draft_split": return "Bill"
        case "list.add_items": return "List"
        case "item.save", "item.set_details": return "Item"
        default: return "Other"
        }
    }

    /// Where the action will put things, in one line.
    static func destination(_ action: InboxActionRow) -> String {
        let payload = action.payload
        switch action.kind {
        case "trip.add_plans":
            let count = payload["plans"]?.array?.count ?? 0
            let plans = count == 1 ? "1 plan" : "\(count) plans"
            if let title = payload["new_trip"]?["title"]?.string { return "New private trip \u{201C}\(title)\u{201D}, \(plans)" }
            return "A trip you already have, \(plans)"
        case "receipt.create": return "Receipts"
        case "recipe.create": return "Recipes"
        case "list.add_link":
            if let hint = payload["list_hint"]?.string, !hint.isEmpty { return "The list \u{201C}\(hint)\u{201D}" }
            return "A list"
        case "trip.update_plans":
            let count = payload["plans"]?.array?.count ?? 0
            return count == 1 ? "Updates 1 plan on your trip" : "Updates \(count) plans on your trip"
        case "trip.cancel_plans":
            let count = payload["plans"]?.array?.count ?? 0
            return count == 1 ? "Marks 1 plan on your trip as cancelled" : "Marks \(count) plans on your trip as cancelled"
        case "receipt.refund": return "Adds a refund to a receipt"
        case "expense.create": return "An expense just for you, in Bills"
        case "bill.draft_split": return "A draft split in Bills, private until you share it"
        case "list.add_items":
            let count = payload["items"]?.array?.count ?? 0
            let items = count == 1 ? "1 item" : "\(count) items"
            if let hint = payload["list_hint"]?.string, !hint.isEmpty { return "\(items) for the list \u{201C}\(hint)\u{201D}" }
            return "\(items) for a list you pick"
        case "item.save": return "Kept as an item" // OWNER REVIEW.
        case "item.set_details": return "Details for an item" // OWNER REVIEW.
        default: return "Held for review"
        }
    }

    // MARK: Fields

    private static func planKindLabel(_ kind: String?) -> String {
        switch kind {
        case "flight": return "Flight"
        case "hotel": return "Stay"
        case "train": return "Train"
        case "event": return "Event"
        default: return "Plan"
        }
    }

    private static func money(minor: Int, currency: String) -> String {
        let formatter = NumberFormatter()
        formatter.numberStyle = .currency
        formatter.currencyCode = currency
        let digits = max(0, formatter.maximumFractionDigits)
        var scale = 1.0
        for _ in 0..<digits { scale *= 10 }
        return (Double(minor) / scale).formatted(.currency(code: currency))
    }

    /// A printed date, or date and time, the way a person reads it (ClearList V2). The day and time are the ones
    /// printed, never moved into the phone's zone; a date alone gets no time; anything else is shown unchanged.
    static func readableWhen(_ raw: String, locale: Locale = .autoupdatingCurrent) -> String {
        guard let match = raw.wholeMatch(of: #/(\d{4})-(\d{2})-(\d{2})(?:[T ](\d{2}):(\d{2})(?::\d{2}(?:\.\d+)?)?(?:Z|[+-]\d{2}:?\d{2})?)?/#)
        else { return raw }
        let (_, year, month, day, hour, minute) = match.output
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = .gmt
        let parts = DateComponents(year: Int(year), month: Int(month), day: Int(day),
                                   hour: hour.flatMap { Int($0) } ?? 12, minute: minute.flatMap { Int($0) } ?? 0)
        guard parts.isValidDate(in: calendar), let date = calendar.date(from: parts) else { return raw }
        var style = Date.FormatStyle(date: .omitted, time: .omitted, locale: locale, calendar: calendar, timeZone: .gmt)
            .weekday(.abbreviated).day().month(.abbreviated).year()
        if hour != nil { style = style.hour().minute() }
        return date.formatted(style)
    }

    /// The lines to show, in order. Those with `isEditable` can be changed; the rest are for reading. `names` maps
    /// a plan's id (lower case) to the name it has on this device, for the reconciling kinds.
    /// `readable` (the V2 choice is offered) words a plan's dates for a person; off, they stay as V1 shows them.
    static func fields(_ action: InboxActionRow, names: [String: String] = [:], readable: Bool = false,
                       locale: Locale = .autoupdatingCurrent) -> [InboxField] {
        let payload = action.payload
        var out: [InboxField] = []
        func add(_ id: String, _ label: String, _ value: String?, editable: Bool = false) {
            guard let value, !value.isEmpty else { return }
            out.append(InboxField(id: id, label: label, value: value, isEditable: editable))
        }
        switch action.kind {
        case "trip.add_plans":
            add("new_trip.title", "Trip", payload["new_trip"]?["title"]?.string, editable: true)
            add("new_trip.destination", "Destination", payload["new_trip"]?["destination"]?.string)
            let tripDays = [payload["new_trip"]?["start_date"]?.string, payload["new_trip"]?["end_date"]?.string].compactMap { $0 }
            add("new_trip.dates", "Trip dates", tripDays.isEmpty ? nil : tripDays.joined(separator: " to "))
            for (index, plan) in (payload["plans"]?.array ?? []).enumerated() {
                let label = planKindLabel(plan["kind"]?.string)
                add("plans.\(index).title", label, plan["title"]?.string, editable: true)
                let when = plan["starts_at"]?.string ?? plan["start_date"]?.string
                func shown(_ value: String) -> String {
                    readable ? readableWhen(value, locale: locale) : String(value.prefix(16)).replacingOccurrences(of: "T", with: " ")
                }
                add("plans.\(index).when", "When", when.map(shown))
                if plan["place"] != nil || action.state == "proposed" {
                    add("plans.\(index).place", "Place", plan["place"]?.string, editable: plan["place"] != nil)
                }
                let until = plan["ends_at"]?.string ?? plan["end_date"]?.string
                add("plans.\(index).until", "Until", until.map(shown))
                add("plans.\(index).reference", "Reference", plan["reference"]?.string)
            }
        case "receipt.create":
            add("merchant", "Shop", payload["merchant"]?.string, editable: true)
            add("purchased_on", "Date", payload["purchased_on"]?.string, editable: true)
            if let minor = payload["total_minor"]?.int, let currency = payload["currency"]?.string, currency.count == 3 {
                add("total", "Total", money(minor: minor, currency: currency))
            }
            let lines = payload["items"]?.array?.count ?? 0
            if lines > 0 { add("lines", "Items", String(lines)) }
            let currency = payload["currency"]?.string ?? ""
            for (index, line) in (payload["items"]?.array ?? []).enumerated() {
                guard let name = line["name"]?.string else { continue }
                var text = name
                if let quantity = line["quantity"]?.double { text += " \u{00D7} \(quantity.formatted())" }
                if let minor = line["total_minor"]?.int, currency.count == 3 { text += ", " + money(minor: minor, currency: currency) }
                add("lines.\(index)", "Item \(index + 1)", text)
            }
        case "recipe.create":
            add("title", "Recipe", payload["title"]?.string, editable: true)
            if let servings = payload["servings"]?.int { add("servings", "Servings", String(servings), editable: true) }
            let ingredients = payload["ingredients"]?.array?.count ?? 0
            if ingredients > 0 { add("ingredients", "Ingredients", String(ingredients)) }
            add("source_url", "Source", payload["source_url"]?.string)
            for (index, text) in (payload["ingredients"]?.array ?? []).enumerated() { add("ingredients.\(index)", "Ingredient", text.string) }
            for (index, text) in (payload["steps"]?.array ?? []).enumerated() { add("steps.\(index)", "Step \(index + 1)", text.string) }
            for (index, row) in (payload["suggested_items"]?.array ?? []).enumerated() {
                add("suggested.\(index)", "Suggested", row["name"]?.string)
            }
        case "list.add_link":
            add("title", "Title", payload["title"]?.string, editable: true)
            add("url", "Link", payload["url"]?.string)
            add("list_hint", "List", payload["list_hint"]?.string)
        case "trip.update_plans", "trip.cancel_plans", "receipt.refund":
            return reconcileFields(action, names: names)
        case "expense.create":
            add("title", "Expense", payload["title"]?.string, editable: true)
            add("spent_on", "Date", payload["spent_on"]?.string, editable: true)
            if let minor = payload["amount_minor"]?.int, let currency = payload["currency"]?.string, currency.count == 3 {
                add("amount", "Amount", money(minor: minor, currency: currency))
            }
        case "bill.draft_split":
            add("merchant", "Restaurant", payload["merchant"]?.string, editable: true)
            add("billed_on", "Date", payload["billed_on"]?.string, editable: true)
            let currency = payload["currency"]?.string ?? ""
            func amount(_ id: String, _ label: String, _ key: String) {
                if let minor = payload[key]?.int, minor > 0, currency.count == 3 { add(id, label, money(minor: minor, currency: currency)) }
            }
            for (index, line) in (payload["lines"]?.array ?? []).enumerated() {
                guard let name = line["name"]?.string else { continue }
                var text = name
                if let quantity = line["quantity"]?.int, quantity > 1 { text += " \u{00D7} \(quantity)" }
                if let minor = line["total_minor"]?.int, currency.count == 3 { text += ", " + money(minor: minor, currency: currency) }
                add("lines.\(index)", "Item \(index + 1)", text)
            }
            amount("service", "Service", "service_minor")
            amount("tip", "Tip", "tip_minor")
            amount("tax", "Tax", "tax_minor")
            amount("discount", "Discount", "discount_minor")
            if let minor = payload["total_minor"]?.int, currency.count == 3 { add("total", "Printed total", money(minor: minor, currency: currency)) }
        case "list.add_items":
            for (index, item) in (payload["items"]?.array ?? []).enumerated() {
                guard let name = item["name"]?.string else { continue }
                var detail = ""
                if let quantity = item["quantity"]?.double { detail += quantity.formatted() }
                if let unit = item["unit"]?.string { detail += (detail.isEmpty ? "" : " ") + unit }
                add("items.\(index).name", "Item \(index + 1)", detail.isEmpty ? name : "\(name), \(detail)", editable: false)
            }
            add("list_hint", "List", payload["list_hint"]?.string)
        default:
            break
        }
        return out
    }

    // MARK: Corrections

    /// The whole payload with the edits applied (`edits` maps a field id to the text the person typed), or why not.
    static func corrected(_ payload: InboxJSON, edits: [String: String]) throws -> InboxJSON {
        var result = payload
        for (id, raw) in edits.sorted(by: { $0.key < $1.key }) {
            let text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            let path = id.split(separator: ".").map(String.init)
            guard let leaf = path.last else { continue }
            let label = leaf == "title" ? "The title" : leaf == "place" ? "The place" : leaf == "merchant" ? "The shop" : "This"
            let value: InboxJSON?
            switch leaf {
            case "purchased_on", "spent_on", "billed_on":
                guard InboxPayloads.isValidDay(text) else { throw InboxEditError.badDate }
                value = .string(text)
            case "servings":
                if text.isEmpty { value = nil }
                else {
                    guard let number = Int(text), (1...1000).contains(number) else { throw InboxEditError.badNumber("Servings") }
                    value = .number(Double(number))
                }
            case "place":
                guard text.count <= 300 else { throw InboxEditError.tooLong(label) }
                value = text.isEmpty ? nil : .string(text)
            default:
                guard !text.isEmpty else { throw InboxEditError.empty(label) }
                guard text.count <= 200 else { throw InboxEditError.tooLong(label) }
                value = .string(text)
            }
            result = setting(result, path: path[...], to: value)
        }
        return result
    }

    /// `json` with the value at `path` set (or removed for nil). Array steps are indexes.
    private static func setting(_ json: InboxJSON, path: ArraySlice<String>, to value: InboxJSON?) -> InboxJSON {
        guard let key = path.first else { return value ?? json }
        let rest = path.dropFirst()
        switch json {
        case .object(var object):
            if rest.isEmpty { object[key] = value }
            else if let child = object[key] { object[key] = setting(child, path: rest, to: value) }
            return .object(object)
        case .array(var array):
            if let index = Int(key), array.indices.contains(index) { array[index] = setting(array[index], path: rest, to: value) }
            return .array(array)
        default:
            return json
        }
    }
}

// MARK: - The remaining domains (S2-11)

nonisolated extension InboxSheetModel {
    // MARK: Alternatives

    /// An expense and a draft split of one receipt, both still waiting: shown as one choice ("Just me" or "Split it").
    struct AlternativePair: Equatable, Sendable {
        var expense: InboxActionRow
        var split: InboxActionRow
        /// The bill id both carry in `new_ids.bill`.
        var bill: UUID
    }

    static func alternatives(in actions: [InboxActionRow]) -> [AlternativePair] {
        let waiting = actions.filter { $0.state == "proposed" }
        var pairs: [AlternativePair] = []
        for expense in waiting where expense.kind == "expense.create" {
            guard let bill = InboxApplier.billID(of: expense),
                  let split = waiting.first(where: { $0.kind == "bill.draft_split" && InboxApplier.billID(of: $0) == bill }) else { continue }
            pairs.append(AlternativePair(expense: expense, split: split, bill: bill))
        }
        return pairs
    }

    /// A dismissed way to record a payment whose alternative was chosen has nothing left to show.
    static func isHiddenAlternative(_ action: InboxActionRow) -> Bool {
        InboxActionKind(rawValue: action.kind)?.isBillAlternative == true && action.state == "dismissed"
    }

    static let alternativePrompt = "How do you want to record this bill?"
    static let justMeLabel = "Just Me"
    static let splitItLabel = "Split It"

    // MARK: Which list

    static let listQuestionPrompt = "Which list should these go on?"
    static let noListNote = "You don't have a list to add these to yet. Make a list first."

    // MARK: Typed drafts

    /// A typed draft the server holds for a module the app doesn't have yet: never applied, never asked about.
    static func isSavedForLater(_ action: InboxActionRow) -> Bool { InboxActionKind.isTypedDraft(action.kind) }

    static let savedForLaterNote = "Saved for later"

    // MARK: Flags that keep an item in review

    private static let reviewFlagNotes: [(flag: String, note: String)] = [
        ("zone_assumed", "No time zone was printed, so the times use the zone you saved this in. Check them."),
        ("recurrence_ignored", "Only the first date was added."),
        ("not_booked", "This lists an event but doesn't show a booking."),
        ("truncated", "This was long, so only the first part was read."),
    ]

    /// One line for each of `zone_assumed`, `recurrence_ignored`, `not_booked` and `truncated` the server recorded for a
    /// proposal (in `match.policy_reasons` or `match.flags`). They keep it waiting for the person.
    static func reviewFlagNotes(_ action: InboxActionRow) -> [String] {
        guard action.state == "proposed", let match = action.match else { return [] }
        var present: Set<String> = []
        for key in ["policy_reasons", "flags"] {
            for value in match[key]?.array ?? [] { if let text = value.string { present.insert(text) } }
        }
        return reviewFlagNotes.filter { present.contains($0.flag) }.map(\.note)
    }
}
