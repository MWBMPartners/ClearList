//
//  ModelsInboxStatus.swift
//  Clearlist
//
//  Smart Inbox item states as the device shows them. Shared with the share
//  extension, so Foundation only. "Saved on Device" (.localPending), "Received"
//  (.received) and "Organised" (.filed) are distinct; nothing claims an upload
//  before the server confirmed it.
//

import Foundation

nonisolated enum InboxStatus: String, Codable, CaseIterable, Sendable {
    case localPending = "local_pending"
    case received
    case queued
    case processing
    case needsReview = "needs_review"
    case filed
    case failed
    case quotaHeld = "quota_held"
    /// The account hasn't agreed to model processing yet (the server's `consent_held`). Added by S1-11; an
    /// older stored status never has it, so every earlier value still decodes.
    case consentHeld = "consent_held"

    /// Maps a server `inbox_imports.status`. Statuses the device has no row for
    /// (`ready`, `duplicate`, `dismissed`, `undone`) return nil; the store decides what they mean.
    init?(serverStatus: String) {
        switch serverStatus {
        case "received": self = .received
        case "queued": self = .queued
        case "processing": self = .processing
        case "needs_review": self = .needsReview
        case "filed": self = .filed
        case "failed": self = .failed
        case "quota_held": self = .quotaHeld
        case "consent_held": self = .consentHeld
        default: return nil
        }
    }

    /// Short label that never overclaims.
    var label: String {
        switch self {
        case .localPending: return "Saved on Device"
        case .received: return "Received"
        case .queued: return "Queued"
        case .processing: return "Reading"
        case .needsReview: return "Needs Review"
        case .filed: return "Organised"
        case .failed: return "Couldn't Send"
        case .quotaHeld: return "On Hold"
        case .consentHeld: return "Needs Your Consent"
        }
    }

    /// The server has the item (or it has been applied).
    var isConfirmedByServer: Bool {
        switch self {
        case .localPending, .failed: return false
        default: return true
        }
    }

    /// Nothing more will happen without the user.
    var isTerminal: Bool { self == .filed }

    /// Counts toward "something needs you" (not a transient or finished state). The same four statuses the
    /// server's `unresolved` counts: `needs_review`, `failed`, `quota_held` and `consent_held`.
    var isUnresolved: Bool { self == .needsReview || self == .failed || self == .quotaHeld || self == .consentHeld }

    /// Allowed moves. Progress only goes forward; `filed` is final; a failed or
    /// held item can be retried.
    func canMove(to next: InboxStatus) -> Bool {
        if self == next { return true }
        switch self {
        case .localPending: return [.received, .queued, .failed].contains(next)
        case .received: return [.queued, .processing, .needsReview, .filed, .failed, .quotaHeld, .consentHeld].contains(next)
        case .queued: return [.processing, .needsReview, .filed, .failed, .quotaHeld, .consentHeld].contains(next)
        case .processing: return [.needsReview, .filed, .failed, .quotaHeld, .consentHeld, .queued].contains(next)
        case .needsReview: return [.filed, .processing, .failed].contains(next)
        case .quotaHeld: return [.queued, .processing, .needsReview, .filed, .failed, .localPending, .consentHeld].contains(next)
        case .consentHeld: return [.queued, .processing, .needsReview, .filed, .failed, .quotaHeld].contains(next)
        case .failed: return [.localPending, .received, .queued].contains(next)
        case .filed: return false
        }
    }
}
