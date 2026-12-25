//
//  UtilitiesRecipeScreens.swift
//  Clearlist
//
//  The logic behind ClearList V2's recipe and meal plan screens (BRIEF §2.7): what a recipe page shows for some
//  servings, reading pasted text into a draft, the editor's fields, the week, what a list item holds for an
//  ingredient, and moving a plan's link ids. Android needs the same rules when it gets these screens; the pasted text's
//  cases are ClearlistTests/RecipeTextVectors.json.
//
//  Only Foundation: no SwiftUI, no SwiftData, no network.
//

import Foundation

// MARK: - Amounts

nonisolated enum RecipeLineText {
    /// A unit's word, as a list item holds it.
    static func word(_ unit: RecipeMath.Unit) -> String {
        switch unit {
        case .l: "L"
        case .floz: "fl oz"
        default: unit.rawValue
        }
    }

    /// "1½ tbsp", "2–3", "2 × 400 g". Nil without an amount. A leading "about" where it was rounded.
    static func amount(_ amount: RecipeMath.Amount?, unit: RecipeMath.Unit?, pack: RecipeMath.PackSize? = nil) -> String? {
        guard let amount else { return nil }
        let shown = RecipeMath.show(amount, unit: unit)
        var text = shown.rounded ? "about \(shown.text)" : shown.text
        if let pack {
            text += " × \(RecipeMath.show(.init(pack.amount), unit: pack.unit).text) \(word(pack.unit))"
        }
        if let unit { text += " \(word(unit))" }
        return text
    }

    nonisolated struct Line: Equatable, Sendable {
        var text: String
        /// The source's own line, when what is shown isn't it.
        var asWritten: String?
    }

    /// The line for `wanted` servings of a recipe written for `servings`. As written when nothing changes, or when the
    /// amount or the servings are unknown: an unclear amount is never turned into a number.
    static func line(_ ingredient: RecipeDocument.Ingredient, servings: Int?, wanted: Int?) -> Line {
        guard let servings, let wanted, servings != wanted, ingredient.amount != nil,
              let scaled = RecipeMath.scale(ingredient.read, from: Int64(servings), to: Int64(wanted)),
              let amount = amount(scaled.amount, unit: scaled.unit, pack: scaled.pack) else {
            return Line(text: ingredient.text)
        }
        var text = "\(amount) \(ingredient.name)"
        if let note = ingredient.note { text += ", \(note)" }
        if ingredient.optional { text += " (optional)" }
        return Line(text: text, asWritten: ingredient.text)
    }
}

extension RecipeLineText {
    /// "25 min", "1 h 30".
    static func time(_ minutes: Int) -> String {
        let (h, m) = (minutes / 60, minutes % 60)
        return h == 0 ? "\(m) min" : m == 0 ? "\(h) h" : "\(h) h \(m)"
    }

    /// What a recipe takes from start to finish, as far as it says.
    static func time(_ document: RecipeDocument) -> String? {
        let known = [document.prepMinutes, document.cookMinutes].compactMap { $0 }
        return known.isEmpty ? document.cookText ?? document.prepText : time(known.reduce(0, +))
    }

    /// An ingredient in two columns. The source's own words are only parted where its amount ends, never rewritten: an
    /// amount written another way stays in the words.
    static func columns(_ ingredient: RecipeDocument.Ingredient, servings: Int?, wanted: Int?) -> (amount: String?, words: String) {
        if line(ingredient, servings: servings, wanted: wanted).asWritten != nil, let servings, let wanted,
           let scaled = RecipeMath.scale(ingredient.read, from: Int64(servings), to: Int64(wanted)) {
            return (amount(scaled.amount, unit: scaled.unit, pack: scaled.pack),
                    ingredient.name + (ingredient.note.map { ", \($0)" } ?? "") + (ingredient.optional ? " (optional)" : ""))
        }
        let text = ingredient.text
        guard let amount = amount(ingredient.amount, unit: ingredient.unit, pack: ingredient.pack) else { return (nil, text) }
        var rest = Substring(text)
        for character in amount where character != " " {
            rest = rest.drop { $0 == " " }
            guard rest.first?.lowercased() == character.lowercased() else { return (nil, text) }
            rest = rest.dropFirst()
        }
        // "2 l" is not the start of "2 lemons".
        guard rest.first == " " else { return (nil, text) }
        return (String(text[..<rest.startIndex]), rest.trimmingCharacters(in: .whitespaces))
    }
}

