//
//  UtilitiesDinnerPlan.swift
//  Clearlist
//
//  "Review project" for a dinner party (ClearList V2 G5; BRIEF journey C): what the review sheet holds, what a proposal
//  from Ask fills in, the money, what stops it being saved, and what would change. Nothing here writes anything, and
//  nothing about anyone's diet or allergies is kept. Pure: no SwiftUI, no SwiftData, no network, no clock. Money is
//  whole minor units. Android copies this; the shared cases are ClearlistTests/DinnerPlanVectors.json.
//

import Foundation

/// Everything on the review sheet. A row is `saved` when it is already an item: its id is the item's.
nonisolated struct DinnerDraft: Equatable, Sendable {
    nonisolated struct Dish: Equatable, Sendable, Identifiable {
        var id: String
        var saved = false
        var name: String
        /// Who cooks it (`AssignablePerson.id`).
        var who: String? = nil
        var recipeID: String? = nil
    }

    nonisolated struct Buy: Equatable, Sendable, Identifiable {
        var id: String
        var saved = false
        var name: String
        var priceMinor: Int64? = nil
    }

    nonisolated struct Job: Equatable, Sendable, Identifiable {
        var id: String
        var saved = false
        var name: String
        /// Days before the dinner; 0 is the day itself.
        var daysBefore = 0
        /// "HH:mm".
        var time: String? = nil
        var who: String? = nil
    }

    var title = ""
    /// "yyyy-MM-dd".
    var day: String? = nil
    var time: String? = nil
    var guests: Int? = nil
    var budgetMinor: Int64? = nil
    var currency: String
    var dishes: [Dish] = []
    var shopping: [Buy] = []
    var jobs: [Job] = []
}

