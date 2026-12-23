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
        let all = defaults.json([Record].self, forKey: Self.key(scope)) ?? []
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
        else { defaults.setJSON(records, forKey: Self.key(scope)) }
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

    private func encode<T: Encodable>(_ value: T?, _ key: String) {
        if let value, let data = try? JSONEncoder().encode(value) { defaults.set(data, forKey: key) }
        else { defaults.removeObject(forKey: key) }
    }

    func settings(list: UUID) -> ReminderSettings { defaults.json(ReminderSettings.self, forKey: Self.listKey(list)) ?? ReminderSettings() }
    func set(_ settings: ReminderSettings, list: UUID) {
        encode(settings == ReminderSettings() ? nil : settings, Self.listKey(list))
    }

    func override(item: UUID) -> ReminderOverride? { defaults.json(ReminderOverride.self, forKey: Self.itemKey(item)) }
    func set(_ override: ReminderOverride?, item: UUID) {
        encode(override == ReminderOverride() ? nil : override, Self.itemKey(item))
    }

    static func holdKey(_ id: UUID) -> String { "clearlist.dateReminders.hold.\(id.uuidString)" }

    /// Nothing when the item's dates have changed since.
    func hold(item: UUID, mark: String) -> ReminderHold {
        defaults.json(ReminderHold.self, forKey: Self.holdKey(item)).flatMap { $0.mark == mark ? $0 : nil } ?? ReminderHold(mark: mark)
    }

    func set(_ hold: ReminderHold, item: UUID) { encode(hold.isEmpty ? nil : hold, Self.holdKey(item)) }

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
        func renamed(_ key: String) -> String { key.hasPrefix(was) ? now + key.dropFirst(was.count) : key }
        ledger = Dictionary(ledger.map { (renamed($0.key), $0.value) }) { first, _ in first }
        if var hold = defaults.json(ReminderHold.self, forKey: Self.holdKey(old)) {
            if var snooze = hold.snooze {
                snooze.id = renamed(snooze.id)
                hold.snooze = snooze
            }
            hold.dismissed = Dictionary(hold.dismissed.map { (renamed($0.key), $0.value) }) { first, _ in first }
            set(hold, item: new)
            set(ReminderHold(), item: old)
        }
    }

    var since: [String: Since] {
        get { defaults.json([String: Since].self, forKey: Self.sinceKey) ?? [:] }
        nonmutating set { encode(newValue.isEmpty ? nil : newValue, Self.sinceKey) }
    }

    /// Reminder id to the second it was set for.
    var ledger: [String: Int] {
        get { defaults.json([String: Int].self, forKey: Self.ledgerKey) ?? [:] }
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

    /// What is coming for one thing, however many lists show it.
    struct Pending {
        var item: ListItem
        var list: ClearList
        var reminders: [ItemReminder]
        var since: DateReminderStore.Since
    }

    /// The row that speaks for a thing: while the item itself is there, its own dates and settings decide; once it has
    /// gone, the oldest row that reminds speaks for the others.
    static func speaker(_ thing: UUID, copies: [ListItem], in context: ModelContext, store: DateReminderStore) -> ListItem? {
        let main = copies.first { $0.id == thing } ?? (try? context.fetch(
            FetchDescriptor<ListItem>(predicate: #Predicate { $0.id == thing })))?.first
        let candidates = main.flatMap { $0.isDeleted || $0.list == nil ? nil : [$0] }
            ?? copies.sorted { ($0.createdAt, $0.id.uuidString) < ($1.createdAt, $1.id.uuidString) }
        let override = store.override(item: thing)
        return candidates.first { item in
            item.factsJSON?.isEmpty == false
                && item.list.map { override?.on ?? store.settings(list: $0.treeRootID).on } == true
        }
    }

    /// The due and cancel-by reminders the phone gives this row anyway.
    static func others(for item: ListItem, now: Int, myUserID: String?) -> [Int] {
        var out: [Int] = []
        if let due = item.dueDate, Int(due.timeIntervalSince1970) > now, NotificationService.remindsHere(item, myUserID: myUserID) {
            out.append(Int(due.timeIntervalSince1970))
        }
        if !item.isChecked, !item.isCrossedOut, let at = CancelByReminder.fireAt(item.cancelByText, now: now) { out.append(at) }
        return out
    }

    static func pending(_ thing: UUID, copies: [ListItem], in context: ModelContext, now: Int, zone: TimeZone,
                        myUserID: String?, store: DateReminderStore,
                        stored: (since: [String: DateReminderStore.Since], ledger: [String: Int])? = nil) -> Pending? {
        guard let item = speaker(thing, copies: copies, in: context, store: store), let list = item.list else { return nil }
        let mark = ReminderPlan.mark(item.details, on: true)
        let stored = stored ?? (store.since, store.ledger)
        let since = stored.since[thing.uuidString].flatMap { $0.mark == mark ? $0 : nil } ?? .init(mark: mark, at: now)
        var reminders = wanted(for: item, store: store, since: since.at, now: now, zone: zone, myUserID: myUserID)
        reminders = ReminderPlan.without(reminders, others: others(for: item, now: now, myUserID: myUserID),
                                         hasCancelBy: item.cancelByText != nil, zone: zone)
        let hold = store.hold(item: thing, mark: mark)
        // A snoozed one waits only while the item could still be reminded of at all.
        let end = hold.snooze.flatMap { open(item, $0, now: now, zone: zone, myUserID: myUserID) }
        reminders = ReminderPlan.held(reminders, hold: hold, end: end, now: now)
        return Pending(item: item, list: list, reminders: ReminderPlan.undelivered(reminders, ledger: stored.ledger, now: now),
                       since: since)
    }

    /// When the date a reminder is for is over; nil once it is, or the item is finished or not this person's to see.
    static func open(_ item: ListItem, _ reminder: ItemReminder, now: Int, zone: TimeZone, myUserID: String?) -> Int? {
        guard !item.isChecked, !item.isCrossedOut, let list = item.list, !list.isTemplate, !list.isArchived,
              list.isVisibleToCurrentAccount,
              !list.isSharedRemotely || item.assigneeKey == nil
                || (myUserID != nil && item.assignedToUserID?.lowercased() == myUserID?.lowercased())
        else { return nil }
        return ItemDates.end(dateID: reminder.dateID, day: reminder.day, facts: item.details, now: now, zone: zone)
    }

    /// Every item's reminders, soonest first, leaving out what the phone already says (`ReminderPlan`).
    static func requests(in context: ModelContext, now date: Date, zone: TimeZone = .current, myUserID: String?,
                         store: DateReminderStore = DateReminderStore()) -> [(reminder: ItemReminder, request: UNNotificationRequest)] {
        let items = ListViewSafety.uniqueByID((try? context.fetch(
            FetchDescriptor<ListItem>(predicate: #Predicate { $0.factsJSON != nil }))) ?? [])
        let now = Int(date.timeIntervalSince1970)
        var seen: [String: DateReminderStore.Since] = [:]
        var out: [(reminder: ItemReminder, request: UNNotificationRequest)] = []
        // Read once: nothing in the loop writes either.
        let stored = (since: store.since, ledger: store.ledger)
        for (thing, copies) in Dictionary(grouping: items, by: \.reminderID) {
            guard let found = pending(thing, copies: copies, in: context, now: now, zone: zone, myUserID: myUserID, store: store,
                                      stored: stored)
            else { continue }
            seen[thing.uuidString] = found.since
            for reminder in found.reminders {
                out.append((reminder, request(reminder, item: found.item, list: found.list, zone: zone,
                                              store: store, myUserID: myUserID)))
            }
        }
        store.since = seen
        return out.sorted { ($0.reminder.at, $0.reminder.id) < ($1.reminder.at, $1.reminder.id) }
    }

    private static func request(_ reminder: ItemReminder, item: ListItem, list: ClearList, zone: TimeZone,
                                store: DateReminderStore, myUserID: String?) -> UNNotificationRequest {
        let content = UNMutableNotificationContent()
        content.title = "⏰ \(item.name)"
        let role = ItemDetailText.role(ItemFacts.DateRole(rawValue: reminder.role))
        let day = ItemFacts.When(start: reminder.day)
        content.body = "\(role) \(ItemDetailText.date(day)) · \(list.name)"
        content.sound = .default
        content.userInfo = ["listID": list.treeRootID.uuidString, ReminderResponse.itemKey: item.reminderID.uuidString,
                            "reminderID": reminder.id, "reminderAt": reminder.at, "reminderDate": reminder.dateID,
                            "reminderRole": reminder.role, "reminderDay": reminder.day]
        // The buttons offered are the ones that still fit when it arrives.
        let offered = open(item, reminder, now: reminder.at, zone: zone, myUserID: myUserID).map {
            choices(for: item, now: reminder.at, end: $0, zone: zone, store: store).map(\.choice)
        } ?? []
        content.categoryIdentifier = ReminderResponse.category(offered)
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = zone
        let parts = calendar.dateComponents([.year, .month, .day, .hour, .minute],
                                            from: Date(timeIntervalSince1970: TimeInterval(reminder.at)))
        return UNNotificationRequest(identifier: NotificationService.dateReminderPrefix + reminder.id, content: content,
                                     trigger: UNCalendarNotificationTrigger(dateMatching: parts, repeats: false))
    }

    /// Which of these items have passed or expired today. A row that shows an item kept elsewhere goes with it. Worked
    /// out; nothing about an item is changed.
    static func passed(_ items: [ListItem], in context: ModelContext? = nil, now: Date = .now,
                       zone: TimeZone = .current) -> Set<UUID> {
        let now = Int(now.timeIntervalSince1970)
        let linked = items.compactMap(\.sameItemID)
        let shown = linked.isEmpty ? [] : (try? context?.fetch(
            FetchDescriptor<ListItem>(predicate: #Predicate { linked.contains($0.id) }))) ?? []
        let kept = Dictionary(shown.filter { !$0.isDeleted && $0.list != nil }.map { ($0.id, $0) }) { first, _ in first }
        return Set(items.filter { row in
            let item = row.sameItemID.flatMap { kept[$0] } ?? row
            return item.factsJSON?.isEmpty == false && ItemDates.state(item.details, now: now, zone: zone).state != "open"
        }.map(\.id))
    }

    // MARK: Snooze and dismiss

    /// From a notification's button, which may have launched the app.
    static func answerAndRefresh(_ response: ReminderResponse) async {
        let context = ClearlistApp.sharedModelContainer.mainContext
        answer(response, in: context, myUserID: SupabaseManager.shared.currentUserId)
        await NotificationService.shared.refreshDueReminders(in: context)
    }

    /// The last reminder of this thing's that has been delivered, from the ledger.
    static func delivered(_ thing: UUID, facts: ItemFacts, store: DateReminderStore, now: Int) -> ItemReminder? {
        let prefix = ItemDates.prefix(item: thing.uuidString.lowercased())
        guard let last = store.ledger.filter({ $0.key.hasPrefix(prefix) && $0.value <= now })
            .max(by: { ($0.value, $0.key) < ($1.value, $1.key) }) else { return nil }
        let parts = last.key.dropFirst(prefix.count).split(separator: ".").map(String.init)
        guard parts.count >= 3, parts[parts.count - 2].count == 8 else { return nil }
        let id = parts.dropLast(2).joined(separator: "."), digits = parts[parts.count - 2]
        guard let role = facts.dates.first(where: { $0.id == id })?.role else { return nil }
        let day = "\(digits.prefix(4))-\(digits.dropFirst(4).prefix(2))-\(digits.suffix(2))"
        return ItemReminder(id: last.key, at: last.value, dateID: id, role: role.rawValue, day: day, kind: "before", days: nil)
    }

    static func choices(for item: ListItem, now: Int, end: Int, zone: TimeZone,
                        store: DateReminderStore) -> [(choice: SnoozeChoice, at: Int)] {
        let settings = item.list.map { store.settings(list: $0.treeRootID) } ?? ReminderSettings()
        return ReminderPlan.snoozeChoices(now: now, end: end, time: store.override(item: item.reminderID)?.time ?? settings.time,
                                          quietFrom: settings.quietFrom, quietTo: settings.quietTo, zone: zone)
    }

    /// Every row of the thing `item` shows.
    static func copies(of item: ListItem, in context: ModelContext) -> [ListItem] {
        let thing = item.reminderID
        return (try? context.fetch(FetchDescriptor<ListItem>(
            predicate: #Predicate { $0.id == thing || $0.sameItemID == thing }))) ?? [item]
    }

    /// Dismisses a reminder, or puts it off. The item isn't touched. Nothing happens once the date is over or the item
    /// finished: its reminders have gone anyway.
    static func answer(_ response: ReminderResponse, in context: ModelContext, now date: Date = .now,
                       zone: TimeZone = .current, myUserID: String?, store: DateReminderStore = DateReminderStore()) {
        let thing = response.thing, reminder = response.reminder
        let rows = (try? context.fetch(FetchDescriptor<ListItem>(
            predicate: #Predicate { $0.id == thing || $0.sameItemID == thing }))) ?? []
        guard let item = speaker(thing, copies: rows, in: context, store: store) else { return }
        let now = Int(date.timeIntervalSince1970)
        let hold = store.hold(item: thing, mark: ReminderPlan.mark(item.details, on: true))
        guard let choice = response.choice else {
            store.set(ReminderPlan.dismissing(reminder, in: hold), item: thing)
            return
        }
        guard let end = open(item, reminder, now: now, zone: zone, myUserID: myUserID),
              let at = ReminderPlan.snoozeTime(choice, among: choices(for: item, now: now, end: end, zone: zone, store: store))
        else { return }
        store.set(ReminderPlan.snoozing(reminder, item: thing.uuidString.lowercased(), until: at, in: hold), item: thing)
    }
}

/// A button pressed on a date reminder.
nonisolated struct ReminderResponse: Equatable, Sendable {
    static let itemKey = "reminderItem"
    static let dismiss = "clearlist.reminder.dismiss"
    static let snoozePrefix = "clearlist.reminder.snooze."
    /// A notification has room for these two; the item's page has the rest.
    static let onNotification: [SnoozeChoice] = [.hour, .tomorrow]

    var thing: UUID
    var reminder: ItemReminder
    /// nil to dismiss.
    var choice: SnoozeChoice?

    init(thing: UUID, reminder: ItemReminder, choice: SnoozeChoice?) {
        self.thing = thing
        self.reminder = reminder
        self.choice = choice
    }

    /// Nil for a tap on the notification itself, and for any other notification.
    init?(action: String, userInfo: [AnyHashable: Any]) {
        guard let thing = (userInfo[Self.itemKey] as? String).flatMap(UUID.init(uuidString:)),
              let id = userInfo["reminderID"] as? String, let at = userInfo["reminderAt"] as? Int,
              let date = userInfo["reminderDate"] as? String, let role = userInfo["reminderRole"] as? String,
              let day = userInfo["reminderDay"] as? String else { return nil }
        if action.hasPrefix(Self.snoozePrefix) {
            guard let choice = SnoozeChoice(rawValue: String(action.dropFirst(Self.snoozePrefix.count))) else { return nil }
            self.choice = choice
        } else if action != Self.dismiss {
            return nil
        }
        self.thing = thing
        reminder = ItemReminder(id: id, at: at, dateID: date, role: role, day: day, kind: "before", days: nil)
    }

    static func category(_ offered: [SnoozeChoice]) -> String {
        "clearlist.dateReminder" + onNotification.filter(offered.contains).map { "." + $0.rawValue }.joined()
    }

    /// The buttons. OWNER REVIEW.
    static func categories() -> [UNNotificationCategory] {
        [[], [.hour], [.tomorrow], [.hour, .tomorrow]].map { (offered: [SnoozeChoice]) in
            let snoozes = offered.map { choice in
                UNNotificationAction(identifier: snoozePrefix + choice.rawValue,
                                     title: choice == .hour ? String(localized: "Snooze 1 Hour")
                                         : String(localized: "Remind Me Tomorrow"))
            }
            let dismiss = UNNotificationAction(identifier: dismiss, title: String(localized: "Dismiss Reminder"))
            return UNNotificationCategory(identifier: category(offered), actions: snoozes + [dismiss], intentIdentifiers: [])
        }
    }
}
