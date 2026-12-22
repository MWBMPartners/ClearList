//
//  ServicesWhenWhere.swift
//  Clearlist
//
//  What V2's location at capture and date reminders keep on this phone, and the reminder requests themselves (ClearList
//  V2 A12, UNI-05 and UNI-06). Nothing here is sent to ClearList's servers or to the AI service. Words are OWNER REVIEW.
//

import Foundation
import SwiftData
import UserNotifications

/// Where a photo taken with ClearList's camera was taken, until its item is written and for a month after, so a nearby
/// place can be matched to the words on it.
struct CaptureLocationStore {
    nonisolated struct Record: Codable, Equatable, Sendable {
        var captureID: UUID
        /// The item the capture is proposed as, once its review has been shown.
        var itemID: UUID?
        var fix: PlaceMatch.Fix
        var takenAt: Int
        /// The words read on the photo by this phone, top to bottom.
        var lines: [String]
    }

    /// The person's switch: off until they turn it on.
    static let settingKey = "clearlist.v2.captureLocation"
    static let keptDays = 30
    static let limit = 50

    var defaults: UserDefaults = .standard
    var scope: String

    static func key(_ scope: String) -> String { "clearlist.capturePlaces.\(scope)" }

    /// Never one older than `keptDays`, whether or not another photo has been taken since.
    private func load(now: Date = .now) -> [Record] {
        let oldest = Int(now.timeIntervalSince1970) - Self.keptDays * 86_400
        let all = defaults.data(forKey: Self.key(scope)).flatMap { try? JSONDecoder().decode([Record].self, from: $0) } ?? []
        return all.filter { $0.takenAt > oldest }
    }

    /// At launch: the old ones go from every account's store.
    static func prune(defaults: UserDefaults = .standard, now: Date = .now) {
        for stored in defaults.dictionaryRepresentation().keys where stored.hasPrefix(key("")) {
            let store = CaptureLocationStore(defaults: defaults, scope: String(stored.dropFirst(key("").count)))
            store.save(store.load(now: now))
        }
    }

    private func save(_ records: [Record]) {
        if records.isEmpty { defaults.removeObject(forKey: Self.key(scope)) }
        else if let data = try? JSONEncoder().encode(records) { defaults.set(data, forKey: Self.key(scope)) }
    }

    func add(_ record: Record, now: Date = .now) {
        var record = record
        record.lines = record.lines.prefix(PlaceMatch.maxLines).map { String($0.prefix(100)) }
        let kept = load(now: now).filter { $0.captureID != record.captureID }
        save(Array((kept + [record]).suffix(Self.limit)))
    }

    func record(capture: UUID, now: Date = .now) -> Record? { load(now: now).first { $0.captureID == capture } }
    func record(item: UUID, now: Date = .now) -> Record? { load(now: now).first { $0.itemID == item } }

    func link(capture: UUID, item: UUID) {
        var all = load()
        guard let index = all.firstIndex(where: { $0.captureID == capture }) else { return }
        all[index].itemID = item
        save(all)
    }

    func remove(capture: UUID) { save(load().filter { $0.captureID != capture }) }

    static func forget(scope: String, defaults: UserDefaults = .standard) { defaults.removeObject(forKey: key(scope)) }
}

/// One person's reminder choices, on this phone only: never on the list, so never on a shared one.
struct DateReminderStore {
    var defaults: UserDefaults = .standard

    static func listKey(_ id: UUID) -> String { "clearlist.dateReminders.list.\(id.uuidString)" }
    static func itemKey(_ id: UUID) -> String { "clearlist.dateReminders.item.\(id.uuidString)" }
    private static let sinceKey = "clearlist.dateReminders.since"
    private static let ledgerKey = "clearlist.dateReminders.ledger"

    private func decoded<T: Decodable>(_ type: T.Type, _ key: String) -> T? {
        defaults.data(forKey: key).flatMap { try? JSONDecoder().decode(type, from: $0) }
    }

    private func encode<T: Encodable>(_ value: T?, _ key: String) {
        if let value, let data = try? JSONEncoder().encode(value) { defaults.set(data, forKey: key) }
        else { defaults.removeObject(forKey: key) }
    }

    func settings(list: UUID) -> ReminderSettings { decoded(ReminderSettings.self, Self.listKey(list)) ?? ReminderSettings() }
    func set(_ settings: ReminderSettings, list: UUID) {
        encode(settings == ReminderSettings() ? nil : settings, Self.listKey(list))
    }

    func override(item: UUID) -> ReminderOverride? { decoded(ReminderOverride.self, Self.itemKey(item)) }
    func set(_ override: ReminderOverride?, item: UUID) {
        encode(override == ReminderOverride() ? nil : override, Self.itemKey(item))
    }

    struct Since: Codable, Equatable {
        var mark: String
        var at: Int
    }

    /// Another row has taken over from a deleted item: its choice and what has been delivered go with it.
    func move(from old: UUID, to new: UUID) {
        if let held = override(item: old) {
            set(held, item: new)
            set(nil, item: old)
        }
        var since = since
        since[new.uuidString] = since.removeValue(forKey: old.uuidString)
        self.since = since
        let (was, now) = (ItemDates.prefix(item: old.uuidString.lowercased()), ItemDates.prefix(item: new.uuidString.lowercased()))
        ledger = Dictionary(ledger.map { key, at in (key.hasPrefix(was) ? now + key.dropFirst(was.count) : key, at) }) { first, _ in first }
    }

    var since: [String: Since] {
        get { decoded([String: Since].self, Self.sinceKey) ?? [:] }
        nonmutating set { encode(newValue.isEmpty ? nil : newValue, Self.sinceKey) }
    }

