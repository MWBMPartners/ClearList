//
//  RecipeLogicCheck.swift
//  scripts/check-recipes.sh compiles this with RecipeMath and CookPlan and runs it on macOS, with no simulator: every case in
//  `ClearlistTests/RecipeVectors.json` and `CookPlanVectors.json` (Android's tests read the same files), then properties that
//  must hold for any input, over generated lines, plans and events.
//

import Foundation

typealias JSON = [String: Any]
typealias Fraction = RecipeMath.Fraction
typealias Amount = RecipeMath.Amount

@main
struct RecipeLogicCheck {
    static var failures: [String] = []
    static var checked = 0

    static func check(_ condition: Bool, _ message: @autoclosure () -> String) {
        if !condition { failures.append(message()) }
    }

    static func main() {
        let arguments = CommandLine.arguments
        guard arguments.count > 2, let recipes = load(arguments[1]), let cooking = load(arguments[2]) else {
            print("usage: recipe-logic-check <RecipeVectors.json> <CookPlanVectors.json>")
            exit(2)
        }
        parseCases(cases(recipes, "parse"))
        fractionCases(cases(recipes, "fractions"))
        scaleCases(cases(recipes, "scale"))
        convertCases(cases(recipes, "convert"))
        showCases(cases(recipes, "show"))
        combineCases(cases(recipes, "combine"))
        proposeCases(cases(recipes, "propose"))
        allergenCases(cases(recipes, "allergens"))
        let recipeCount = checked
        planCases(cases(cooking, "plans"))
        let planCount = checked - recipeCount
        liveCases(cooking["livePlan"] as? JSON ?? [:], cases(cooking, "live"))
        let liveCount = checked - recipeCount - planCount
        scalingProperties(cases(recipes, "parse"))
        hostileLines()
        planProperties()
        if failures.isEmpty {
            print("recipe-logic: \(recipeCount) recipe, \(planCount) plan and \(liveCount) live vector cases passed, and the properties")
            return
        }
        for failure in failures { print("FAIL \(failure)") }
        print("recipe-logic: \(failures.count) failure(s)")
        exit(1)
    }

    // MARK: Reading

    private static func load(_ path: String) -> JSON? {
        guard let data = FileManager.default.contents(atPath: path) else { return nil }
        return (try? JSONSerialization.jsonObject(with: data)) as? JSON
    }

    private static func cases(_ root: JSON, _ key: String) -> [JSON] {
        let list = root[key] as? [JSON] ?? []
        check(!list.isEmpty, "\(key): no cases")
        checked += list.count
        return list
    }

    private static func string(_ value: Any?) -> String? { value as? String }
    private static func flag(_ value: Any?) -> Bool { value as? Bool ?? false }
    private static func number(_ value: Any?) -> Int64 { (value as? NSNumber)?.int64Value ?? 0 }

    private static func fraction(_ text: String) -> Fraction {
        let parts = text.split(separator: "/").map { Int64($0)! }
        return Fraction(parts[0], parts.count > 1 ? parts[1] : 1)!
    }

    private static func amount(_ value: Any?) -> Amount? {
        guard let text = string(value) else { return nil }
        let ends = text.components(separatedBy: "..")
        return Amount(fraction(ends[0]), ends.count > 1 ? fraction(ends[1]) : nil)
    }

    private static func unit(_ value: Any?) -> RecipeMath.Unit? { string(value).flatMap(RecipeMath.Unit.init(rawValue:)) }
    private static func convention(_ value: Any?) -> RecipeMath.Convention? {
        string(value).flatMap(RecipeMath.Convention.init(rawValue:))
    }

    // MARK: Recipes

    static func parseCases(_ list: [JSON]) {
        for c in list {
            let line = string(c["line"])!
            let got = RecipeMath.parse(line)
            let pack = got.pack.map { "\($0.amount.text) \($0.unit.rawValue)" }
            let actual = [got.amount?.text, got.unit?.rawValue, got.name, got.note, got.optional ? "optional" : nil, pack]
            let name = string(c["name"])!
            let expected = [string(c["amount"]), string(c["unit"]), name, string(c["note"]), flag(c["optional"]) ? "optional" : nil,
                            string(c["pack"])]
            // A line that wasn't read keeps its whole text, single-spaced.
            check(actual == expected, "parse \(line.prefix(80)): got \(actual.map { $0?.prefix(80) })")
            check(got.original == line, "parse \(line.prefix(80)): the original line was changed")
        }
    }

    static func fractionCases(_ list: [JSON]) {
        for c in list {
            let a = fraction(string(c["a"])!), b = fraction(string(c["b"])!)
            let got: String?
            switch string(c["op"])! {
            case "add": got = a.adding(b)?.text
            case "mul": got = a.multiplied(by: b)?.text
            case "div": got = a.divided(by: b)?.text
            default: got = String(a.compare(b))
            }
            check(got == string(c["result"]), "fraction \(c): got \(got ?? "nil")")
        }
    }

