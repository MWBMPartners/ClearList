//
//  UtilitiesTripAIPlacement.swift
//  Clearlist
//
//  What the trip screens show of AI suggestions, as pure rules (AI trips I2; docs/plans loop-ai-trip-plan.md I2):
//  whether to show anything at all, which drafts belong on a stop and a day, where a draft sits among the day's
//  plans, the words on a card, and what each decision sends. No SwiftUI and no store: tests pass states in.
//  Android: `core/features-logic` `TripAiPlacement.kt` (`TripAiPlacementTest`).
//
//  • NOTHING UNLESS PRESENT. The probe must say the server has the feature and the state must be `available` (the
//    server's switch lets this caller generate), or already hold drafts to show (a switch turned off later keeps
//    reading, voting and deciding working, §2.2.2). Off, an ordinary user sees no change at all.
//  • WHICH DRAFTS. Only `suggested` drafts, plus `discarded` ones (for Undo) when the person can decide; never an
//    accepted draft (it is an ordinary plan now), a `superseded` one, or a status this build doesn't know.
//  • WHERE. A timed draft sits before the first plan that starts after it, on its stop and its day; an untimed
//    draft goes to the stop's Ideas.
//

import Foundation

/// A row of a day or of Ideas: a plan (by its `TimedPlan.id`) or a draft.
nonisolated enum TripAIRow: Equatable, Sendable {
    case plan(String)
    case draft(TripAISuggestion)
}

nonisolated enum TripAIPlacement {
    /// Whether AI suggestions show at all (see the file header).
    static func shows(isAvailable: Bool?, state: TripAIState?) -> Bool {
        guard isAvailable == true, let state else { return false }
        return state.available || !state.shownSuggestions.isEmpty
    }

    /// The drafts on `stop`: suggested ones, and discarded ones for someone who can decide (their Undo).
    static func visible(_ state: TripAIState?, stop: UUID) -> [TripAISuggestion] {
        guard let state else { return [] }
        return state.shownSuggestions.filter { draft in
            guard draft.listId == stop else { return false }
            switch draft.statusValue {
            case .suggested: return true
            case .discarded: return state.canManage
            default: return false
            }
        }
    }

    /// The stop's drafts that belong in Ideas: the untimed ones, and any whose day the stop no longer has.
    static func ideaDrafts(_ drafts: [TripAISuggestion], days: [String]) -> [TripAISuggestion] {
        drafts.filter { $0.startAt == nil || !($0.dayDate.map(days.contains) ?? false) }
    }

    /// The rows of `day` (nil: Ideas) from the plans in the order shown and the stop's visible drafts. On a day,
    /// drafts of another day or without a time are left out and a draft sits before the first timed plan that starts
    /// after it (several before the same plan by start, then id); Ideas shows the plans first, then the drafts it
    /// is given (`ideaDrafts`).
    static func rows(plans: [TimedPlan], drafts: [TripAISuggestion], day: String?) -> [TripAIRow] {
        guard let day else {
            return plans.map { .plan($0.id) } + drafts.sorted(by: order).map { .draft($0) }
        }
        let mine = drafts.filter { $0.startAt != nil && $0.dayDate == day }.sorted(by: order)
        var before: [Int: [TripAISuggestion]] = [:]
        for draft in mine {
            let start = draft.startAt ?? .distantFuture
            let index = plans.firstIndex { plan in plan.start.map { $0 > start } ?? false } ?? plans.count
            before[index, default: []].append(draft)
        }
        var rows: [TripAIRow] = []
        for (index, plan) in plans.enumerated() {
            rows += (before[index] ?? []).map { .draft($0) }
            rows.append(.plan(plan.id))
        }
        rows += (before[plans.count] ?? []).map { .draft($0) }
        return rows
    }

    /// Start, then creation, then id: the server's own order.
    static func order(_ a: TripAISuggestion, _ b: TripAISuggestion) -> Bool {
        if a.startAt != b.startAt { return (a.startAt ?? .distantFuture) < (b.startAt ?? .distantFuture) }
        if a.createdAt != b.createdAt { return a.createdAt < b.createdAt }
        return a.id.uuidString < b.id.uuidString
    }
}

