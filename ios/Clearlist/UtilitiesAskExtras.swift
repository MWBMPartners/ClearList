//
//  UtilitiesAskExtras.swift
//  Clearlist
//
//  Ask ClearList's small rules (ClearList V2 G4; BRIEF §2.5), all worked out on the device: the suggestions for a
//  screen, the words of a follow-up, whether a question is clearly nothing to do with ClearList, and reading
//  "move my theatre booking into the London trip". Pure: no SwiftUI, no SwiftData, no network, no clock.
//  Android copies these; the shared cases are ClearlistTests/AskExtrasVectors.json. English only. Words are OWNER REVIEW.
//

import Foundation

// MARK: - Suggestions

nonisolated enum AskSuggestions {
    nonisolated enum Screen: String, Sendable {
        case home, groceryList = "grocery_list", list, dinnerParty = "dinner_party", mealPlan = "meal_plan", project
    }

    /// Two or three, fixed. Picking one fills the field; it isn't sent.
    static func forScreen(_ screen: Screen) -> [String] {
        switch screen {
        case .home: ["Make a packing list for a weekend away", "Plan a dinner party for 6 on Saturday", "Suggest a quick dinner for tonight"]
        case .groceryList: ["What meals could I make from this list?", "What might be missing from this list?"]
        case .list: ["What is left on this list?", "What should I do first on this list?"]
        case .dinnerParty: ["Plan the menu, shopping and timings for this dinner party", "What is left to do for this?"]
        case .mealPlan: ["What is planned this week?", "Suggest a dinner for a free day"]
        case .project: ["What should happen next on this project?", "Who has what on this project?", "What is left to do for this?"]
        }
    }
}

// MARK: - Follow-up

nonisolated enum AskFollowUp {
    /// The words sent for a follow-up: the question before goes with it, so "and on Sunday?" means something. The
    /// preview shows both. The earlier one is left out when the two don't fit (`AskContext.maxQuestion`).
    static func command(earlier: String, follow: String) -> (text: String, includesEarlier: Bool) {
        let follow = follow.trimmingCharacters(in: .whitespacesAndNewlines)
        let both = "Earlier I asked: \u{201C}\(earlier.trimmingCharacters(in: .whitespacesAndNewlines))\u{201D} Now: \(follow)"
        return both.utf16.count <= AskContext.maxQuestion ? (both, true) : (follow, false)
    }
}

// MARK: - Off topic

nonisolated enum AskTopic {
    /// Ways of asking for something ClearList doesn't do. Matched on whole words at the start, or anywhere.
    private static let starts = [
        "who is", "who was", "who won", "whos the", "what is the capital", "whats the capital", "how tall", "how old is",
        "how far is", "tell me a joke", "tell me about", "tell me a story", "write a poem", "write me a poem", "write a story",
        "write me a story", "write a song", "write me a song", "write an essay", "write me an essay", "write code",
        "write me code", "translate", "what is the meaning of", "do you", "are you",
    ]
    private static let anywhere = ["the weather", "the news", "stock market", "world cup", "prime minister", "the president",
                                   "football score", "lottery numbers"]
    /// Any of these and it may well be about their things, so it isn't called off topic.
    private static let ours: Set<String> = [
        "list", "lists", "buy", "bought", "shop", "shopping", "cook", "cooking", "recipe", "recipes", "meal", "meals", "dinner",
        "lunch", "breakfast", "food", "ingredient", "ingredients", "party", "trip", "trips", "holiday", "pack", "packing",
        "flight", "hotel", "booking", "booked", "ticket", "tickets", "plan", "plans", "project", "task", "tasks", "due",
        "remind", "reminder", "budget", "cost", "spend", "spent", "receipt", "group", "folder", "share", "shared", "item", "items",
        "add", "tick", "left", "my", "our", "we",
    ]

    /// True only when it is clearly something else: it is asked in one of those ways, and nothing in it is a ClearList
    /// word or the name of anything they have. The person can still send it.
    static func isClearlyOff(_ question: String, names: [String]) -> Bool {
        let words = NativeCommand.folded(question).split(separator: " ").map(String.init)
        var text = " " + words.joined(separator: " ") + " "
        if text.hasPrefix(" please ") { text.removeFirst(7) }
        let sum = !words.isEmpty && isSum(question)
        guard sum || starts.contains(where: { text.hasPrefix(" \($0) ") }) || anywhere.contains(where: { text.contains(" \($0) ") })
        else { return false }
        guard ours.isDisjoint(with: words) else { return false }
        return !names.contains { name in
            let folded = NativeCommand.folded(name)
            return !folded.isEmpty && text.contains(" \(folded) ")
        }
    }

    /// "What is 17 x 23?": only figures and signs after the opening words.
    private static func isSum(_ question: String) -> Bool {
        var rest = question.lowercased().trimmingCharacters(in: .whitespacesAndNewlines)
        for opening in ["what is ", "what's ", "whats ", "calculate "] where rest.hasPrefix(opening) {
            rest.removeFirst(opening.count)
            let signs = "+-*/x×÷=^"
            return rest.contains(where: \.isNumber) && rest.contains(where: signs.contains)
                && rest.allSatisfy { $0.isNumber || $0 == " " || $0 == "." || $0 == "," || $0 == "?" || signs.contains($0) }
        }
        return false
    }
}

