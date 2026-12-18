//
//  ServicesPushKeys.swift
//  Clearlist
//
//  The device's end-to-end push keys (docs/gdpr/PUSH_E2E.md section 4.1). A key is 32 random bytes, kept in the
//  Keychain under the push access group, one item per key (account = its kid), so the Notification Service
//  Extension can read it and nothing else can. The app keeps the bookkeeping beside the key. Nothing is logged.
//

import Foundation
import Security

nonisolated struct PushKeyRing: Sendable {
    /// A new key replaces the current one after this long.
    static let rotateAfter: TimeInterval = 30 * 24 * 3600
    /// A superseded key still opens alerts that were in flight (APNs holds one for 24 hours) or arrive after the phone was off.
    static let keepSuperseded: TimeInterval = 7 * 24 * 3600

    static let live = PushKeyRing(keychain: .live)

    let keychain: PushKeychain

    /// What the app records beside each key.
    struct Meta: Codable, Equatable, Sendable {
        var createdAt: TimeInterval
        /// When a newer key took over; nil for the current key.
        var supersededAt: TimeInterval?
        /// The account the key was registered for.
        var scope: String
    }

    struct Entry: Equatable, Sendable {
        var kid: String
        var key: Data
        var meta: Meta
    }

    /// The rule for making a new key: none yet, a new token (`force`), another account, or 30 days old.
    static func shouldRotate(current: Meta?, force: Bool, scope: String, now: Date) -> Bool {
        guard let current else { return true }
        return force || current.scope != scope || now.timeIntervalSince1970 - current.createdAt >= rotateAfter
    }

    /// The key to send with this registration, standard base64, or nil when the Keychain would not keep one
    /// (the device then gets today's behaviour). A new key is saved as current before it is returned, so an alert
    /// sealed the moment the server has it can be opened; one that was never sent is sent next time.
    func keyForRegistration(force: Bool, scope: String, now: Date = Date()) -> String? {
        var entries = all()
        prune(&entries, now: now)
        let current = entries.first { $0.meta.supersededAt == nil }
        guard Self.shouldRotate(current: current?.meta, force: force, scope: scope, now: now) else {
            return current?.key.base64EncodedString()
        }
        var bytes = [UInt8](repeating: 0, count: 32)
        guard SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes) == errSecSuccess else { return current?.key.base64EncodedString() }
        let key = Data(bytes)
        let fresh = Entry(kid: PushE2E.kid(of: key), key: key,
                          meta: Meta(createdAt: now.timeIntervalSince1970, supersededAt: nil, scope: scope))
        guard save(fresh) else { return current?.key.base64EncodedString() }
        if let current {
            var old = current
            old.meta.supersededAt = now.timeIntervalSince1970
            update(old)
        }
        return key.base64EncodedString()
    }

    /// Sign-out and account deletion: every key of this device goes.
    func deleteAll() {
        SecItemDelete(keychain.query() as CFDictionary)
    }

    /// Every key held, current and superseded.
    func all() -> [Entry] {
        var request = keychain.query()
        request[kSecReturnAttributes] = true
        request[kSecReturnData] = true
        request[kSecMatchLimit] = kSecMatchLimitAll
        var out: CFTypeRef?
        guard SecItemCopyMatching(request as CFDictionary, &out) == errSecSuccess,
              let rows = out as? [[CFString: Any]] else { return [] }
        return rows.compactMap { row in
            guard let kid = row[kSecAttrAccount] as? String, let key = row[kSecValueData] as? Data, key.count == 32,
                  let raw = row[kSecAttrGeneric] as? Data, let meta = try? JSONDecoder().decode(Meta.self, from: raw)
            else { return nil }
            return Entry(kid: kid, key: key, meta: meta)
        }
    }

    func key(forKid kid: String) -> Data? { keychain.key(forKid: kid) }

    private func prune(_ entries: inout [Entry], now: Date) {
        let stale = entries.filter { ($0.meta.supersededAt).map { now.timeIntervalSince1970 - $0 >= Self.keepSuperseded } ?? false }
        for entry in stale { SecItemDelete(keychain.query(account: entry.kid) as CFDictionary) }
        entries.removeAll { entry in stale.contains { $0.kid == entry.kid } }
    }

    private func save(_ entry: Entry) -> Bool {
        guard let meta = try? JSONEncoder().encode(entry.meta) else { return false }
        var item = keychain.query(account: entry.kid)
        item[kSecValueData] = entry.key
        item[kSecAttrGeneric] = meta
        item[kSecAttrAccessible] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemDelete(keychain.query(account: entry.kid) as CFDictionary)
        return SecItemAdd(item as CFDictionary, nil) == errSecSuccess
    }

    private func update(_ entry: Entry) {
        guard let meta = try? JSONEncoder().encode(entry.meta) else { return }
        SecItemUpdate(keychain.query(account: entry.kid) as CFDictionary, [kSecAttrGeneric: meta] as CFDictionary)
    }
}