    static func scaleCases(_ list: [JSON]) {
        for c in list {
            let got = RecipeMath.scale(RecipeMath.parse(string(c["line"])!), from: number(c["from"]), to: number(c["to"]))
            check((got == nil) == flag(c["fails"]), "scale \(c): refused \(got == nil)")
            if let got { check(got.amount?.text == string(c["amount"]), "scale \(c): got \(got.amount?.text ?? "nil")") }
        }
    }

    static func convertCases(_ list: [JSON]) {
        for c in list {
            let got = RecipeMath.convert(amount(c["amount"])!, from: unit(c["from"])!, to: unit(c["to"])!,
                                         stated: convention(c["stated"]), assumed: convention(c["assumed"])!)
            check(got?.amount.text == string(c["result"]) && (got?.approximate ?? false) == flag(c["approximate"]),
                  "convert \(c): got \(got.map { "\($0.amount.text) \($0.approximate)" } ?? "nil")")
        }
    }

    static func showCases(_ list: [JSON]) {
        for c in list {
            let got = RecipeMath.show(amount(c["amount"])!, unit: unit(c["unit"]))
            check(got.text == string(c["text"]) && got.rounded == flag(c["rounded"]), "show \(c): got \(got.text) \(got.rounded)")
        }
    }

    private static func sources(_ value: Any?) -> [RecipeMath.Source] {
        (value as? [JSON] ?? []).map {
            RecipeMath.Source(recipe: string($0["recipe"])!, ingredient: RecipeMath.parse(string($0["line"])!),
                              convention: convention($0["convention"]))
        }
    }

    static func combineCases(_ list: [JSON]) {
        for c in list {
            let lines = RecipeMath.combine(sources(c["sources"]), assumed: convention(c["assumed"])!)
            let actual = lines.map {
                [$0.name, $0.amount?.text ?? "-", $0.unit?.rawValue ?? "-", $0.sources.map(\.recipe).joined(separator: ","),
                 String($0.approximate), $0.pack?.text ?? "-", String($0.optional)]
            }
            let expected = (c["expect"] as! [JSON]).map {
                [string($0["name"])!, string($0["amount"]) ?? "-", string($0["unit"]) ?? "-",
                 ($0["recipes"] as! [String]).joined(separator: ","), String(flag($0["approximate"])), string($0["pack"]) ?? "-",
                 String(flag($0["optional"]))]
            }
            check(actual == expected, "combine \(string(c["case"])!): got \(actual)")
        }
    }

    static func proposeCases(_ list: [JSON]) {
        for c in list {
            let existing = (c["existing"] as! [JSON]).map { e -> RecipeMath.Existing in
                let item = RecipeMath.parse(string(e["line"])!)
                return RecipeMath.Existing(id: string(e["id"])!, name: item.name, amount: item.amount, unit: item.unit,
                                           pack: item.pack, userEdited: flag(e["edited"]))
            }
            let before = existing
            let got = RecipeMath.propose(RecipeMath.combine(sources(c["sources"]), assumed: .metric), for: existing)
            let actual = got.map {
                [$0.kind.rawValue, $0.itemID ?? "-", $0.line.name, $0.line.amount?.text ?? "-", $0.line.unit?.rawValue ?? "-"]
            }
            let expected = (c["expect"] as! [JSON]).map {
                [string($0["kind"])!, string($0["item"]) ?? "-", string($0["name"])!, string($0["amount"]) ?? "-",
                 string($0["unit"]) ?? "-"]
            }
            check(actual == expected && existing == before, "propose \(string(c["case"])!): got \(actual)")
        }
    }

    static func allergenCases(_ list: [JSON]) {
        for c in list {
            let got = RecipeMath.allergens((c["stated"] as! [Any]).map { $0 as? String })
            check(got.statements == c["statements"] as! [String] && got.unknown == flag(c["unknown"]), "allergens \(c): got \(got)")
        }
    }

    // MARK: Cooking

    private static func input(_ c: JSON) -> CookPlan.Input {
        var steps = (c["steps"] as! [JSON]).map { s in
            CookPlan.Step(id: string(s["id"])!, minutes: Int(number(s["minutes"])), handsOn: flag(s["handsOn"]),
                          after: s["after"] as! [String], equipment: s["equipment"] as! [String])
        }
        if let count = c["generate"] as? Int {
            steps = (0..<count).map { CookPlan.Step(id: "s\($0)", minutes: 1, handsOn: true) }
        }
        return CookPlan.Input(steps: steps, cooks: c["cooks"] as! [String],
                              equipment: (c["equipment"] as! [String: NSNumber]).mapValues(\.intValue),
                              serveAt: number(c["serveAt"]) * 60, notBefore: number(c["notBefore"]) * 60)
    }

