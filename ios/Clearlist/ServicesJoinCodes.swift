//
//  ServicesJoinCodes.swift
//  Clearlist
//
//  "Code for a Watch" (docs/widgets/DESIGN.md §8.6, §7.6; API_CONTRACT §3.43): a short code a standalone Watch types
//  in to join through an invite. The share sheet asks the server for one with `clearlist_create_join_code`; this file
//  reads the reply. The code is shown once and is never logged or stored.
//
//  The button is hidden while the app's switch (`WatchStandalone.isEnabled`, the compile-time condition
//  `CLEARLIST_WATCH_STANDALONE`) is off, and again whenever the server says `join_codes_off` (SQLSTATE 0A000, or a
//  server without the migration, 404 `PGRST202`): the person sees nothing about it.
//

import Foundation

/// The owner's switch for standalone Watches (§13 question 1). Off until the owner answers it.
nonisolated enum WatchStandalone {
    static var isEnabled: Bool {
        #if CLEARLIST_WATCH_STANDALONE
        true
        #else
        false
        #endif
    }
}

/// A join code and when it stops working.
nonisolated struct JoinCode: Equatable {
    /// As the server writes it: two groups of five, `ABCDE-FGHJK`.
    let code: String
    let expiresAt: Date
}

nonisolated enum JoinCodeReply: Equatable {
    case code(JoinCode)
    /// The server's switch is off (or it has no join codes): hide the button and say nothing.
    case off
    /// Not the invite's creator or an admin of its list, or no such invite.
    case forbidden
    /// The invite was revoked, expired or used up: make a fresh one.
    case inviteUnusable
    case signedOut
    case failed

    private struct Body: Decodable {
        var code: String?
        var hint: String?
        var message: String?
        var expiresAt: String?
    }

    /// Reads the answer of `clearlist_create_join_code`. Errors are matched on the error's `code`, not the HTTP status
    /// (§3.43): `0A000` is "off", whatever status carries it.
    static func parse(status: Int, data: Data) -> JoinCodeReply {
        let body = try? JSONDecoder().decode(Body.self, from: data)
        guard (200..<300).contains(status) else {
            if body?.code == "0A000" || body?.hint == "join_codes_off" { return .off }
            if status == 404, body?.code == "PGRST202" { return .off }
            if body?.code == "23514" || body?.hint == "invite_unusable" || body?.message == "invite_unusable" { return .inviteUnusable }
            if body?.code == "42501" {
                return body?.message == "NOT_AUTHENTICATED" || status == 401 ? .signedOut : .forbidden
            }
            return status == 401 ? .signedOut : .failed
        }
        guard let code = body?.code, isWellFormed(code), let expires = body?.expiresAt.flatMap(parseDate) else { return .failed }
        return .code(JoinCode(code: code, expiresAt: expires))
    }

    /// "ABCDE-FGHJK": ten symbols of Crockford's alphabet in two groups of five.
    static func isWellFormed(_ code: String) -> Bool {
        let alphabet = Set("0123456789ABCDEFGHJKMNPQRSTVWXYZ")
        let parts = code.split(separator: "-", omittingEmptySubsequences: false)
        return parts.count == 2 && parts.allSatisfy { $0.count == 5 && $0.allSatisfy(alphabet.contains) }
    }

    private static func parseDate(_ text: String) -> Date? {
        let plain = ISO8601DateFormatter()
        if let date = plain.date(from: text) { return date }
        let fractional = ISO8601DateFormatter()
        fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return fractional.date(from: text)
    }
}
