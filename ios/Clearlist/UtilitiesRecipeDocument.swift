//
//  UtilitiesRecipeDocument.swift
//  Clearlist
//
//  ClearList V2 Phase 6 (docs/clearlist-v2/BRIEF.md §2.7): the structured recipe, stored as one JSON value beside V1's
//  fields, which V1 goes on reading. An ingredient keeps the line as written and what `RecipeMath` read from it; a step
//  keeps its text. Fields a later version adds survive being saved here; a later major version opens read-only. Dietary
//  and allergen notes are only what the source or the person said: nothing here works them out, and there is no
//  "free from". Android: `core/features-logic` `RecipeDocument`; the shared vectors are
//  ClearlistTests/RecipeDocumentVectors.json.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network.
//

import Foundation

nonisolated struct RecipeDocument: Hashable, Sendable {
    static let currentVersion = 1
    static let maxBytes = 1_000_000
    static let maxIngredients = 500
    static let maxSteps = 300
    static let maxTitle = 300
    static let maxIngredientLine = 2000
    static let maxStepText = 10_000
    /// Servings, section, author, publisher and other one-line words.
    static let maxWords = 200
    static let maxNote = 1000
    static let maxURL = 2000
    static let maxEquipment = 10
    static let maxEquipmentName = 40
    static let maxDietary = 30
    static let maxDietaryText = 500
    static let maxID = 40

    // MARK: - Model

    nonisolated struct Ingredient: Hashable, Sendable {
        var id: String
        /// The line as the source or the person wrote it.
        var text: String
        var amount: RecipeMath.Amount?
        var unit: RecipeMath.Unit?
        var name: String
        var pack: RecipeMath.PackSize?
        var optional = false
        var section: String?
        var note: String?
        var extra = RecipeJSON.Object()

        /// For `RecipeMath`'s scaling and combining: what was read when the line was saved.
        var read: RecipeMath.Ingredient {
            RecipeMath.Ingredient(original: text, amount: amount, unit: unit, name: name, note: note, optional: optional,
                                  pack: pack)
        }

        static func reading(_ line: String, id: String, section: String? = nil) -> Ingredient {
            let r = RecipeMath.parse(line)
            return Ingredient(id: id, text: line, amount: r.amount, unit: r.unit,
                              name: RecipeDocument.prefix(r.name, maxIngredientLine), pack: r.pack, optional: r.optional,
                              section: section, note: r.note.map { RecipeDocument.prefix($0, maxNote) })
        }
    }

    nonisolated struct Step: Hashable, Sendable {
        var id: String
        var text: String
        var section: String?
        /// Stated by the source as a field, or confirmed by the person. A time found in the text is only ever offered
        /// (`RecipeReading.durations`).
        var minutes: Int?
        /// false: waiting (baking, resting). nil: nobody has said.
        var handsOn: Bool?
        /// Steps written earlier that this one waits for. nil: nobody has said, so it follows the one before it.
        var after: [String]?
        var equipment: [String] = []
        var extra = RecipeJSON.Object()
    }

    nonisolated struct Source: Hashable, Sendable {
        var url: String?
        var site: String?
        var author: String?
        var publisher: String?
        /// Typed in by a person, not read from somewhere.
        var typed = true
        var extra = RecipeJSON.Object()
    }

    nonisolated struct DietaryNote: Hashable, Sendable {
        var text: String
        /// false: the person said it.
        var fromSource: Bool
        var extra = RecipeJSON.Object()
    }

    var version = currentVersion
    var title = ""
    var servings: Int?
    /// The source's own words.
    var servingsText: String?
    var prepMinutes: Int?
    var prepText: String?
    var cookMinutes: Int?
    var cookText: String?
    var imageURL: String?
    var ingredients: [Ingredient] = []
    var steps: [Step] = []
    var source = Source()
    var dietary: [DietaryNote] = []
    /// The last number given to an ingredient or step, so an id is never used twice.
    var seq = 0
    var extra = RecipeJSON.Object()
    /// A later version's text, kept to be written back as it was.
    private(set) var original: String?

    var isReadOnly: Bool { version > RecipeDocument.currentVersion }

    mutating func nextID(_ prefix: String) -> String {
        seq += 1
        return prefix + String(seq)
    }

    /// What a step waits for: what it says, else the step written before it.
    func waits(_ index: Int) -> [String] {
        steps[index].after ?? (index == 0 ? [] : [steps[index - 1].id])
    }

    /// Every step waits only for steps written before it, so nothing can wait in a circle.
    var dependenciesValid: Bool {
        // By bytes, as Android tells ids apart.
        var seen = Set<Data>()
        for step in steps {
            if !(step.after ?? []).allSatisfy({ seen.contains(Data($0.utf8)) }) { return false }
            seen.insert(Data(step.id.utf8))
        }
        return true
    }

    static func prefix(_ text: String, _ max: Int) -> String {
        text.unicodeScalars.count <= max ? text : String(String.UnicodeScalarView(text.unicodeScalars.prefix(max)))
    }

    static func fits(_ text: String?, _ max: Int) -> Bool { (text?.unicodeScalars.count ?? 0) <= max }

    /// Everything within its bounds. A document that isn't is never saved.
    var isWithinBounds: Bool {
        let f = RecipeDocument.fits
        func minutes(_ m: Int?) -> Bool { m.map { (1...CookPlan.maxMinutes).contains($0) } ?? true }
        guard f(title, Self.maxTitle), f(servingsText, Self.maxWords), f(prepText, Self.maxWords), f(cookText, Self.maxWords),
              f(imageURL, Self.maxURL), f(source.url, Self.maxURL), f(source.site, Self.maxWords),
              f(source.author, Self.maxWords), f(source.publisher, Self.maxWords),
              servings.map({ (1...Int(RecipeMath.maxServings)).contains($0) }) ?? true,
              minutes(prepMinutes), minutes(cookMinutes), (0...1_000_000).contains(seq),
              ingredients.count <= Self.maxIngredients, steps.count <= Self.maxSteps, dietary.count <= Self.maxDietary,
              dietary.allSatisfy({ f($0.text, Self.maxDietaryText) })
        else { return false }
        var ids = Set<Data>()
        func unique(_ id: String) -> Bool { !id.isEmpty && f(id, Self.maxID) && ids.insert(Data(id.utf8)).inserted }
        for i in ingredients {
            guard unique(i.id), f(i.text, Self.maxIngredientLine), f(i.name, Self.maxIngredientLine),
                  f(i.section, Self.maxWords), f(i.note, Self.maxNote) else { return false }
        }
        for s in steps {
            guard unique(s.id), f(s.text, Self.maxStepText), f(s.section, Self.maxWords), minutes(s.minutes),
                  (s.after?.count ?? 0) <= Self.maxSteps, s.equipment.count <= Self.maxEquipment,
                  s.equipment.allSatisfy({ !$0.isEmpty && f($0, Self.maxEquipmentName) }) else { return false }
        }
        return dependenciesValid
    }

    // MARK: - Writing

    var json: RecipeJSON {
        func string(_ s: String?) -> RecipeJSON? { s.map { .string($0) } }
        func int(_ i: Int?) -> RecipeJSON? { i.map { .int($0) } }
        func merged(_ extra: RecipeJSON.Object, _ known: [(String, RecipeJSON?)]) -> RecipeJSON {
            var object = extra
            for (key, value) in known { object[key] = value }
            return .object(object)
        }
        let ingredientValues = ingredients.map { i in
            merged(i.extra, [
                ("id", .string(i.id)), ("text", .string(i.text)), ("name", .string(i.name)),
                ("amount", i.amount.map { .string($0.text) }), ("unit", i.unit.map { .string($0.rawValue) }),
                ("pack", i.pack.map { .object(.init([("amount", .string($0.amount.text)), ("unit", .string($0.unit.rawValue))])) }),
                ("optional", i.optional ? .bool(true) : nil), ("section", string(i.section)), ("note", string(i.note)),
            ])
        }
        let stepValues = steps.map { s in
            merged(s.extra, [
                ("id", .string(s.id)), ("text", .string(s.text)), ("section", string(s.section)), ("minutes", int(s.minutes)),
                ("handsOn", s.handsOn.map { .bool($0) }), ("after", s.after.map { .array($0.map { .string($0) }) }),
                ("equipment", s.equipment.isEmpty ? nil : .array(s.equipment.map { .string($0) })),
            ])
        }
        let sourceValue = merged(source.extra, [
            ("kind", .string(source.typed ? "typed" : "imported")), ("url", string(source.url)),
            ("site", string(source.site)), ("author", string(source.author)), ("publisher", string(source.publisher)),
        ])
        let dietaryValues = dietary.map {
            merged($0.extra, [("text", .string($0.text)), ("from", .string($0.fromSource ? "source" : "person"))])
        }
        return merged(extra, [
            ("version", .int(version)), ("seq", .int(seq)), ("title", .string(title)), ("servings", int(servings)),
            ("servingsText", string(servingsText)), ("prepMinutes", int(prepMinutes)), ("prepText", string(prepText)),
            ("cookMinutes", int(cookMinutes)), ("cookText", string(cookText)), ("imageURL", string(imageURL)),
            ("ingredients", .array(ingredientValues)), ("steps", .array(stepValues)), ("source", sourceValue),
            ("dietary", dietary.isEmpty ? nil : .array(dietaryValues)),
        ])
    }

    /// The value to store; the same bytes on both platforms. nil when something is out of bounds.
    func encoded() -> String? {
        if let original { return original }
        guard isWithinBounds else { return nil }
        let text = json.text
        return text.utf8.count <= Self.maxBytes ? text : nil
    }

    // MARK: - Reading

    /// nil for what isn't a recipe document. A version this build knows must be wholly within bounds, so nothing is
    /// quietly cut; a later one opens with what can be read, and is written back untouched.
    static func decode(_ text: String) -> RecipeDocument? {
        guard let root = RecipeJSON.parse(text, maxBytes: maxBytes)?.objectValue,
              let version = root["version"]?.intValue, version >= 1 else { return nil }
        var reader = Fields(object: root)
        _ = reader.take("version")
        var doc = RecipeDocument()
        doc.version = version
        doc.title = reader.string("title", maxTitle) ?? ""
        doc.servings = reader.int("servings", 1...Int(RecipeMath.maxServings))
        doc.servingsText = reader.string("servingsText", maxWords)
        doc.prepMinutes = reader.int("prepMinutes", 1...CookPlan.maxMinutes)
        doc.prepText = reader.string("prepText", maxWords)
        doc.cookMinutes = reader.int("cookMinutes", 1...CookPlan.maxMinutes)
        doc.cookText = reader.string("cookText", maxWords)
        doc.imageURL = reader.string("imageURL", maxURL)
        doc.seq = reader.int("seq", 0...1_000_000) ?? 0
        doc.ingredients = reader.objects("ingredients", maxIngredients) { f in
            guard let id = f.string("id", maxID), let text = f.string("text", maxIngredientLine) else { return nil }
            var i = Ingredient(id: id, text: text, name: f.string("name", maxIngredientLine) ?? "")
            i.amount = f.string("amount", maxWords).flatMap { f.check(amount($0)) }
            i.unit = f.string("unit", maxWords).flatMap { f.check(RecipeMath.Unit(rawValue: $0)) }
            // A pack is exactly these two: a new field in it needs a new version.
            if let value = f.take("pack") {
                if let a = value["amount"]?.stringValue.flatMap(fraction),
                   let u = value["unit"]?.stringValue.flatMap(RecipeMath.Unit.init(rawValue:)) {
                    i.pack = RecipeMath.PackSize(amount: a, unit: u)
                } else {
                    f.fail()
                }
            }
            i.optional = f.bool("optional") ?? false
            i.section = f.string("section", maxWords)
            i.note = f.string("note", maxNote)
            i.extra = f.object
            return i
        }
        doc.steps = reader.objects("steps", maxSteps) { f in
            guard let id = f.string("id", maxID), let text = f.string("text", maxStepText) else { return nil }
            var s = Step(id: id, text: text)
            s.section = f.string("section", maxWords)
            s.minutes = f.int("minutes", 1...CookPlan.maxMinutes)
            s.handsOn = f.bool("handsOn")
            s.after = f.strings("after", maxSteps, maxID)
            s.equipment = f.strings("equipment", maxEquipment, maxEquipmentName) ?? []
            s.extra = f.object
            return s
        }
        if let value = reader.take("source") {
            if let object = value.objectValue {
                var f = Fields(object: object)
                let kind = f.string("kind", maxWords)
                if let kind, kind != "typed", kind != "imported" { f.fail() }
                doc.source.typed = kind != "imported"
                doc.source.url = f.string("url", maxURL)
                doc.source.site = f.string("site", maxWords)
                doc.source.author = f.string("author", maxWords)
                doc.source.publisher = f.string("publisher", maxWords)
                doc.source.extra = f.object
                if f.failed { reader.fail() }
            } else {
                reader.fail()
            }
        }
        doc.dietary = reader.objects("dietary", maxDietary) { f in
            guard let text = f.string("text", maxDietaryText) else { return nil }
            // Who said it is never guessed.
            let from = f.string("from", maxWords)
            if from != "source", from != "person" { f.fail() }
            var note = DietaryNote(text: text, fromSource: from == "source")
            note.extra = f.object
            return note
        }
        doc.extra = reader.object
        if doc.isReadOnly {
            doc.original = text
            return doc
        }
        return reader.failed || !doc.isWithinBounds ? nil : doc
    }

    private static func fraction(_ text: String) -> RecipeMath.Fraction? {
        let parts = text.split(separator: "/", omittingEmptySubsequences: false).map { Int64($0) }
        guard (1...2).contains(parts.count), let num = parts[0], let den = parts.count == 2 ? parts[1] : 1 else { return nil }
        return RecipeMath.Fraction(num, den)
    }

    /// "3/2", or "2..3".
    static func amount(_ text: String) -> RecipeMath.Amount? {
        let ends = text.components(separatedBy: "..")
        guard (1...2).contains(ends.count), let low = fraction(ends[0]),
              let high = ends.count == 2 ? fraction(ends[1]) : low, low.compare(high) <= 0 else { return nil }
        return RecipeMath.Amount(low, high)
    }

    /// One object's fields, taken as they are read; what is left is what this version doesn't know.
    private struct Fields {
        var object: RecipeJSON.Object
        private(set) var failed = false

        init(object: RecipeJSON.Object) { self.object = object }

        mutating func fail() { failed = true }

        mutating func check<T>(_ value: T?) -> T? {
            if value == nil { fail() }
            return value
        }

        mutating func take(_ key: String) -> RecipeJSON? {
            let value = object[key]
            object[key] = nil
            return value
        }

        mutating func string(_ key: String, _ max: Int) -> String? {
            guard let value = take(key) else { return nil }
            return check(value.stringValue.flatMap { RecipeDocument.fits($0, max) ? $0 : nil })
        }

        mutating func int(_ key: String, _ range: ClosedRange<Int>) -> Int? {
            guard let value = take(key) else { return nil }
            return check(value.intValue.flatMap { range.contains($0) ? $0 : nil })
        }

        mutating func bool(_ key: String) -> Bool? {
            guard let value = take(key) else { return nil }
            return check(value.boolValue)
        }

        mutating func strings(_ key: String, _ count: Int, _ max: Int) -> [String]? {
            guard let value = take(key) else { return nil }
            guard let items = value.arrayValue, items.count <= count else { fail(); return nil }
            let strings = items.compactMap { $0.stringValue.flatMap { RecipeDocument.fits($0, max) ? $0 : nil } }
            if strings.count != items.count { fail() }
            return strings
        }

        mutating func objects<T>(_ key: String, _ count: Int, _ read: (inout Fields) -> T?) -> [T] {
            guard let value = take(key) else { return [] }
            guard let items = value.arrayValue else { fail(); return [] }
            if items.count > count { fail() }
            var result: [T] = []
            for item in items.prefix(count) {
                var fields = Fields(object: item.objectValue ?? .init())
                if let value = read(&fields) { result.append(value) } else { fail() }
                if fields.failed { fail() }
            }
            return result
        }
    }

    // MARK: - V1

    /// V1's `Recipe` fields: everything as plain text.
    nonisolated struct Plain: Hashable, Sendable {
        var title: String
        var sourceURL: String?
        var imageURL: String?
        var servings: String?
        var prepTime: String?
        var cookTime: String?
        var ingredients: [String]
        var instructions: [String]
    }

    /// Every line kept as it is. nil when something is too long or too many to hold: V1's fields are then all there is.
    static func from(_ plain: Plain) -> RecipeDocument? {
        guard plain.ingredients.count <= maxIngredients, plain.instructions.count <= maxSteps,
              plain.ingredients.allSatisfy({ fits($0, maxIngredientLine) }) else { return nil }
        var doc = RecipeDocument()
        doc.title = plain.title
        doc.source.url = plain.sourceURL
        doc.source.typed = plain.sourceURL == nil
        doc.source.site = plain.sourceURL.flatMap(RecipeReading.host)
        doc.imageURL = plain.imageURL
        doc.servingsText = plain.servings
        doc.servings = plain.servings.flatMap { RecipeReading.servings([$0]) }
        doc.prepText = plain.prepTime
        doc.prepMinutes = plain.prepTime.flatMap(RecipeReading.wholeMinutes)
        doc.cookText = plain.cookTime
        doc.cookMinutes = plain.cookTime.flatMap(RecipeReading.wholeMinutes)
        for line in plain.ingredients { doc.ingredients.append(.reading(line, id: doc.nextID("i"))) }
        for line in plain.instructions { doc.steps.append(Step(id: doc.nextID("s"), text: line)) }
        return doc.encoded() == nil ? nil : doc
    }

    /// What V1 is given to read: the same lines, in order. Sections aren't written into them.
    var plain: Plain {
        Plain(title: title, sourceURL: source.url, imageURL: imageURL,
              servings: servingsText ?? servings.map { String($0) },
              prepTime: prepText ?? prepMinutes.map(RecipeReading.timeText),
              cookTime: cookText ?? cookMinutes.map(RecipeReading.timeText),
              ingredients: ingredients.map(\.text), instructions: steps.map(\.text))
    }

    // MARK: - Editing

    /// What the manual-entry screen sets on a step.
    nonisolated struct StepDraft: Hashable, Sendable {
        var text: String
        var section: String?
        var minutes: Int?
        var handsOn: Bool?
        var after: [String]?
        var equipment: [String] = []
    }

    nonisolated enum Edit: Hashable, Sendable {
        case title(String)
        /// The number and the words replace what was there.
        case servings(Int?, text: String?)
        case times(prep: Int?, cook: Int?)
        /// The person's own notes; the source's stay.
        case dietary([String])
        /// `at` nil, or past the end: last.
        case addIngredient(line: String, section: String?, at: Int?)
        /// The line is read again; `optional` and `note` nil take what it says.
        case setIngredient(id: String, line: String, section: String?, optional: Bool?, note: String?)
        case moveIngredient(id: String, to: Int)
        case removeIngredient(id: String)
        case addStep(StepDraft, at: Int?)
        case setStep(id: String, StepDraft)
        case moveStep(id: String, to: Int)
        /// What waited for it then waits for what it waited for.
        case removeStep(id: String)
    }

    nonisolated enum EditError: String, Error, Sendable {
        case readOnly, unknownID
        /// Too long, too many or out of range.
        case outOfBounds
        /// A step would wait for one that isn't written before it.
        case badDependency
    }

    func applying(_ edit: Edit) -> Result<RecipeDocument, EditError> {
        if isReadOnly { return .failure(.readOnly) }
        var doc = self
        func ingredient(_ id: String) -> Int? { doc.ingredients.firstIndex { $0.id == id } }
        func step(_ id: String) -> Int? { doc.steps.firstIndex { $0.id == id } }
        func clamp(_ i: Int?, _ count: Int) -> Int { min(max(i ?? count, 0), count) }
        func make(_ draft: StepDraft, id: String, extra: RecipeJSON.Object) -> Step {
            Step(id: id, text: draft.text, section: draft.section, minutes: draft.minutes, handsOn: draft.handsOn,
                 after: draft.after, equipment: draft.equipment, extra: extra)
        }
        switch edit {
        case .title(let title):
            doc.title = title
        case .servings(let number, let text):
            doc.servings = number
            doc.servingsText = text
        case .times(let prep, let cook):
            // The source's words stay only beside the number they were read as.
            if prep != doc.prepMinutes { doc.prepMinutes = prep; doc.prepText = nil }
            if cook != doc.cookMinutes { doc.cookMinutes = cook; doc.cookText = nil }
        case .dietary(let notes):
            doc.dietary = doc.dietary.filter(\.fromSource) + notes.map { DietaryNote(text: $0, fromSource: false) }
        case .addIngredient(let line, let section, let at):
            let new = Ingredient.reading(line, id: doc.nextID("i"), section: section)
            doc.ingredients.insert(new, at: clamp(at, doc.ingredients.count))
        case .setIngredient(let id, let line, let section, let optional, let note):
            guard let i = ingredient(id) else { return .failure(.unknownID) }
            var new = Ingredient.reading(line, id: id, section: section)
            new.optional = optional ?? new.optional
            new.note = note ?? new.note
            new.extra = doc.ingredients[i].extra
            doc.ingredients[i] = new
        case .moveIngredient(let id, let to):
            guard let i = ingredient(id) else { return .failure(.unknownID) }
            let moved = doc.ingredients.remove(at: i)
            doc.ingredients.insert(moved, at: clamp(to, doc.ingredients.count))
        case .removeIngredient(let id):
            guard let i = ingredient(id) else { return .failure(.unknownID) }
            doc.ingredients.remove(at: i)
        case .addStep(let draft, let at):
            let new = make(draft, id: doc.nextID("s"), extra: .init())
            doc.steps.insert(new, at: clamp(at, doc.steps.count))
        case .setStep(let id, let draft):
            guard let i = step(id) else { return .failure(.unknownID) }
            doc.steps[i] = make(draft, id: id, extra: doc.steps[i].extra)
        case .moveStep(let id, let to):
            guard let i = step(id) else { return .failure(.unknownID) }
            let moved = doc.steps.remove(at: i)
            doc.steps.insert(moved, at: clamp(to, doc.steps.count))
        case .removeStep(let id):
            guard let i = step(id) else { return .failure(.unknownID) }
            let inherited = doc.waits(i)
            doc.steps.remove(at: i)
            for j in doc.steps.indices {
                guard let after = doc.steps[j].after, after.contains(id) else { continue }
                var replaced: [String] = []
                for name in after.flatMap({ $0 == id ? inherited : [$0] }) where !replaced.contains(name) {
                    replaced.append(name)
                }
                doc.steps[j].after = replaced
            }
        }
        if !doc.dependenciesValid { return .failure(.badDependency) }
        return doc.encoded() == nil ? .failure(.outOfBounds) : .success(doc)
    }
}

/// Stored as the one canonical JSON string, so a round trip through any coder keeps it byte for byte.
nonisolated extension RecipeDocument: Codable {
    init(from decoder: any Decoder) throws {
        let container = try decoder.singleValueContainer()
        guard let document = RecipeDocument.decode(try container.decode(String.self)) else {
            throw DecodingError.dataCorruptedError(in: container, debugDescription: "not a recipe document")
        }
        self = document
    }

    func encode(to encoder: any Encoder) throws {
        var container = encoder.singleValueContainer()
        guard let text = encoded() else {
            throw EncodingError.invalidValue(self, .init(codingPath: encoder.codingPath,
                                                         debugDescription: "recipe document out of bounds"))
        }
        try container.encode(text)
    }
}
