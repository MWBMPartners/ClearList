//
//  UtilitiesPlaceMatch.swift
//  Clearlist
//
//  Which place a photographed sign belongs to (ClearList V2 A12): from the words read on it, where the camera was, and what a
//  search nearby found. A place is matched only when its whole name is on the sign and it stands where the photo was just
//  taken, with nothing else close to it. Everything else is a choice for the person, or no answer. Where the camera was is never
//  the place by itself. Pure. Android: `core/features-logic` `PlaceMatch.kt`, on ClearlistTests/PlaceMatchVectors.json.
//
//  How to call it:
//    PlaceMatch.match(sign, results)   `sign.lines` as they were read, top to bottom; `results` from a map search near the camera
//      matched     save that place as `checked`: two sources agree
//      choose      show `options`, best first, with `reason`; the person picks one, drops a pin or leaves it
//      unknown     say `reason`; offer the pin
//    Where the camera was goes in the place with the role `taken`, whatever the answer.
//  Cost: O(results × lines), both bounded.
//

import Foundation

nonisolated enum PlaceMatch {
    /// A position less exact than this says which part of town, not which door.
    static let maxAccuracy = 100
    /// A sign is read from across the street, and the map's point is somewhere in the building.
    static let reach = 60
    /// Between the position and the photo.
    static let maxAge = 120
    /// Another place with the name this near means the name isn't enough.
    static let branchReach = 1000
    static let maxOptions = 3
    static let maxLines = 40
    static let maxResults = 50

    nonisolated struct Fix: Codable, Equatable, Sendable {
        var lat: Double
        var lon: Double
        /// In metres.
        var accuracy: Double
        /// Seconds since 1970.
        var at: Int
    }

    nonisolated struct Sign: Codable, Equatable, Sendable {
        var lines: [String]
        /// Where the camera was, if the person lets ClearList know.
        var fix: Fix?
        /// Seconds since 1970; nil when the photo doesn't say.
        var takenAt: Int?
        /// Taken with ClearList's camera, not from the library or another app.
        var isCamera: Bool
        /// The words are about something at a time or place of its own: a poster on the wall of another place.
        var isPoster: Bool
    }

    /// A place a map search found.
    nonisolated struct Found: Codable, Equatable, Sendable {
        var id: String
        var name: String
        var aliases: [String]?
        var lat: Double
        var lon: Double
    }

    nonisolated struct Option: Codable, Equatable, Sendable {
        var id: String
        /// From the camera, in metres; nil when either position is missing.
        var meters: Int?
    }

    nonisolated struct Answer: Codable, Equatable, Sendable {
        /// matched, choose or unknown.
        var verdict: String
        /// matched: `nameAndDistance`. unknown: `noWords`, or `noName` (nothing found has the words' name). choose, the first
        /// that holds: `poster`, `imported`, `noPosition`, `oldPosition`, `poorAccuracy`, `partName` (only a part of the name is
        /// on the sign), `tooFar`, `branches` (another with the same name is near) or `severalNames` (another name on the sign is near too).
        var reason: String
        /// matched: that place. choose: best first, at most `maxOptions`.
        var options: [Option]
    }

    static func match(_ sign: Sign, _ results: [Found]) -> Answer {
        let lines = Array(sign.lines.lazy.map(name).filter { !$0.isEmpty }.prefix(maxLines))
        guard lines.contains(where: isTelling) else { return Answer(verdict: "unknown", reason: "noWords", options: []) }
        // A name may run over two or three lines.
        var spans: [[String]] = []
        for first in lines.indices {
            for last in first..<min(first + 3, lines.count) { spans.append(lines[first...last].flatMap { $0 }) }
        }
        let whole = Set(spans)
        let camera = sign.fix.flatMap { point($0.lat, $0.lon) }

        struct Candidate { var id: String; var names: [[String]]; var strength: Int; var meters: Int? }
        var seen: Set<String> = []
        var candidates: [Candidate] = []
        for place in results.prefix(maxResults) where !place.id.isEmpty && seen.insert(place.id).inserted {
            let names = ([place.name] + (place.aliases ?? [])).map(name).filter(isTelling)
            let there = point(place.lat, place.lon)
            let meters = camera.flatMap { from in there.map { TravelEstimate.meters(from: from, to: $0) } }
            candidates.append(Candidate(id: place.id, names: names, strength: names.map { strength($0, whole, spans, lines) }.max() ?? 0, meters: meters))
        }
        let ranked = candidates.filter { $0.strength > 0 }.sorted { a, b in
            if a.strength != b.strength { return a.strength > b.strength }
            let (x, y) = (a.meters ?? Int.max, b.meters ?? Int.max)
            return x != y ? x < y : a.id.utf8.lexicographicallyPrecedes(b.id.utf8)
        }
        guard let best = ranked.first else { return Answer(verdict: "unknown", reason: "noName", options: []) }

        func branches() -> Bool {
            candidates.contains { other in
                other.id != best.id && (other.meters ?? 0) <= branchReach && other.names.contains { theirs in
                    best.names.contains { whole.contains($0) && Set($0).isSubset(of: theirs) }
                }
            }
        }
        let reason: String? = if sign.isPoster {
            "poster"
        } else if !sign.isCamera {
            "imported"
        } else if let fix = sign.fix, camera != nil, let near = best.meters {
            if sign.takenAt.map({ abs(Double($0) - Double(fix.at)) > Double(maxAge) }) ?? true {
                "oldPosition"
            } else if !(fix.accuracy > 0 && fix.accuracy <= Double(maxAccuracy)) {
                "poorAccuracy"
            } else if best.strength < 3 {
                "partName"
            } else if near > Int(fix.accuracy) + reach {
                "tooFar"
            } else if branches() {
                "branches"
            } else if ranked.dropFirst().contains(where: { $0.strength == 3 && ($0.meters ?? 0) <= branchReach }) {
                "severalNames"
            } else {
                nil
            }
        } else {
            "noPosition"
        }
        let options = ranked.map { Option(id: $0.id, meters: $0.meters) }
        guard let reason else { return Answer(verdict: "matched", reason: "nameAndDistance", options: [options[0]]) }
        return Answer(verdict: "choose", reason: reason, options: Array(options.prefix(maxOptions)))
    }

    /// 3: the whole name is a line, or lines, of the sign. 2: a line has it among other words. 1: a line is how it begins.
    private static func strength(_ name: [String], _ whole: Set<[String]>, _ spans: [[String]], _ lines: [[String]]) -> Int {
        if whole.contains(name) { return 3 }
        let words = Set(name)
        if spans.contains(where: { words.isSubset(of: $0) }) { return 2 }
        return lines.contains { isTelling($0) && name.starts(with: $0) } ? 1 : 0
    }

    /// The words of a name as they are written: "Boot" and "Boots" are two places. Only "the", "and" and apostrophes go,
    /// which a sign often leaves out.
    private static func name(_ text: String) -> [String] {
        let joined = String(String.UnicodeScalarView(text.unicodeScalars.filter { !"'\u{2018}\u{2019}\u{02BC}".unicodeScalars.contains($0) }))
        return BookingShape.words(joined).unicodeScalars.split(separator: " ").map { String($0) }.filter { $0 != "the" && $0 != "and" }
    }

    /// More than a letter or a number: a house number or a year on a wall names nothing.
    private static func isTelling(_ words: [String]) -> Bool {
        let letters = words.joined().unicodeScalars.filter { $0.properties.isAlphabetic }
        return letters.count >= (letters.allSatisfy(\.isASCII) ? 3 : 2)
    }

    private static func point(_ lat: Double, _ lon: Double) -> TravelPoint? {
        // 0, 0 is what a missing position turns into.
        guard abs(lat) <= 90, abs(lon) <= 180, lat != 0 || lon != 0 else { return nil }
        return TravelPoint(lat: lat, lng: lon)
    }
}
