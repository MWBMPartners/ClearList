//
//  WatchKeychain.swift
//  ClearlistWatch
//
//  The standalone Watch's session (docs/widgets/DESIGN.md W36): in the Watch's own keychain, service
//  `com.mwbm.Clearlist.watch`, account `supabaseSession`, readable after the first unlock and never copied to
//  another device. A paired Watch holds no session (W33).
//

import Foundation
import Security

/// What the Watch keeps of a sign-in (API_CONTRACT §1.1).
nonisolated struct WatchSession: Codable, Equatable, Sendable {
    var accessToken: String
    var refreshToken: String
    var expiresAt: Date
    var userId: String
}

protocol WatchSessionStore: AnyObject {
    func load() -> WatchSession?
    func save(_ session: WatchSession) -> Bool
    func clear()
}

final class WatchKeychain: WatchSessionStore {
    static let service = "com.mwbm.Clearlist.watch"
    static let account = "supabaseSession"

    private var query: [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: Self.service,
         kSecAttrAccount as String: Self.account]
    }

    func load() -> WatchSession? {
        var request = query
        request[kSecReturnData as String] = true
        request[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: AnyObject?
        guard SecItemCopyMatching(request as CFDictionary, &result) == errSecSuccess, let data = result as? Data else { return nil }
        return try? JSONDecoder().decode(WatchSession.self, from: data)
    }

    @discardableResult
    func save(_ session: WatchSession) -> Bool {
        guard let data = try? JSONEncoder().encode(session) else { return false }
        let update: [String: Any] = [kSecValueData as String: data]
        if SecItemUpdate(query as CFDictionary, update as CFDictionary) == errSecSuccess { return true }
        var add = query
        add[kSecValueData as String] = data
        add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        return SecItemAdd(add as CFDictionary, nil) == errSecSuccess
    }

    func clear() { SecItemDelete(query as CFDictionary) }
}

/// For tests, and for previews.
final class WatchMemorySessionStore: WatchSessionStore {
    private(set) var session: WatchSession?
    init(_ session: WatchSession? = nil) { self.session = session }
    func load() -> WatchSession? { session }
    func save(_ session: WatchSession) -> Bool { self.session = session; return true }
    func clear() { session = nil }
}