    private static func describe(_ failure: CookPlan.Failure) -> [String] {
        switch failure {
        case .tooManySteps: return ["tooManySteps"]
        case .tooManyCooks: return ["tooManyCooks"]
        case .noCooks: return ["noCooks"]
        case .badTime: return ["badTime"]
        case .emptyStepID: return ["emptyStepID"]
        case .duplicateCook(let id): return ["duplicateCook", id]
        case .badEquipmentCount(let id): return ["badEquipmentCount", id]
        case .duplicateStep(let id): return ["duplicateStep", id]
        case .badDuration(let id): return ["badDuration", id]
        case .impossibleEquipment(let step, let equipment): return ["impossibleEquipment", step, equipment]
        case .missingDependency(let step, let dependency): return ["missingDependency", step, dependency]
        case .cycle(let ids): return ["cycle"] + ids
        }
    }

    static func planCases(_ list: [JSON]) {
        for c in list {
            let name = string(c["case"])!
            let expect = c["expect"] as! JSON
            let input = input(c)
            switch CookPlan.plan(input) {
            case .failure(let failure):
                let expected = [string(expect["error"]) ?? "no error", string(expect["id"]), string(expect["other"])]
                    .compactMap { $0 } + (expect["ids"] as? [String] ?? [])
                check(describe(failure) == expected, "plan \(name): got \(describe(failure))")
            case .success(let plan):
                if let error = string(expect["error"]) { check(false, "plan \(name): expected \(error)"); continue }
                check(plan.start == number(expect["start"]) * 60 && plan.finish == number(expect["finish"]) * 60
                        && plan.lateBy == number(expect["lateBy"]) * 60,
                      "plan \(name): start \(plan.start / 60) finish \(plan.finish / 60) late \(plan.lateBy / 60)")
                checkPlan(input, plan, "plan \(name)")
                guard let steps = expect["steps"] as? JSON else { continue }
                check(steps.count == plan.steps.count, "plan \(name): \(plan.steps.count) steps")
                for step in plan.steps {
                    let e = steps[step.id] as? [Any]
                    check(e != nil && step.start == number(e?[0]) * 60 && step.end == number(e?[1]) * 60 && step.cook == e?[2] as? String,
                          "plan \(name): \(step.id) \(step.start / 60)-\(step.end / 60) \(step.cook ?? "-")")
                }
            }
        }
    }

    private static func event(_ e: [Any]) -> CookPlan.Event {
        let kinds: [String: CookPlan.EventKind] = ["started": .started, "paused": .paused, "resumed": .resumed, "finished": .finished, "reopened": .reopened]
        return CookPlan.Event(kind: kinds[e[0] as! String]!, step: e[1] as! String, at: number(e[2]), by: e[3] as! String)
    }

    static func liveCases(_ base: JSON, _ list: [JSON]) {
        planCases([base])
        let input = input(base)
        guard case .success(let plan) = CookPlan.plan(input) else { return check(false, "live: the base plan failed") }
        for c in list {
            let name = string(c["case"])!
            let events = (c["events"] as! [[Any]]).map(event)
            let got = CookPlan.live(input, plan: plan, events: events, now: number(c["now"]))
            for (id, value) in c["steps"] as! JSON {
                let e = value as! JSON
                let state = got.steps.first { $0.id == id }!
                let actual = [state.status.rawValue, state.endsAt.map(String.init) ?? "-", state.remaining.map(String.init) ?? "-",
                              state.by ?? "-", state.doneAt.map(String.init) ?? "-", String(state.overdue), String(state.lateToStart)]
                func optional(_ key: String) -> String { e[key] == nil ? "-" : String(number(e[key])) }
                let expected = [string(e["status"])!, optional("endsAt"), optional("remaining"), string(e["by"]) ?? "-",
                                optional("doneAt"), String(flag(e["overdue"])), String(flag(e["late"]))]
                check(actual == expected, "live \(name): \(id) got \(actual)")
            }
            for (id, value) in c["cooks"] as? JSON ?? [:] {
                let cook = got.cooks.first { $0.id == id }!
                let expected = (value as! [Any]).map { $0 as? String }
                check([cook.current, cook.next] == expected, "live \(name): cook \(id) got \([cook.current, cook.next])")
            }
            if let waiting = c["waiting"] as? [String] { check(got.readyWaiting == waiting, "live \(name): waiting \(got.readyWaiting)") }
        }
    }

    // MARK: Properties

