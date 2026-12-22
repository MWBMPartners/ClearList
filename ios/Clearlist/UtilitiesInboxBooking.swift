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

    /// The first of `inputs` (a plan against what the message says) with something to ask the person: a cancellation, or
    /// a field that reads differently.
    static func offer(_ inputs: [BookingPlanInput]) -> Int? {
        inputs.firstIndex { input in
            let result = BookingPlan.compare(input).result
            return result.verdict == "cancellation" || (result.verdict != "unrelated" && !result.changes.isEmpty)
        }
    }
}
