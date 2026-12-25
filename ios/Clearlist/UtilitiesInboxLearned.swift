//
//  UtilitiesInboxLearned.swift
//  Clearlist
//
//  What the Smart Inbox says about its own suggestions and about what it has learned (ClearList V2 G8), with no views
//  and no models: the words a suggestion rests on, the weekly "What I learned" card, and what still needs approval.
//  Only words the item or a rule already holds are quoted; none are made up. Android ports this on
//  ClearlistTests/InboxLearnedVectors.json.
//

import Foundation

// MARK: - The words a suggestion is based on

nonisolated struct InboxBasisInput: Codable, Equatable, Sendable {
    /// A `DestinationSuggestion.reason`, or `rule` when a rule's own note is the one shown.
    var reason: String
    /// `learned`: sender or type.
    var by: String?
    /// `nameMatch`: sender, title or place.
    var field: String?
    var title: String?
    var place: String?
    var sender: String?
    /// The date and time as they are to be read, already worded.
    var date: String?
    var time: String?
    /// The server rule's `label`.
    var ruleLabel: String?
    /// The item's own printed words by field (`title`, `place`, `date`), from a server that sends them. They win over the
    /// values read from them; a date's words stand for the time too.
    var quotes: [String: String]?
}

nonisolated enum InboxBasisText {
    static let limit = 40
    /// A quotation is cut by the server; this only bounds one that wasn't.
    static let quoteLimit = 80

    static func words(_ input: InboxBasisInput) -> String? {
        func quote(_ field: String) -> String? { short(input.quotes?[field], quoteLimit).map { "“\($0)”" } }
        let title = quote("title") ?? short(input.title), place = quote("place") ?? short(input.place)
        let date = quote("date") ?? short(input.date), time = quote("date") == nil ? short(input.time) : nil
        let parts: [String?]
        switch input.reason {
        case "rule": parts = [short(input.ruleLabel)]
        case "learned": parts = input.by == "sender" ? [short(input.sender)] : []
        case "nameMatch":
            parts = [input.field == "sender" ? short(input.sender) : input.field == "place" ? place : title]
        case "datesInTrip": parts = [date, place]
        case "newTrip", "tripNearby": parts = [date]
        case "dated": parts = [date, time]
        default: parts = []
        }
        let found = parts.compactMap { $0 }
        return found.isEmpty ? nil : found.joined(separator: ", ")
    }

    /// One line, at most `limit` characters (Unicode scalars); nil when blank.
    static func short(_ text: String?, _ limit: Int = limit) -> String? {
        let clean = (text ?? "").split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard !clean.isEmpty else { return nil }
        let scalars = Array(clean.unicodeScalars)
        guard scalars.count > limit else { return clean }
        var cut = String(String.UnicodeScalarView(scalars[0..<(limit - 1)]))
        while cut.last?.isWhitespace == true { cut.removeLast() }
        return cut + "…"
    }

    static func line(_ words: String) -> String { "Based on: \(words)" } // OWNER REVIEW.
}

// MARK: - What I learned

/// What the card has already said, per account.
nonisolated struct InboxLearnedSeen: Codable, Equatable, Sendable {
    /// The day (since 1970) the card was last dismissed.
    var dismissed: Int?
    var told: [String] = []
}

nonisolated enum InboxLearnedCard {
    static let days = 7

    static func signature(_ rule: DestinationRule) -> String {
        "\(rule.key)|\(rule.choice.calendar ? "calendar" : "")|\(rule.choice.kind ?? "")|\(rule.choice.id ?? "")"
    }

    /// The rules worth a card: ones it hasn't told of, and not within a week of being dismissed.
    static func news(_ rules: [DestinationRule], seen: InboxLearnedSeen, today: Int) -> [DestinationRule] {
        // Compared this way round, a damaged day can't overflow.
        if let dismissed = seen.dismissed, dismissed <= today, dismissed > today - days { return [] }
        let told = Set(seen.told)
        return rules.filter { !told.contains(signature($0)) }
    }

    static func dismissing(_ rules: [DestinationRule], today: Int) -> InboxLearnedSeen {
        InboxLearnedSeen(dismissed: today, told: rules.map(signature))
    }
}

// OWNER REVIEW: every sentence below.
nonisolated enum InboxLearnedText {
    /// "type:event" as "Event"; "sender:event:ticketmaster" as "Event from Ticketmaster".
    static func scope(_ key: String) -> String {
        let parts = key.split(separator: ":", maxSplits: 2).map(String.init)
        guard parts.count >= 2 else { return key }
        let type = InboxDestinationText.typeLabel(parts[1])
        guard parts[0] == "sender", parts.count == 3 else { return type }
        return "\(type) from \(InboxDestinationText.providerName(parts[2].replacingOccurrences(of: " ", with: "-")))"
    }

    static func reason(_ rule: DestinationRule) -> String {
        InboxDestinationText.reason(DestinationSuggestion(calendar: rule.choice.calendar, kind: rule.choice.kind, id: rule.choice.id,
                                                          reason: "learned", count: rule.count, by: rule.by), shape: nil)
    }

    /// `learned`: whether learned rules may file, where the server can stop just those.
    static func approvalNote(filesByItself: Bool, learned: Bool = true) -> String {
        if filesByItself, !learned {
            return "Anything a learned rule would file waits for you. ClearList may still file other bookings, receipts, recipes and things you said yes to by itself. Places you usually choose are still suggested."
        }
        return filesByItself
            ? "ClearList may file a booking, receipt or recipe by itself when every check passes. These wait for you unless you said yes to filing things like them: events, table bookings, shared places, changes, cancellations, payments, links, sensitive items and anything unclear."
            : "Receipts, recipes and things you said yes to are filed by themselves. Everything else waits for you to approve it. Places you usually choose are still suggested."
    }
}
