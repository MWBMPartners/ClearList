//
//  UtilitiesFilingMemory.swift
//  Clearlist
//
//  What this device remembers about where a person puts things of any kind (ClearList V2 A12, UNI-03): their own choices,
//  the rules they wrote or accepted, and the suggestions they turned down. Per account, on this device. Only
//  general words and locks leave it, while the person lets the AI see their lists (`ListAboutReader`).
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

/// What a reading of the person's lists said each of them is for (A12, "Reading the lists themselves"): the phone's own model, or
/// Haiku where the phone has none. It exists only while that setting is on, so turning it off, signing out and deleting the account
/// remove every word of it.
nonisolated struct ListsAbout: Codable, Equatable, Sendable {
    struct Entry: Codable, Equatable, Sendable {
        /// The name it was read under: a list with another name now is read once more, and these words don't count for it.
        var name: String
        var words: [String] = []
        /// One general line for the person to read, where the phone's model wrote one. Nothing is ranked by it.
        var line: String?
        var reads = 0
        /// The person removed its words (any of them, where Haiku read it): it isn't read again.
        var isRemoved = false
        /// How far the list had grown when the phone last looked (`ListToDescribe.stage`), whatever came of it.
        var stage: Int?
        /// The day the server had no such list. It may be asked about again on a later one.
        var missing: Int?
        /// The words said the list is sensitive, and have gone: that is still known, under this name.
        var held: Bool?
    }

    /// Why the last round ended early, and the day. Nothing is asked again by itself that day.
    struct Stop: Codable, Equatable, Sendable {
        var reason: String
        var day: Int
    }

    var lists: [String: Entry] = [:]
    var stopped: Stop?
    /// The phone's own model reads them, and nothing is sent. Absent: Haiku does.
    var onPhone: Bool?
    /// What the person removed, by list. It doesn't come back, whoever reads the list next.
    var refused: [String: [String]]?

    static let maxReads = 3

    /// The words that count for a list, nil when it wasn't read under this name.
    func words(for id: String, named name: String) -> [String]? {
        lists[id].flatMap { Self.isSame($0.name, name) ? $0.words : nil }
    }

    /// Whether a list is still to be read: once, again after a rename, and never once the person removed its words.
    func wants(_ id: String, named name: String, today: Int) -> Bool {
        guard let entry = lists[id] else { return true }
        if entry.isRemoved || entry.reads >= Self.maxReads { return false }
        return entry.missing.map { $0 != today } ?? !Self.isSame(entry.name, name)
    }

    /// The same for the phone's own model, which costs nothing: once it has enough on it, again each time it has clearly grown, and
    /// after a rename. What came of the last look doesn't matter, so a refusal isn't repeated.
    func wantsDescribing(_ id: String, named name: String, stage: Int) -> Bool {
        guard stage > 0, let entry = lists[id] else { return stage > 0 }
        return !entry.isRemoved && (stage > (entry.stage ?? 0) || !Self.isSame(entry.name, name))
    }

    /// `description`: what the phone's model said of the list, nil when nothing of it could be kept. Then the words it has stay.
    mutating func describe(_ id: String, named name: String, as description: ListDescription?, stage: Int) {
        var entry = lists[id].flatMap { Self.isSame($0.name, name) ? $0 : nil } ?? Entry(name: name)
        entry.stage = stage
        let words = (description?.words ?? []).filter { !isRefused($0, for: id) }
        if !words.isEmpty {
            entry.words = words
            entry.line = description?.line.flatMap { isRefused($0, for: id) ? nil : $0 }
        }
        lists[id] = entry
    }

    func isHeld(_ id: String, named name: String) -> Bool {
        lists[id].map { $0.held == true && Self.isSame($0.name, name) } ?? false
    }

    /// The list is private now: what was written of it goes, and it is looked at again if it is opened. `held`: it is private as
    /// sensitive, which only those words may have said, so that stays known.
    mutating func forget(_ id: String, named name: String, held: Bool) {
        guard var entry = lists[id] else { return }
        guard entry.isRemoved || held else {
            lists[id] = nil
            return
        }
        (entry.name, entry.words, entry.line, entry.held) = (name, [], nil, held ? true : nil)
        lists[id] = entry
    }

    private func isRefused(_ text: String, for id: String) -> Bool {
        let forms = ListDescription.forms(text)
        return refused?[id]?.contains { ListDescription.forms($0).isSubset(of: forms) } ?? false
    }

    /// `words`: what the reading said; nil when it said nothing of the list. `missing`: the server had no such list.
    mutating func record(_ id: String, named name: String, words: [String]?, missing: Bool, today: Int) {
        lists[id] = Entry(name: name, words: Array((words ?? []).filter { !isRefused($0, for: id) }.prefix(ListPurpose.maxBelongs)),
                          reads: (lists[id]?.reads ?? 0) + 1, missing: missing ? today : nil)
    }

    mutating func remove(_ word: String, from id: String) {
        guard var entry = lists[id], entry.words.contains(word) else { return }
        refused = (refused ?? [:]).merging([id: [word]]) { $0 + $1 }
        entry.words.removeAll { $0 == word }
        if entry.words.isEmpty || entry.line.map({ isRefused($0, for: id) }) == true { entry.line = nil }
        if onPhone != true { entry.isRemoved = true }
        lists[id] = entry
    }

    mutating func removeAll(from id: String) {
        lists[id]?.words.forEach { remove($0, from: id) }
        lists[id]?.isRemoved = true
    }

    /// Every word goes. The lists stay marked, so they aren't read again.
    mutating func clear() { lists.keys.forEach { removeAll(from: $0) } }

    /// Capitals, accents and signs alone don't make another name.
    private static func isSame(_ a: String, _ b: String) -> Bool {
        let words = ListPurpose.words(a)
        return a == b || !words.isEmpty && words == ListPurpose.words(b)
    }
}

