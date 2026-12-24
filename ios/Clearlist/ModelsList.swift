//
//  ClearList.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import Foundation
import SwiftData

@Model
final class ClearList {
    var id: UUID = UUID()
    var name: String = ""
    var emoji: String = "📝"
    var listType: ListType = ListType.general
    var accentColorHex: String = "#007AFF"
    var isPinned: Bool = false
    var isArchived: Bool = false
    var isPermanent: Bool = false
    /// Unused since assignments show whenever an item has someone (see
    /// `ListAssignments`); kept because CloudKit schemas can't drop fields.
    var isSplit: Bool = false
    /// Reusable starting point (holiday packing, party shop). Hidden from the
    /// everyday lists; starting one copies its items into a fresh list.
    var isTemplate: Bool = false
    /// Event details shown on the list (a party's date and place).
    var eventDate: Date? = nil
    var eventPlace: String? = nil
    /// When the event ends (a trip's last day); counts only when it isn't before `eventDate` (`effectiveEventEnd`).
    var eventEndDate: Date? = nil
    /// The event's structured place (see `place`, ModelsPlace.swift). Counts only while `eventPlace` is its
    /// name (`effectivePlace`). Flat optionals, never in `init`, so older CloudKit builds keep decoding.
    var placeName: String? = nil
    var placeAddress: String? = nil
    var placeLatitude: Double? = nil
    var placeLongitude: Double? = nil
    var placeMapsID: String? = nil
    var placeTimeZoneID: String? = nil
    var createdAt: Date = Date()
    var updatedAt: Date = Date()

    // CloudKit requires to-many relationships to be optional. Call sites keep using
    // `items` / `recipes`, which read and write these stored relationships.
    @Relationship(deleteRule: .cascade, inverse: \ListItem.list)
    var storedItems: [ListItem]? = []

    var items: [ListItem] {
        get { storedItems ?? [] }
        set { storedItems = newValue }
        _modify {
            var copy = storedItems ?? []
            yield &copy
            storedItems = copy
        }
    }

    @Relationship(deleteRule: .cascade, inverse: \Recipe.list)
    var storedRecipes: [Recipe]? = []

    var recipes: [Recipe] {
        get { storedRecipes ?? [] }
        set { storedRecipes = newValue }
        _modify {
            var copy = storedRecipes ?? []
            yield &copy
            storedRecipes = copy
        }
    }
    
    var storeLayout: StoreLayout?

    /// CKShare recordName — set when this list is shared via CloudKit.
    /// Legacy Phase 1 path; superseded by Supabase cooperative sharing below.
    var cloudShareRecordName: String? = nil

    /// True when this list lives in Supabase as a cooperative (multi-user) list.
    /// SwiftData stays the local working copy; SharedListSyncEngine keeps it
    /// in sync with `grocery_lists` / `list_items` over Realtime.
    var isSharedRemotely: Bool = false

    /// Collaboration copies belong to one Supabase identity. Nil legacy copies
    /// remain quarantined until their owner can be established safely.
    var sharedAccountScope: String? = nil
    /// The account that first backed up this personal iCloud-owned list.
    var backupAccountScope: String? = nil
    var legacyRecoveryCompleted: Bool = false

    func isVisible(in scope: String) -> Bool {
        #if DEBUG
        // `-clearlist.uiTestSeedVotes` (ServicesTripSeed.swift): a seeded shared trip shows while signed out.
        if isSharedRemotely, sharedAccountScope == "uitest-votes" { return true }
        #endif
        return !isSharedRemotely || (scope != "guest" && sharedAccountScope == scope)
    }

    func isEligibleForBackup(in scope: String) -> Bool {
        scope != "guest" && !isSharedRemotely && backupAccountScope == scope
    }

    @MainActor var isVisibleToCurrentAccount: Bool {
        isVisible(in: SupabaseManager.shared.accountScope)
    }

    /// The current user's role on this shared list: "owner" | "editor" | "viewer".
    var shareRole: String? = nil

    /// Supabase user id of the list owner. Nil for local-only lists.
    var shareOwnerId: String? = nil

    /// Optional budget in the user's local currency. When set, shown as a
    /// spending-vs-budget bar in ListCard and a warning inside ListDetailView.
    var budget: Double? = nil

