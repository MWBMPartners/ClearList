//
//  RecipeDocumentLogicCheck.swift
//  scripts/check-recipe-document.sh compiles this with the recipe document, its reading, the CookPlan bridge and the week's
//  shopping, and runs it on macOS with no simulator: every case in `ClearlistTests/RecipeDocumentVectors.json` and
//  `MealShoppingVectors.json` (Android's tests read the same files). Each result is written as canonical JSON and compared
//  with the case's `expect`. The `generated` cases run the same made-up hostile input on both platforms and compare a hash.
//

import Foundation

typealias J = RecipeJSON

@main
struct RecipeDocumentLogicCheck {
    static var failures: [String] = []
    static var checked = 0

    static func expect(_ actual: J, _ wanted: J?, _ name: String) {
        checked += 1
        let wanted = wanted ?? .null
        if actual.text != wanted.text { failures.append("\(name)\n   got  \(actual.text)\n   want \(wanted.text)") }
    }

    static func load(_ path: String) -> J {
        guard let text = try? String(contentsOfFile: path, encoding: .utf8),
              let value = J.parse(text, maxBytes: 4_000_000) else {
            print("can't read \(path)")
            exit(2)
        }
        return value
    }

    static func cases(_ root: J, _ key: String) -> [J] {
        let list = root[key]?.arrayValue ?? []
        if list.isEmpty { failures.append("\(key): no cases") }
        return list
    }

    static func main() {
        let arguments = CommandLine.arguments
        guard arguments.count > 2 else {
            print("usage: recipe-document-check <RecipeDocumentVectors.json> <MealShoppingVectors.json>")
            exit(2)
        }
        let root = load(arguments[1])
        decodeCases(cases(root, "decode"))
        plainCases(cases(root, "plain"))
        readingCases(root)
        jsonLDCases(cases(root, "jsonld"))
        editCases(cases(root, "edits"))
        cookingCases(cases(root, "cooking"))
        for c in cases(root, "generated") {
            expect(.string(generated(c["kind"]?.stringValue ?? "", count: c["count"]?.intValue ?? 0)), c["hash"],
                   "generated \(c["kind"]?.stringValue ?? "")")
        }
        let shopping = load(arguments[2])
        shoppingCases(cases(shopping, "shopping"))
        plannedCases(cases(shopping, "planned"))
        recordCases(cases(shopping, "records"))
        bounds()
        if failures.isEmpty {
            print("recipe-document: \(checked) checks passed")
            return
        }
        for failure in failures { print("FAIL \(failure)") }
        print("recipe-document: \(failures.count) failure(s)")
        exit(1)
    }

    // MARK: Values

    static func opt(_ s: String?) -> J { s.map { .string($0) } ?? .null }
    static func opt(_ i: Int?) -> J { i.map { .int($0) } ?? .null }
    static func strings(_ value: J?) -> [String] { value?.arrayValue?.compactMap(\.stringValue) ?? [] }

    /// A string as it is; anything else written out.
    static func source(_ value: J?) -> String { value?.stringValue ?? value?.text ?? "" }

    static func document(_ value: J?, _ name: String) -> RecipeDocument {
        guard let doc = RecipeDocument.decode(source(value)) else {
            failures.append("\(name): the case's document doesn't decode")
            return RecipeDocument()
        }
        return doc
    }

    static func written(_ doc: RecipeDocument?) -> J {
        guard let text = doc?.encoded() else { return .null }
        return J.parse(text, maxBytes: RecipeDocument.maxBytes) ?? .string("unreadable")
    }

    // MARK: Cases

    static func decodeCases(_ cases: [J]) {
        for c in cases {
            let name = "decode: \(c["case"]?.stringValue ?? "")"
            let doc = RecipeDocument.decode(source(c["in"]))
            // The exact text, so order and escaping are checked too.
            expect(opt(doc?.encoded()), c["out"], name)
            if doc != nil {
                expect(.bool(doc?.isReadOnly ?? false), c["readOnly"] ?? .bool(false), name + " (read only)")
                let again = doc?.encoded().flatMap(RecipeDocument.decode)
                expect(opt(again?.encoded()), c["out"], name + " (again)")
            }
        }
    }

