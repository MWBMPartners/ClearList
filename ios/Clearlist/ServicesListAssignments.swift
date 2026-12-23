//
//  ServicesListAssignments.swift
//  Clearlist
//
//  Who's getting what. Any item can be given to one person: on a shared list a
//  member (synced with their account) or someone without the app, on a
//  personal list someone from the household. Share Out divides the open items
//  between people; Take Turns moves everyone's items on by one person, like a
//  chore rota.
//

import Foundation
import SwiftData

// MARK: - People

/// Someone an item can be given to.
struct AssignablePerson: Identifiable, Hashable {
    let name: String
    /// A shared-list member's account (lowercased); nil for someone without the app.
    let userID: String?
    let colorHex: String
    let isMe: Bool

    var id: String { Self.key(name: name, userID: userID) }
    /// "You" for the current user, otherwise their name.
    var displayName: String { isMe ? "You" : name }
    var initial: String {
        name.trimmingCharacters(in: .whitespacesAndNewlines).first.map { String($0).uppercased() } ?? "?"
    }

    /// Identity: the account when there is one, else the name (ignoring case).
    static func key(name: String?, userID: String?) -> String {
        if let userID, !userID.isEmpty { return "u:" + userID.lowercased() }
        return "n:" + (name ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    }

    /// A colour for someone without a household colour, the same on every device.
    static func colorHex(for key: String) -> String {
        let palette = HouseholdMember.memberColors
        let hash = key.unicodeScalars.reduce(0) { ($0 &* 31 &+ Int($1.value)) & 0x7FFF_FFFF }
        return palette[hash % palette.count].hex
    }
}

extension ListItem {
    /// The `AssignablePerson.id` this item is given to; nil when nobody has it.
    var assigneeKey: String? {
        guard assignedTo != nil || assignedToUserID != nil else { return nil }
        return AssignablePerson.key(name: assignedTo, userID: assignedToUserID)
    }

    /// Gives the item to `person` (nil: to nobody), writing only what changes.
    func assign(to person: AssignablePerson?) {
        let name = person.map {
            ServerBounds.text($0.name.trimmingCharacters(in: .whitespacesAndNewlines), limit: ServerBounds.displayNameLength)
        }
        let userID = person?.userID?.lowercased()
        if assignedTo != name { assignedTo = name }
        if assignedToUserID != userID { assignedToUserID = userID }
    }
}

/// Which items the list shows: everyone's, one person's, or nobody's yet.
enum PersonFilter: Hashable {
    case everyone
    case person(String)
    case nobody

    /// The filter a screen applies: this one, unless it names a person none of `items` is given to any more.
    func active(in items: [ListItem]) -> PersonFilter {
        guard case .person(let key) = self, !items.contains(where: { $0.assigneeKey == key }) else { return self }
        return .everyone
    }

    func includes(_ item: ListItem) -> Bool {
        switch self {
        case .everyone: return true
        case .person(let key): return item.assigneeKey == key
        case .nobody: return item.assigneeKey == nil
        }
    }
}

// MARK: - Share Out

enum ShareOutStrategy: String, CaseIterable, Identifiable {
    case byCategory
    case evenly

    var id: String { rawValue }

    func displayName(for listType: ListType) -> String {
        switch self {
        case .byCategory: return listType == .grocery ? "By Aisle" : "By Category"
        case .evenly: return "Evenly"
        }
    }

    func description(for listType: ListType) -> String {
        switch self {
        case .byCategory:
            return "Each person takes whole \(listType == .grocery ? "aisles" : "categories"), so nobody crosses the shop."
        case .evenly:
            return "Items are dealt out one at a time, so everyone gets the same number."
        }
    }

    var icon: String {
        switch self {
        case .byCategory: return "square.grid.2x2"
        case .evenly: return "arrow.triangle.branch"
        }
    }
}

// MARK: - Assignments

enum ListAssignments {

    /// Everyone `list`'s items can be given to, the current user first. A shared
    /// list offers its members (owner first), then household people who aren't
    /// members; a personal list, the household. Anyone an item still names (a
    /// member not loaded yet, a name added on another device) is included too.
    static func people(for list: ClearList, members: [ListShareMember], household: [HouseholdMember],
                       myUserID: String?, myName: String?) -> [AssignablePerson] {
        var people: [AssignablePerson] = []
        var keys: Set<String> = []
        func add(_ person: AssignablePerson) {
            if keys.insert(person.id).inserted { people.append(person) }
        }
        func memberName(_ member: ListShareMember) -> String {
            member.displayName.flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).nonEmpty } ?? "Member"
        }
        let me = myUserID?.lowercased()

