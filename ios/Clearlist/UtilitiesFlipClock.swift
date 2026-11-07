//
//  UtilitiesFlipClock.swift
//  Clearlist
//
//  The logic behind the split-flap countdown (`FlipClockView`) and the final-hour
//  Live Activity: which units and digits the clock shows for a moment, which cards
//  flip between two moments, how the motion degrades, and when the Live Activity
//  runs. Pure values, so it's tested without a screen.
//

import Foundation

/// One unit the clock can show.
nonisolated enum FlipClockUnit: String, CaseIterable, Equatable {
    case days, hours, minutes, seconds

    /// The caption under a pair of cards.
    var label: String {
        switch self {
        case .days: return "Days"
        case .hours: return "Hours"
        case .minutes: return "Minutes"
        case .seconds: return "Seconds"
        }
    }
}

/// One digit card: `id` is stable across ticks ("hours.0" is the ones digit of hours),
/// so a card keeps its identity while its digit changes.
nonisolated struct FlipClockCard: Equatable, Identifiable {
    let id: String
    let digit: Int
}

/// What the clock shows at one moment.
///
/// - A day or more out: days, hours, minutes (it updates each minute, so no seconds).
/// - The final day: hours, minutes and seconds ("HH:MM:SS"); days are hidden.
/// - The final day while the system updates less than each second (always-on):
///   hours and minutes only.
/// - At zero and after: no face (`init` returns nil), and the celebration takes over.
nonisolated struct FlipClockFace: Equatable {
    struct Group: Equatable {
        let unit: FlipClockUnit
        /// Most significant first; at least two digits ("05"), more for 100+ days.
        let digits: [Int]
    }

    let groups: [Group]

    init?(to date: Date, now: Date = .now, showsSeconds: Bool = true) {
        let remaining = Int(date.timeIntervalSince(now).rounded(.down))
        guard remaining > 0 else { return nil }
        let days = remaining / 86_400
        let hours = (remaining % 86_400) / 3_600
        let minutes = (remaining % 3_600) / 60
        let seconds = remaining % 60
        if days >= 1 {
            groups = [Self.group(.days, days), Self.group(.hours, hours), Self.group(.minutes, minutes)]
        } else if showsSeconds {
            groups = [Self.group(.hours, hours), Self.group(.minutes, minutes), Self.group(.seconds, seconds)]
        } else {
            groups = [Self.group(.hours, hours), Self.group(.minutes, minutes)]
        }
    }

    private static func group(_ unit: FlipClockUnit, _ value: Int) -> Group {
        var digits = String(value).compactMap { $0.wholeNumberValue }
        if digits.count < 2 { digits.insert(0, at: 0) }
        return Group(unit: unit, digits: digits)
    }

    /// Every card, left to right.
    var cards: [FlipClockCard] {
        groups.flatMap { group in
            group.digits.enumerated().map { index, digit in
                FlipClockCard(id: "\(group.unit.rawValue).\(group.digits.count - 1 - index)", digit: digit)
            }
        }
    }

    /// The same moment as text: "2d 14h 05m" is "02:14:05" here, "07:00:05" in the final day.
    var text: String {
        groups.map { $0.digits.map(String.init).joined() }.joined(separator: ":")
    }

    /// The cards that flip going from `previous` to this face: those on both faces whose
    /// digit changed. A card that is new (the seconds appearing, a longer day count) or gone
    /// (days hiding) doesn't flip; it just appears or leaves. No previous face: none flip.
    func flippingCards(from previous: FlipClockFace?) -> Set<String> {
        guard let previous else { return [] }
        let before = Dictionary(uniqueKeysWithValues: previous.cards.map { ($0.id, $0.digit) })
        return Set(cards.filter { card in before[card.id].map { $0 != card.digit } ?? false }.map(\.id))
    }
}

/// How the digits change, and the pulse through the last seconds.
nonisolated enum FlipClockMotion: Equatable {
    case flip, crossFade

    /// The flip: the top half falls over the middle in this long, ease-in.
    static let flipDuration: TimeInterval = 0.35
    /// Reduce Motion: the old digit fades into the new in this long, ease in and out.
    static let crossFadeDuration: TimeInterval = 0.25
    /// Seconds left from which the clock pulses once a second.
    static let pulseWindow: TimeInterval = 10
    /// The pulse: the seconds cards swell to this scale and settle back.
    static let pulseScale: Double = 1.06

    static func resolve(reduceMotion: Bool) -> FlipClockMotion { reduceMotion ? .crossFade : .flip }

    /// A light pulse through the final 10 seconds (never with Reduce Motion).
    static func pulses(secondsLeft: TimeInterval, reduceMotion: Bool) -> Bool {
        !reduceMotion && secondsLeft > 0 && secondsLeft <= pulseWindow
    }
}

/// When the event's Live Activity runs: the final hour before the event, until the moment arrives.
nonisolated enum EventCountdownWindow {
    static let length: TimeInterval = 3_600

    static func isOpen(eventDate: Date, now: Date = .now) -> Bool {
        let remaining = eventDate.timeIntervalSince(now)
        return remaining > 0 && remaining <= length
    }

    /// The one event to show on the lock screen: the soonest inside its final hour.
    static func soonest<ID: Hashable>(_ events: [(id: ID, date: Date)], now: Date = .now) -> (id: ID, date: Date)? {
        events.filter { isOpen(eventDate: $0.date, now: now) }.min { $0.date < $1.date }
    }
}