    static func plain(_ p: J?) -> RecipeDocument.Plain {
        RecipeDocument.Plain(title: p?["title"]?.stringValue ?? "", sourceURL: p?["sourceURL"]?.stringValue,
                             imageURL: p?["imageURL"]?.stringValue, servings: p?["servings"]?.stringValue,
                             prepTime: p?["prepTime"]?.stringValue, cookTime: p?["cookTime"]?.stringValue,
                             ingredients: strings(p?["ingredients"]), instructions: strings(p?["instructions"]))
    }

    static func plainCases(_ cases: [J]) {
        for c in cases {
            let name = "plain: \(c["case"]?.stringValue ?? "")"
            let input = plain(c["in"])
            let doc = RecipeDocument.from(input)
            expect(written(doc), c["expect"], name)
            if let doc {
                expect(.bool(doc.encoded().flatMap(RecipeDocument.decode)?.plain == input), .bool(true), name + " (back)")
            }
        }
    }

    static func readingCases(_ root: J) {
        for c in cases(root, "durations") {
            let text = c["text"]?.stringValue ?? ""
            let found = RecipeReading.durations(text).map { J.array([.int($0.low), .int($0.high), .string($0.text)]) }
            expect(.array(found), c["expect"], "durations: \(text)")
        }
        for pair in cases(root, "wholeMinutes") {
            let text = pair.arrayValue?.first?.stringValue ?? ""
            expect(opt(RecipeReading.wholeMinutes(text)), pair.arrayValue?.last, "wholeMinutes: \(text)")
        }
        for pair in cases(root, "iso") {
            let text = pair.arrayValue?.first?.stringValue ?? ""
            expect(opt(RecipeReading.isoMinutes(text)), pair.arrayValue?.last, "iso: \(text)")
        }
        for pair in cases(root, "servings") {
            let words = strings(pair.arrayValue?.first)
            expect(opt(RecipeReading.servings(words)), pair.arrayValue?.last, "servings: \(words)")
        }
        for pair in cases(root, "lines") {
            let text = pair.arrayValue?.first?.stringValue ?? ""
            expect(.array(RecipeReading.lines(text).map { .string($0) }), pair.arrayValue?.last, "lines: \(text)")
        }
        for pair in cases(root, "hosts") {
            let text = pair.arrayValue?.first?.stringValue ?? ""
            expect(opt(RecipeReading.host(text)), pair.arrayValue?.last, "host: \(text)")
        }
    }

    static func jsonLDCases(_ cases: [J]) {
        for c in cases {
            let blocks = c["blocks"]?.arrayValue?.map { source($0) } ?? []
            let doc = RecipeReading.document(jsonLD: blocks, url: c["url"]?.stringValue)
            expect(written(doc), c["expect"], "jsonld: \(c["case"]?.stringValue ?? "")")
        }
    }

    static func draft(_ e: J) -> RecipeDocument.StepDraft {
        RecipeDocument.StepDraft(text: e["text"]?.stringValue ?? "", section: e["section"]?.stringValue,
                                 minutes: e["minutes"]?.intValue, handsOn: e["handsOn"]?.boolValue,
                                 after: e["after"]?.arrayValue.map { $0.compactMap(\.stringValue) },
                                 equipment: strings(e["equipment"]))
    }

    static func edit(_ e: J) -> RecipeDocument.Edit? {
        let id = e["id"]?.stringValue ?? ""
        let line = e["line"]?.stringValue ?? ""
        let section = e["section"]?.stringValue
        let to = e["to"]?.intValue ?? 0
        let at = e["at"]?.intValue
        switch e["op"]?.stringValue {
        case "title": return .title(e["title"]?.stringValue ?? "")
        case "servings": return .servings(e["servings"]?.intValue, text: e["text"]?.stringValue)
        case "times": return .times(prep: e["prep"]?.intValue, cook: e["cook"]?.intValue)
        case "dietary": return .dietary(strings(e["notes"]))
        case "addIngredient": return .addIngredient(line: line, section: section, at: at)
        case "setIngredient":
            return .setIngredient(id: id, line: line, section: section, optional: e["optional"]?.boolValue,
                                  note: e["note"]?.stringValue)
        case "moveIngredient": return .moveIngredient(id: id, to: to)
        case "removeIngredient": return .removeIngredient(id: id)
        case "addStep": return .addStep(draft(e), at: at)
        case "setStep": return .setStep(id: id, draft(e))
        case "moveStep": return .moveStep(id: id, to: to)
        case "removeStep": return .removeStep(id: id)
        default: return nil
        }
    }

