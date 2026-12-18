//
//  UtilitiesPushE2E.swift
//  Clearlist
//
//  Opens a sealed push alert (docs/gdpr/PUSH_E2E.md section 5). Compiled into the app, which opens one as a
//  fallback when a tapped alert still holds its envelope, and into the Notification Service Extension, which
//  opens it before the alert is shown. Nothing here is logged: not a key, not the text.
//

import CryptoKit
import Foundation
import Security
import UserNotifications

nonisolated enum PushE2E {
    /// What an opened envelope shows and routes.
    struct Opened: Equatable, Sendable {
        var title: String
        var body: String
        var thread: String?
        var data: [String: String]
    }

    static let generic = (title: "ClearList", body: "New activity")
    static let envelopeKey = "e2e"

    /// The lowercase hex of the first 4 bytes of SHA-256(key).
    static func kid(of key: Data) -> String {
        SHA256.hash(data: key).prefix(4).map { String(format: "%02x", $0) }.joined()
    }

    /// Section 5, steps 1 to 6. Nil is "show the generic alert".
    static func open(envelope: [AnyHashable: Any], keyForKid: (String) -> Data?) -> Opened? {
        // 1. `v` is a number on APNs and a string on FCM.
        let version: Int?
        if let number = envelope["v"] as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() {
            version = Int(exactly: number.doubleValue)
        } else if let text = envelope["v"] as? String {
            version = Int(text)
        } else {
            version = nil
        }
        guard version == 1 else { return nil }
        // 2.
        guard let cat = envelope["cat"] as? String, cat == "list" || cat == "inbox",
              let kid = envelope["kid"] as? String, let id = envelope["id"] as? String,
              let n = envelope["n"] as? String, let c = envelope["c"] as? String else { return nil }
        // 3.
        guard let nonce = Data(base64Encoded: n), nonce.count == 12,
              let sealed = Data(base64Encoded: c), sealed.count >= 16 else { return nil }
        // 4.
        guard let key = keyForKid(kid), key.count == 32 else { return nil }
        // 5.
        guard let nonceValue = try? AES.GCM.Nonce(data: nonce),
              let box = try? AES.GCM.SealedBox(nonce: nonceValue, ciphertext: sealed.dropLast(16), tag: sealed.suffix(16)),
              let plain = try? AES.GCM.open(box, using: SymmetricKey(data: key),
                                            authenticating: Data("clearlist-push:1:\(cat):\(id)".utf8)) else { return nil }
        // 6. Padding is spaces; the JSON ends in `}`.
        var bytes = plain
        while bytes.last == 0x20 { bytes.removeLast() }
        guard let text = String(data: bytes, encoding: .utf8),
              let object = (try? JSONSerialization.jsonObject(with: Data(text.utf8))) as? [String: Any],
              let title = object["title"] as? String, let body = object["body"] as? String else { return nil }
        var data: [String: String] = [:]
        for (name, value) in (object["data"] as? [String: Any]) ?? [:] {
            if let value = value as? String { data[name] = value }
        }
        return Opened(title: title, body: body, thread: object["thread"] as? String, data: data)
    }

    /// The `e2e` object of a notification's userInfo, if it holds one.
    static func envelope(in userInfo: [AnyHashable: Any]) -> [AnyHashable: Any]? {
        userInfo[envelopeKey] as? [AnyHashable: Any]
    }

    /// A copy of `content` showing the opened alert: title, body and thread set, `data` merged into the userInfo
    /// (so `AlertRoute` and `InboxNotifyRoute` work unchanged) and the envelope removed; the category stays.
    /// Nil when there is no envelope, or it won't open.
    static func opened(_ content: UNNotificationContent, keyForKid: (String) -> Data?) -> UNMutableNotificationContent? {
        guard let envelope = envelope(in: content.userInfo),
              let alert = open(envelope: envelope, keyForKid: keyForKid),
              let mutable = content.mutableCopy() as? UNMutableNotificationContent else { return nil }
        mutable.title = alert.title
        mutable.body = alert.body
        if let thread = alert.thread { mutable.threadIdentifier = thread }
        var info = content.userInfo
        info.removeValue(forKey: envelopeKey)
        for (name, value) in alert.data { info[name] = value }
        mutable.userInfo = info
        return mutable
    }

    /// What a tap routes with: the opened alert's userInfo, or, when it won't open, just the category, so an inbox
    /// alert still opens the inbox and a list alert opens the app. Plaintext alerts come back unchanged.
    static func routingInfo(_ userInfo: [AnyHashable: Any], keyForKid: (String) -> Data?) -> [AnyHashable: Any] {
        guard let envelope = envelope(in: userInfo) else { return userInfo }
        var info = userInfo
        info.removeValue(forKey: envelopeKey)
        if let alert = open(envelope: envelope, keyForKid: keyForKid) {
            for (name, value) in alert.data { info[name] = value }
        } else if envelope["cat"] as? String == "inbox" {
            info["inbox"] = "digest"
        }
        return info
    }
}

/// The push keys, one Keychain item each, shared by the app and the extension through their own access group.
/// The extension only reads; the app (`PushKeyRing`) writes.
nonisolated struct PushKeychain: Sendable {
    static let accessGroup = "Y5XK559SV9.com.mwbm.Clearlist.push"
    static let service = "com.mwbm.Clearlist.push-e2e"

    let service: String
    /// nil only for tests, where an unsigned host has no group entitlement.
    let accessGroup: String?

    init(service: String = Self.service, accessGroup: String? = Self.accessGroup) {
        self.service = service
        self.accessGroup = accessGroup
    }

    static let live = PushKeychain()

    func query(account: String? = nil) -> [CFString: Any] {
        var query: [CFString: Any] = [
            kSecClass: kSecClassGenericPassword,
            kSecAttrService: service,
            kSecAttrSynchronizable: false,
        ]
        if let account { query[kSecAttrAccount] = account }
        if let accessGroup { query[kSecAttrAccessGroup] = accessGroup }
        return query
    }

    /// The key whose kid this is; nil when there is none or it is not 32 bytes.
    func key(forKid kid: String) -> Data? {
        var request = query(account: kid)
        request[kSecReturnData] = true
        request[kSecMatchLimit] = kSecMatchLimitOne
        var out: CFTypeRef?
        guard SecItemCopyMatching(request as CFDictionary, &out) == errSecSuccess,
              let data = out as? Data, data.count == 32 else { return nil }
        return data
    }
}
