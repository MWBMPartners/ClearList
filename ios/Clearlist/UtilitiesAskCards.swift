//
//  UtilitiesAskCards.swift
//  Clearlist
//
//  Ask ClearList's rules with no screen (ClearList V2 P5-1): whether typed words are added, carried out or asked;
//  which cards an answer makes; what a proposal would change, and which of its fields can be edited; what each
//  server state means; and the record of what was already applied. Pure: no SwiftUI, no SwiftData, no network,
//  no clock. Android copies these.
//

import CryptoKit
import Foundation

// MARK: - Where typed words go

nonisolated enum AskRouting {
    nonisolated enum Route: Equatable {
        /// An item for the list in the box, as quick add does.
        case add
        /// Ask ClearList.
        case ask
        /// `NativeCommand` understood.
        case command(NativeCommand.Outcome)
    }

    /// Words that start a question or a request. "Make sauce" and "plan B" stay items: three words or more.
    private static let openers: Set<String> = [
        "what", "whats", "what's", "when", "where", "who", "how", "why", "which", "is", "are", "am", "do", "does", "did",
        "can", "could", "should", "would", "will", "suggest", "plan", "draft", "make", "create", "write", "help", "give",
        "tell", "remind", "move", "schedule",
    ]

    static func wantsAsk(_ text: String) -> Bool {
        let words = text.lowercased().split(separator: " ").map(String.init)
        guard let first = words.first else { return false }
        if text.trimmingCharacters(in: .whitespaces).hasSuffix("?") { return words.count > 1 }
        return words.count > 2 && openers.contains(first)
    }

    /// Nothing else understood it, so it may be about the person's receipts (`ReceiptSearch`).
    static func mayBeReceipts(_ outcome: NativeCommand.Outcome) -> Bool {
        if case .notUnderstood(let reason) = outcome { return ![.alreadySo, .empty, .tooLong].contains(reason) }
        return false
    }

    /// With no Ask, whatever isn't understood is added, so quick add works as it always did.
    static func route(_ text: String, _ outcome: NativeCommand.Outcome, askAvailable: Bool) -> Route {
        switch outcome {
        case .notUnderstood(.alreadySo): .command(outcome)
        case .notUnderstood(let reason): reason != .empty && askAvailable && wantsAsk(text) ? .ask : .add
        default: .command(outcome)
        }
    }
}

// MARK: - Consent wording

nonisolated enum AskConsentText {
    /// The wording for a `consent_version`, or nil for one this build doesn't have: then Ask isn't shown.
    static func message(version: Int) -> String? {
        // OWNER REVIEW: never say that names or details are removed before they reach Anthropic.
        version == 1
            ? "Your question, and what is shown to you before you send it, may be shared with Anthropic, our AI provider, to answer it. That can include names and details from your lists, and in a shared list, words other people wrote. Nothing is sent until you tap Send. By continuing, you agree to this. You can withdraw it in Settings."
            : nil
    }

    static func offersAsk(_ status: AskStatus?) -> Bool {
        guard let status, status.available else { return false }
        return message(version: status.consentVersion) != nil
    }
}

// MARK: - The cards an answer makes

/// What one proposal's card is doing.
nonisolated enum AskProposalState: Equatable, Sendable {
    case ready
    case working
    /// Carried out; Undo is offered while there is one.
    case done(String)
    /// Over: nothing more to do with it here.
    case closed(String)
    case dismissed
}

nonisolated struct AskProposalCard: Equatable, Sendable, Identifiable {
    let index: Int
    var proposal: AskProposal
    var token: String?
    var state: AskProposalState = .ready
    /// Why it is shown again.
    var note: String?

    var id: Int { index }
}

nonisolated enum AskReply: Equatable, Sendable {
    case answer(AskResult)
    case clarification(AskResult)
    case proposals(AskResult, [AskProposalCard])
    case notEnough(AskResult)

    static func make(_ result: AskResult) -> AskReply {
        switch result.kind {
        case "answer", "draft": return .answer(result)
        case "clarification": return .clarification(result)
        case "action_proposals":
            let cards = result.proposals.enumerated().map { index, proposal in
                AskProposalCard(index: index, proposal: proposal,
                                token: result.approvals.indices.contains(index) ? result.approvals[index] : nil)
            }
            return cards.isEmpty ? .notEnough(result) : .proposals(result, cards)
        // The server sends "abstain"; the contract calls it "insufficient_evidence". An unknown kind is read as this too.
        default: return .notEnough(result)
        }
    }
}