/// A recipe's colour, always the same for its name. Android: the same sum and the same list.
nonisolated enum RecipeHue {
    static let all = ["#FF2D55", "#34C759", "#FF9500", "#007AFF", "#AF52DE", "#30B0C7", "#FF3B30", "#5856D6"]

    static func hex(_ name: String) -> String {
        let sum = name.lowercased().utf8.reduce(UInt32(2_166_136_261)) { ($0 ^ UInt32($1)) &* 16_777_619 }
        return all[Int(sum % UInt32(all.count))]
    }
}

// MARK: - A list item's quantity

/// What a list item holds for an ingredient. An item's quantity is one number and a unit, so a range is bought at its
/// upper end.
nonisolated enum MealQuantity {
    static func item(_ amount: RecipeMath.Amount?, unit: RecipeMath.Unit?, pack: RecipeMath.PackSize?) -> (quantity: Double, unit: String) {
        guard let amount else { return (1, "each") }
        let value = (Double(amount.high.num) / Double(amount.high.den) * 100).rounded(.up) / 100
        var word = unit.map(RecipeLineText.word) ?? "each"
        if let pack {
            word = "× \(RecipeMath.show(.init(pack.amount), unit: pack.unit).text) \(RecipeLineText.word(pack.unit))"
                + (unit.map { " \(RecipeLineText.word($0))" } ?? "")
        }
        return (value, word)
    }

    /// An item as `MealShopping.propose` sees it. One the plan added and nobody has touched says what the plan gave it.
    /// Anything else is the person's: its amount is read from its quantity, where "1 each" says nothing.
    static func shopping(id: String, name: String, quantity: Double, unit word: String, done: Bool,
                         record: MealShoppingRecord?) -> MealShopping.Item {
        if let record {
            let given = item(record.amount, unit: record.unit, pack: record.pack)
            if given.quantity == quantity, given.unit == word {
                return MealShopping.Item(id: id, name: name, amount: record.amount, unit: record.unit, pack: record.pack, done: done)
            }
        }
        let unit = RecipeMath.Unit.allCases.first { RecipeLineText.word($0).caseInsensitiveCompare(word) == .orderedSame }
        var amount: RecipeMath.Amount?
        if !(quantity == 1 && word == "each"), quantity > 0, quantity < 1_000_000,
           let fraction = RecipeMath.Fraction(Int64((quantity * 100).rounded()), 100) {
            amount = RecipeMath.Amount(fraction)
        }
        return MealShopping.Item(id: id, name: name, amount: amount, unit: unit, userEdited: true, done: done)
    }
}

// MARK: - Pasted text