// MARK: - Moving a booking into a trip

nonisolated enum BookingMove {
    nonisolated struct Thing: Equatable, Sendable {
        let id: String
        let name: String
        /// The list or trip it is on.
        let placeID: String
        /// It has a booking reference, a time or a day.
        let booked: Bool
    }

    nonisolated struct Trip: Equatable, Sendable {
        let id: String
        let name: String
    }

    nonisolated struct Match: Equatable, Sendable {
        /// Best first, at most `maxChoices`.
        let items: [String]
        let trips: [String]
    }

    static let maxChoices = 6
    private static let generic: Set<String> = ["booking", "bookings", "reservation", "reservations", "ticket", "tickets", "confirmation"]
    private static let articles: Set<String> = ["my", "the", "our", "a", "an"]
    private static let tripWords: Set<String> = ["trip", "holiday"]

    /// Nil unless it reads as "move <something booked> into <one of their trips>".
    static func read(_ text: String, things: [Thing], trips: [Trip]) -> Match? {
        var words = NativeCommand.folded(text).split(separator: " ").map(String.init)
        while let first = words.first, ["please", "can", "could", "you"].contains(first) { words.removeFirst() }
        guard words.first == "move" else { return nil }
        words.removeFirst()
        guard let at = words.lastIndex(where: { $0 == "into" || $0 == "to" }) else { return nil }
        var what = Array(words[..<at]), where_ = Array(words[(at + 1)...])
        what.removeAll { articles.contains($0) }
        while let first = where_.first, articles.contains(first) { where_.removeFirst() }
        let saidBooking = !generic.isDisjoint(with: what)
        what.removeAll { generic.contains($0) }
        let wanted = where_.filter { !tripWords.contains($0) }
        guard !wanted.isEmpty, saidBooking || !what.isEmpty else { return nil }

        func nameWords(_ name: String) -> [String] { NativeCommand.folded(name).split(separator: " ").map(String.init) }
        let exact = trips.filter { nameWords($0.name).filter { !tripWords.contains($0) } == wanted }
        let found = exact.isEmpty ? trips.filter { Set(nameWords($0.name)).isSuperset(of: wanted) } : exact
        guard !found.isEmpty else { return nil }

        let items = things.filter { thing in
            (thing.booked || saidBooking) && Set(nameWords(thing.name)).isSuperset(of: what)
                && !found.allSatisfy { $0.id == thing.placeID }
        }
        // "Move the booking" with no name: only things that are booked.
        let kept = what.isEmpty ? items.filter(\.booked) : items
        guard !kept.isEmpty else { return nil }
        let ordered = kept.filter(\.booked) + kept.filter { !$0.booked }
        return Match(items: ordered.prefix(maxChoices).map(\.id), trips: found.prefix(maxChoices).map(\.id))
    }
}
