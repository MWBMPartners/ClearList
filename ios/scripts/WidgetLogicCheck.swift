//
//  WidgetLogicCheck.swift
//  scripts/check-widgets.sh compiles this with the widget logic and runs it on macOS, with no simulator (docs/widgets/DESIGN.md
//  W43, §11.1): every case in `ClearlistTests/WidgetVectors.json`, the snapshot v2 encode and decode round trip (including
//  `groupName`, iOS bug 1.53), and the key lists of the account removal.
//

import Foundation

@main
struct WidgetLogicCheck {
    static var failures: [String] = []

    static func check(_ condition: Bool, _ message: @autoclosure () -> String) {
        if !condition { failures.append(message()) }
    }

    static func main() {
        let arguments = CommandLine.arguments
        guard arguments.count > 1, let data = FileManager.default.contents(atPath: arguments[1]) else {
            print("usage: widget-logic-check <WidgetVectors.json>")
            exit(2)
        }
        let result = WidgetVectorRunner.run(data)
        failures += result.failures
        for group in WidgetVectorRunner.groups { check((result.perGroup[group] ?? 0) > 0, "vectors: group \(group) ran no cases") }
        roundTrip()
        if failures.isEmpty {
            let groups = WidgetVectorRunner.groups.map { "\($0) \(result.perGroup[$0] ?? 0)" }.joined(separator: ", ")
            print("widget-logic: \(result.checked) vector cases passed (\(groups)) and the snapshot round trip")
            return
        }
        for failure in failures { print("FAIL \(failure)") }
        print("widget-logic: \(failures.count) failure(s)")
        exit(1)
    }

    /// Snapshot v2 encodes every new field, writes `groupName` (bug 1.53), and an older snapshot still decodes.
    static func roundTrip() {
        var item = WidgetItemSnapshot(id: "1", name: "Milk", emoji: "🥛", quantity: 1, unit: "L", isChecked: false)
        item.tick = "pending"; item.pendingMine = true; item.pendingBy = "Sam"; item.pendingAt = Date(timeIntervalSince1970: 100)
        item.addedBy = "Alex"; item.assignee = "Sam"; item.assignedToMe = true; item.dueAt = Date(timeIntervalSince1970: 200)
        var list = WidgetListSnapshot(id: "L", name: "Chores", emoji: "🧹", accentColorHex: "#34C759", isPinned: false, items: [item],
                                      accountScope: "a", isReadOnly: false, groupName: "Home")
        list.groupID = "g"; list.listType = "todo"; list.isShared = true; list.canAdd = false; list.isAdmin = false; list.needsApproval = true
        guard let data = try? JSONEncoder().encode(list), let back = try? JSONDecoder().decode(WidgetListSnapshot.self, from: data) else {
            failures.append("round trip: encode or decode failed")
            return
        }
        check(back == list, "round trip: the decoded snapshot differs")
        check(back.groupName == "Home" && back.groupID == "g", "round trip: groupName and groupID were dropped")
        let text = String(decoding: data, as: UTF8.self)
        check(text.contains("\"groupName\":\"Home\""), "round trip: groupName is not in the JSON")
        check(text.contains("\"canAdd\":false"), "round trip: a known false is not written")

        var plain = item
        plain.pendingMine = false; plain.assignedToMe = false
        let plainText = String(decoding: (try? JSONEncoder().encode(plain)) ?? Data(), as: UTF8.self)
        check(!plainText.contains("pendingMine") && !plainText.contains("assignedToMe"), "round trip: a false flag is written")

        let old = "{\"id\":\"L\",\"name\":\"Old\",\"emoji\":\"\",\"accentColorHex\":\"#007AFF\",\"isPinned\":false,\"items\":[{\"id\":\"1\",\"name\":\"Milk\",\"emoji\":\"\",\"quantity\":1,\"unit\":\"each\",\"isChecked\":false}]}"
        let older = try? JSONDecoder().decode(WidgetListSnapshot.self, from: Data(old.utf8))
        check(older != nil && older?.canAdd == nil && older?.items.first?.tick == nil, "round trip: an older snapshot did not decode with nothing offered")
    }
}
