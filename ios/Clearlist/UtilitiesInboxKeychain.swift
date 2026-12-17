//
//  UtilitiesInboxKeychain.swift
//  Clearlist
//
//  The per-device Smart Inbox capture key, kept in the Keychain so the share
//  extension can send without the app's session. Shared with the extension.
//  The secret is never logged; failures are plain OSStatus codes.
//

import Foundation
import Security

/// `keyID.secret`, the value of the `X-ClearList-Capture` header.
nonisolated struct InboxCaptureKey: Equatable, Sendable {
    let keyID: String
    let secret: String
    var headerValue: String { "\(keyID).\(secret)" }

    init(keyID: String, secret: String) { self.keyID = keyID; self.secret = secret }

    init?(headerValue: String) {
        guard let dot = headerValue.firstIndex(of: ".") else { return nil }
        let id = String(headerValue[..<dot])
        let secret = String(headerValue[headerValue.index(after: dot)...])
        guard !id.isEmpty, !secret.isEmpty else { return nil }
        self.init(keyID: id, secret: secret)
    }
}

nonisolated struct InboxKeychainError: Error, Equatable { let status: OSStatus }

/// One generic-password item per account scope. The access group is the App Group
/// so the app and the extension see the same item.
nonisolated struct InboxKeychain: Sendable {
    let service: String
    /// nil only for tests, where an unsigned host has no group entitlement.
    let accessGroup: String?

    init(service: String = "com.mwbm.Clearlist.inbox.capture-key", accessGroup: String? = AppGroup.identifier) {
        self.service = service
        self.accessGroup = accessGroup
    }

    private func query(scope: String) -> [CFString: Any] {
        var query: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: service,
            kSecAttrAccount: scope,
        ]
        if let accessGroup { query[kSecAttrAccessGroup] = accessGroup }
        return query
    }

    func save(_ key: InboxCaptureKey, scope: String) throws {
        let data = Data(key.headerValue.utf8)
        let status = SecItemUpdate(query(scope: scope) as CFDictionary, [
            kSecValueData: data,
            kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ] as CFDictionary)
        if status == errSecSuccess { return }
        guard status == errSecItemNotFound else { throw InboxKeychainError(status: status) }
        var add = query(scope: scope)
        add[kSecValueData] = data
        add[kSecAttrAccessible] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        add[kSecAttrSynchronizable] = false
        let added = SecItemAdd(add as CFDictionary, nil)
        guard added == errSecSuccess else { throw InboxKeychainError(status: added) }
    }

    /// nil when no key is stored (or it can't be read yet, for example before first unlock).
    func load(scope: String) -> InboxCaptureKey? {
        var query = query(scope: scope)
        query[kSecReturnData] = true
        query[kSecMatchLimit] = kSecMatchLimitOne
        var result: AnyObject?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data, let text = String(data: data, encoding: .utf8) else { return nil }
        return InboxCaptureKey(headerValue: text)
    }

    @discardableResult
    func delete(scope: String) -> Bool {
        let status = SecItemDelete(query(scope: scope) as CFDictionary)
        return status == errSecSuccess || status == errSecItemNotFound
    }
}