/// A recipe read from text a person pasted, or that the device read from a photo or a file. It only fills the editor:
/// nothing is saved until they check it and tap Save. Nothing is sent anywhere.
nonisolated struct RecipeTextDraft: Codable, Equatable, Sendable {
    var title = ""
    var servings: Int?
    var ingredients: [String] = []
    var steps: [String] = []

    private static let ingredientHeadings = ["ingredients", "you will need", "you'll need"]
    private static let stepHeadings = ["method", "instructions", "directions", "steps", "preparation"]
    private static let bullets = ["- ", "* ", "• ", "· "]

    static func read(_ text: String) -> RecipeTextDraft {
        enum Section { case unknown, ingredients, steps }
        var draft = RecipeTextDraft()
        var section = Section.unknown
        for raw in text.split(whereSeparator: \.isNewline) {
            var line = raw.trimmingCharacters(in: .whitespaces)
            if line.isEmpty { continue }
            let heading = line.lowercased().trimmingCharacters(in: CharacterSet(charactersIn: ":# "))
            if ingredientHeadings.contains(heading) { section = .ingredients; continue }
            if stepHeadings.contains(heading) { section = .steps; continue }
            // A servings line is never an ingredient or a step, even when its number isn't one ("Serves 4-6").
            if isServings(line) { draft.servings = RecipeReading.servings([String(line.drop { !$0.isNumber })]); continue }
            for bullet in bullets where line.hasPrefix(bullet) { line.removeFirst(bullet.count) }
            if draft.title.isEmpty, section == .unknown {
                draft.title = RecipeDocument.prefix(line.trimmingCharacters(in: CharacterSet(charactersIn: "# ")), RecipeDocument.maxTitle)
                continue
            }
            let numbered = unnumbered(line)
            switch section {
            case .ingredients: draft.ingredients.append(line)
            case .steps: draft.steps.append(numbered ?? line)
            case .unknown:
                // Without headings: a short line starting with an amount is an ingredient, the rest are steps.
                if numbered == nil, line.count <= 80, RecipeMath.parse(line).amount != nil { draft.ingredients.append(line) }
                else { draft.steps.append(numbered ?? line) }
            }
        }
        draft.ingredients = draft.ingredients.prefix(RecipeDocument.maxIngredients).map { RecipeDocument.prefix($0, RecipeDocument.maxIngredientLine) }
        draft.steps = draft.steps.prefix(RecipeDocument.maxSteps).map { RecipeDocument.prefix($0, RecipeDocument.maxStepText) }
        return draft
    }

    /// "Serves 4", "Servings: 4".
    private static func isServings(_ line: String) -> Bool {
        let lower = line.lowercased()
        return line.count <= 30 && ["serves", "servings", "makes"].contains(where: lower.hasPrefix) && line.contains(where: \.isNumber)
    }

    /// "2. Stir" → "Stir". Nil when the line isn't numbered.
    private static func unnumbered(_ line: String) -> String? {
        let digits = line.prefix { $0.isNumber }
        guard !digits.isEmpty, digits.count <= 3 else { return nil }
        let rest = line.dropFirst(digits.count)
        guard rest.hasPrefix(". ") || rest.hasPrefix(") ") else { return nil }
        return String(rest.dropFirst(2))
    }
}

// MARK: - The editor's fields

