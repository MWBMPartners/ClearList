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
        }
    }

    var why: String {
        switch self {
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
        }
    }

    var symbol: String {
        switch self {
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
        }
    }
}

enum HomeCardText {
    static func title(_ card: HomeCard) -> String {
        switch card.kind {
        case .clash: "\(card.name) overlaps \(card.otherName ?? "")"
        case .approvals: card.count == 1 ? "1 tick to approve" : "\(card.count ?? 0) ticks to approve"
        case .inbox: card.count == 1 ? "1 item to review" : "\(card.count ?? 0) items to review"
        case .packing: "Pack for \(card.name)"
        case .lowStock: "\(capitalised(card.name)) may be running low"
        case .overdue, .overBudget, .nextPlan, .eventToday, .dueToday, .yours, .pinned, .recent, .trip, .event: card.name
        }
    }

    static func detail(_ card: HomeCard, now: Date, calendar: Calendar = .current) -> String {
        switch card.kind {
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
        case .trip: (card.days ?? 0) < 0 ? "Under way" : starts(card.days ?? 0)
        case .event: "\(inDays(card.days ?? 0)) · \(card.count ?? 0) left"
        case .packing: "\(card.count ?? 0) left to pack · \(starts(card.days ?? 0))"
        case .lowStock: "Based on your usual shopping pattern"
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
