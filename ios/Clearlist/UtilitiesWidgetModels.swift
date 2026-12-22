//
//  UtilitiesWidgetModels.swift
//  Clearlist
//
//  Pure, Foundation-only widget logic that the app, the widget extension, the Watch and the unit tests share:
//  `WidgetStyleResolver` (how a widget draws in each rendering context, docs/widgets/DESIGN.md W3, W4) and the
//  derivations of §4.4 (List, Today, Group, Chores and Inbox content, timelines, relevance). Android mirrors them in
//  `WidgetLook.kt` and `WidgetModels.kt`; `ClearlistTests/WidgetVectors.json` is the shared truth.
//

import Foundation

/// The WidgetKit kind strings, one per widget (docs/widgets/DESIGN.md §5, W14).
nonisolated enum WidgetKinds {
    static let list = "ClearlistWidget"
    static let today = "TodayWidget"
    static let group = "GroupWidget"
    static let chores = "ChoresWidget"
    static let inbox = "InboxWidget"
    static let nowNext = "TripNowNextWidget"
    /// The kinds the list snapshot feeds (W14: "`writeWidgetData` changed").
    static let snapshotFed = [list, today, group, chores]
}

/// A widget's "Style" option: the app's style, or one fixed style (W3). Raw values match the `WidgetStyleOption` AppEnum.
nonisolated enum WidgetStyleChoice: String, CaseIterable, Sendable {
    case matchApp, native, ledger, tint, soft, compact
}

/// Which typefaces a widget draws in (W5).
nonisolated enum TypefaceKind: Equatable, Sendable {
    /// The system font: accessory families, the Dynamic Island, the Watch.
    case system
    /// The style's bundled faces (`FontFamily`): Home Screen families and the Live Activity card.
    case bundled
}

nonisolated enum WidgetStyleResolver {
    /// What the widget is being drawn into.
    struct Context: Equatable, Sendable {
        /// `widgetRenderingMode == .fullColor` (not tinted, clear or vibrant).
        var isFullColor: Bool
        /// `showsWidgetContainerBackground`.
        var showsContainerBackground: Bool
        /// A Lock Screen accessory family.
        var isAccessory: Bool

        init(isFullColor: Bool = true, showsContainerBackground: Bool = true, isAccessory: Bool = false) {
            self.isFullColor = isFullColor
            self.showsContainerBackground = showsContainerBackground
            self.isAccessory = isAccessory
        }
    }

    struct Look: Equatable, Sendable {
        let style: AppStyle
        /// True only in full colour with the container background shown; otherwise every fill is dropped (§3.1).
        let fills: Bool
        let typeface: TypefaceKind
    }

    /// The mirrored app style; anything missing or unknown is Native (W2).
    static func appStyle(raw: String?) -> AppStyle {
        raw.flatMap(AppStyle.init(rawValue:)) ?? .native
    }

    static func look(option: WidgetStyleChoice, appStyleRaw: String?, context: Context) -> Look {
        let style: AppStyle
        switch option {
        case .matchApp: style = appStyle(raw: appStyleRaw)
        case .native: style = .native
        case .ledger: style = .ledger
        case .tint: style = .tint
        case .soft: style = .soft
        case .compact: style = .compact
        }
        let fills = context.isFullColor && context.showsContainerBackground && !context.isAccessory
        return Look(style: style, fills: fills, typeface: context.isAccessory ? .system : .bundled)
    }
}

// MARK: - Widget derivations (docs/widgets/DESIGN.md §4.4)
//
// Each function is pure and takes `now` and a `Calendar` where the date matters. The widgets, the Watch and the tests call them
// with the snapshot, so the content of Today, Group, Chores and Inbox is worked out when the timeline is built, not stored.
// Android mirrors them line for line in `WidgetModels.kt`; `ClearlistTests/WidgetVectors.json` holds the cases both run.