    /// Optional reason why the list was archived. One of the preset strings from
    /// `ClearList.archiveReasons` or a custom value. Shown in ArchivedListsView.
    var archiveReason: String? = nil

    /// Set when all items on this list are checked off. Used to trigger the
    /// auto-archive nudge after the list has been 100% complete for 30+ minutes.
    var completedAt: Date? = nil

    /// Unused (weekly budget carryover was never shown); kept because CloudKit
    /// schemas can't drop fields.
    var weeklyBudgetResetDate: Date? = nil
    var budgetCarryover: Double? = nil

    // MARK: Recurrence & reminders
    //
    // All optional/defaulted so the SwiftData change is a safe lightweight
    // migration. `RecurrenceFrequency` maps the raw Int.

    /// 0 = off, 1 = daily, 2 = weekly, 3 = monthly.
    var recurrenceFrequency: Int = 0
    /// 1–7 (Calendar weekday, Sun = 1) for a weekly reset.
    var recurrenceWeekday: Int? = nil
    /// Day-of-month (1–28) for a monthly reset.
    var recurrenceDay: Int? = nil
    var recurrenceHour: Int = 20
    var recurrenceMinute: Int = 0
    /// When the recurring reset last ran — the reconcile pass compares against this.
    var lastResetAt: Date? = nil

    /// A "check you have everything" reminder before the list is needed.
    var reminderEnabled: Bool = false
    var reminderHour: Int = 17
    var reminderMinute: Int = 0
    /// Weekday for a repeating reminder (nil = one-time, uses `reminderDate`).
    var reminderWeekday: Int? = nil
    /// Exact fire date for a one-time reminder on a non-recurring list.
    var reminderDate: Date? = nil

    // MARK: Trips (holiday plan M5, ModelsTrip.swift)
    //
    // CloudKit: deploy the schema (`CD_layout`, `CD_parentListID`, `CD_rootListID`,
    // `CD_sortOrderInParent` on `CD_ClearList`) to Production before a build with them ships.

    /// How the list is shown: nil for a plain list, "itinerary" for a trip or a stop (`TripLayout`).
    /// Unknown values read as a plain list. Optional, no enum: older builds keep decoding.
    var layout: String? = nil
    /// The trip or stop this list sits in; nil at the top level. A plain id, not a relationship:
    /// CloudKit can deliver a stop before its trip, and older builds must be able to delete either alone.
    var parentListID: UUID? = nil
    /// The trip at the top of this list's tree; nil at the top level.
    var rootListID: UUID? = nil
    /// Order among the parent's stops (nil reads as 0).
    var sortOrderInParent: Int? = nil

    // MARK: The trip hub (ClearList V2, ARCHITECTURE.md A11; ServicesTripHub.swift)
    //
    // On a trip (its top list) only; its budget is `projectBudgetMinor` and `projectBudgetCurrency` below. CloudKit: deploy
    // `CD_travellers` and `CD_stayDraftJSON` on `CD_ClearList` to Production before V2 is on. All optional, never in
    // `init`. 0 and "" read as nil: there was one and it was taken away, which a personal list's next backup clears on the
    // server.

    /// How many people go (`grocery_lists.travellers`): not the members.
    var travellers: Int? = nil
    /// The choice of where to stay while it is worked out (`StayDraft.text`, `grocery_lists.stay_draft`).
    var stayDraftJSON: String? = nil

    /// ClearList V2 (`grocery_lists.purpose`, 20270101100000): what the list is for, in the person's own words, at most
    /// 280 characters. Optional, never in `init`; "" is one that was taken away, as `stayDraftJSON`. CloudKit: deploy
    /// `CD_purpose` on `CD_ClearList` to Production before V2 is on.
    var purpose: String? = nil

    // MARK: Groups and List Rules (docs/groups/DESIGN.md §5.1; ModelsGroups.swift)
    //
    // CloudKit: deploy `CD_groupID`, `CD_ruleMembersAdd`, `CD_ruleMembersTick`, `CD_ruleTickApproval`,
    // `CD_ruleMembersClear`, `CD_ruleMembersDeleteOwn`, `CD_rulesFollowGroup` and `CD_rulesRev` on
    // `CD_ClearList` to Production before a build with them ships. All optional, never in `init`: nil
    // reads as "not in a group" and the default rules, so older builds keep decoding.

