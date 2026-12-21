//
//  PendingInviteStore.swift
//  Clearlist
//
//  The invite token, on this device only. Not iCloud Key-Value Storage. The file
//  is excluded from backup. It expires 24 hours after it was stored. Android's
//  "clearlist.pendingInviteToken" is this file, and the moment is
//  "clearlist.pendingInviteSavedAt". The token is never logged.
//

import Foundation

enum PendingInviteStore {
    static let ttl: TimeInterval = 24 * 60 * 60
    /// The old `@AppStorage` key. A launch removes it so a leftover token is not backed up.
    static let legacyDefaultsKey = "clearlist.pendingInviteToken"
    private static let fileName = "pending-invite"

    private struct Record: Codable {
        var token: String
        var savedAt: Date
    }

    static func token(now: Date = Date()) -> String? {
        guard let record = read() else { return nil }
        let age = now.timeIntervalSince(record.savedAt)
        if age < 0 || age > ttl {
            clear()
            return nil
        }
        return record.token
    }

    static func store(_ token: String, now: Date = Date()) {
        guard !token.isEmpty else {
            clear()
            return
        }
        write(Record(token: token, savedAt: now))
    }

    static func purgeLegacyDefaults(_ defaults: UserDefaults = .standard) {
        defaults.removeObject(forKey: legacyDefaultsKey)
    }

    static func clear() {
        guard let url = try? fileURL() else { return }
        try? FileManager.default.removeItem(at: url)
    }

    private static func read() -> Record? {
        guard let url = try? fileURL(),
              let data = try? Data(contentsOf: url) else { return nil }
        return try? JSONDecoder().decode(Record.self, from: data)
    }

    private static func write(_ record: Record) {
        guard let url = try? fileURL(),
              let data = try? JSONEncoder().encode(record) else { return }
        try? data.write(to: url, options: .atomic)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var file = url
        try? file.setResourceValues(values)
    }

    private static func fileURL() throws -> URL {
        let base = try FileManager.default.url(
            for: .applicationSupportDirectory,
            in: .userDomainMask,
            appropriateFor: nil,
            create: true
        )
        let dir = base.appendingPathComponent("Clearlist", isDirectory: true)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        var excluded = dir
        try excluded.setResourceValues(values)
        return dir.appendingPathComponent(fileName)
    }
}

/// What a link does to a stored invite. A join replaces it. Anything else leaves it.
enum InviteHold {
    static func after(current: String, incomingJoin: String?) -> String {
        incomingJoin ?? current
    }

    /// Cancel of the join sheet forgets the token. Cancel of any other sheet does not.
    static func afterCancel(current: String, sheetWasJoin: Bool) -> String {
        sheetWasJoin ? "" : current
    }
}

/// A stored invite is offered again only as a Join sheet. Confirm is still required.
enum StoredInviteOffer {
    static func sheet(token: String?) -> PendingLinkAction? {
        guard let token, !token.isEmpty else { return nil }
        return .join(token: token, summary: LinkConfirmationCopy.join)
    }
}

/// Leaving a real account forgets the token. Signing in from the guest keeps it.
enum PendingInvitePolicy {
    static let guestScope = "guest"

    static func clearOnLeaving(scope: String) {
        if scope != guestScope { PendingInviteStore.clear() }
    }
}

/// Whether an add-items link may write. Hidden is missing. An empty name is still writable.
enum LinkedListWrite: Equatable {
    case writable(name: String?)
    case missing
    case viewOnly
    case unavailable

    static func classify(isVisible: Bool, isSharedViewer: Bool, name: String) -> LinkedListWrite {
        if !isVisible { return .missing }
        if isSharedViewer { return .viewOnly }
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        return .writable(name: trimmed.isEmpty ? nil : trimmed)
    }
}
