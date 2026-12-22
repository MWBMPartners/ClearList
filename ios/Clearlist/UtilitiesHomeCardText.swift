//
//  UtilitiesHomeCardText.swift
//  Clearlist
//
//  The words on V2's Home cards (docs/clearlist-v2/ARCHITECTURE.md A3). Every word here is OWNER REVIEW.
//  Android's strings cite this file.
//

import Foundation

extension HomeSection {
    var title: String {
        switch self {
        case .attention: "Needs Attention"
        case .today: "Today"
        case .pinned: "Pinned"
        case .plans: "Active Plans"
        case .suggestions: "Suggestions"
        }
    }
}

extension HomeCardKind {
    /// What the kind is called where it can be turned back on.
    var name: String {
        switch self {
        case .cancelBy: "Cancel-by Dates"
        case .unassigned: "Unassigned Items"
        case .mealToday: "Today's Meals"
        case .project: "Projects"
        case .mealPlan: "Meal Plans"
        case .mealPrep: "Meal Shopping"
        case .clash: "Overlapping Plans"
        case .overdue: "Overdue Items"
        case .approvals: "Ticks to Approve"
        case .inbox: "Inbox Reviews"
        case .overBudget: "Lists over Budget"
        case .nextPlan: "Next Plan"
        case .eventToday: "Events Today"
        case .dueToday: "Items Due Today"
        case .yours: "Items for You"
        case .pinned: "Pinned Lists"
        case .recent: "Recent Lists"
        case .trip: "Trips"
        case .event: "Upcoming Events"
        case .packing: "Packing"
        case .lowStock: "Running Low"
        case .cookAgain: "Cook It Again"
        }
    }

    var why: String {
        switch self {
        case .cancelBy: "This booking's cancel-by date is within 3 days."
        case .unassigned: "This shared list has unticked items due within 3 days that nobody is assigned to."
        case .mealToday: "This meal is planned for today."
        case .project: "This project has tasks left to do."
        case .mealPlan: "This meal plan has meals planned today or later."
        case .mealPrep: "A meal is planned for tomorrow, and this plan's shopping isn't all ticked."
        case .clash: "Two plans on the same day of this trip have times that overlap."
        case .overdue: "This item's due date has passed and it isn't ticked."
        case .approvals: "You approve ticks on this list, and someone is waiting."
        case .inbox: "Smart Inbox needs your answer before it can file these."
        case .overBudget: "This list's estimated total is more than its budget."
        case .nextPlan: "This is the next timed plan on your trip."
        case .eventToday: "This list's date is today."
        case .dueToday: "This item is due today."
        case .yours: "These items are assigned to you."
        case .pinned: "You pinned this list."
        case .recent: "You haven't pinned any lists, so Home shows the ones you use most."
        case .trip: "This trip is under way or starts within 30 days."
        case .event: "This list's date is within 30 days."
        case .packing: "This trip starts within 3 days and there is packing left."
        case .lowStock: "You usually tick this off at a steady interval, and it's been at least that long. ClearList can't see what you have at home."
        case .cookAgain: "You cooked this a while ago and haven't planned it since."
        }
    }

    var symbol: String {
        switch self {
        case .cancelBy: "clock.badge.exclamationmark"
        case .unassigned: "person.2"
        case .mealToday: "fork.knife"
        case .project: "checklist"
        case .mealPlan: "fork.knife"
        case .mealPrep: "cart"
        case .clash: "exclamationmark.triangle"
        case .overdue: "clock.badge.exclamationmark"
        case .approvals: "checkmark.seal"
        case .inbox: "tray"
        case .overBudget: "chart.line.uptrend.xyaxis"
        case .nextPlan: "arrow.right.circle"
        case .eventToday, .event: "calendar"
        case .dueToday: "clock"
        case .yours: "person.crop.circle"
        case .pinned, .recent: "list.bullet"
        case .trip: "airplane"
        case .packing: "suitcase"
        case .lowStock: "cart"
        case .cookAgain: "frying.pan"
        }
    }
}

enum HomeCardText {
    static func title(_ card: HomeCard) -> String {
        switch card.kind {
        case .cancelBy: "Decide about \(card.name)"
        case .unassigned: card.count == 1 ? "1 item has nobody assigned" : "\(card.count ?? 0) items have nobody assigned"
        case .mealPrep: "Shop for tomorrow's meals"
        case .clash: "\(card.name) overlaps \(card.otherName ?? "")"
        case .approvals: card.count == 1 ? "1 tick to approve" : "\(card.count ?? 0) ticks to approve"
        case .inbox: card.count == 1 ? "1 item to review" : "\(card.count ?? 0) items to review"
        case .packing: "Pack for \(card.name)"
        case .lowStock: "\(capitalised(card.name)) may be running low"
        case .cookAgain: "Cook \(card.name) again?"
        case .overdue, .overBudget, .nextPlan, .eventToday, .dueToday, .mealToday, .yours, .pinned, .recent, .trip, .event,
             .project, .mealPlan: card.name
        }
    }