    /// The group this list is in (a group is a list whose `layout` is "group"); nil when it is in none.
    /// A plain id, not a relationship, as `parentListID` is. The server holds it (docs/groups/DESIGN.md D46).
    var groupID: UUID? = nil
    /// The folder this person keeps the list in when the server can't hold that (D46): theirs alone, like a pin.
    /// CloudKit: deploy `CD_folderID` with the rest.
    var folderID: UUID? = nil
    /// The List Rules (nil reads as the default of each, see `ListRules`).
    var ruleMembersAdd: Bool? = nil
    var ruleMembersTick: Bool? = nil
    var ruleTickApproval: Bool? = nil
    var ruleMembersClear: Bool? = nil
    var ruleMembersDeleteOwn: Bool? = nil
    /// A grouped list follows its group's rules unless the owner customised it (nil reads as following).
    var rulesFollowGroup: Bool? = nil
    /// The server's revision of the rules (+1 per change).
    var rulesRev: Int? = nil

    // MARK: Projects (ClearList V2 A5; ModelsProject.swift)
    //
    // CloudKit: deploy `CD_projectType`, `CD_projectBudgetMinor`, `CD_projectBudgetCurrency` and `CD_projectLinksData`
    // on `CD_ClearList` to Production before a build with them ships. All optional, never in `init`.

    /// `ProjectType` raw value. Set on anything that is or was a project.
    var projectType: String? = nil
    /// The budget of a project or a trip in minor units, with its ISO 4217 currency: both or neither.
    var projectBudgetMinor: Int? = nil
    var projectBudgetCurrency: String? = nil
    /// `[LocalProjectLink]` as JSON: a project's links while they can't be on the server (ids only, no names).
    var projectLinksData: Data? = nil

    static let archiveReasons = ["Completed", "Seasonal", "On Hold", "Replaced"]

    init(
        id: UUID = UUID(),
        name: String,
        emoji: String? = nil,
        listType: ListType = .general,
        accentColorHex: String = "#007AFF",
        isPinned: Bool = false,
        isArchived: Bool = false,
        isPermanent: Bool = false,
        createdAt: Date = Date(),
        updatedAt: Date = Date(),
        items: [ListItem] = [],
        storeLayout: StoreLayout? = nil
    ) {
        self.backupAccountScope = "unassigned"
        self.id = id
        self.name = name
        self.emoji = emoji ?? listType.defaultEmoji
        self.listType = listType
        self.accentColorHex = accentColorHex
        self.isPinned = isPinned
        self.isArchived = isArchived
        self.isPermanent = isPermanent
        self.createdAt = createdAt
        self.updatedAt = updatedAt
        self.items = items
        self.storeLayout = storeLayout
    }
}

// MARK: - Recurrence & Reminders

/// How often a recurring list resets. Raw value is persisted in `recurrenceFrequency`.
enum RecurrenceFrequency: Int, CaseIterable, Identifiable {
    case off = 0, daily = 1, weekly = 2, monthly = 3
    var id: Int { rawValue }
    var label: String {
        switch self {
        case .off: return "Off"
        case .daily: return "Daily"
        case .weekly: return "Weekly"
        case .monthly: return "Monthly"
        }
    }
}

extension ClearList {
    var recurrence: RecurrenceFrequency {
        get { RecurrenceFrequency(rawValue: recurrenceFrequency) ?? .off }
        set { recurrenceFrequency = newValue.rawValue }
    }

    /// True when this list auto-resets on a schedule.
    var isRecurring: Bool { recurrence != .off }

    /// True when the list has any schedule the user set (drives the card badge).
    var hasSchedule: Bool { isRecurring || reminderEnabled }

    /// The `DateComponents` that describe the recurrence's firing time, or nil when off.
    var recurrenceComponents: DateComponents? {
        guard isRecurring else { return nil }
        var c = DateComponents()
        c.hour = recurrenceHour
        c.minute = recurrenceMinute
        switch recurrence {
        case .weekly:  c.weekday = recurrenceWeekday ?? 1          // default Sunday
        case .monthly: c.day = recurrenceDay ?? 1
        case .daily, .off: break
        }
        return c
    }