/// The List widget's derivations.
nonisolated enum ListWidgetModel {
    /// Unticked items (pending included, which count as left) in snapshot order, then ticked ones, up to `limit`.
    static func rows(_ list: WidgetListSnapshot, limit: Int) -> [WidgetItemSnapshot] {
        guard limit > 0 else { return [] }
        let left = list.items.filter { !$0.isChecked }
        let done = list.items.filter { $0.isChecked }
        return Array((left + done).prefix(limit))
    }

    /// Items that aren't ticked. A pending tick is still left (W12).
    static func left(_ list: WidgetListSnapshot) -> Int {
        list.items.filter { !$0.isChecked }.count
    }

    /// "5 left"; with nothing left, "Done" (OWNER REVIEW).
    static func leftText(_ left: Int) -> String {
        left > 0 ? "\(left) left" : "Done"
    }

    /// The longest name a chip shows.
    static let chipLength = 10

    /// The first word of `name`, cut to `chipLength` characters; nil when there is none.
    static func firstWord(_ name: String?) -> String? {
        guard let word = name?.split(whereSeparator: { $0.isWhitespace }).first else { return nil }
        return String(word.prefix(chipLength))
    }

    /// "You" for the person's own, else the assignee's first name.
    static func assigneeChip(_ item: WidgetItemSnapshot) -> String? {
        if item.assignedToMe == true { return "You" }
        return firstWord(item.assignee)
    }

    /// "+ Alex": who added it, on a shared list, when it wasn't the person.
    static func adderChip(_ item: WidgetItemSnapshot) -> String? {
        firstWord(item.addedBy).map { "+ \($0)" }
    }

    /// The assignee, then the adder.
    static func chips(_ item: WidgetItemSnapshot) -> [String] {
        [assigneeChip(item), adderChip(item)].compactMap { $0 }
    }
}

/// One item of a list, with the list it is on (Today and Chores rows).
nonisolated struct WidgetListedItem: Equatable {
    let list: WidgetListSnapshot
    let item: WidgetItemSnapshot

    var key: String { "\(list.id)/\(item.id)" }
}

/// What Today shows (W9, §5.2).
nonisolated struct TodayModel: Equatable {
    var next: NowNextEntry?
    var due: [WidgetListedItem]
    var yours: [WidgetListedItem]
    var shopping: [WidgetListSnapshot]

    var isEmpty: Bool { next == nil && due.isEmpty && yours.isEmpty && shopping.isEmpty }

    /// - `next`: `NowNextPhase.current`.
    /// - `due`: unticked items due before the start of tomorrow, overdue ones included, by due date then list order.
    /// - `yours`: unticked items assigned to the person that aren't already in `due`, in list order.
    /// - `shopping`: grocery lists with something left, the `groceryID` list first, then snapshot order.
    static func make(lists: [WidgetListSnapshot], nowNext: [NowNextEntry], groceryID: String?, now: Date,
                     calendar: Calendar = .current) -> TodayModel {
        let startOfTomorrow = WidgetTimelines.startOfTomorrow(now, calendar: calendar)
        // An item shown in two lists is named once: by its own row when that is here (V2 A12).
        let rows = lists.flatMap { list in list.items.filter { !$0.isChecked }.map { WidgetListedItem(list: list, item: $0) } }
        let own = Set(rows.map { $0.item.id })
        var shown: Set<String> = []
        let unticked = rows.filter { row in
            guard let same = row.item.sameItemID else { return true }
            return !own.contains(same) && shown.insert(same).inserted
        }
        let dueEntries = unticked.enumerated().compactMap { index, entry -> (Int, Date, WidgetListedItem)? in
            guard let due = entry.item.dueAt, due < startOfTomorrow else { return nil }
            return (index, due, entry)
        }
        let due = dueEntries.sorted { ($0.1, $0.0) < ($1.1, $1.0) }.map { $0.2 }
        let dueKeys = Set(due.map(\.key))
        let yours = unticked.filter { $0.item.assignedToMe == true && !dueKeys.contains($0.key) }
        let groceries = lists.filter { $0.listType == "grocery" && ListWidgetModel.left($0) > 0 }
        let shopping = groceries.filter { $0.id == groceryID } + groceries.filter { $0.id != groceryID }
        return TodayModel(next: NowNextPhase.current(nowNext, at: now), due: due, yours: yours, shopping: shopping)
    }
}