nonisolated struct RecipeForm: Equatable, Sendable {
    struct Line: Equatable, Identifiable, Sendable {
        var id = UUID()
        /// The document's id for a line that was there already.
        var documentID: String?
        var text = ""
    }

    struct Step: Equatable, Identifiable, Sendable {
        var id = UUID()
        var documentID: String?
        var text = ""
        var minutes = ""
        var handsOn: Bool?
        /// Comma separated.
        var equipment = ""
        /// The rows above that this one starts after (`StepOrder`). nil: it follows the one above.
        var after: [UUID]?
    }

    var title = ""
    var servings = ""
    var prepMinutes = ""
    var cookMinutes = ""
    var ingredients: [Line] = []
    var steps: [Step] = []
    /// The person's own dietary and allergen notes, one a line. The source's stay as they are.
    var dietary = ""
    /// Comma separated. Kept on the person's own recipe, never shared.
    var tags = ""
    var notes = ""

    init() {}

    init(_ document: RecipeDocument, tags: [String] = [], notes: String = "") {
        title = document.title
        servings = document.servings.map(String.init) ?? ""
        prepMinutes = document.prepMinutes.map(String.init) ?? ""
        cookMinutes = document.cookMinutes.map(String.init) ?? ""
        ingredients = document.ingredients.map { Line(documentID: $0.id, text: $0.text) }
        steps = document.steps.map {
            Step(documentID: $0.id, text: $0.text, minutes: $0.minutes.map(String.init) ?? "", handsOn: $0.handsOn,
                 equipment: $0.equipment.joined(separator: ", "))
        }
        let rows = Dictionary(steps.compactMap { step in step.documentID.map { ($0, step.id) } }, uniquingKeysWith: { a, _ in a })
        for (i, step) in document.steps.enumerated() {
            steps[i].after = step.after.map { $0.compactMap { rows[$0] } }
        }
        dietary = document.dietary.filter { !$0.fromSource }.map(\.text).joined(separator: "\n")
        self.tags = tags.joined(separator: ", ")
        self.notes = notes
    }

    init(_ draft: RecipeTextDraft) {
        title = draft.title
        servings = draft.servings.map(String.init) ?? ""
        ingredients = draft.ingredients.map { Line(text: $0) }
        steps = draft.steps.map { Step(text: $0) }
    }

    /// The steps as `StepOrder` sees them.
    var stepRows: [StepOrder.Row<UUID>] { steps.map { StepOrder.Row(id: $0.id, after: $0.after) } }

    /// Puts the steps in the order of `rows`, with what each starts after. A row not there is removed.
    mutating func setSteps(_ rows: [StepOrder.Row<UUID>]) {
        let held = Dictionary(steps.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        steps = rows.compactMap { row in
            guard var step = held[row.id] else { return nil }
            step.after = row.after
            return step
        }
    }

    static func words(_ text: String) -> [String] {
        var seen = Set<String>()
        return text.split(separator: ",").map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && seen.insert($0.lowercased()).inserted }
    }

    private static func trimmed(_ text: String) -> String { text.trimmingCharacters(in: .whitespacesAndNewlines) }

    private static func number(_ text: String) -> Int? {
        let text = trimmed(text)
        return text.isEmpty ? nil : Int(text) ?? -1
    }

    /// Why it can't be saved, or nil.
    var problem: String? {
        if Self.trimmed(title).isEmpty { return "Add a title." }
        if let n = Self.number(servings), !(1...Int(RecipeMath.maxServings)).contains(n) { return "Servings is a whole number from 1 to 1,000." }
        let times = [prepMinutes, cookMinutes] + steps.map(\.minutes)
        if times.compactMap(Self.number).contains(where: { !(1...CookPlan.maxMinutes).contains($0) }) {
            return "Times are whole minutes, from 1 to \(CookPlan.maxMinutes)."
        }
        return nil
    }

    /// `base` with these fields. A line whose words are unchanged keeps everything that was read or added to it. Nil
    /// when something is wrong or too long.
    func document(over base: RecipeDocument) -> RecipeDocument? {
        guard problem == nil, !base.isReadOnly else { return nil }
        var doc = base
        doc.title = Self.trimmed(title)
        let count = Self.number(servings)
        if count != base.servings { doc.servings = count; doc.servingsText = nil }
        guard case .success(let timed) = doc.applying(.times(prep: Self.number(prepMinutes), cook: Self.number(cookMinutes))) else { return nil }
        doc = timed
        var old = Dictionary(base.ingredients.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        doc.ingredients = []
        for line in ingredients where !Self.trimmed(line.text).isEmpty {
            let text = Self.trimmed(line.text)
            if let id = line.documentID, let was = old.removeValue(forKey: id) {
                if was.text == text { doc.ingredients.append(was); continue }
                var new = RecipeDocument.Ingredient.reading(text, id: id, section: was.section)
                new.extra = was.extra
                doc.ingredients.append(new)
            } else {
                doc.ingredients.append(.reading(text, id: doc.nextID("i")))
            }
        }
        var oldSteps = Dictionary(base.steps.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        doc.steps = []
        // A step left empty is dropped as a removed one is.
        var filled = self
        while let empty = filled.steps.firstIndex(where: { Self.trimmed($0.text).isEmpty }) {
            filled.setSteps(StepOrder.removing(filled.stepRows, empty))
        }
        var ids: [UUID: String] = [:]
        for step in filled.steps {
            var new: RecipeDocument.Step
            if let id = step.documentID, let was = oldSteps.removeValue(forKey: id) {
                new = was
            } else {
                new = RecipeDocument.Step(id: doc.nextID("s"), text: "")
            }
            new.text = Self.trimmed(step.text)
            new.minutes = Self.number(step.minutes)
            new.handsOn = step.handsOn
            new.equipment = Self.words(step.equipment)
            ids[step.id] = new.id
            new.after = step.after.map { $0.compactMap { ids[$0] } }
            doc.steps.append(new)
        }
        // A step can only wait for one written before it. The editor keeps that so; nothing else is let through.
        var earlier = Set<String>()
        for i in doc.steps.indices {
            doc.steps[i].after = doc.steps[i].after.map { $0.filter(earlier.contains) }
            earlier.insert(doc.steps[i].id)
        }
        let mine = dietary.split(whereSeparator: \.isNewline).map { Self.trimmed(String($0)) }.filter { !$0.isEmpty }
        let kept = base.dietary.filter { !$0.fromSource }
        if mine != kept.map(\.text) {
            doc.dietary = base.dietary.filter(\.fromSource) + mine.map { .init(text: $0, fromSource: false) }
        }
        return doc.encoded() == nil ? nil : doc
    }
}

// MARK: - Search

nonisolated enum RecipeSearch {
    /// Every word typed is somewhere in the title, an ingredient or a tag (a cuisine and a category are tags).
    static func matches(_ query: String, title: String, ingredients: [String], tags: [String]) -> Bool {
        let haystack = ([title] + ingredients + tags).joined(separator: "\n")
        return query.split(whereSeparator: \.isWhitespace).allSatisfy {
            haystack.range(of: $0, options: [.caseInsensitive, .diacriticInsensitive]) != nil
        }
    }
}

// MARK: - The week

nonisolated enum MealWeek {
    /// "2026-12-26" in the person's calendar days, always the Gregorian calendar.
    static func day(_ date: Date, timeZone: TimeZone = .current) -> String {
        let parts = gregorian(timeZone).dateComponents([.year, .month, .day], from: date)
        return String(format: "%04d-%02d-%02d", parts.year ?? 1970, parts.month ?? 1, parts.day ?? 1)
    }

    /// Noon of that day, so adding days never lands on the wrong one.
    static func date(_ day: String, timeZone: TimeZone = .current) -> Date? {
        let parts = day.split(separator: "-").compactMap { Int($0) }
        guard parts.count == 3 else { return nil }
        return gregorian(timeZone).date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2], hour: 12))
    }

    /// The seven days of the week holding `date`, starting on `firstWeekday` (1 is Sunday).
    static func days(containing date: Date, firstWeekday: Int = Calendar.current.firstWeekday,
                     timeZone: TimeZone = .current) -> [String] {
        let calendar = gregorian(timeZone)
        let noon = calendar.date(bySettingHour: 12, minute: 0, second: 0, of: date) ?? date
        let back = (calendar.component(.weekday, from: noon) - firstWeekday + 7) % 7
        return (0..<7).compactMap { calendar.date(byAdding: .day, value: $0 - back, to: noon) }.map { self.day($0, timeZone: timeZone) }
    }

    private static func gregorian(_ timeZone: TimeZone) -> Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        return calendar
    }
}

// MARK: - Link ids

/// A plan's link ids change when a personal plan is shared: its meals and shopping items must follow (§16.1).
nonisolated enum MealLinks {
    /// The meal's text with its link moved, or nil when nothing in it changes.
    static func moved(meal text: String?, _ ids: [UUID: UUID]) -> String? {
        guard var meal = text.flatMap(PlannedMeal.decode), let new = new(meal.link, ids) else { return nil }
        meal.link = new
        return meal.encoded()
    }

    static func moved(shopping text: String?, _ ids: [UUID: UUID]) -> String? {
        guard var record = text.flatMap(MealShoppingRecord.decode), let new = new(record.link, ids) else { return nil }
        record.link = new
        return record.encoded()
    }

    private static func new(_ link: String?, _ ids: [UUID: UUID]) -> String? {
        guard let old = link.flatMap(UUID.init(uuidString:)), let new = ids[old], new != old else { return nil }
        return new.uuidString.lowercased()
    }
}
