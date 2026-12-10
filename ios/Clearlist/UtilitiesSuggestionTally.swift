//
//  UtilitiesSuggestionTally.swift
//  Clearlist
//
//  F8 §3 (docs/plans/designs/F8-suggestions-you-can-trust.md): how often a suggestion was kept as offered, counted on
//  this device only. Nothing is sent: Send Feedback puts one line of these counts under the email the person writes,
//  where they see it and can delete it. Android: `SuggestionTally` in `core/features-logic` `SuggestionTally.kt`.
//

import Foundation

nonisolated struct SuggestionTally: Equatable, Sendable {
    /// The suggestions counted, in the order the line says them.
    nonisolated enum Kind: String, CaseIterable, Sendable {
        /// A stay's stop suggested from where its hotel is (F6 §2).
        case hotelStop = "hotel-stop"
        /// A stay's stop suggested on opening Add Stay on the trip: the first with nights left (F6 §2, Add Next Stay).
        case nextStop = "next-stop"
        /// A place's share of a new trip's days (F7 §1).
        case tripDays = "trip-days"

        var label: String {
            switch self {
            case .hotelStop: return "hotel stops"
            case .nextStop: return "next stops"
            case .tripDays: return "trip days"
            }
        }
    }

    private(set) var counts: [String: Int]

    init(counts: [String: Int] = [:]) { self.counts = counts }

    func kept(_ kind: Kind) -> Int { counts[key(kind, kept: true)] ?? 0 }
    func changed(_ kind: Kind) -> Int { counts[key(kind, kept: false)] ?? 0 }

    /// One suggestion resolved: taken as offered, or changed to something else.
    mutating func record(_ kind: Kind, kept: Bool) {
        counts[key(kind, kept: kept), default: 0] += 1
    }

    /// "Suggestions kept as offered: hotel stops 9 of 12, trip days 3 of 4." Nil before any.
    var line: String? {
        let parts = Kind.allCases.compactMap { kind -> String? in
            let shown = kept(kind) + changed(kind)
            return shown == 0 ? nil : "\(kind.label) \(kept(kind)) of \(shown)"
        }
        return parts.isEmpty ? nil : "Suggestions kept as offered: \(parts.joined(separator: ", "))."
    }

    /// Send Feedback's link: `base` (a mailto with its subject), with the line under room to write, when there is one.
    func feedbackMail(_ base: String) -> String {
        guard let line else { return base }
        return base + "&body=" + Self.percentEncoded("\n\n\n---\n" + line)
    }

    /// Every byte but A–Z, a–z, 0–9 and `-._~` as %XX (RFC 3986's unreserved), as Android encodes it too.
    static func percentEncoded(_ text: String) -> String {
        text.utf8.map { byte -> String in
            let unreserved = (0x41...0x5A).contains(byte) || (0x61...0x7A).contains(byte) || (0x30...0x39).contains(byte)
                || byte == 0x2D || byte == 0x2E || byte == 0x5F || byte == 0x7E
            return unreserved ? String(UnicodeScalar(byte)) : String(format: "%%%02X", byte)
        }.joined()
    }

    private func key(_ kind: Kind, kept: Bool) -> String { "\(kind.rawValue).\(kept ? "kept" : "changed")" }
}

// MARK: - On this device

extension SuggestionTally {
    /// UserDefaults, not synced, not sent. Android keeps it under the same key (`SuggestionTallyStore`).
    static let defaultsKey = "clearlist.suggestionTally"

    /// This device's tally.
    static var onDevice: SuggestionTally {
        SuggestionTally(counts: UserDefaults.standard.dictionary(forKey: defaultsKey) as? [String: Int] ?? [:])
    }

    /// Counts one suggestion resolved on this device.
    static func recordOnDevice(_ kind: Kind, kept: Bool) {
        var tally = onDevice
        tally.record(kind, kept: kept)
        UserDefaults.standard.set(tally.counts, forKey: defaultsKey)
    }
}
