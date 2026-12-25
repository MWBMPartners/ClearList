//
//  UtilitiesInboxSelfFiling.swift
//  Clearlist
//
//  What ClearList V2 files without being asked about (the owner, 25 December 2026): receipts and recipes, which have one place
//  each, and things like those the person has always put in one list, once they said yes to that (`FilingPatterns`). One the server
//  says a person should look at first still waits, as does a type set to "Always ask". Android: `InboxSelfFiling.kt`.
//

import Foundation

nonisolated enum InboxSelfFiling {
    /// Set to "Always ask" (or to be suggested), a type waits; any other level lets it be saved.
    static let types = ["receipt.create": "receipt", "recipe.create": "recipe"]
    /// What goes to a list, and so what the person's filing is learned from.
    static let placed: Set = ["item.save", "list.add_link", "list.add_items", "trip.add_plans"]

    /// It may be one they have already, a figure on it couldn't be checked, or a rule or the server's operator holds it.
    private static let holds: Set = ["possible_duplicate", "possible_amendment", "validation_failed", "conflict", "user_edited",
                                     "rule_conflict", "rule_dismiss", "sensitive", "external_action", "shared_target", "domain_paused"]

    static func asks(_ level: String?) -> Bool { level == "ask" || level == "suggest" }

    private static func isClear(_ action: InboxActionRow) -> Bool {
        let said = action.match?["policy_reasons"]?.array?.compactMap(\.string) ?? []
        return action.state == "proposed" && holds.isDisjoint(with: said) && action.question?.object == nil
            && action.match?["field_flags"]?.array?.isEmpty != false
            && action.match?["possible_amendment"] != .bool(true) && action.match?["suggestion_only"] != .bool(true)
    }

    /// Whether a receipt or a recipe is saved now.
    static func files(_ action: InboxActionRow, levels: [String: String]) -> Bool {
        types[action.kind].map { !asks(levels[$0]) } == true && isClear(action)
    }

    /// Whether an agreed pattern may place it. Beside something else to decide, such as details for a thing they have, the person
    /// chooses between the two; one that came back is theirs to say as well.
    static func mayPlace(_ action: InboxActionRow, beside others: [InboxActionRow]) -> Bool {
        placed.contains(action.kind) && isClear(action) && action.handedBack == nil
            && others.allSatisfy { $0.kind == action.kind || $0.state != "proposed" }
    }

    /// What the thing is, from its reading or its page. `row`: the capture it came with.
    static func thing(_ action: InboxActionRow, _ row: InboxImportRow?, kinds: ThingKinds) -> FiledThing {
        let payload = action.applyPayload, title = payload["title"]?.string, subject = row?.subject(of: action)
        func read(_ title: String?, _ facts: ItemFacts) -> FiledThing {
            kinds.thing(title: title, type: facts.type, concepts: facts.concepts, belongs: subject?["belongs"]?.array?.compactMap(\.string) ?? [],
                        fields: facts.fields.compactMap { field in
                            if case .text(let text) = field.value { (field.label, text) } else { nil }
                        }, provider: InboxDetails(row?.details)?.provider.map(InboxDestinationText.providerName))
        }
        switch action.kind {
        case "list.add_link":
            let page = kinds.thing(title: title, url: payload["url"]?.string)
            guard let facts = subject?["facts"] else { return page }
            return read(title, InboxFacts.read(facts)).joined(by: page)
        case "list.add_items": return kinds.thing(names: payload["items"]?.array?.compactMap { $0["name"]?.string } ?? [])
        case "trip.add_plans":
            let plan = action.plansPayload["plans"]?.array?.first
            var facts = ItemFacts()
            facts.type = InboxDetails(row?.details)?.subtype
            return read(plan?["title"]?.string, facts)
        default: return read(title, InboxFacts.read(payload["facts"]))
        }
    }
}

/// "T-Shirt from Abercrombie: the last 5 went to Summer": what the inbox asks once.
nonisolated struct FilingOffer: Equatable, Sendable {
    var found: FilingPatterns.Found
    /// The pattern in words, and the list's name.
    var about: String
    var list: String
    /// Other people see that list.
    var shared: Bool
}

/// Something ClearList filed without being asked.
nonisolated struct SelfFiled: Codable, Equatable, Sendable {
    /// The inbox action.
    var id: UUID
    /// The pattern it went by and the place, until the person puts it elsewhere. Nil for a receipt or a recipe.
    var rule: String?
    var place: String?
    /// That pattern in words.
    var about: String?
}