// MARK: - What the server said (§17.4, §17.5)

nonisolated enum AskStep: Equatable, Sendable {
    /// The server carried it out.
    case done
    /// The app has to do it.
    case perform
    /// Sent, and waiting for an admin.
    case pending
    /// Changed since it was shown: show it again.
    case stale
    case closed(String)

    static func from(state: String) -> AskStep {
        switch state {
        case "done": .done
        case "device": .perform
        case "pending": .pending
        case "changed": .stale
        // OWNER REVIEW: every message.
        case "already": .closed("It was already so.")
        case "not_found": .closed("That isn't there any more, or that person isn't on the list.")
        case "read_only": .closed("You can only view this. Ask its owner to make the change.")
        case "refused": .closed("The list's rules don't allow this.")
        case "dates": .closed("The trip would end before it starts, or last over a year.")
        case "needs_app": .closed("This trip has stops, or plans on a day being dropped. Change it in Trip Details.")
        default: .closed("This couldn't be applied.")
        }
    }

    /// Whether a shared list has to be fetched again: the server wrote it, and Realtime drops the person's own echo.
    var refetches: Bool { self == .done || self == .pending }

    static func undone(state: String, kept: Int) -> String {
        // OWNER REVIEW.
        switch state {
        case "undone": "Undone."
        case "partly": "Partly undone. \(kept) \(kept == 1 ? "item was" : "items were") changed since, or the rules keep \(kept == 1 ? "it" : "them"), so \(kept == 1 ? "it stays" : "they stay")."
        case "changed": "It has changed since, so it was left as it is."
        case "refused": "The list's rules don't allow undoing this."
        default: "That isn't there any more."
        }
    }
}

// MARK: - Days and times

/// The wire's `YYYY-MM-DD` and `HH:MM`, as the person writes them. Both are wall-clock values, so they are read and
/// shown in UTC: no zone can move them.
nonisolated enum AskDays {
    static let zone = TimeZone(identifier: "UTC")!
    static var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        return calendar
    }

    static func date(day: String) -> Date? {
        let parts = day.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3 else { return nil }
        return calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2]))
    }

    static func date(time: String) -> Date? {
        let parts = time.split(separator: ":").compactMap { Int($0) }
        guard parts.count == 2, (0..<24).contains(parts[0]), (0..<60).contains(parts[1]) else { return nil }
        return calendar.date(from: DateComponents(year: 2000, month: 1, day: 1, hour: parts[0], minute: parts[1]))
    }

    static func wireDay(_ date: Date) -> String {
        let parts = calendar.dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 0, parts.month ?? 0, parts.day ?? 0)
    }

    static func wireTime(_ date: Date) -> String {
        let parts = calendar.dateComponents([.hour, .minute], from: date)
        return String(format: "%02d:%02d", parts.hour ?? 0, parts.minute ?? 0)
    }

    /// The text as it came when it isn't one.
    static func day(_ text: String, locale: Locale) -> String {
        date(day: text).map { $0.formatted(Date.FormatStyle(date: .abbreviated, time: .omitted, locale: locale, calendar: calendar, timeZone: zone)) } ?? text
    }

    static func time(_ text: String, locale: Locale) -> String {
        date(time: text).map { $0.formatted(Date.FormatStyle(date: .omitted, time: .shortened, locale: locale, calendar: calendar, timeZone: zone)) } ?? text
    }
}

// MARK: - What a proposal would change

nonisolated struct AskEditField: Equatable, Sendable, Identifiable {
    nonisolated enum Kind: Equatable, Sendable { case text, lines, day, time, choice([String]) }
    let id: String
    let label: String
    let kind: Kind
    var value: String
}