    static func editCases(_ cases: [J]) {
        for c in cases {
            let name = "edits: \(c["case"]?.stringValue ?? "")"
            var doc = document(c["doc"], name)
            var error: RecipeDocument.EditError?
            for e in c["edits"]?.arrayValue ?? [] {
                guard error == nil, let op = edit(e) else { continue }
                switch doc.applying(op) {
                case .success(let next): doc = next
                case .failure(let failure): error = failure
                }
            }
            // After a refused edit the document is as the last good one left it.
            expect(opt(error?.rawValue), c["error"], name + " (error)")
            if c["expect"] != nil { expect(written(doc), c["expect"], name) }
        }
    }

    static func cookingCases(_ cases: [J]) {
        for c in cases {
            let name = "cooking: \(c["case"]?.stringValue ?? "")"
            let dishes = (c["dishes"]?.arrayValue ?? []).map {
                RecipeCooking.Dish(key: $0["key"]?.stringValue ?? "", document: document($0["doc"], name))
            }
            let outcome = RecipeCooking.steps(dishes)
            let steps = outcome.steps.map { s in
                J.object(.init([
                    ("id", .string(s.id)), ("dish", .string(s.dish)), ("minutes", .int(s.minutes)), ("handsOn", .bool(s.handsOn)),
                    ("after", .array(s.after.map { .string($0) })), ("equipment", .array(s.equipment.map { .string($0) })),
                ]))
            }
            let questions = outcome.questions.map { q in
                J.array([.string(q.dish), opt(q.step), .string(q.kind.rawValue),
                         .array(q.suggestions.map { .array([.int($0.low), .int($0.high)]) })])
            }
            expect(.object(.init([("steps", .array(steps)), ("questions", .array(questions))])), c["expect"], name)
            if !outcome.steps.isEmpty {
                let input = CookPlan.Input(steps: outcome.steps, cooks: ["A"], equipment: ["oven": 1, "hob": 4],
                                           serveAt: 1_000_000, notBefore: 0)
                expect(opt(CookPlan.validate(input).map { "\($0)" }), .null, name + " (CookPlan takes it)")
            }
        }
    }

    static func item(_ v: J) -> (id: String, name: String, amount: RecipeMath.Amount?, unit: RecipeMath.Unit?,
                                 pack: RecipeMath.PackSize?) {
        let pack = v["pack"]?.stringValue.map { $0.split(separator: " ").map(String.init) }
        return (v["id"]?.stringValue ?? "", v["name"]?.stringValue ?? "",
                v["amount"]?.stringValue.flatMap(RecipeDocument.amount),
                v["unit"]?.stringValue.flatMap(RecipeMath.Unit.init(rawValue:)),
                pack.flatMap { parts in
                    RecipeDocument.amount(parts[0]).flatMap { a in
                        RecipeMath.Unit(rawValue: parts[1]).map { RecipeMath.PackSize(amount: a.low, unit: $0) }
                    }
                })
    }