extension Destination {
    /// "list:<id>", as `PlacedThing` keeps it.
    nonisolated var place: String? { kind.flatMap { kind in id.map { "\(kind):\($0)" } } }

    nonisolated init?(place: String) {
        let parts = place.split(separator: ":", maxSplits: 1).map(String.init)
        guard parts.count == 2 else { return nil }
        self.init(calendar: false, kind: parts[0], id: parts[1])
    }
}

nonisolated extension FilingMemory {
    /// Where something from the inbox is now, nil when its save was taken back, and when that was last said.
    struct Standing {
        var id: UUID
        var place: String?
        var at: String
    }

    /// So many more like it before something turned down is offered again.
    static let askAgain = 5

    /// What the person placed, moved or took back since the last look. What ClearList filed teaches nothing until they put it
    /// elsewhere, and then the pattern it went by is forgotten. `standings`: oldest first.
    mutating func look(at standings: [Standing], thing: (UUID) -> FiledThing) {
        var placed = placed ?? [], filed = itself ?? [], known = Set(placed.map(\.id))
        /// The person's own word on where things like it go.
        func add(_ new: PlacedThing) {
            if let rule = FilingPatterns.place(for: new.thing, agreed: agreed ?? [], placed: placed), rule.place != new.place {
                agreed?.removeAll { $0.id == rule.id }
            }
            placed.append(new)
        }
        for one in standings {
            let id = one.id.uuidString.lowercased()
            if known.contains(id), let index = placed.firstIndex(where: { $0.id == id }) {
                guard placed[index].place != one.place ?? "" else { continue }
                var old = placed.remove(at: index)
                if let place = one.place { old.place = place; add(old) } else { known.remove(id) }
            } else if let index = filed.firstIndex(where: { $0.id == one.id }) {
                guard let rule = filed[index].rule, filed[index].place != one.place else { continue }
                agreed?.removeAll { $0.id == rule }
                (filed[index].rule, filed[index].place) = (nil, nil)
                add(PlacedThing(id: id, thing: thing(one.id), place: one.place ?? ""))
                known.insert(id)
            } else if let place = one.place, placedSince.map({ one.at > $0 }) ?? true {
                add(PlacedThing(id: id, thing: thing(one.id), place: place))
                known.insert(id)
            }
        }
        if placed.count > FilingPatterns.most {
            // Older ones aren't taken for new the next time.
            let gone = Set(placed.prefix(placed.count - FilingPatterns.most).map(\.id))
            placedSince = standings.filter { gone.contains($0.id.uuidString.lowercased()) }.map(\.at).max().map { max($0, placedSince ?? "") } ?? placedSince
            placed.removeFirst(placed.count - FilingPatterns.most)
        }
        if self.placed != nil || !placed.isEmpty { self.placed = placed }
        if itself != nil { itself = filed }
    }

    /// What to offer filing by itself, from the newest things they placed. Nil while nothing is sure, and for a while after "Not
    /// Now". `asks`: whether they want to be asked about that thing.
    func offer(asks: (String) -> Bool = { _ in false }) -> FilingPatterns.Found? {
        let placed = placed ?? [], agreed = agreed ?? []
        for one in placed.suffix(8).reversed() where !asks(one.id) && FilingPatterns.place(for: one.thing, agreed: agreed, placed: placed) == nil {
            guard let found = FilingPatterns.found(for: one.thing, in: placed) else { continue }
            let isDeclined = declined?.contains { $0.place == found.place && $0.pattern.fits(one.thing) && found.run < $0.run + Self.askAgain }
            if isDeclined != true { return found }
        }
        return nil
    }

    mutating func agree(_ found: FilingPatterns.Found, shared: Bool) {
        agreed = Array(((agreed ?? []).filter { $0.pattern != found.pattern }
            + [AgreedPattern(id: UUID().uuidString.lowercased(), pattern: found.pattern, place: found.place, shared: shared)]).suffix(Self.maxRules))
    }

    mutating func decline(_ found: FilingPatterns.Found) {
        declined = Array(((declined ?? []).filter { $0.pattern != found.pattern || $0.place != found.place }
            + [RefusedPattern(pattern: found.pattern, place: found.place, run: found.run)]).suffix(Self.maxRules))
    }

    mutating func filedItself(_ action: UUID, by rule: AgreedPattern? = nil, about: String? = nil) {
        itself = Array(((itself ?? []).filter { $0.id != action } + [SelfFiled(id: action, rule: rule?.id, place: rule?.place, about: about)])
            .suffix(Self.maxRules))
    }

    func isSelfFiled(_ action: UUID) -> Bool { itself?.contains { $0.id == action } == true }
}