    /// Next reset instant strictly after `date`, or nil when not recurring.
    func nextResetDate(after date: Date, calendar: Calendar = .current) -> Date? {
        guard let components = recurrenceComponents else { return nil }
        return calendar.nextDate(after: date, matching: components,
                                 matchingPolicy: .nextTime)
    }

    /// When a recurring list's reminder repeats each cycle, or nil when the
    /// list isn't recurring (its reminder is then the one-time `reminderDate`).
    var reminderComponents: DateComponents? {
        guard isRecurring else { return nil }
        var c = DateComponents()
        c.hour = reminderHour
        c.minute = reminderMinute
        switch recurrence {
        case .weekly:  c.weekday = reminderWeekday ?? recurrenceWeekday ?? 1
        case .monthly: c.day = recurrenceDay ?? 1
        case .daily, .off: break
        }
        return c
    }

    /// Resets the list for a new cycle: un-ticks every item (keeping them) and
    /// clears the completion marker. Used by the recurring-reset reconcile pass.
    /// The most recent reset instant at or before `now` after `date`; nil when none is due.
    func latestResetDate(after date: Date, now: Date = Date(), calendar: Calendar = .current) -> Date? {
        var latest: Date?
        var cursor = date
        // Bounded: a daily list left for years still ends.
        for _ in 0..<5_000 {
            guard let next = nextResetDate(after: cursor, calendar: calendar), next <= now else { break }
            latest = next
            cursor = next
        }
        return latest
    }

    /// Un-ticks what was ticked before the reset at `due` (keeping the items and
    /// who's doing them), and restores what was crossed out before it. Ticks and
    /// cross-outs made since belong to the new cycle and stay, so running the
    /// same reset twice (two of the owner's devices) changes nothing.
    func resetForNewCycle(due: Date = Date(), now: Date = Date()) {
        var unticked: [ListItem] = []
        for item in items {
            if item.isChecked && (item.checkedAt ?? .distantPast) < due {
                item.isChecked = false
                item.checkedAt = nil
                item.checkedBy = nil
                unticked.append(item)
                // An untick never brings a leftover cross-out back (as `toggleChecked`).
                item.clearCrossOut()
            } else if let crossedOutAt = item.crossedOutAt, crossedOutAt < due {
                item.clearCrossOut()
            }
        }
        completedAt = nil
        lastResetAt = now
        markAsUpdated()
        followReset(of: unticked, due: due)
    }