    static func detail(_ card: HomeCard, now: Date, calendar: Calendar = .current) -> String {
        switch card.kind {
        case .cancelBy: "\(cancelBy(card.cancelBy, now: now)) · \(card.otherName ?? "")"
        case .unassigned: "\(card.name) · Due within 3 days"
        case .mealToday: "\(mealSlot(card.slot)) · \(card.otherName ?? "")"
        case .mealPrep: "\(card.count ?? 0) still to tick · \(card.name)"
        case .project, .mealPlan: plan(card, lead: nil)
        case .clash: inDays(card.days ?? 0)
        case .overdue: "\(card.otherName ?? "") · \(overdue(card.date, now: now, calendar: calendar))"
        case .approvals: card.name
        case .inbox: "Smart Inbox"
        case .overBudget: "Over budget"
        case .nextPlan: card.otherName ?? ""
        case .eventToday: "Today"
        case .dueToday: "\(card.otherName ?? "") · Due today"
        case .yours: "\(card.count ?? 0) for you"
        case .pinned, .recent: ""
        case .trip: plan(card, lead: (card.days ?? 0) < 0 ? "Under way" : starts(card.days ?? 0))
        case .event: plan(card, lead: inDays(card.days ?? 0))
        case .packing: "\(card.count ?? 0) left to pack · \(starts(card.days ?? 0))"
        case .lowStock: "Based on your usual shopping pattern"
        case .cookAgain: "Last cooked \(Kitchen.age(card.days ?? 0))"
        }
    }

    /// A plan's "when · done of total", then its next step on a second line. What it has none of, it doesn't say.
    private static func plan(_ card: HomeCard, lead: String?) -> String {
        let progress = card.total.flatMap { $0 > 0 ? "\(card.done ?? 0) of \($0) done" : nil }
        let first = [lead, progress].compactMap { $0 }.joined(separator: " · ")
        return [first, nextStep(card)].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: "\n")
    }

    /// The trip hub's kinds (`TripHubStep`), in its words, or the next item.
    private static func nextStep(_ card: HomeCard) -> String? {
        switch card.step {
        case "item", "nextPlan": card.stepName.map { "Next: \($0)" }
        case "decideCancellation": "Next: decide about \(card.stepName ?? "this booking")"
        case "completeBooking": "Next: finish \(card.stepName ?? "this booking")"
        case "fixOverlap": "Next: check overlapping plans"
        case "addPlan": "Next: add a first plan"
        case "pack": "Next: finish packing"
        case "addDates": "Next: add the trip's dates"
        default: nil
        }
    }

    /// A stored cancel-by in the trip hub's words (`TripHubText.cancelBy`, which replaces this once the trip screens merge):
    /// an assumed zone says so.
    static func cancelBy(_ stored: String?, now: Date, locale: Locale = .current) -> String {
        guard let stored = StoredCancelBy(stored) else { return "" }
        let moment = [TripText.headerDate(stored.by.date, locale: locale), stored.by.time].compactMap { $0 }.joined(separator: ", ")
        let city = stored.by.zone.split(separator: "/").last.map { $0.replacingOccurrences(of: "_", with: " ") } ?? stored.by.zone
        let text = stored.zoneAssumed ? "\(moment) (\(city) time, assumed)" : "\(moment) (\(city) time)"
        let mention = stored.by.mention(now: Int(now.timeIntervalSince1970))
        switch mention.level {
        case "today": return "Cancel by today: \(text)"
        case "soon", "coming": return mention.daysLeft == 1 ? "Cancel by \(text): 1 day left" : "Cancel by \(text): \(mention.daysLeft) days left"
        default: return "Cancel by \(text)"
        }
    }

    static func mealSlot(_ slot: Int?) -> String {
        switch slot {
        case 0: "Breakfast"
        case 1: "Lunch"
        case 2: "Dinner"
        case 3: "Snack"
        default: "Meal"
        }
    }

    static func inDays(_ days: Int) -> String {
        switch days {
        case ..<1: "Today"
        case 1: "Tomorrow"
        default: "In \(days) days"
        }
    }

    static func starts(_ days: Int) -> String {
        switch days {
        case ..<1: "Starts today"
        case 1: "Starts tomorrow"
        default: "Starts in \(days) days"
        }
    }

    static func overdue(_ due: Date?, now: Date, calendar: Calendar) -> String {
        let days = due.flatMap { calendar.dateComponents([.day], from: calendar.startOfDay(for: $0), to: calendar.startOfDay(for: now)).day } ?? 0
        return days <= 1 ? "Due yesterday" : "Due \(days) days ago"
    }

    /// Purchase history keeps names in lower case.
    static func capitalised(_ name: String) -> String { name.prefix(1).localizedUppercase + name.dropFirst() }
}