nonisolated enum TripAIDecisions {
    /// Owner or delegated admin (a local trip: the person): only they see Accept, Edit, Discard and the day actions.
    static func showsDecisions(_ state: TripAIState) -> Bool { state.canManage }

    /// A poll can be opened and closed on a shared trip by someone who can decide; a local draft has none.
    static func canPoll(_ state: TripAIState) -> Bool { state.canManage && state.mode == .shared }

    /// Members vote while a poll is open on a suggested shared draft, viewers too.
    static func canVote(_ state: TripAIState, _ draft: TripAISuggestion) -> Bool {
        state.mode == .shared && draft.pollOpen && draft.statusValue == .suggested
    }

    /// The tallies line, only when there's a poll or a vote to report.
    static func tallies(_ state: TripAIState, _ draft: TripAISuggestion) -> String? {
        guard state.mode == .shared, draft.pollOpen || draft.interested + draft.notInterested > 0 else { return nil }
        return TripAIText.tallies(interested: draft.interested, notInterested: draft.notInterested, notVoted: state.notVoted(draft))
    }

    /// A draft whose place or route isn't confirmed (or that went stale) asks before it is accepted.
    static func needsChecking(_ drafts: [TripAISuggestion]) -> Bool {
        drafts.contains { $0.validationValue != .current }
    }

    /// Accept Day: every suggested draft of the stop on that day, at most the server's batch.
    static func dayDrafts(_ state: TripAIState, stop: UUID, day: String) -> [TripAISuggestion] {
        TripAIPlacement.visible(state, stop: stop).filter { $0.statusValue == .suggested && $0.dayDate == day }
            .sorted(by: TripAIPlacement.order)
    }

    static func items(_ drafts: [TripAISuggestion], limit: Int) -> [TripAIItem] {
        drafts.prefix(limit).map { TripAIItem(suggestionId: $0.id, revision: $0.revision) }
    }

    /// The conflict reply in words: each draft named with its reason, so the person knows which to move.
    static func conflictMessage(_ conflicts: [TripAIConflict], drafts: [TripAISuggestion]) -> String {
        let lines = conflicts.map { conflict -> String in
            let name = drafts.first { $0.id == conflict.suggestionId }?.name
            return "\(name ?? TripAIText.aiSuggestion) \(TripAIText.conflictReason(conflict.reason))"
        }
        return lines.isEmpty ? TripAIText.message(for: .conflict([])) : lines.joined(separator: "\n")
    }
}

/// The words and times on a card. Names, places and reasons are the server's plain text: they are shown as typed.
nonisolated enum TripAIDraftText {
    static func formatter(zone: TimeZone, locale: Locale) -> Date.FormatStyle {
        Date.FormatStyle(date: .omitted, time: .shortened, locale: locale, calendar: Calendar(identifier: .gregorian), timeZone: zone)
    }

    /// "9:00 AM – 11:00 AM" in the stop's zone; nil for an Idea.
    static func timeRange(_ draft: TripAISuggestion, zone: TimeZone, locale: Locale = .current) -> String? {
        guard let start = draft.startAt else { return nil }
        let style = formatter(zone: zone, locale: locale)
        guard let end = draft.endAt else { return start.formatted(style) }
        return "\(start.formatted(style)) – \(end.formatted(style))"
    }

    /// "Musée d'Orsay, 1 Rue de la Légion d'Honneur"; nil without a place.
    static func place(_ draft: TripAISuggestion) -> String? {
        guard let place = draft.place else { return nil }
        return [place.name, place.address].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ", ")
    }

    /// "About 12 min walk, estimated at 10:00 AM"; nil without a travel time.
    static func travel(_ draft: TripAISuggestion, zone: TimeZone, locale: Locale = .current) -> String? {
        guard let minutes = draft.travelMinutes else { return nil }
        let checked = draft.routeCheckedAt.map { $0.formatted(formatter(zone: zone, locale: locale)) }
        return TripAIText.travelEstimate(minutes: minutes, mode: draft.travelMode, time: checked)
    }

    /// What VoiceOver reads for the card: it says the draft isn't confirmed.
    static func accessibilityLabel(_ draft: TripAISuggestion, zone: TimeZone, locale: Locale = .current) -> String {
        TripAIText.cardLabel(name: draft.name, time: timeRange(draft, zone: zone, locale: locale))
    }
}
