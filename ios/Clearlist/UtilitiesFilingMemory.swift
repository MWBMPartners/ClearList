//
//  UtilitiesFilingMemory.swift
//  Clearlist
//
//  What this device remembers about where a person puts things of any kind (ClearList V2 A12, UNI-03): their own choices,
//  the rules they wrote or accepted, and the suggestions they turned down. Per account, on this device only, never sent.
//  Only a choice the person made themselves is recorded: nothing filed for them and nothing merely suggested.
//

import Foundation

/// A rule the person wrote, or accepted from what was learned (`FilingRule.origin`).
nonisolated struct StoredFilingRule: Codable, Equatable, Identifiable, Sendable {
    var id: String
    var rule: FilingRule

    /// What the rule is about, in the person's or the item's own words.
    var about: String { ([rule.type].compactMap { $0 } + (rule.concepts ?? [])).joined(separator: ", ") }
}

nonisolated struct FilingMemory: Codable, Equatable, Sendable {
    var meaning = DestinationLearningState()
    /// A learned key's words as they were read, for showing it and for making a rule of it.
    var labels: [String: String] = [:]
    /// Items the person chose the list for (lower-case ids), oldest first.
    var chosen: [String] = []
    var rules: [StoredFilingRule] = []
    /// Keys of suggested lists the person said no to.
    var refused: [String] = []

    static let maxChosen = 500
    static let maxRules = 100

    /// The person saved `item`, which means `meaning`, to `choice`.
    mutating func record(_ capture: CaptureMeaning, account: String, item: UUID, choice: Destination, today: Int) {
        meaning = MeaningLearning.record(MeaningLearningState(account: account, state: meaning), account: account,
                                         capture, choice: choice, today: today).state
        for key in MeaningLearning.keys(capture) {
            labels[key] = key.hasPrefix("what:") ? capture.type
                : capture.concepts.first { "concept:" + ListPurpose.words($0).joined(separator: " ") == key }
        }
        let known = Set(meaning.entries.map(\.key))
        labels = labels.filter { known.contains($0.key) }
        chosen = Array((chosen.filter { $0 != item.uuidString.lowercased() } + [item.uuidString.lowercased()]).suffix(Self.maxChosen))
    }

    /// The person took that save back.
    mutating func forget(_ capture: CaptureMeaning, account: String, item: UUID, choice: Destination) {
        meaning = MeaningLearning.undo(MeaningLearningState(account: account, state: meaning), account: account,
                                       capture, choice: choice).state
        chosen.removeAll { $0 == item.uuidString.lowercased() }
    }

    func learned(today: Int) -> [DestinationRule] { DestinationLearning.rules(meaning, today: today) }

    func words(_ rule: DestinationRule) -> String {
        labels[rule.key] ?? String(rule.key.drop { $0 != ":" }.dropFirst())
    }

    /// What was learned becomes a rule, because the person asked for it. It stops being listed as learned.
    mutating func accept(_ learned: DestinationRule) {
        let words = words(learned)
        let isType = learned.key.hasPrefix("what:")
        add(origin: "accepted", type: isType ? words : nil, concepts: isType ? nil : [words], target: learned.choice)
        meaning = DestinationLearning.reset(meaning, key: learned.key)
    }

    /// A rule the person wrote: things about `words` go to `target`. One about the same words replaces it.
    mutating func write(_ words: String, target: Destination) {
        let clean = words.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard !ListPurpose.words(clean).isEmpty else { return }
        add(origin: "written", type: nil, concepts: [String(clean.prefix(40))], target: target)
    }

    private mutating func add(origin: String, type: String?, concepts: [String]?, target: Destination) {
        rules.removeAll { $0.rule.type == type && $0.rule.concepts == concepts }
        rules.append(StoredFilingRule(id: UUID().uuidString.lowercased(),
                                      rule: FilingRule(origin: origin, type: type, concepts: concepts, target: target)))
        rules = Array(rules.suffix(Self.maxRules))
    }

    mutating func forgetLearned(_ key: String) { meaning = DestinationLearning.reset(meaning, key: key) }
    mutating func remove(rule id: String) { rules.removeAll { $0.id == id } }

    mutating func refuse(_ key: String) { refused = Array((refused.filter { $0 != key } + [key]).suffix(100)) }
}

nonisolated struct FilingMemoryStore: @unchecked Sendable {
    let defaults: UserDefaults
    let scope: String

    static func key(_ scope: String) -> String { "clearlist.filing.\(scope)" }

    var memory: FilingMemory {
        defaults.data(forKey: Self.key(scope)).flatMap { try? JSONDecoder().decode(FilingMemory.self, from: $0) } ?? FilingMemory()
    }

    func change(_ body: (inout FilingMemory) -> Void) {
        var memory = memory
        body(&memory)
        if let data = try? JSONEncoder().encode(memory) { defaults.set(data, forKey: Self.key(scope)) }
    }

    static func removeAll(scope: String, defaults: UserDefaults) { defaults.removeObject(forKey: key(scope)) }

    /// "Forget What You've Learned": everything goes but the rules the person wrote, which aren't something learned.
    func forgetLearned() {
        let written = memory.rules.filter { $0.rule.origin == "written" }
        Self.removeAll(scope: scope, defaults: defaults)
        if !written.isEmpty { change { $0.rules = written } }
    }
}