nonisolated enum DinnerPlan {
    static let maxDishes = 30, maxShopping = 200, maxJobs = 100, maxGuests = 500, maxDaysBefore = 14
    static let maxMinor: Int64 = 100_000_000_000

    // MARK: - From a proposal

    /// "18:30 Put the lamb in" is a job at 18:30; a line with no time is just a job.
    static func job(_ line: String, id: String) -> DinnerDraft.Job {
        let text = line.trimmingCharacters(in: .whitespacesAndNewlines)
        let parts = text.split(separator: " ", maxSplits: 1).map(String.init)
        if parts.count == 2, let time = clock(parts[0]) {
            let rest = parts[1].drop { " -–:".contains($0) }
            if !rest.isEmpty { return DinnerDraft.Job(id: id, name: String(rest), time: time) }
        }
        return DinnerDraft.Job(id: id, name: text)
    }

    private static func clock(_ word: String) -> String? {
        let parts = word.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 2, (1...2).contains(parts[0].count), parts[1].count == 2,
              parts.allSatisfy({ $0.allSatisfy { $0.isASCII && $0.isNumber } }),
              let hour = Int(parts[0]), let minute = Int(parts[1]), hour < 24, minute < 60 else { return nil }
        return String(format: "%02d:%02d", hour, minute)
    }

    static func guests(_ text: String?) -> Int? {
        guard let value = text.flatMap({ Int($0.trimmingCharacters(in: .whitespaces)) }), (1...maxGuests).contains(value) else { return nil }
        return value
    }

    /// What Ask suggested, as a draft. `budgetMinor` is already read in `currency`.
    static func read(title: String, day: String?, time: String?, guests text: String?, budgetMinor: Int64?, currency: String,
                     menu: [String], shopping: [String], preparation: [String]) -> DinnerDraft {
        var draft = DinnerDraft(currency: currency)
        draft.title = title
        draft.day = day
        draft.time = time
        draft.guests = guests(text)
        draft.budgetMinor = budgetMinor
        draft.dishes = menu.enumerated().map { DinnerDraft.Dish(id: "ask-d\($0.offset)", name: $0.element) }
        draft.shopping = shopping.enumerated().map { DinnerDraft.Buy(id: "ask-s\($0.offset)", name: $0.element) }
        draft.jobs = preparation.enumerated().map { job($0.element, id: "ask-j\($0.offset)") }
        return draft
    }

    /// The suggestion on top of what is there: it fills what is empty and adds what isn't already listed. It never
    /// changes what the person has set.
    static func merge(_ draft: DinnerDraft, adding more: DinnerDraft) -> DinnerDraft {
        var out = draft
        if out.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { out.title = more.title }
        out.day = out.day ?? more.day
        out.time = out.time ?? more.time
        out.guests = out.guests ?? more.guests
        out.budgetMinor = out.budgetMinor ?? more.budgetMinor
        func key(_ name: String) -> String { name.lowercased().split(separator: " ").joined(separator: " ") }
        var dishes = Set(out.dishes.map { key($0.name) }), shopping = Set(out.shopping.map { key($0.name) })
        var jobs = Set(out.jobs.map { key($0.name) })
        out.dishes += more.dishes.filter { dishes.insert(key($0.name)).inserted }
        out.shopping += more.shopping.filter { shopping.insert(key($0.name)).inserted }
        out.jobs += more.jobs.filter { jobs.insert(key($0.name)).inserted }
        return out
    }

    // MARK: - Money

    nonisolated struct Money: Equatable, Sendable {
        /// The prices typed in, added up.
        var planned: Int64
        /// Shopping lines with a name and no price.
        var unpriced: Int
        /// Budget less planned; negative is over. Nil without a budget.
        var left: Int64?
    }

    static func money(_ draft: DinnerDraft) -> Money {
        var planned: Int64 = 0, unpriced = 0
        for line in draft.shopping where !blank(line.name) {
            if let price = line.priceMinor { planned = min(maxMinor, planned + max(0, min(price, maxMinor))) } else { unpriced += 1 }
        }
        return Money(planned: planned, unpriced: unpriced, left: draft.budgetMinor.map { $0 - planned })
    }

    // MARK: - Saving

    nonisolated enum Problem: String, Sendable {
        /// The dinner needs a name.
        case noTitle = "no_title"
        /// A saved row can't lose its name: remove it on its list.
        case emptiedRow = "emptied_row"
        /// Preparation times need the dinner's date.
        case timeNeedsDay = "time_needs_day"
        case tooMany = "too_many"
    }

    private static func blank(_ name: String) -> Bool { name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }

    static func problems(_ draft: DinnerDraft) -> [Problem] {
        var out: [Problem] = []
        if blank(draft.title) { out.append(.noTitle) }
        if draft.dishes.contains(where: { $0.saved && blank($0.name) }) || draft.shopping.contains(where: { $0.saved && blank($0.name) })
            || draft.jobs.contains(where: { $0.saved && blank($0.name) }) { out.append(.emptiedRow) }
        if draft.day == nil && draft.jobs.contains(where: { !blank($0.name) && $0.time != nil && !$0.saved }) { out.append(.timeNeedsDay) }
        if draft.dishes.count > maxDishes || draft.shopping.count > maxShopping || draft.jobs.count > maxJobs { out.append(.tooMany) }
        return out
    }

    nonisolated struct Due: Equatable, Sendable {
        let daysBefore: Int
        let time: String
    }

    /// One saved row's changes; only what `sets…` says is written.
    nonisolated struct Edit: Equatable, Sendable {
        let id: String
        var name: String? = nil
        var setsWho = false
        var who: String? = nil
        var setsDue = false
        var due: Due? = nil
        var setsPrice = false
        var priceMinor: Int64? = nil

        var isEmpty: Bool { name == nil && !setsWho && !setsDue && !setsPrice }
    }

    nonisolated struct Changes: Equatable, Sendable {
        var title = false
        var date = false
        var budget = false
        /// Rows to add, blank ones left out.
        var dishes: [DinnerDraft.Dish] = []
        var shopping: [DinnerDraft.Buy] = []
        var jobs: [DinnerDraft.Job] = []
        var edits: [Edit] = []

        var isEmpty: Bool { !title && !date && !budget && dishes.isEmpty && shopping.isEmpty && jobs.isEmpty && edits.isEmpty }
    }

    static func changes(from old: DinnerDraft, to new: DinnerDraft) -> Changes {
        var out = Changes()
        out.title = old.title != new.title
        out.date = old.day != new.day || old.time != new.time
        out.budget = old.budgetMinor != new.budgetMinor || (new.budgetMinor != nil && old.currency != new.currency)
        out.dishes = new.dishes.filter { !$0.saved && !blank($0.name) }
        out.shopping = new.shopping.filter { !$0.saved && !blank($0.name) }
        out.jobs = new.jobs.filter { !$0.saved && !blank($0.name) }
        for row in new.dishes where row.saved {
            guard let was = old.dishes.first(where: { $0.id == row.id }) else { continue }
            var edit = Edit(id: row.id)
            if was.name != row.name { edit.name = row.name }
            if was.who != row.who { edit.setsWho = true; edit.who = row.who }
            if !edit.isEmpty { out.edits.append(edit) }
        }
        for row in new.shopping where row.saved {
            guard let was = old.shopping.first(where: { $0.id == row.id }) else { continue }
            var edit = Edit(id: row.id)
            if was.name != row.name { edit.name = row.name }
            if was.priceMinor != row.priceMinor { edit.setsPrice = true; edit.priceMinor = row.priceMinor }
            if !edit.isEmpty { out.edits.append(edit) }
        }
        for row in new.jobs where row.saved {
            guard let was = old.jobs.first(where: { $0.id == row.id }) else { continue }
            var edit = Edit(id: row.id)
            if was.name != row.name { edit.name = row.name }
            if was.who != row.who { edit.setsWho = true; edit.who = row.who }
            // A new date moves the times with it; a job with no time shown keeps whatever due date it had.
            if was.time != row.time || was.daysBefore != row.daysBefore || (old.day != new.day && row.time != nil) {
                edit.setsDue = true
                edit.due = row.time.map { Due(daysBefore: row.daysBefore, time: $0) }
            }
            if !edit.isEmpty { out.edits.append(edit) }
        }
        return out
    }
}
