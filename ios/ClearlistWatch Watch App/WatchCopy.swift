//
//  WatchCopy.swift
//  ClearlistWatch
//
//  The Watch's own words. OWNER REVIEW: all of it, and none of it promises anything (docs/widgets/DESIGN.md §4.8).
//  The sentences the widgets already use are repeated here as they are.
//

import Foundation

enum WatchCopy {
    // Home
    static func toApprove(_ n: Int) -> String { "To Approve (\(n))" }
    static func myChores(left n: Int) -> String { "My Chores (\(n) left)" }
    static let myChores = "My Chores"
    static let next = "Next"
    static let otherLists = "Other Lists"
    static let settings = "Settings"
    static let emptyHome = "Open ClearList on your iPhone to sync"

    // A list
    static let tickNext = "Tick Next"
    static let shop = "Shop"
    static let addItem = "Add Item"
    static func waitingToSend(_ n: Int) -> String { n == 1 ? "1 waiting to send" : "\(n) waiting to send" }
    static let skip = "Skip"
    static func left(_ n: Int) -> String { n > 0 ? "\(n) left" : "Done" }

    // Approvals and chores (the widgets' own words)
    static func ticksToApprove(_ n: Int) -> String { n == 1 ? "1 tick to approve" : "\(n) ticks to approve" }
    static let nothingToApprove = "Nothing to approve"
    static let noChores = "No chores"
    static func choresLeft(_ n: Int) -> String {
        switch n {
        case ..<1: return "All chores done"
        case 1: return "1 chore left"
        default: return "\(n) chores left"
        }
    }
    static func by(_ name: String) -> String { "by \(name)" }
    static let approve = "Approve"
    static let reject = "Reject"
}
