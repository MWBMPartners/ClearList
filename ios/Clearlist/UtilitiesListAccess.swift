//
//  UtilitiesListAccess.swift
//  Clearlist
//
//  Lists the AI may see (ClearList V2 A13, docs/clearlist-v2/AI_LISTS.md): which lists are private and why, what this device
//  keeps of the switch, and what a list's entry in the menu says. Pure: no I/O, no clock. Android runs the same cases,
//  ClearlistTests/ListAccessVectors.json.
//

import Foundation

/// Why a list is private.
nonisolated enum ListLockReason: String, Codable, Sendable {
    case person, shared, sensitive, onlyHere
}

/// A list's lock, as the person sees it.
nonisolated struct ListLock: Equatable, Sendable {
    /// Private, as far as the server has it. A lock the person asked for that isn't saved yet doesn't count.
    var isOn: Bool
    /// Why it is private; for an open one, why it would have been (the person allowed it). Nil: an ordinary open list.
    var reason: ListLockReason?
    /// The person's last tap hasn't reached the server.
    var isUnsaved = false
    /// It goes in nothing this phone sends.
    var isLeftOut: Bool

    /// It can't be unlocked.
    var isFixed: Bool { reason == .onlyHere }

    /// `saved`: what the server has, "private" or "open"; nil: automatic. `pending`: what is still to be saved, "auto" too.
    static func of(onlyHere: Bool, shared: Bool, sensitive: Bool, saved: String?, pending: String?) -> ListLock {
        if onlyHere { return ListLock(isOn: true, reason: .onlyHere, isLeftOut: true) }
        let automatic: ListLockReason? = shared ? .shared : sensitive ? .sensitive : nil
        let isOn = saved == "private" || saved != "open" && automatic != nil
        return ListLock(isOn: isOn, reason: saved == "private" ? .person : automatic, isUnsaved: pending != nil,
                        isLeftOut: isOn || pending == "private")
    }

    /// What to tell the server for the person's tap.
    static func state(locked: Bool, shared: Bool, sensitive: Bool) -> String {
        locked ? "private" : shared || sensitive ? "open" : "auto"
    }
}

/// What this device keeps of the switch. Signing out, another account and "Delete Smart Inbox Data" remove it.
nonisolated struct AIListState: Codable, Equatable, Sendable {
    var isOn = false
    /// The locks as the server has them, by list id.
    var saved: [String: String] = [:]
    /// The person's taps the server hasn't taken yet.
    var pending: [String: String] = [:]
    /// The menu the server holds, as it was sent. Nil: none.
    var sent: String?
    /// The day it was sent: the server drops one not sent for 90 days.
    var sentDay: Int?
    /// The server reads captures with a menu (`menu` of `lists_status`). False: none is sent.
    var hasMenu: Bool?
    /// Lists the server left out of the menu as shared or sensitive, by id: they read as private here too.
    var heldBack: [String: String]?
    /// The one suggestion to turn it on: "due" to be shown, "done" never again. Nil: nothing has called for it.
    var offer: String?
}

/// One list as `lists_menu` takes it. Never an item's name.
nonisolated struct MenuList: Codable, Equatable, Sendable {
    var id: String
    var name: String
    var kind: String
    var words: [String]
    var shared: Bool

    static let maxLists = 60, maxWords = 6, maxWordLength = 40, resendAfter = 30
    static let kinds: Set<String> = ["grocery", "todo", "packing", "gift", "general"]

    /// The person's own words for the list first, then what a reading said, then what filing has taught: each once, short,
    /// and none the sensitive check holds.
    static func words(purpose: String?, about: [String], learned: [String]) -> [String] {
        var seen: Set<String> = []
        return Array(([purpose ?? ""] + about + learned).lazy
            .map { $0.split(whereSeparator: \.isWhitespace).joined(separator: " ") }
            .filter { !$0.isEmpty && $0.unicodeScalars.count <= maxWordLength && !SensitiveWords.isHeld($0) && seen.insert($0.lowercased()).inserted }
            .prefix(maxWords))
    }

    var json: [String: Any] { ["id": id, "name": ListToRead.cut(name), "kind": kind, "words": words, "shared": shared] }
}