/// A proposal in words.
nonisolated struct AskProposalText: Equatable, Sendable {
    let title: String
    var lines: [String] = []
    /// The button that approves it.
    var approve = "Approve"
    /// Set when this app has nowhere to put it: it can't be approved here.
    var unsupported: String?
    /// Set when other people will see the change.
    var sharedNotice: String?

    /// What the app knows about a record a proposal names.
    nonisolated struct Subject: Equatable, Sendable {
        var name: String
        /// An item's list, named on the card: two lists can hold the same words.
        var list: String?
        /// What it holds now, by the field a proposal would change.
        var current: [String: String] = [:]
    }

    // OWNER REVIEW: every word below.
    static func make(_ proposal: AskProposal, locale: Locale = .current, subject: (AskBound) -> Subject?) -> AskProposalText {
        var words = describe(proposal, locale: locale, subject: subject)
        if proposal.needsApproval, words.unsupported == nil,
           proposal.raw["risk"]?.string == "shared" || proposal.target?.shared == true {
            words.sharedNotice = "Others on this list will see the change."
        }
        return words
    }

    private static func describe(_ proposal: AskProposal, locale: Locale, subject: (AskBound) -> Subject?) -> AskProposalText {
        let target = proposal.target.flatMap(subject)
        let name = target?.name ?? "something that isn't here"
        func quoted(_ text: String) -> String { "\u{201C}\(text)\u{201D}" }
        func bullets(_ lines: [String]) -> [String] { lines.map { "• \($0)" } }
        func now(_ key: String) -> [String] { target?.current[key].map { ["Now: \($0)"] } ?? [] }
        let onList = target?.list.map { ["On \($0)"] } ?? []
        switch proposal.action {
        case "summary.read":
            return AskProposalText(title: "Look at \(name)", approve: "Open")
        case "list.create":
            return AskProposalText(title: "New list \(quoted(proposal.text("title") ?? ""))", lines: bullets(proposal.lines("items")), approve: "Create List")
        case "project.create":
            return AskProposalText(title: "New project \(quoted(proposal.text("title") ?? ""))",
                                   lines: proposal.text("note").map { [$0, "A project has no note, so this isn't saved."] } ?? [],
                                   approve: "Create Project")
        case "item.add":
            let items = proposal.lines("items")
            return AskProposalText(title: "Add \(items.count) \(items.count == 1 ? "item" : "items") to \(name)", lines: bullets(items), approve: "Add")
        case "item.mark":
            let done = proposal.text("state") == "done"
            return AskProposalText(title: "\(done ? "Tick off" : "Untick") \(quoted(name))", lines: onList + now("state"), approve: done ? "Tick Off" : "Untick")
        case "reminder.propose":
            let time = proposal.text("time").map { " at \(AskDays.time($0, locale: locale))" } ?? ""
            return AskProposalText(title: "Set a reminder for \(quoted(name))",
                                   lines: onList + [proposal.text("title") ?? "", "On \(AskDays.day(proposal.text("day") ?? "", locale: locale))\(time)"].filter { !$0.isEmpty } + now("reminder"),
                                   approve: "Set Reminder")
        case "trip.change":
            let field = proposal.text("field") ?? ""
            let words = ["title": "name", "destination": "place", "start_day": "first day", "end_day": "last day", "note": "note"]
            let isDay = field == "start_day" || field == "end_day"
            func shown(_ value: String) -> String { isDay ? AskDays.day(value, locale: locale) : value }
            return AskProposalText(title: "Change the \(words[field] ?? field) of \(name)",
                                   lines: (target?.current[field].map { ["Now: \(shown($0))"] } ?? []) + ["New: \(shown(proposal.text("value") ?? ""))"],
                                   approve: "Change",
                                   unsupported: field == "note" ? "A trip has no note here." : nil)
        case "recipe.propose":
            return AskProposalText(title: "Recipe: \(proposal.text("title") ?? "")",
                                   lines: bullets(proposal.lines("ingredients")) + proposal.lines("steps").enumerated().map { "\($0.offset + 1). \($0.element)" },
                                   approve: "Review Recipe")
        case "meal_plan.propose":
            let recipe = proposal.ref("recipe").flatMap(subject).map { ["Recipe: \($0.name)"] } ?? []
            return AskProposalText(title: "Meal: \(proposal.text("title") ?? "")",
                                   lines: ["\((proposal.text("meal") ?? "").capitalized) on \(AskDays.day(proposal.text("day") ?? "", locale: locale))"] + recipe,
                                   approve: "Review Meal")
        case "dinner.propose":
            var lines: [String] = []
            if let day = proposal.text("day") {
                lines.append("On \(AskDays.day(day, locale: locale))\(proposal.text("time").map { " at \(AskDays.time($0, locale: locale))" } ?? "")")
            }
            if let guests = proposal.text("guests") { lines.append("For \(guests)") }
            if let budget = proposal.text("budget") { lines.append("Budget \(budget)") }
            for (label, key) in [("Menu", "menu"), ("Shopping", "shopping"), ("Preparation", "preparation")] where !proposal.lines(key).isEmpty {
                lines += ["\(label):"] + bullets(proposal.lines(key))
            }
            return AskProposalText(title: "Dinner party: \(proposal.text("title") ?? "")", lines: lines, approve: "Review Project")
        case "assignment.propose":
            let person = proposal.ref("assignee").flatMap(subject)?.name ?? "someone"
            return AskProposalText(title: "Give \(quoted(name)) to \(person)", lines: onList + now("assignee"), approve: "Assign")
        case "filing.propose":
            return AskProposalText(title: "File \(name)", unsupported: "Filing is done in the Smart Inbox.")
        default:
            return AskProposalText(title: "A change this version doesn't know", unsupported: "Update ClearList to use it.")
        }
    }

    /// The fields a person can change before approving. A record a proposal names can't be swapped here.
    static func fields(_ proposal: AskProposal) -> [AskEditField] {
        func text(_ key: String, _ label: String, _ kind: AskEditField.Kind = .text) -> AskEditField {
            AskEditField(id: key, label: label, kind: kind, value: kind == .lines ? proposal.lines(key).joined(separator: "\n") : proposal.text(key) ?? "")
        }
        // OWNER REVIEW: labels.
        switch proposal.action {
        case "list.create": return [text("title", "Name"), text("items", "Items, one a line", .lines)]
        case "project.create": return [text("title", "Name")]
        case "item.add": return [text("items", "Items, one a line", .lines)]
        case "item.mark": return [text("state", "Set it to", .choice(["done", "not_done"]))]
        case "reminder.propose": return [text("title", "Title"), text("day", "Day", .day), text("time", "Time", .time)]
        case "trip.change":
            let day = proposal.text("field") == "start_day" || proposal.text("field") == "end_day"
            return [day ? text("value", "Day", .day) : text("value", "New value")]
        default: return []
        }
    }

    /// `proposal` with the edited fields. The server checks them again (`revise`).
    static func edited(_ proposal: AskProposal, _ fields: [AskEditField]) -> AskProposal {
        var changes: [String: InboxJSON] = [:]
        for field in fields {
            let value = field.value.trimmingCharacters(in: .whitespacesAndNewlines)
            if field.kind == .lines {
                changes[field.id] = .array(value.split(separator: "\n").map { $0.trimmingCharacters(in: .whitespaces) }
                    .filter { !$0.isEmpty }.map(InboxJSON.string))
            } else {
                changes[field.id] = value.isEmpty ? .null : .string(value)
            }
        }
        return proposal.with(params: changes)
    }
}