        if list.isSharedRemotely {
            if let me {
                let name = members.first { $0.userId.lowercased() == me }.map(memberName) ?? myName?.nonEmpty ?? "Me"
                add(AssignablePerson(name: name, userID: me, colorHex: AssignablePerson.colorHex(for: "u:" + me), isMe: true))
            }
            let owners = members.filter { $0.role == "owner" }
            let others = members.filter { $0.role != "owner" }.sorted { memberName($0).lowercased() < memberName($1).lowercased() }
            for member in owners + others {
                let id = member.userId.lowercased()
                add(AssignablePerson(name: memberName(member), userID: id,
                                     colorHex: AssignablePerson.colorHex(for: "u:" + id), isMe: id == me))
            }
            let memberNames = Set(people.map { $0.name.lowercased() })
            for person in household where !person.isCurrentUser && !memberNames.contains(person.name.lowercased()) {
                add(AssignablePerson(name: person.name, userID: nil, colorHex: person.colorHex, isMe: false))
            }
        } else {
            for person in household.filter(\.isCurrentUser) + household.filter({ !$0.isCurrentUser }) {
                add(AssignablePerson(name: person.name, userID: nil, colorHex: person.colorHex, isMe: person.isCurrentUser))
            }
            if !people.contains(where: \.isMe) {
                people.insert(AssignablePerson(name: "You", userID: nil, colorHex: "#5856D6", isMe: true), at: 0)
                keys.insert(people[0].id)
            }
        }

