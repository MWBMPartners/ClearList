//
//  ServicesOutbox.swift
//  Clearlist
//
//  What the two server-row stores share (`SharedBills`, M7 §7.3; `SharedVotes`, M9c §A4.5): their files in the
//  `{"v":1,"scope":…}` envelope (`ScopedJSONFile`). Each store keeps its own envelopes, ops, replies and rules.
//

import Foundation

/// A store's file in the `{"v":1,"scope":"<account>",…}` envelope (an outbox, a list's cache, the dismissed payments):
/// written atomically and readable once the device has been unlocked after a restart, read back only as version 1 of
/// the account that wrote it. The caller builds the envelope (its bytes are the caller's) and keeps its own rule for a
/// signed-out ("guest") scope.
enum ScopedJSONFile {
    /// Writes `object` to `url`, making its folder; nothing when it isn't JSON.
    static func write(_ object: [String: Any], to url: URL) {
        guard JSONSerialization.isValidJSONObject(object), let data = try? JSONSerialization.data(withJSONObject: object) else { return }
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        try? data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    /// The object at `url` when it's version 1 of `scope`'s; nil when it's missing, unreadable, another version or
    /// another account's.
    static func read(_ url: URL, scope: String) -> [String: Any]? {
        guard let data = try? Data(contentsOf: url),
              let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              BillWire.int64(object["v"]) == 1, object["scope"] as? String == scope else { return nil }
        return object
    }
}
