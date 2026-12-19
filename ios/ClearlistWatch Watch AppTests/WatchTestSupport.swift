//
//  WatchTestSupport.swift
//  ClearlistWatch Watch AppTests
//
//  Snapshots and contexts the Watch tests share.
//

import Foundation
import WatchConnectivity
@testable import ClearlistWatch_Watch_App

enum WatchFixtures {
    static func item(_ id: String, _ name: String = "Milk", checked: Bool = false, tick: String? = "allowed",
                     pending: Bool = false, mine: Bool = false, by: String? = nil, assigned: Bool = false,
                     pendingAt: Date? = nil) -> WidgetItemSnapshot {
        WidgetItemSnapshot(id: id, name: name, emoji: "🥛", quantity: 1, unit: "", isChecked: checked, category: nil,
                           isPending: pending ? true : nil, tick: tick, pendingMine: mine ? true : nil, pendingBy: by,
                           pendingAt: pendingAt, assignedToMe: assigned ? true : nil)
    }

    static func list(_ id: String = "L1", scope: String, items: [WidgetItemSnapshot], canAdd: Bool? = true,
                     admin: Bool? = false, approval: Bool? = nil, shared: Bool? = nil, readOnly: Bool = false,
                     name: String = "Shop", hex: String = "#34C759") -> WidgetListSnapshot {
        WidgetListSnapshot(id: id, name: name, emoji: "🛒", accentColorHex: hex, isPinned: true, items: items,
                           accountScope: scope, isReadOnly: readOnly, canAdd: canAdd, isAdmin: admin,
                           needsApproval: approval)
            .withShared(shared)
    }

    static func plan(_ id: String, start: Date) -> NowNextEntry {
        NowNextEntry(tripID: "T1", tripName: "Trip", tripEmoji: "🧭", accentColorHex: "#2DD4BF", stopID: "S1", day: "2026-06-02",
                     planID: id, planName: "Plan \(id)", start: start, leaveBy: start.addingTimeInterval(-600),
                     caption: "Next · Plan \(id)", startText: "11:00", journey: nil, modeSymbol: nil)
    }

    /// A context as the phone sends it. `v` 2 adds the style and the next plans.
    static func context(_ scope: String, lists: [WidgetListSnapshot], grocery: String = "L1", version: Int? = nil,
                        style: String? = nil, nowNext: [NowNextEntry]? = nil) throws -> [String: Any] {
        var context: [String: Any] = ["accountScope": scope, "lists": try JSONEncoder().encode(lists), "groceryListID": grocery]
        if let version { context["v"] = version }
        if let style { context["style"] = style }
        if let nowNext { context["nowNext"] = try JSONEncoder().encode(nowNext) }
        return context
    }
}

extension WidgetListSnapshot {
    func withShared(_ shared: Bool?) -> WidgetListSnapshot {
        var copy = self
        copy.isShared = shared
        return copy
    }
}

/// A scratch outbox folder for one test.
@MainActor
final class WatchTestOutbox {
    let directory = FileManager.default.temporaryDirectory.appendingPathComponent("watch-tests-\(UUID().uuidString)", isDirectory: true)

    init() throws {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        AppGroupService.inboxDirectoryForTesting = directory
    }

    func finish() {
        try? AppGroupService.deactivateAccountScope()
        AppGroupService.inboxDirectoryForTesting = nil
        try? FileManager.default.removeItem(at: directory)
    }

    /// Hands the manager a context as WatchConnectivity would, and waits for its main-actor hop.
    func deliver(_ context: [String: Any], to manager: WatchConnectivityManager, until done: () -> Bool) async {
        manager.session(WCSession.default, didReceiveApplicationContext: context)
        for _ in 0..<100 where !done() { try? await Task.sleep(nanoseconds: 50_000_000) }
    }

    func deliverUserInfo(_ info: [String: Any], to manager: WatchConnectivityManager, until done: () -> Bool) async {
        manager.session(WCSession.default, didReceiveUserInfo: info)
        for _ in 0..<100 where !done() { try? await Task.sleep(nanoseconds: 50_000_000) }
    }
}