    /// A new cycle unticks the items' other own rows too, those ticked before it; what was bought stays bought (V2 A12,
    /// `SameItem.reset`).
    private func followReset(of unticked: [ListItem], due: Date) {
        guard !isSharedRemotely, let context = modelContext, !unticked.isEmpty,
              let linked = try? context.fetch(FetchDescriptor<ListItem>(predicate: #Predicate { $0.sameItemID != nil })),
              !linked.isEmpty else { return }
        let identities = Set(unticked.map { $0.sameItemID ?? $0.id })
        let mains = (try? context.fetch(FetchDescriptor<ListItem>()))?.filter { identities.contains($0.id) } ?? []
        var family: [String: ListItem] = [:]
        for member in unticked + mains + linked.filter({ identities.contains($0.sameItemID!) }) {
            if !member.isDeleted, member.list != nil { family[member.id.uuidString.lowercased()] = member }
        }
        let rows = family.map { id, member in
            SameItem.Row(id: id, same: member.sameItemID?.uuidString.lowercased(),
                         shared: member.list?.isSharedRemotely == true, done: member.isChecked,
                         since: (member.checkedAt ?? .distantPast) >= due)
        }
        for id in SameItem.reset(rows, unticked: unticked.map { $0.id.uuidString.lowercased() }) {
            guard let member = family[id] else { continue }
            member.toggleChecked()
            member.list?.completedAt = nil
            member.list?.markAsUpdated()
        }
    }
}

// MARK: - Computed Properties

extension ClearList {
    /// Items still to get: neither checked nor crossed out (`ListItem.isOpen`).
    /// Every "remaining" / "N to get" count uses this.
    var uncheckedCount: Int {
        items.filter(\.isOpen).count
    }
    
    /// Number of checked items
    var checkedCount: Int {
        items.filter { $0.isChecked }.count
    }

    /// The items that count toward "c of t" and progress: every item but the
    /// crossed-out ones (a checked item always counts, as a tick wins).
    var countedCount: Int {
        items.filter { !$0.isCrossedOut }.count
    }
    
    /// Progress as a value between 0 and 1: checked of counted, so crossed-out
    /// items are left out. 0 when nothing counts.
    var progress: Double {
        let counted = countedCount
        guard counted > 0 else { return 0 }
        return Double(checkedCount) / Double(counted)
    }

    /// Nothing left to get: every item is checked or crossed out (true for an
    /// empty list; callers that need items check `totalCount > 0`). Drives the
    /// "list is done" alert and the reminder cancel, as the server's `all_done`.
    var allCollected: Bool {
        items.allSatisfy { $0.isChecked || $0.isCrossedOut }
    }
    
    /// Every item, crossed out or not: what a template's "N items" copies.
    var totalCount: Int {
        items.count
    }
    
    /// Estimated total price of the items that count (crossed-out ones are left
    /// out: the budget bar and widget spend, decision D7).
    var estimatedTotal: Double? {
        let prices = items.filter { !$0.isCrossedOut }.compactMap { $0.priced.estimatedPrice }
        guard !prices.isEmpty else { return nil }
        return prices.moneySum
    }

    /// How far the estimated spend is toward the budget (0.0 – 1.0+).
    /// Returns nil when either budget or estimatedTotal is unset.
    var budgetUsageRatio: Double? {
        guard let b = budget, b > 0, let spent = estimatedTotal else { return nil }
        return spent / b
    }

    /// Semantic colour for the budget bar: green → orange → red as spend climbs.
    var budgetStatusColor: String {
        guard let ratio = budgetUsageRatio else { return "#34C759" }
        if ratio >= 1.0 { return "#FF3B30" }
        if ratio >= 0.8 { return "#FF9500" }
        return "#34C759"
    }

    /// True when the current user can only view (not edit) this shared list.
    var isSharedViewer: Bool {
        isSharedRemotely && (shareRole == "viewer" || shareRole == "revoked")
    }

}

// MARK: - Helper Methods

extension ClearList {
    /// Update the updatedAt timestamp
    func markAsUpdated() {
        updatedAt = Date()
    }
    
    /// Sort order that places a newly inserted item after every existing one.
    var nextSortOrder: Int {
        (items.map(\.sortOrder).max() ?? -1) + 1
    }

    /// Items in the order the list shows them. Ties (merged from two devices)
    /// break on id, so snapshots built from them are byte-stable.
    var orderedItems: [ListItem] {
        items.sorted { $0.sortOrder != $1.sortOrder ? $0.sortOrder < $1.sortOrder : $0.id.sortsBefore($1.id) }
    }

    /// The Lists screen's order: pinned first, then most recently updated.
    static func inHomeOrder(_ lists: [ClearList]) -> [ClearList] {
        lists.sorted {
            if $0.isPinned != $1.isPinned { return $0.isPinned }
            return $0.updatedAt != $1.updatedAt ? $0.updatedAt > $1.updatedAt : $0.id.sortsBefore($1.id)
        }
    }

    /// Back from the archive, it is an open list again: no "done, archive it?" nudge.
    func restoreFromArchive() {
        isArchived = false
        completedAt = nil
        markAsUpdated()
    }

    /// Add a new item to the list
    func addItem(_ item: ListItem) {
        items.append(item)
        markAsUpdated()
    }
    
    /// Remove an item from the list
    func removeItem(_ item: ListItem) {
        items.removeAll { $0.id == item.id }
        markAsUpdated()
    }
}

// MARK: - Collected Items

/// The item waiting in an undo-delete window, persisted so a relaunch can
/// finish the delete if the app was killed first.
enum PendingItemDelete {
    private static let key = "clearlist.pendingItemDelete"

    static var recordedID: UUID? {
        UserDefaults.standard.string(forKey: key).flatMap(UUID.init(uuidString:))
    }

    static func record(_ id: UUID) {
        UserDefaults.standard.set(id.uuidString, forKey: key)
    }

    static func clear() {
        UserDefaults.standard.removeObject(forKey: key)
    }
}

extension ClearList {
    var collectedItems: [ListItem] { items.filter(\.isChecked) }
}

enum CollectedItems {
    /// Deletes every checked item. `beforeDelete` runs for each item while it
    /// still exists, so shared lists can send the delete to other members.
    @discardableResult
    static func clear(
        from list: ClearList,
        in context: ModelContext,
        beforeDelete: (ListItem) -> Void = { _ in }
    ) -> Int {
        let collected = list.collectedItems
        guard !collected.isEmpty else { return 0 }
        for item in collected {
            beforeDelete(item)
            list.removeItem(item)
            context.delete(item)
        }
        list.completedAt = nil
        list.markAsUpdated()
        return collected.count
    }
}

/// When a permanent list finishes a shop, keep a dated copy of what was bought
/// in the archive, then clear those items so the list is ready to refill.
@MainActor
enum PermanentListCycle {
    @discardableResult
    static func archiveTripAndClear(
        _ list: ClearList,
        in context: ModelContext,
        on date: Date = Date(),
        beforeDelete: (ListItem) -> Void = { _ in }
    ) -> Int {
        let checked = list.collectedItems
        guard !checked.isEmpty else { return 0 }

        let formatter = DateFormatter()
        formatter.dateStyle = .medium
        formatter.timeStyle = .none

        let archive = ClearList(
            name: "\(list.name) · \(formatter.string(from: date))",
            emoji: list.emoji,
            listType: list.listType,
            accentColorHex: list.accentColorHex
        )
        archive.isArchived = true
        archive.archiveReason = "Completed"
        AccountDataMigration.bindNewPersonalList(archive)
        context.insert(archive)

        for item in checked {
            let copy = ListTemplates.copy(of: item, keepChecked: true)
            copy.list = archive
            context.insert(copy)
        }
        return CollectedItems.clear(from: list, in: context, beforeDelete: beforeDelete)
    }

    /// No trip is still in progress once the last check-off is this old.
    static let tripEndedAfter: TimeInterval = 12 * 60 * 60

    /// The automatic tidy-up of a permanent list that was shopped without
    /// pressing Finish: once the trip is over it is archived and cleared as
    /// Finish would have done. Shared lists are left alone (clearing them clears
    /// them for every member); Finish and Clear Collected stay the explicit paths.
    @discardableResult
    static func archiveEndedTrip(_ list: ClearList, now: Date = Date(), in context: ModelContext) -> Int {
        // A project's ticked tasks are its progress: never cleared by itself.
        guard list.isPermanent, !list.isArchived, !list.isTemplate, !list.isSharedRemotely, !list.isProject else { return 0 }
        let checkOffs = list.collectedItems.map { $0.checkedAt ?? .distantPast }
        guard let lastCheckOff = checkOffs.max(), now.timeIntervalSince(lastCheckOff) > tripEndedAfter else { return 0 }
        return archiveTripAndClear(list, in: context, on: lastCheckOff == .distantPast ? now : lastCheckOff)
    }
}

/// The pinned "Groceries" list a first launch starts with.
@MainActor
enum StarterGroceryList {
    /// Stands in for the starter's id when an install began with lists already
    /// in the store, so none is seeded later (after every list is deleted, say).
    static let notSeeded = "none"

    /// Seeds it only into an empty store: on a reinstall or a new device the
    /// user's lists may already be here, and must not gain a second Groceries.
    static func seed(in context: ModelContext) -> ClearList? {
        guard (try? context.fetchCount(FetchDescriptor<ClearList>())) == 0 else { return nil }
        let list = ClearList(name: "Groceries", emoji: "🛒", listType: .grocery, accentColorHex: "#34C759")
        list.isPinned = true
        AccountDataMigration.bindNewPersonalList(list)
        context.insert(list)
        return list
    }

    /// iCloud can deliver the user's lists after a starter was seeded (the store
    /// was empty at first launch). An unused starter — no items, never edited —
    /// is deleted once an older personal grocery list exists. The age check means
    /// two devices seeded at once keep exactly one starter between them.
    /// Returns false while undecided: the starter is unused and nothing older arrived.
    @discardableResult
    static func settle(_ id: UUID, in context: ModelContext) -> Bool {
        let descriptor = FetchDescriptor<ClearList>(predicate: #Predicate {
            !$0.isArchived && !$0.isTemplate && !$0.isSharedRemotely
        })
        let lists = (try? context.fetch(descriptor)) ?? []
        guard let starter = lists.first(where: { $0.id == id }),
              starter.items.isEmpty, starter.updatedAt.timeIntervalSince(starter.createdAt) < 1 else { return true }
        let rank = { (list: ClearList) in (list.createdAt, list.id.uuidString) }
        guard lists.contains(where: { $0.listType == .grocery && rank($0) < rank(starter) }) else { return false }
        context.delete(starter)
        return true
    }
}

// MARK: - Templates

@MainActor
enum ListTemplates {
    /// Copies a template into a new everyday list with every item unchecked.
    @discardableResult
    static func startList(
        from template: ClearList,
        named name: String? = nil,
        in context: ModelContext
    ) -> ClearList {
        let trimmed = name?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let list = ClearList(
            name: trimmed.isEmpty ? template.name : trimmed,
            emoji: template.emoji,
            listType: template.listType,
            accentColorHex: template.accentColorHex
        )
        list.budget = template.budget
        list.purpose = template.purpose
        list.storeLayout = template.storeLayout
        AccountDataMigration.bindNewPersonalList(list)
        context.insert(list)
        copyItems(from: template, to: list, in: context)
        return list
    }