        for item in ListViewSafety.uniqueByID(list.items) {
            guard let key = item.assigneeKey, !keys.contains(key) else { continue }
            let userID = item.assignedToUserID?.lowercased()
            add(AssignablePerson(name: item.assignedTo?.nonEmpty ?? "Someone", userID: userID,
                                 colorHex: AssignablePerson.colorHex(for: key), isMe: me != nil && userID == me))
        }
        return people
    }

    /// Adds someone without the app to the household (synced to the user's
    /// devices) and returns them; an existing person of that name is reused.
    static func addPerson(named rawName: String, to people: [AssignablePerson],
                          in context: ModelContext) -> AssignablePerson? {
        let name = ServerBounds.text(rawName.trimmingCharacters(in: .whitespacesAndNewlines),
                                     limit: ServerBounds.displayNameLength)
        guard !name.isEmpty else { return nil }
        if let existing = people.first(where: { $0.name.caseInsensitiveCompare(name) == .orderedSame }) { return existing }
        let used = Set(people.map(\.colorHex))
        let color = HouseholdMember.memberColors.first { !used.contains($0.hex) }?.hex
            ?? AssignablePerson.colorHex(for: "n:" + name.lowercased())
        context.insert(HouseholdMember(name: name, colorHex: color))
        return AssignablePerson(name: name, userID: nil, colorHex: color, isMe: false)
    }

    /// Who the user is, for counting what is theirs: an account on a shared list, a household name on a personal one.
    struct Me: Equatable {
        var userID: String?
        var householdName: String?
    }

    /// How many open items (`ListItem.isOpen`: not checked, not crossed out) on
    /// `list` are the user's: by account on a shared list, by household name on a personal one.
    static func openItemsForMe(on list: ClearList, items: [ListItem]? = nil, myUserID: String?, myHouseholdName: String?) -> Int {
        let key = list.isSharedRemotely
            ? myUserID.map { AssignablePerson.key(name: nil, userID: $0) }
            : AssignablePerson.key(name: myHouseholdName ?? "You", userID: nil)
        guard let key else { return 0 }
        return ListViewSafety.uniqueByID(items ?? list.items).filter { $0.isOpen && $0.assigneeKey == key }.count
    }

    /// Whether rows offer assigning: always on a shared list, otherwise once
    /// there's someone besides the user to give items to.
    static func offersAssigning(on list: ClearList, people: [AssignablePerson]) -> Bool {
        list.isSharedRemotely || people.contains { !$0.isMe }
    }

    /// How many of the items given to `key` (nil: to nobody) are done.
    /// Crossed-out items count in neither.
    static func progress(of key: String?, in items: [ListItem]) -> (done: Int, total: Int) {
        let theirs = items.filter { $0.assigneeKey == key && !$0.isCrossedOut }
        return (theirs.filter(\.isChecked).count, theirs.count)
    }

    /// Done/total per assignee key in a single pass, so `leader`/`finished` don't
    /// re-scan all items once per person (these run in chores-list view bodies).
    /// Crossed-out items count in neither.
    static func progressByKey(_ items: [ListItem]) -> [String: (done: Int, total: Int)] {
        var byKey: [String: (done: Int, total: Int)] = [:]
        for item in items where !item.isCrossedOut {
            guard let key = item.assigneeKey else { continue }
            var entry = byKey[key, default: (0, 0)]
            entry.total += 1
            if item.isChecked { entry.done += 1 }
            byKey[key] = entry
        }
        return byKey
    }

    /// Who has done most (a chores list's crown); nobody on a tie or before anything's done.
    static func leader(among people: [AssignablePerson], in items: [ListItem]) -> AssignablePerson? {
        let byKey = progressByKey(items)
        let scores = people.map { ($0, byKey[$0.id]?.done ?? 0) }.sorted { $0.1 > $1.1 }
        guard let top = scores.first, top.1 > 0, scores.dropFirst().first?.1 != top.1 else { return nil }
        return top.0
    }

    /// People who have finished every item given to them (at least one).
    static func finished(_ people: [AssignablePerson], in items: [ListItem]) -> Set<String> {
        let byKey = progressByKey(items)
        return Set(people.filter { person in
            guard let p = byKey[person.id] else { return false }
            return p.total > 0 && p.done == p.total
        }.map(\.id))
    }

    /// Who gets each of `items`: whole aisles (in `aisleOrder`) or single items
    /// in turn, always to whoever has least so far, counting `kept` items
    /// people already have.
    static func shareOut(_ items: [ListItem], among people: [AssignablePerson], keeping kept: [ListItem] = [],
                         strategy: ShareOutStrategy, aisleOrder: [AisleCategory]) -> [UUID: AssignablePerson] {
        guard !people.isEmpty else { return [:] }
        var load = Dictionary(uniqueKeysWithValues: people.map { ($0.id, 0) })
        for item in kept { if let key = item.assigneeKey, load[key] != nil { load[key, default: 0] += 1 } }
        func leastLoaded() -> AssignablePerson {
            people.min { (load[$0.id] ?? 0) < (load[$1.id] ?? 0) } ?? people[0]
        }

        let unique = ListViewSafety.uniqueByID(items)
        let groups: [[ListItem]]
        switch strategy {
        case .evenly:
            groups = unique.sorted { $0.sortOrder < $1.sortOrder }.map { [$0] }
        case .byCategory:
            let byCategory = Dictionary(grouping: unique, by: \.category)
            groups = ShoppingItemOrdering.categories(preferred: aisleOrder, available: Set(byCategory.keys))
                .compactMap { byCategory[$0]?.sorted { $0.sortOrder < $1.sortOrder } }
        }

        var result: [UUID: AssignablePerson] = [:]
        for group in groups {
            let person = leastLoaded()
            for item in group { result[item.id] = person }
            load[person.id, default: 0] += group.count
        }
        return result
    }

    /// A chore rota: each item moves to the next person (in `people` order,
    /// the last back to the first) among those who have items. Nil when fewer
    /// than two people have any.
    static func takeTurns(_ items: [ListItem], people: [AssignablePerson]) -> [UUID: AssignablePerson]? {
        let unique = ListViewSafety.uniqueByID(items)
        let assignedKeys = Set(unique.compactMap(\.assigneeKey))
        let rota = people.filter { assignedKeys.contains($0.id) }
        guard rota.count >= 2 else { return nil }
        var result: [UUID: AssignablePerson] = [:]
        for item in unique {
            guard let key = item.assigneeKey, let index = rota.firstIndex(where: { $0.id == key }) else { continue }
            result[item.id] = rota[(index + 1) % rota.count]
        }
        return result
    }
}

private extension String {
    var nonEmpty: String? { isEmpty ? nil : self }
}