    static func scalingProperties(_ list: [JSON]) {
        for c in list {
            let item = RecipeMath.parse(string(c["line"])!)
            if let amount = item.amount { check(amount.low.num > 0 && amount.high.compare(amount.low) >= 0, "property: amount of \(item.original)") }
            for n: Int64 in [1, 2, 3, 7, 12, 1000] {
                let there = RecipeMath.scale(item, from: 1, to: n)
                check(there.flatMap { RecipeMath.scale($0, from: n, to: 1) } == item, "property: \(item.original) by \(n) and back")
            }
        }
    }

    /// Any text is read without trapping: the original is kept, and an amount is above zero and in order.
    static func hostileLines() {
        let pieces = ["1", "2", "0", "999999", "/", ".", ",", " ", " ", "-", "½", "g", "x", "(", ")", "cup", "can", "a", "to", "of",
                      "%", "plus", "optional", "é", "🍋"]
        var seed: UInt64 = 7
        for _ in 0..<4000 {
            var line = ""
            for _ in 0..<12 {
                seed = seed &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
                line += pieces[Int((seed >> 33) % UInt64(pieces.count))]
            }
            let got = RecipeMath.parse(line)
            check(got.original == line, "hostile \(line): original changed")
            if let amount = got.amount { check(amount.low.num > 0 && amount.high.compare(amount.low) >= 0, "hostile \(line): amount") }
            check(got.amount != nil || (got.unit == nil && got.pack == nil), "hostile \(line): a unit without an amount")
        }
    }

    /// No schedule may break its own rules, whatever the graph.
    private static func checkPlan(_ input: CookPlan.Input, _ plan: CookPlan.Plan, _ name: String) {
        let byID = Dictionary(uniqueKeysWithValues: plan.steps.map { ($0.id, $0) })
        check(plan.steps.map(\.id) == input.steps.map(\.id), "\(name): steps missing or reordered")
        check(plan.start >= input.notBefore && plan.finish == input.serveAt + plan.lateBy, "\(name): window")
        check(plan.steps.isEmpty || plan.steps.map(\.start).min() == plan.start, "\(name): the start is not the first step's")
        for (step, planned) in zip(input.steps, plan.steps) {
            check(planned.end - planned.start == Int64(step.minutes) * 60, "\(name): \(step.id) was resized")
            check(planned.end <= plan.finish, "\(name): \(step.id) ends after the finish")
            check((planned.cook != nil) == step.handsOn, "\(name): \(step.id) cook")
            for before in step.after { check(byID[before]!.end <= planned.start, "\(name): \(step.id) starts before \(before) ends") }
            let at = planned.start
            let now = zip(input.steps, plan.steps).filter { $0.1.start <= at && $0.1.end > at }
            let cooks = now.compactMap(\.1.cook)
            check(Set(cooks).count == cooks.count, "\(name): a cook does two things at \(at)")
            for (equipment, count) in input.equipment {
                let used = now.reduce(0) { $0 + $1.0.equipment.filter { $0 == equipment }.count }
                check(used <= count, "\(name): \(equipment) over-booked at \(at)")
            }
        }
    }

    static func planProperties() {
        var seed: UInt64 = 2027
        func random(_ below: Int) -> Int {
            seed = seed &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
            return Int((seed >> 33) % UInt64(below))
        }
        for run in 0..<400 {
            let cooks = (0..<(1 + random(3))).map { "c\($0)" }
            let equipment = ["oven": 1 + random(2), "hob": 2 + random(3)]
            let steps = (0..<(1 + random(14))).map { i -> CookPlan.Step in
                let needs = [[], [], ["oven"], ["hob"], ["hob", "hob"], ["oven", "hob"]][random(6)]
                let after = (0..<i).filter { _ in random(5) == 0 }.map { "s\($0)" }
                return CookPlan.Step(id: "s\(i)", minutes: 1 + random(40), handsOn: random(3) > 0, after: after, equipment: needs)
            }
            let input = CookPlan.Input(steps: steps, cooks: cooks, equipment: equipment, serveAt: 60_000,
                                       notBefore: run % 2 == 0 ? 0 : 59_000)
            guard case .success(let plan) = CookPlan.plan(input) else { check(false, "property run \(run): refused"); continue }
            checkPlan(input, plan, "property run \(run)")
            check(CookPlan.plan(input) == .success(plan), "property run \(run): not deterministic")
            let events = (0..<random(20)).map { _ in
                CookPlan.Event(kind: CookPlan.EventKind.allCases[random(5)], step: "s\(random(steps.count))",
                               at: Int64(57_000 + random(8) * 500), by: cooks[random(cooks.count)])
            }
            let live = CookPlan.live(input, plan: plan, events: events, now: 61_000)
            check(CookPlan.live(input, plan: plan, events: events.reversed() + events, now: 61_000) == live,
                  "property run \(run): events in another order or twice changed the result")
            for state in live.steps where state.status == .done {
                check(events.contains { $0.kind == .finished && $0.step == state.id }, "property run \(run): done without a person")
            }
        }
    }
}
