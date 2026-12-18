//
//  ServicesInboxURLSanitizer.swift
//  Clearlist
//
//  Cleans a shared or Safari link before it is queued for the Smart Inbox (GDPR sweep DEV-07). A page
//  address can carry a session or reset token, an e-mail address or a tracking id, none of which the
//  inbox needs: it fetches the page and reads what is on it. So the fragment goes, and so does any query
//  parameter that is a known tracker or a known secret by name. Every other parameter stays, byte for
//  byte and in order, so product and booking links still resolve. Shared with the extensions, so
//  Foundation only. The Android twin is `InboxUrlSanitizer`; the shared vectors are
//  `supabase/tests/url-sanitize-vectors.json`.
//

import Foundation

nonisolated enum InboxURLSanitizer {
    private static let trackingNames: Set<String> = [
        "fbclid", "gclid", "dclid", "msclkid", "mc_eid", "mc_cid", "_hsenc", "_hsmi", "igshid", "yclid", "ref_src",
    ]
    private static let secretNames: Set<String> = [
        "email", "e", "token", "access_token", "auth", "session", "sid", "key", "code", "password", "reset",
    ]

    /// `link` without its fragment and its tracking or secret parameters. Anything that isn't an http(s) link comes back as it was.
    static func clean(_ link: String) -> String {
        let lower = link.lowercased()
        guard lower.hasPrefix("http://") || lower.hasPrefix("https://") else { return link }
        let withoutFragment = link.split(separator: "#", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? link
        guard let mark = withoutFragment.firstIndex(of: "?") else { return withoutFragment }
        let base = String(withoutFragment[..<mark])
        let kept = withoutFragment[withoutFragment.index(after: mark)...]
            .split(separator: "&", omittingEmptySubsequences: true)
            .filter { !isDropped(name: $0.split(separator: "=", maxSplits: 1, omittingEmptySubsequences: false).first.map(String.init) ?? "") }
        return kept.isEmpty ? base : base + "?" + kept.joined(separator: "&")
    }

    private static func isDropped(name raw: String) -> Bool {
        let name = decodeASCII(raw).lowercased()
        return name.hasPrefix("utm_") || trackingNames.contains(name) || secretNames.contains(name)
    }

    /// Decodes `%XX` for ASCII only (the names we match are ASCII); anything else stays.
    private static func decodeASCII(_ text: String) -> String {
        guard text.contains("%") else { return text }
        let bytes = Array(text.utf8)
        var out: [UInt8] = []
        var index = 0
        while index < bytes.count {
            if bytes[index] == UInt8(ascii: "%"), index + 2 < bytes.count,
               let high = hex(bytes[index + 1]), let low = hex(bytes[index + 2]), high * 16 + low < 0x80 {
                out.append(UInt8(high * 16 + low))
                index += 3
            } else {
                out.append(bytes[index])
                index += 1
            }
        }
        return String(decoding: out, as: UTF8.self)
    }

    private static func hex(_ byte: UInt8) -> Int? {
        switch byte {
        case UInt8(ascii: "0")...UInt8(ascii: "9"): return Int(byte - UInt8(ascii: "0"))
        case UInt8(ascii: "a")...UInt8(ascii: "f"): return Int(byte - UInt8(ascii: "a")) + 10
        case UInt8(ascii: "A")...UInt8(ascii: "F"): return Int(byte - UInt8(ascii: "A")) + 10
        default: return nil
        }
    }
}