nonisolated struct FilingMemory: Codable, Equatable, Sendable {
    var meaning = DestinationLearningState()
    /// A learned key's words as they were read, for showing it and for making a rule of it.
    var labels: [String: String] = [:]
    /// Items the person chose the list for (lower-case ids), oldest first.
    var chosen: [String] = []
    /// By item id, what the reading said that item would be kept under (`PurposeItem.belongs`): its words count for the list
    /// the item is on. Only for ids in `chosen`. Absent in older data.
    var belongs: [String: [String]]?
    var rules: [StoredFilingRule] = []
    /// Keys of suggested lists the person said no to.
    var refused: [String] = []
    /// What the lists were read to be for. Nil: the person hasn't turned that on. Absent in older data.
    var about: ListsAbout?
    /// The setting was turned off and the server hasn't heard yet that the agreement is withdrawn.
    var withdrawsAbout: Bool?
    /// The person turned off the phone's own reading, which is otherwise on wherever the phone can do it.
    var offOnPhone: Bool?
    /// `ListsAbout.refused` while the setting is off, so what the person removed doesn't come back with it.
    var refusedAbout: [String: [String]]?
    /// The switch that lets the AI see the lists, and the locks (`ListAboutReader`). Absent: never touched.
    var ai: AIListState?
    /// What this device filed without being asked, oldest first. This and the rest below are absent in older data.
    var itself: [SelfFiled]?
    /// What the person put somewhere from the inbox themselves, oldest first (`FilingPatterns`).
    var placed: [PlacedThing]?
    /// What was placed before this says nothing: they asked for it to be forgotten, or it is too long ago to keep. A server time.
    var placedSince: String?
    var agreed: [AgreedPattern]?
    var declined: [RefusedPattern]?

    static let maxChosen = 500
    static let maxRules = 100
    static let maxBelongsLength = 40

    /// The person saved `item`, which means `meaning`, to `choice`.
    mutating func record(_ capture: CaptureMeaning, account: String, item: UUID, choice: Destination, today: Int,
                         belongs under: [String] = []) {
        meaning = MeaningLearning.record(MeaningLearningState(account: account, state: meaning), account: account,
                                         capture, choice: choice, today: today).state
        for key in MeaningLearning.keys(capture) {
            labels[key] = key.hasPrefix("what:") ? capture.type
                : capture.concepts.first { "concept:" + ListPurpose.words($0).joined(separator: " ") == key }
        }
        let known = Set(meaning.entries.map(\.key))
        labels = labels.filter { known.contains($0.key) }
        hold(item, belongs: under)
    }

    /// The person placed `item` themselves. Also on its own for "Kept for later", which counts once the item is moved to a list.
    mutating func hold(_ item: UUID, belongs under: [String]) {
        let id = item.uuidString.lowercased()
        chosen = Array((chosen.filter { $0 != id } + [id]).suffix(Self.maxChosen))
        var all = belongs ?? [:]
        all[id] = under.isEmpty ? nil : under.prefix(ListPurpose.maxBelongs).map { String($0.prefix(Self.maxBelongsLength)) }
        let held = Set(chosen)
        belongs = all.filter { held.contains($0.key) }
    }

    /// The person no longer wants these items to count (Settings).
    mutating func forgetWords(of items: Set<String>) {
        chosen.removeAll { items.contains($0) }
        belongs = belongs?.filter { !items.contains($0.key) }
    }

    /// The person moved a saved item from one list to another themselves: it counts as one save there, and no longer as one
    /// where it was. What it is kept under stays with the item.
    mutating func moved(_ capture: CaptureMeaning, account: String, item: UUID, from: Destination, to choice: Destination, today: Int) {
        let under = belongs?[item.uuidString.lowercased()] ?? []
        meaning = MeaningLearning.undo(MeaningLearningState(account: account, state: meaning), account: account, capture, choice: from).state
        record(capture, account: account, item: item, choice: choice, today: today, belongs: under)
    }

    /// The person took that move back: what it taught goes. A save it replaced is not counted again, so undoing can only
    /// leave less to choose by, never more.
    mutating func unmoved(_ capture: CaptureMeaning, account: String, to choice: Destination) {
        meaning = MeaningLearning.undo(MeaningLearningState(account: account, state: meaning), account: account, capture, choice: choice).state
    }

    /// The person took that save back.
    mutating func forget(_ capture: CaptureMeaning, account: String, item: UUID, choice: Destination) {
        meaning = MeaningLearning.undo(MeaningLearningState(account: account, state: meaning), account: account,
                                       capture, choice: choice).state
        forgetWords(of: [item.uuidString.lowercased()])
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

    /// Nothing learned is left, only the rules in `keeping`. The setting for reading the lists stays as the person has it.
    func emptied(keeping rules: [StoredFilingRule] = []) -> FilingMemory {
        var new = FilingMemory(rules: rules, about: about, withdrawsAbout: withdrawsAbout, offOnPhone: offOnPhone, refusedAbout: refusedAbout, ai: ai,
                               placedSince: Date().ISO8601Format())
        new.about?.clear()
        return new
    }

    /// The lists are read from now on, by the phone or by Haiku. Words that are already there stay, and count as read: `stage` is how
    /// far each list has grown.
    mutating func startAbout(onPhone: Bool, stage: (String) -> Int = { _ in 0 }) {
        var next = about ?? ListsAbout(refused: refusedAbout)
        next.lists = next.lists.filter { $1.isRemoved || !$1.words.isEmpty }
        for id in next.lists.keys {
            next.lists[id]?.reads = 1
            next.lists[id]?.missing = nil
            next.lists[id]?.stage = onPhone ? stage(id) : nil
        }
        next.stopped = nil
        next.onPhone = onPhone ? true : nil
        (about, refusedAbout, offOnPhone) = (next, nil, nil)
    }

    /// Nobody reads them, and every word goes.
    mutating func endAbout() {
        refusedAbout = about?.refused ?? refusedAbout
        about = nil
    }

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
        change { $0 = $0.emptied(keeping: $0.rules.filter { $0.rule.origin == "written" }) }
    }
}