    /// Saves a copy of `list` as a template and leaves the original untouched.
    @discardableResult
    static func saveAsTemplate(_ list: ClearList, in context: ModelContext) -> ClearList {
        let template = ClearList(
            name: list.name,
            emoji: list.emoji,
            listType: list.listType,
            accentColorHex: list.accentColorHex
        )
        template.isTemplate = true
        template.budget = list.budget
        template.purpose = list.purpose
        template.storeLayout = list.storeLayout
        AccountDataMigration.bindNewPersonalList(template)
        context.insert(template)
        copyItems(from: list, to: template, in: context)
        return template
    }

    static func copy(of item: ListItem, keepChecked: Bool = false) -> ListItem {
        let copy = ListItem(
            name: item.name,
            emoji: item.emoji,
            quantity: item.quantity,
            unit: item.unit,
            category: item.category,
            isChecked: keepChecked && item.isChecked,
            notes: item.notes,
            estimatedPrice: item.estimatedPrice,
            isRecurring: item.isRecurring,
            recurringInterval: item.recurringInterval,
            recipeSource: item.recipeSource,
            sortOrder: item.sortOrder
        )
        if copy.isChecked {
            copy.checkedAt = item.checkedAt
            copy.checkedBy = item.checkedBy
        }
        // A chores template keeps who does what.
        copy.assignedTo = item.assignedTo
        copy.assignedToUserID = item.assignedToUserID
        // Templates, archives and account copies keep the item's web page.
        copy.link = item.link
        // With its starting price: the same link, so the same key (M9e §2.3).
        copy.linkPriceMinor = item.linkPriceMinor
        copy.linkPriceCurrency = item.linkPriceCurrency
        copy.linkPriceAt = item.linkPriceAt
        copy.linkPriceKey = item.linkPriceKey
        // And a plan's fields (M5: `TripTreeEdits.movePlan`; nil on every plain list's items).
        copy.startAt = item.startAt
        copy.endAt = item.endAt
        copy.durationMinutes = item.durationMinutes
        copy.dayDate = item.dayDate
        copy.place = item.place
        copy.bookingRef = item.bookingRef
        copy.costMinor = item.costMinor
        copy.currency = item.currency
        copy.travelModeToNext = item.travelModeToNext
        // And its meal, or what a meal plan put there (V2).
        copy.mealJSON = item.mealJSON
        copy.mealShoppingJSON = item.mealShoppingJSON
        // And a booking's cancel-by date, and what its confirmation said (V2; as `bookingRef`).
        copy.cancelByText = item.cancelByText
        copy.bookingSaidJSON = item.bookingSaidJSON
        // And its details (V2), a newer version's included.
        copy.factsJSON = item.factsJSON
        return copy
    }

    private static func copyItems(from source: ClearList, to destination: ClearList, in context: ModelContext) {
        for item in source.orderedItems {
            let copy = copy(of: item)
            copy.list = destination
            context.insert(copy)
        }
        destination.markAsUpdated()
    }
}