    static func shoppingCases(_ cases: [J]) {
        for c in cases {
            let name = "shopping: \(c["case"]?.stringValue ?? "")"
            let meals = (c["meals"]?.arrayValue ?? []).map { m in
                MealShopping.Meal(id: m["id"]?.stringValue ?? "", date: m["date"]?.stringValue ?? "",
                                  slot: MealShopping.Slot.allCases.first { "\($0)" == m["slot"]?.stringValue } ?? .other,
                                  document: document(m["doc"], name), servings: m["servings"]?.intValue)
            }
            let items = (c["items"]?.arrayValue ?? []).map { v in
                let i = item(v)
                return MealShopping.Item(id: i.id, name: i.name, amount: i.amount, unit: i.unit, pack: i.pack,
                                         userEdited: v["userEdited"]?.boolValue ?? false, done: v["done"]?.boolValue ?? false)
            }
            let added = (c["added"]?.arrayValue ?? []).map { v in
                let i = item(v)
                return MealShopping.Added(itemID: i.id, key: v["key"]?.stringValue ?? "", name: i.name, amount: i.amount,
                                          unit: i.unit, pack: i.pack)
            }
            guard let result = MealShopping.propose(meals, items: items, added: added, assumed: .uk) else {
                expect(.null, c["expect"], name)
                continue
            }
            let entries = result.entries.map { e in
                J.object(.init([
                    ("kind", .string(e.kind.rawValue)), ("item", e.itemID.map { .string($0) }), ("key", .string(e.key)),
                    ("name", .string(e.name)), ("amount", e.amount.map { .string($0.text) }),
                    ("unit", e.unit.map { .string($0.rawValue) }), ("pack", e.pack.map { .string($0.text) }),
                    ("optional", e.optional ? .bool(true) : nil), ("approximate", e.approximate ? .bool(true) : nil),
                    ("was", e.was.map { .string($0.text) }), ("wasUnit", e.wasUnit.map { .string($0.rawValue) }),
                    ("meals", e.meals.isEmpty ? nil : .array(e.meals.map { .string($0) })),
                    ("removedBefore", e.removedBefore ? .bool(true) : nil),
                ]))
            }
            expect(.object(.init([("entries", .array(entries)), ("unscaled", .array(result.unscaled.map { .string($0) }))])),
                   c["expect"], name)
        }
    }

    /// The value read, and what is written back: `written`, else the same text.
    static func stored(_ c: J, _ name: String, _ value: J?, _ written: String?) {
        expect(value ?? .null, c["expect"], name)
        if value != nil { expect(opt(written), c["written"] ?? c["text"], "\(name): written") }
    }

    static func plannedCases(_ cases: [J]) {
        for c in cases {
            var meal = PlannedMeal.decode(c["text"]?.stringValue ?? "")
            let read = meal.map { m in
                J.object(.init([("date", .string(m.date)), ("slot", .string(m.slot.id)), ("servings", m.servings.map { .int($0) }),
                                ("link", m.link.map { .string($0) })]))
            }
            if let slot = MealShopping.Slot.allCases.first(where: { $0.id == c["setSlot"]?.stringValue }) { meal?.slot = slot }
            stored(c, "planned: \(c["case"]?.stringValue ?? "")", read, meal?.encoded())
        }
    }

    static func recordCases(_ cases: [J]) {
        for c in cases {
            let record = MealShoppingRecord.decode(c["text"]?.stringValue ?? "")
            let read = record.map { r in
                J.object(.init([("key", .string(r.key)), ("name", .string(r.name)), ("amount", r.amount.map { .string($0.text) }),
                                ("unit", r.unit.map { .string($0.rawValue) }), ("pack", r.pack.map { .string($0.text) }),
                                ("link", .string(r.link))]))
            }
            stored(c, "records: \(c["case"]?.stringValue ?? "")", read, record?.encoded())
        }
    }

    // MARK: Generated

    /// Pieces that make a reader work: structure, escapes, units, entities and some non-ASCII.
    static let pieces = [
        "{", "}", "[", "]", ",", ":", "\"", "\\", "\\u", "d83d", "de00", " ", "\n", "0", "1", "2", "12", ".", "-", "/",
        "e", "true", "null", "\"version\"", "\"title\"", "\"steps\"", "\"id\"", "\"text\"", "½", "é", "e\u{301}", "\u{1F600}",
        "hour", "hr", "h", "min", "m", "and", "a", "half", "an", "to", "or", "–", "&", "amp;", "#x41;", "<br>", "<", ">",
        "PT", "P", "H", "M", "D", "T", "serves", "inch",
    ]