/// The Group widget's rows (§5.3).
nonisolated struct GroupWidgetModel: Equatable {
    struct Row: Equatable {
        let listID: String, emoji: String, name: String, accentColorHex: String
        let left: Int, total: Int
    }
    var rows: [Row]
    var totalLeft: Int

    /// The group's lists in `listIDs` order; a list that isn't in `lists` is skipped.
    static func make(group: WidgetGroupSnapshot, lists: [WidgetListSnapshot]) -> GroupWidgetModel {
        let byID = Dictionary(lists.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        let rows = group.listIDs.compactMap { byID[$0] }.map {
            Row(listID: $0.id, emoji: $0.emoji, name: $0.name, accentColorHex: $0.accentColorHex,
                left: ListWidgetModel.left($0), total: $0.items.count)
        }
        return GroupWidgetModel(rows: rows, totalLeft: rows.reduce(0) { $0 + $1.left })
    }
}

/// The Chores widget's content (§5.4, W12).
nonisolated struct ChoresModel: Equatable {
    enum Mode: String, CaseIterable, Sendable { case automatic, toApprove, myChores }
    /// Which pane the widget draws.
    enum Pane: String, Sendable { case approvals, mine, nothingToApprove, noChores }

    var pane: Pane
    /// Pending ticks other people made, on lists where this person approves, oldest first.
    var approvals: [WidgetListedItem]
    /// The person's own unticked chores on approval lists they don't run.
    var mine: [WidgetListedItem]
    /// Over the same lists and chores as `mine`, ticked ones included: ticked, waiting for approval, and all.
    var done: Int, waiting: Int, total: Int

    /// What the person has left: neither ticked nor waiting.
    var left: Int { max(total - done - waiting, 0) }

    static func make(lists: [WidgetListSnapshot], mode: Mode, now: Date) -> ChoresModel {
        _ = now
        let approvalLists = lists.filter { $0.isAdmin == true && $0.isShared == true }
        let approvals = approvalLists.enumerated().flatMap { listIndex, list in
            list.items.enumerated().compactMap { itemIndex, item -> (Int, Int, WidgetListedItem)? in
                guard item.isPending == true, item.pendingMine != true else { return nil }
                return (listIndex, itemIndex, WidgetListedItem(list: list, item: item))
            }
        }
        .sorted { lhs, rhs in
            switch (lhs.2.item.pendingAt, rhs.2.item.pendingAt) {
            case let (a?, b?) where a != b: return a < b
            case (_?, nil): return true
            case (nil, _?): return false
            default: return (lhs.0, lhs.1) < (rhs.0, rhs.1)
            }
        }
        .map { $0.2 }

        let choreLists = lists.filter { $0.needsApproval == true && $0.isAdmin == false }
        let chores = choreLists.enumerated().flatMap { listIndex, list in
            list.items.enumerated().compactMap { itemIndex, item -> (Int, Int, WidgetListedItem)? in
                guard item.assignedToMe == true || item.assignee == nil else { return nil }
                return (listIndex, itemIndex, WidgetListedItem(list: list, item: item))
            }
        }
        let mine = chores.filter { !$0.2.item.isChecked }.sorted { lhs, rhs in
            let (l, r) = (lhs.2.item, rhs.2.item)
            if (l.assignedToMe == true) != (r.assignedToMe == true) { return l.assignedToMe == true }
            switch (l.dueAt, r.dueAt) {
            case let (a?, b?) where a != b: return a < b
            case (_?, nil): return true
            case (nil, _?): return false
            default: return (lhs.0, lhs.1) < (rhs.0, rhs.1)
            }
        }.map { $0.2 }
        let done = chores.filter { $0.2.item.isChecked }.count
        let waiting = chores.filter { $0.2.item.isPending == true && $0.2.item.pendingMine == true }.count

        let pane: Pane
        switch mode {
        case .automatic:
            if !approvals.isEmpty { pane = .approvals }
            else if !mine.isEmpty { pane = .mine }
            else if lists.contains(where: { $0.needsApproval == true && $0.isAdmin == true }) { pane = .nothingToApprove }
            else { pane = .noChores }
        case .toApprove:
            pane = approvals.isEmpty ? .nothingToApprove : .approvals
        case .myChores:
            pane = chores.isEmpty ? .noChores : .mine
        }
        return ChoresModel(pane: pane, approvals: approvals, mine: mine, done: done, waiting: waiting, total: chores.count)
    }
}

/// The Smart Inbox widget's one sentence (W26).
nonisolated enum InboxWidgetModel {
    static func text(_ snapshot: WidgetInboxSnapshot?) -> String {
        guard let snapshot else { return "Nothing needs you" }
        if !snapshot.enabled { return "Smart Inbox is off" }
        switch snapshot.count {
        case ..<1: return "Nothing needs you"
        case 1: return "1 item needs you"
        default: return "\(snapshot.count) items need you"
        }
    }
}

/// When each widget's timeline has an entry (§4.6).
nonisolated enum WidgetTimelines {
    /// How long a provider waits before it asks again (W14).
    static let refresh: TimeInterval = 3_600

    static func startOfTomorrow(_ now: Date, calendar: Calendar) -> Date {
        let today = calendar.startOfDay(for: now)
        return calendar.date(byAdding: .day, value: 1, to: today) ?? today.addingTimeInterval(86_400)
    }

    /// The next local midnight after `now`.
    static func nextMidnight(after now: Date, calendar: Calendar) -> Date { startOfTomorrow(now, calendar: calendar) }

    /// The List widget: `now`, the event countdown's boundaries, and the next local midnight when a due date is today
    /// or tomorrow (so "due today" changes on time). Ascending, no repeats.
    static func listDates(eventDate: Date?, dueDates: [Date], now: Date, calendar: Calendar = .current) -> [Date] {
        var dates = [now] + EventPhase.boundaries(of: eventDate, after: now)
        let today = calendar.startOfDay(for: now)
        let afterTomorrow = calendar.date(byAdding: .day, value: 2, to: today) ?? today.addingTimeInterval(172_800)
        if dueDates.contains(where: { $0 >= today && $0 < afterTomorrow }) {
            dates.append(nextMidnight(after: now, calendar: calendar))
        }
        return ascending(dates)
    }

    /// Today: `now`, the Now and Next phase boundaries (at most 16), then the next local midnight.
    static func todayDates(nowNext: [NowNextEntry], now: Date, calendar: Calendar = .current) -> [Date] {
        ascending([now] + NowNextPhase.boundaries(nowNext, after: now) + [nextMidnight(after: now, calendar: calendar)])
    }

    /// Today's reload: the earliest of the next local midnight, its last boundary and `now` + 60 minutes.
    static func todayReloadAt(nowNext: [NowNextEntry], now: Date, calendar: Calendar = .current) -> Date {
        let boundaries = NowNextPhase.boundaries(nowNext, after: now)
        return ([nextMidnight(after: now, calendar: calendar), now.addingTimeInterval(refresh)] + boundaries.suffix(1)).min() ?? now
    }

    private static func ascending(_ dates: [Date]) -> [Date] {
        var seen = Set<Date>()
        return dates.sorted().filter { seen.insert($0).inserted }
    }
}

/// How much the system should surface a widget (`TimelineEntryRelevance`).
nonisolated enum WidgetRelevance {
    struct Score: Equatable {
        let score: Double
        /// Seconds the score lasts; nil for a score of 0.
        let duration: TimeInterval?
    }

    /// 100 when the next plan's leave-by (or start) is within 90 minutes, until its start; else 70 when something is due
    /// or yours, until midnight; else 40 when there is shopping, for 3 hours; else 0.
    static func today(_ model: TodayModel, now: Date, calendar: Calendar = .current) -> Score {
        if let next = model.next {
            let soonest = [next.leaveBy.flatMap { $0 > now ? $0 : nil }, next.start].compactMap { $0 }.min() ?? next.start
            if soonest.timeIntervalSince(now) <= 90 * 60 {
                return Score(score: 100, duration: max(next.start.timeIntervalSince(now), 0))
            }
        }
        if !model.due.isEmpty || !model.yours.isEmpty {
            return Score(score: 70, duration: WidgetTimelines.nextMidnight(after: now, calendar: calendar).timeIntervalSince(now))
        }
        if !model.shopping.isEmpty { return Score(score: 40, duration: 3 * 3_600) }
        return Score(score: 0, duration: nil)
    }
}

/// What a Live Activity shows when it has no pushed rows (W27).
nonisolated enum LiveActivityRows {
    /// The first `limit` unticked items of the list whose tick isn't refused.
    static func fallback(listID: String, snapshot: [WidgetListSnapshot], limit: Int) -> [WidgetItemSnapshot] {
        guard limit > 0, let list = snapshot.first(where: { $0.id == listID }) else { return [] }
        return Array(list.items.filter { !$0.isChecked && $0.tick != "refused" }.prefix(limit))
    }
}