    /// Reminder id to the second it was set for.
    var ledger: [String: Int] {
        get { decoded([String: Int].self, Self.ledgerKey) ?? [:] }
        nonmutating set { encode(newValue.isEmpty ? nil : newValue, Self.ledgerKey) }
    }
}

extension ListItem {
    /// One item shown in several lists is one thing to be reminded of (`ItemPlaces`), under this id.
    var reminderID: UUID { sameItemID ?? id }
}

/// An item's dates as they stand for this person.
@MainActor
enum ItemReminders {
    /// What should be pending for one item from now on, by this person's settings. Nothing for a list that isn't theirs
    /// to see, and on a shared list only for their own items and nobody's.
    static func wanted(for item: ListItem, store: DateReminderStore, since: Int, now: Int, zone: TimeZone,
                       myUserID: String?) -> [ItemReminder] {
        guard item.factsJSON?.isEmpty == false, let list = item.list, !list.isTemplate, !list.isArchived,
              list.isVisibleToCurrentAccount,
              !list.isSharedRemotely || item.assigneeKey == nil
                || (myUserID != nil && item.assignedToUserID?.lowercased() == myUserID?.lowercased())
        else { return [] }
        return ItemDates.reminders(item: item.reminderID.uuidString.lowercased(), facts: item.details,
                                   settings: store.settings(list: list.treeRootID), override: store.override(item: item.reminderID),
                                   closed: item.isChecked || item.isCrossedOut, since: since, now: now, zone: zone)
    }

    /// Every item's reminders, soonest first, leaving out what the phone already says (`ReminderPlan`).
    static func requests(in context: ModelContext, now date: Date, zone: TimeZone = .current, myUserID: String?,
                         store: DateReminderStore = DateReminderStore()) -> [(reminder: ItemReminder, request: UNNotificationRequest)] {
        let items = ListViewSafety.uniqueByID((try? context.fetch(
            FetchDescriptor<ListItem>(predicate: #Predicate { $0.factsJSON != nil }))) ?? [])
        let now = Int(date.timeIntervalSince1970)
        let ledger = store.ledger
        var since = store.since, seen: [String: DateReminderStore.Since] = [:]
        var out: [(reminder: ItemReminder, request: UNNotificationRequest)] = []
        // Once for each thing, however many lists show it. While the item itself is there, its own dates and settings
        // decide; once it has gone, the oldest row that reminds speaks for the others.
        let rows = Dictionary(grouping: items, by: \.reminderID)
        for (thing, copies) in rows {
            let main = copies.first { $0.id == thing } ?? (try? context.fetch(
                FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == thing })))?.first
            let candidates = main.flatMap { $0.isDeleted || $0.list == nil ? nil : [$0] }
                ?? copies.sorted { ($0.createdAt, $0.id.uuidString) < ($1.createdAt, $1.id.uuidString) }
            let override = store.override(item: thing)
            guard let item = candidates.first(where: { item in
                item.factsJSON?.isEmpty == false
                    && item.list.map { override?.on ?? store.settings(list: $0.treeRootID).on } == true
            }), let list = item.list else { continue }
            let key = thing.uuidString
            let mark = ReminderPlan.mark(item.details, on: true)
            let held = since[key].flatMap { $0.mark == mark ? $0 : nil } ?? .init(mark: mark, at: now)
            seen[key] = held
            var others: [Int] = []
            if let due = item.dueDate, NotificationService.remindsHere(item, myUserID: myUserID) {
                others.append(Int(due.timeIntervalSince1970))
            }
            if let at = CancelByReminder.fireAt(item.cancelByText, now: now) { others.append(at) }
            var reminders = wanted(for: item, store: store, since: held.at, now: now, zone: zone, myUserID: myUserID)
            reminders = ReminderPlan.without(reminders, others: others, hasCancelBy: item.cancelByText != nil, zone: zone)
            for reminder in ReminderPlan.undelivered(reminders, ledger: ledger, now: now) {
                out.append((reminder, request(reminder, item: item, list: list, zone: zone)))
            }
        }
        since = seen
        store.since = since
        return out.sorted { ($0.reminder.at, $0.reminder.id) < ($1.reminder.at, $1.reminder.id) }
    }

    private static func request(_ reminder: ItemReminder, item: ListItem, list: ClearList, zone: TimeZone) -> UNNotificationRequest {
        let content = UNMutableNotificationContent()
        content.title = "⏰ \(item.name)"
        let role = ItemDetailText.role(ItemFacts.DateRole(rawValue: reminder.role))
        let day = ItemFacts.When(start: reminder.day)
        content.body = "\(role) \(ItemDetailText.date(day)) · \(list.name)"
        content.sound = .default
        content.userInfo = ["listID": list.treeRootID.uuidString]
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        let parts = calendar.dateComponents([.year, .month, .day, .hour, .minute],
                                            from: Date(timeIntervalSince1970: TimeInterval(reminder.at)))
        return UNNotificationRequest(identifier: NotificationService.dateReminderPrefix + reminder.id, content: content,
                                     trigger: UNCalendarNotificationTrigger(dateMatching: parts, repeats: false))
    }

    /// Which of these items have passed or expired today. Worked out; nothing about an item is changed.
    static func passed(_ items: [ListItem], now: Date = .now, zone: TimeZone = .current) -> Set<UUID> {
        let now = Int(now.timeIntervalSince1970)
        return Set(items.filter {
            $0.factsJSON?.isEmpty == false && ItemDates.state($0.details, now: now, zone: zone).state != "open"
        }.map(\.id))
    }
}
