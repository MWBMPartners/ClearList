//
//  ServicesInboxReadPolicy.swift
//  Clearlist
//
//  GDPR sweep DV-03. When the share extension or an App Intent saves a photo, it first tries to read the photo's text
//  there and then (Vision, accurate, on a copy of at most 2,000 px), so the upload can start at once with the text as its
//  sidecar. It does so only when there is room: at least 60 MB of memory headroom, and within a 4 s budget. Otherwise
//  the item is held and the app reads it (background refresh or the next open). Nothing unread is ever uploaded.
//  Pure rules, so they can be checked with `swiftc` alone.
//

import Foundation

nonisolated enum InboxReadPolicy {
    /// Memory the process must still have before Vision runs (`os_proc_available_memory()`); an extension is capped near 120 MB.
    static let minHeadroomBytes = 60 * 1024 * 1024
    /// The whole read of one photo, copy and recognition, gives up after this long.
    static let budget: TimeInterval = 4
    /// The longest side of the copy that is read, in pixels.
    static let longestSide = 2_000
    /// How soon the background refresh is asked to run again: normally 4 h, but soon when a file waits to be read.
    static let heldRefreshInterval: TimeInterval = 15 * 60
    static let idleRefreshInterval: TimeInterval = 4 * 60 * 60

    /// Read here only with known, enough headroom. Unknown (nil, or not above zero) means hold.
    static func shouldRead(headroom: Int?) -> Bool {
        guard let headroom, headroom > 0 else { return false }
        return headroom >= minHeadroomBytes
    }

    /// A reading counts only when it came back with text, in time. Anything else holds the item for the app.
    static func canSend(text: String?, elapsed: TimeInterval) -> Bool {
        guard let text, !text.isEmpty else { return false }
        return elapsed <= budget
    }

    static func refreshInterval(hasHeldItems: Bool) -> TimeInterval {
        hasHeldItems ? heldRefreshInterval : idleRefreshInterval
    }
}
