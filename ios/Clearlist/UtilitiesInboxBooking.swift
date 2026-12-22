//
//  UtilitiesInboxBooking.swift
//  Clearlist
//
//  What a booking read by the Smart Inbox adds to the plan it files, and when a new confirmation is about a booking
//  already on a trip and has something to ask (ClearList V2 G1; API_CONTRACT §15.1, §18.4). Pure. Android ports it on
//  ClearlistTests/InboxBookingVectors.json.
//

import Foundation

nonisolated enum InboxBooking {
    struct Stamp: Codable, Equatable, Sendable {
        /// `StoredCancelBy.text`.
        var cancelBy: String?
        var said: BookingSaid?
    }

    /// The import's cancel-by date is the booking's, so only its first plan takes it: one deadline, not one for each leg.
    static func stamp(planID: String, isFirst: Bool, facts: [InboxDetails.Fact], cancelBy: String?, zoneAssumed: Bool,
                      sentAt: Int?) -> Stamp {
        let by = isFirst ? CancelBy(cancelBy) : nil
        var said = facts.first { $0.plan == planID.lowercased() }?.facts
        if let by { said?.cancelBy = by.text }
        return Stamp(cancelBy: by.map { StoredCancelBy($0, zoneAssumed: zoneAssumed).text },
                     said: said.map { BookingSaid(facts: $0, sentAt: sentAt) })
    }

    // MARK: Reviewing an action
    //
    // A proposed action about bookings already on a trip has parts: each difference on each plan, each cancellation, and
    // each plan of a `trip.add_plans` that isn't on a trip yet. Every part is answered on its own; the action closes only
    // when none is left.

    /// One plan on a trip against one of the message's bookings.
    struct Pair: Codable, Equatable, Sendable {
        /// The id the action would add that booking under; nil when the message gives none.
        var message: String?
        /// The plan on the trip.
        var plan: String
        var input: BookingPlanInput
    }

    struct Review: Codable, Equatable, Sendable {
        /// The first pair with a part to answer.
        var next: Int?
        /// The keys of the changes and cancellations not yet answered.
        var open: [String]
        /// The only plans a confirmation may add now; empty when it adds what it says, or nothing.
        var add: [String]
        /// Confirming the action as it stands would add a plan twice, or apply what wasn't accepted.
        var holdsConfirm: Bool
        /// "reviewed" or "dismiss" once every part is answered (§15.7).
        var closes: String?
    }

    /// What a comparison asks the person. An answered part is never asked, or applied, again.
    static func keys(plan: String, _ result: BookingChangeResult) -> [String] {
        switch result.verdict {
        case "unrelated": []
        case "cancellation": ["\(plan)|cancel"]
        default: result.changes.map { "\(plan)|\($0.field)|\($0.new)" }
        }
    }

    /// The pairs that are one booking: each plan is at most one of the message's, and each of the message's at most one
    /// plan. A shared reference alone matches every leg to every other, so the surer pairs are taken first: one that
    /// names the plan (its title or number), then one that brings no number the plan doesn't show, then one with more
    /// than the reference agreeing, then the closer.
    private static func matches(_ pairs: [Pair]) -> [(index: Int, result: BookingChangeResult)] {
        let found = pairs.enumerated().compactMap { index, pair -> (rank: [Int], index: Int, result: BookingChangeResult)? in
            let comparison = BookingPlan.compare(pair.input)
            let result = comparison.result
            guard result.verdict != "unrelated" else { return nil }
            let captured = pair.input.captured
            let number = BookingPlan.facts(pair.input).number
            let title = BookingChange.key(captured.title)
            let named = title != nil && title == BookingChange.key(pair.input.plan.name)
                || number != nil && BookingChange.key(number) == BookingChange.key(captured.number)
            return ([named ? 0 : 1, comparison.unplacedNumber == nil ? 0 : 1, result.reasons.first == "uncorroborated" ? 1 : 0,
                     result.changes.count, index], index, result)
        }.sorted { $0.rank.lexicographicallyPrecedes($1.rank) }
        var plans: Set<String> = [], messages: Set<String> = []
        return found.filter { match in
            let pair = pairs[match.index]
            guard !plans.contains(pair.plan), !(pair.message.map(messages.contains) ?? false) else { return false }
            plans.insert(pair.plan)
            if let message = pair.message { messages.insert(message) }
            return true
        }.map { ($0.index, $0.result) }.sorted { $0.0 < $1.0 }
    }

    /// `adds` for `trip.add_plans`, with `messages` the ids of the plans it would add. `answers`: true for a part accepted.
    static func review(adds: Bool, cancels: Bool, messages: [String], pairs: [Pair], answers: [String: Bool]) -> Review {
        var next: Int?
        var open: [String] = []
        /// The messages' bookings that are on a trip already.
        var onTrip: Set<String> = []
        let matched = matches(pairs)
        var asked = false
        for (index, result) in matched {
            let pair = pairs[index]
            if let message = pair.message { onTrip.insert(message) }
            let parts = keys(plan: pair.plan, result)
            asked = asked || !parts.isEmpty
            let unanswered = parts.filter { answers[$0] == nil && !open.contains($0) }
            if !unanswered.isEmpty, next == nil { next = index }
            open += unanswered
        }
        let fresh = adds && !cancels && !matched.isEmpty ? messages.filter { !onTrip.contains($0) } : []
        // A message that only repeats what the trip says asks nothing, and stays as any other.
        let reviewing = asked || !answers.isEmpty || !fresh.isEmpty && !onTrip.isEmpty
        let add = reviewing && open.isEmpty ? fresh : []
        let holds = reviewing && (adds ? add.isEmpty : true)
        let closes = reviewing && open.isEmpty && fresh.isEmpty ? dismissal(answers) : nil
        return Review(next: next, open: open, add: add, holdsConfirm: holds, closes: closes)
    }

    /// Whether what the message said may now be kept on `plan`: nothing on it is left to answer and something was
    /// accepted. Kept sooner, the changes still to answer would read as the person's own edits.
    static func remembers(plan: String, _ result: BookingChangeResult, answers: [String: Bool]) -> Bool {
        keys(plan: plan, result).allSatisfy { answers[$0] != nil } && answers.contains { $0.value && $0.key.hasPrefix("\(plan)|") }
    }

    /// How closing the action records it: "If they accept none, use `dismiss`" (§15.7).
    static func dismissal(_ answers: [String: Bool]) -> String { answers.values.contains(true) ? "reviewed" : "dismiss" }

    /// `payload` with only the plans whose ids are in `ids`, each beside its own id. Unchanged if it holds none of them.
    static func narrowed(_ payload: InboxJSON, to ids: [String]) -> InboxJSON {
        guard var object = payload.object, var allIDs = object["new_ids"]?.object else { return payload }
        for key in ["plans", "events"] {
            guard let plans = object[key]?.array, let planIDs = allIDs[key]?.array, plans.count == planIDs.count else { continue }
            let kept = planIDs.indices.filter { planIDs[$0].string.map { ids.contains($0.lowercased()) } ?? false }
            guard !kept.isEmpty else { continue }
            object[key] = .array(kept.map { plans[$0] })
            allIDs[key] = .array(kept.map { planIDs[$0] })
        }
        object["new_ids"] = .object(allIDs)
        return .object(object)
    }

    /// The message describes a booking the action no longer adds: the person was left with only the new plans. One of
    /// those sharing its booking reference with a plan on the trip is added all the same.
    static func isNarrowed(planIDs: [String], described: [String]) -> Bool {
        let planIDs = Set(planIDs.map { $0.lowercased() })
        return !planIDs.isEmpty && described.contains { !planIDs.contains($0.lowercased()) }
    }
}

/// The parts of each action this person has answered, on this device, until the action is closed.
nonisolated struct InboxBookingAnswers: @unchecked Sendable {
    let defaults: UserDefaults
    let scope: String

    private static func key(_ scope: String) -> String { "clearlist.inbox.bookingAnswers.\(scope)" }
    private func load() -> [String: [String: Bool]] { defaults.dictionary(forKey: Self.key(scope)) as? [String: [String: Bool]] ?? [:] }

    func answers(for action: UUID) -> [String: Bool] { load()[action.uuidString.lowercased()] ?? [:] }

    /// The first answer to a part stands.
    func record(_ part: String, accepted: Bool, for action: UUID) {
        var all = load()
        var answers = all[action.uuidString.lowercased()] ?? [:]
        guard answers[part] == nil else { return }
        answers[part] = accepted
        all[action.uuidString.lowercased()] = answers
        defaults.set(all, forKey: Self.key(scope))
    }

    func clear(_ action: UUID) {
        var all = load()
        all[action.uuidString.lowercased()] = nil
        defaults.set(all, forKey: Self.key(scope))
    }

    static func removeAll(scope: String, defaults: UserDefaults) { defaults.removeObject(forKey: key(scope)) }
}