// MARK: - Revisions and applying once

nonisolated enum AskRevision {
    /// The revision of a record that lives on this device: a digest of what a proposal could be overwriting.
    static func make(_ parts: [String]) -> String {
        let text = parts.map { $0.replacingOccurrences(of: "\u{1F}", with: " ") }.joined(separator: "\u{1F}")
        return "d" + SHA256.hash(data: Data(text.utf8)).prefix(12).map { String(format: "%02x", $0) }.joined()
    }
}

/// The approvals this device has applied, by the server's `key` (§17.4): one approval changes things once, however
/// often it is sent. Keys only, no words of the person's.
nonisolated struct AskAppliedLedger {
    var defaults: UserDefaults = .standard
    /// The account's scope.
    let scope: String

    static let limit = 200
    var key: String { "clearlist.ask.applied.\(scope)" }
    private var keys: [String] { defaults.stringArray(forKey: key) ?? [] }

    /// Account deletion: this account's keys go; another account's stay.
    func forget() { defaults.removeObject(forKey: key) }

    func contains(_ approval: String) -> Bool { keys.contains(approval) }

    func record(_ approval: String) {
        guard !contains(approval) else { return }
        defaults.set(Array((keys + [approval]).suffix(Self.limit)), forKey: key)
    }

    /// The change wasn't made after all, so the approval can be used again.
    func remove(_ approval: String) { defaults.set(keys.filter { $0 != approval }, forKey: key) }
}

// MARK: - Commands in words

nonisolated enum AskCommandText {
    /// Who can do what Ask ClearList won't. OWNER REVIEW.
    static func refusal(_ refusal: NativeCommand.Refusal) -> String {
        switch refusal {
        case .delete: "ClearList doesn't delete from here. You can do it yourself on the list."
        case .share: "Sharing is yours to do, from the list's Share screen."
        case .invite: "Inviting is yours to do, from the list's Share screen."
        case .pay: "ClearList never pays anyone. You can see who owes what and record a payment in Balances."
        case .message: "ClearList doesn't send messages. Use your messaging app."
        case .readOnly: "You can only view this list. Ask its owner to make the change."
        }
    }

    static func list(_ names: [String]) -> String {
        names.count < 2 ? names.joined() : names.dropLast().joined(separator: ", ") + " and " + names.last!
    }
}