    static func generated(_ kind: String, count: Int) -> String {
        var seed: UInt64 = 2027
        func random(_ below: Int) -> Int {
            seed = seed &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
            return Int((seed >> 33) % UInt64(below))
        }
        var hash: UInt64 = 1_469_598_103_934_665_603
        func add(_ text: String) {
            for byte in (text + "\u{1}").utf8 { hash = (hash ^ UInt64(byte)) &* 1_099_511_628_211 }
        }
        func words() -> String {
            var text = ""
            for _ in 0..<(1 + random(24)) { text += pieces[random(pieces.count)] }
            return text
        }
        func line() -> J { .string(words()) }
        for _ in 0..<count {
            switch kind {
            case "string": add(J.parse("\"" + words() + "\"", maxBytes: 10_000)?.text ?? "-")
            case "reading":
                let text = words()
                add(RecipeReading.durations(text).map { "\($0.low),\($0.high),\($0.text)" }.joined(separator: ";"))
                add(RecipeReading.lines(text).joined(separator: "\n"))
                add(RecipeReading.isoMinutes(text).map { String($0) } ?? "-")
                add(RecipeReading.servings([text]).map { String($0) } ?? "-")
            default:
                // A page's recipe with made-up words: read, written, read back and given to V1.
                let recipe = J.object(.init([
                    ("@type", .string("Recipe")), ("name", line()),
                    ("recipeIngredient", .array([line(), .string(String(random(2000)) + " " + words()), line()])),
                    ("recipeInstructions", .array([line(), line()])), ("recipeYield", line()), ("prepTime", line()),
                ]))
                let text = RecipeReading.document(jsonLD: [recipe.text], url: words())?.encoded()
                add(text ?? "-")
                let again = text.flatMap(RecipeDocument.decode)
                add(again?.encoded() ?? "-")
                add((again?.plain.ingredients ?? []).joined(separator: "\n"))
            }
        }
        return String(hash, radix: 16)
    }

    // MARK: Bounds, too big to write out as vectors

    static func bounds() {
        let long = String(repeating: "x", count: RecipeDocument.maxIngredientLine + 1)
        var p = plain(nil)
        p.ingredients = [long]
        expect(written(RecipeDocument.from(p)), .null, "bounds: a line too long to keep")
        p.ingredients = Array(repeating: "salt", count: RecipeDocument.maxIngredients + 1)
        expect(written(RecipeDocument.from(p)), .null, "bounds: too many ingredients")
        p.ingredients = []
        p.instructions = Array(repeating: String(repeating: "x", count: 9000), count: 200)
        expect(written(RecipeDocument.from(p)), .null, "bounds: too big altogether")
        let deep = String(repeating: "[", count: 100_000)
        expect(.bool(J.parse(deep, maxBytes: 1_000_000) == nil), .bool(true), "bounds: deep")
        let many = "[" + String(repeating: "0,", count: J.maxValues) + "0]"
        expect(.bool(J.parse(many, maxBytes: 1_000_000) == nil), .bool(true), "bounds: many values")
        let recipe = "{\"@type\":\"Recipe\",\"name\":\"n\",\"recipeIngredient\":[\""
        expect(written(RecipeReading.document(jsonLD: [recipe + long + "\"]}"], url: nil)), .null, "bounds: page line")
        let lots = String(repeating: "salt\",\"", count: RecipeDocument.maxIngredients) + "salt\"]}"
        expect(written(RecipeReading.document(jsonLD: [recipe + lots], url: nil)), .null, "bounds: page ingredients")
        let tags = String(repeating: "<a", count: 45_000)
        expect(.int(RecipeReading.lines(tags).count), .int(1), "bounds: unclosed tags")
        expect(.int(RecipeReading.lines(String(repeating: "x", count: RecipeReading.maxFieldLength + 1)).count), .int(0),
               "bounds: a field too long")
        expect(.int(RecipeReading.durations(String(repeating: "1 min ", count: 100)).count),
               .int(RecipeReading.maxDurations), "bounds: many times")
        let meal = MealShopping.Meal(id: "m", date: "d", slot: .dinner, document: RecipeDocument())
        let week = Array(repeating: meal, count: MealShopping.maxMeals + 1)
        expect(.bool(PlannedMeal(date: "2026-12-26", slot: .lunch, link: "Pie").encoded() == nil), .bool(true), "bounds: a link")
        expect(.bool(MealShoppingRecord(key: String(repeating: "k", count: 10_000), name: "n", amount: nil, unit: nil,
                                        link: "0a1b2c3d-0000-4000-8000-00000000000f").encoded() == nil), .bool(true), "bounds: a record")
        expect(.bool(MealShopping.propose(week, items: [], added: [], assumed: .uk) == nil), .bool(true), "bounds: meals")
    }
}
