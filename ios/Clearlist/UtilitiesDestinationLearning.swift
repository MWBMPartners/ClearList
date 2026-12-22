//
//  UtilitiesDestinationLearning.swift
//  Clearlist
//
//  What the person usually does with a kind of item (V2 brief §5): after `threshold` consistent choices in a row a
//  destination is suggested first. It never files anything. An undo or a different choice stops it until there is a new
//  run; choices expire after `windowDays`; rules can be listed and reset. The state stays on the device. Android:
//  `core/features-logic` `DestinationLearning.kt`, on ClearlistTests/DestinationVectors.json.
//
//  Foundation only. Days are counted from 1970-01-01 (`CivilDate`), passed in by the caller.
//

import Foundation

nonisolated struct DestinationLearningState: Codable, Equatable, Sendable {
    struct Event: Codable, Equatable, Sendable {
        /// nil: a break in the run (an undo, or a choice there is nothing to learn from).
        var choice: Destination?
        var day: Int
    }

    struct Entry: Codable, Equatable, Sendable {
        var key: String
        var events: [Event]
    }

    var version = 1
    /// Least recently used first.
    var entries: [Entry] = []
}

nonisolated struct DestinationRule: Codable, Equatable, Sendable {
    var key: String
    /// What it was learned under: sender or type; what or concept (`MeaningLearning`).
    var by: String
    var choice: Destination
    var count: Int
}

nonisolated enum DestinationLearning {
    static let threshold = 3
    static let windowDays = 180
    static let maxEntries = 100
    static let maxEvents = 5

    /// What a choice is remembered under, most specific first. "Not sure" alone says nothing about the next one.
    static func keys(type: String, sender: String?) -> [String] {
        let type = (DestinationItemType(rawValue: type) ?? .notSure).rawValue
        let sender = DestinationSuggest.words(sender).joined(separator: " ")
        var keys: [String] = []
        if !sender.isEmpty { keys.append("sender:\(type):\(sender)") }
        if type != DestinationItemType.notSure.rawValue { keys.append("type:\(type)") }
        return keys
    }

    /// The person saved an item of this type and sender to `choice`.
    static func record(_ state: DestinationLearningState, type: String, sender: String?, choice: Destination,
                       today: Int) -> DestinationLearningState {
        record(state, keys: keys(type: type, sender: sender), choice: choice, today: today, maxEntries: maxEntries)
    }

    /// Under any keys (`MeaningLearning` has its own).
    static func record(_ state: DestinationLearningState, keys: [String], choice: Destination, today: Int,
                       maxEntries: Int) -> DestinationLearningState {
        // A new trip is a different trip each time.
        let repeatable = choice.kind == nil ? choice.calendar : choice.kind != "newTrip" && choice.id != nil
        var out = state
        for key in keys {
            var entry = out.entries.first { $0.key == key } ?? .init(key: key, events: [])
            entry.events.removeAll { $0.day < today - windowDays }
            entry.events.append(.init(choice: repeatable ? choice : nil, day: today))
            entry.events = Array(entry.events.suffix(maxEvents))
            out.entries.removeAll { $0.key == key }
            out.entries.append(entry)
        }
        out.entries = Array(out.entries.suffix(maxEntries))
        return out
    }

    /// The person took back a save to `choice`: its latest record becomes a break.
    static func undo(_ state: DestinationLearningState, type: String, sender: String?,
                     choice: Destination) -> DestinationLearningState {
        undo(state, keys: keys(type: type, sender: sender), choice: choice)
    }

    static func undo(_ state: DestinationLearningState, keys: [String], choice: Destination) -> DestinationLearningState {
        var out = state
        for index in out.entries.indices where keys.contains(out.entries[index].key) {
            if let last = out.entries[index].events.lastIndex(where: { $0.choice == choice }) {
                out.entries[index].events[last].choice = nil
            }
        }
        return out
    }

    /// The person moved a saved item from one destination to another.
    static func correct(_ state: DestinationLearningState, type: String, sender: String?, from: Destination,
                        to: Destination, today: Int) -> DestinationLearningState {
        record(undo(state, type: type, sender: sender, choice: from), type: type, sender: sender, choice: to,
               today: today)
    }

    /// The rule in force under `key`: the last `threshold` unexpired events agree.
    static func rule(_ state: DestinationLearningState, key: String, today: Int) -> DestinationRule? {
        guard let entry = state.entries.first(where: { $0.key == key }) else { return nil }
        // Compared this way round, a damaged day can't overflow.
        let live = entry.events.filter { $0.day >= today - windowDays }
        guard let choice = live.last?.choice else { return nil }
        let count = live.reversed().prefix { $0.choice == choice }.count
        guard count >= threshold else { return nil }
        return DestinationRule(key: key, by: String(key.prefix { $0 != ":" }), choice: choice, count: count)
    }

    /// Every rule in force, for the screen that shows and resets them: the most recently used first.
    static func rules(_ state: DestinationLearningState, today: Int) -> [DestinationRule] {
        state.entries.reversed().compactMap { rule(state, key: $0.key, today: today) }
    }

    /// Forgets one rule and its choices. `DestinationLearningState()` forgets all of them.
    static func reset(_ state: DestinationLearningState, key: String) -> DestinationLearningState {
        var out = state
        out.entries.removeAll { $0.key == key }
        return out
    }

    /// Drops choices whose target is gone, archived or read-only. Pass every container the person has: one that is only
    /// not loaded yet would be forgotten.
    static func prune(_ state: DestinationLearningState,
                      containers: [DestinationContainer]) -> DestinationLearningState {
        let usable = Set(DestinationSuggest.eligible(containers).map(\.id))
        var out = state
        for index in out.entries.indices {
            for event in out.entries[index].events.indices {
                if let id = out.entries[index].events[event].choice?.id, !usable.contains(id) {
                    out.entries[index].events[event].choice = nil
                }
            }
        }
        out.entries.removeAll { entry in entry.events.allSatisfy { $0.choice == nil } }
        return out
    }
}
