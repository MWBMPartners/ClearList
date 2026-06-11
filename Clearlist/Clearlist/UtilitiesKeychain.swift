//
//  UtilitiesKeychain.swift
//  Clearlist
//
//  Thin wrapper around the iOS/macOS Keychain (Security framework).
//  Used exclusively for sensitive credentials — currently the Anthropic API key.
//
//  Design notes:
//  • Uses kSecClassGenericPassword with a fixed service ID (bundle ID) and
//    a per-key account string. This isolates Clearlist entries from other apps.
//  • Values are stored as UTF-8 data; retrieval always returns a String.
//  • Never logs key material — error results are plain OSStatus codes only.
//  • The same API compiles on iOS, iPadOS, and macOS (Security is cross-platform).
//

import Foundation
import Security

enum KeychainService {

    private static let service = "com.mwbm.Clearlist"

    /// Accessibility class for every Clearlist secret (API key, Supabase
    /// session): available after the first unlock (background refresh still
    /// works) but never migrated to other devices via iCloud Keychain or
    /// device backups — sessions and keys are per-install.
    private static let accessibility = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly

    // MARK: – Write

    /// Stores `value` for `account`, replacing any existing entry.
    /// Pass `nil` or an empty string to delete the entry.
    @discardableResult
    static func set(_ value: String?, forAccount account: String) -> Bool {
        // Empty / nil → treat as deletion
        guard let value, !value.isEmpty else {
            return delete(account: account)
        }

        guard let data = value.data(using: .utf8) else { return false }

        // Try updating first; if the item doesn't exist, add it.
        // Including kSecAttrAccessible in the update migrates pre-existing
        // items (stored before the class was pinned) on their next write.
        // Note: accessibility is deliberately NOT part of baseQuery — it is
        // not a searchable attribute.
        let query = baseQuery(account: account)
        let updateAttributes: [CFString: Any] = [
            kSecValueData:      data,
            kSecAttrAccessible: accessibility
        ]

        let updateStatus = SecItemUpdate(query as CFDictionary, updateAttributes as CFDictionary)

        if updateStatus == errSecSuccess {
            return true
        }

        if updateStatus == errSecItemNotFound {
            var addQuery = baseQuery(account: account)
            addQuery[kSecValueData]      = data
            addQuery[kSecAttrAccessible] = accessibility
            return SecItemAdd(addQuery as CFDictionary, nil) == errSecSuccess
        }

        return false
    }

    // MARK: – Read

    /// Returns the stored string for `account`, or `nil` if absent.
    static func get(account: String) -> String? {
        var query = baseQuery(account: account)
        query[kSecReturnData]    = true
        query[kSecMatchLimit]    = kSecMatchLimitOne

        var result: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &result)

        guard status == errSecSuccess,
              let data = result as? Data,
              let value = String(data: data, encoding: .utf8),
              !value.isEmpty else {
            return nil
        }
        return value
    }

    // MARK: – Delete

    @discardableResult
    static func delete(account: String) -> Bool {
        let query = baseQuery(account: account)
        let status = SecItemDelete(query as CFDictionary)
        return status == errSecSuccess || status == errSecItemNotFound
    }

    // MARK: – Private

    private static func baseQuery(account: String) -> [CFString: Any] {
        [
            kSecClass:       kSecClassGenericPassword,
            kSecAttrService: service,
            kSecAttrAccount: account
        ]
    }
}
