//
//  ParityRun.swift
//  scripts/parity/run.sh compiles this with the rules written in both Swift and Kotlin and runs them on macOS over the
//  generated inputs: `parity-run <engine> <inputs.jsonl> <skip>` prints one JSON answer a line, flushed, so a crash
//  names its case. Android's ParityRunTest reads the same files.
//

import Foundation

/// `TripTime.days` reads it; nothing here calls that, and the real one needs the list model.
enum EventRange {
    nonisolated static func days(start: Date, end: Date?, in zone: TimeZone, limit: Int) -> [String] { fatalError("not used") }
}

typealias Fraction = RecipeMath.Fraction

struct LearningOp: Decodable {
    var op: String
    var type: String?
    var sender: String?
    var choice: Destination?
    var to: Destination?
    var day: String?
    var key: String?
    var containers: [DestinationContainer]?
}

struct LearningInput: Decodable { var today: String; var ops: [LearningOp] }
struct LearningOutput: Encodable { var rules: [DestinationRule]; var keys: [String] }

struct ParseInput: Decodable { var line: String; var from: Int64; var to: Int64 }
struct MathInput: Decodable { var a: [Int64]; var b: [Int64]; var from: String; var to: String; var stated: String?; var assumed: String; var unit: String? }
struct SourceInput: Decodable { var recipe: String; var line: String; var convention: String? }
struct ExistingInput: Decodable { var id: String; var line: String; var edited: Bool }
struct CombineInput: Decodable { var sources: [SourceInput]; var assumed: String; var existing: [ExistingInput]; var stated: [String?] }

struct CookStep: Decodable { var id: String; var minutes: Int; var handsOn: Bool; var after: [String]; var equipment: [String] }
struct CookEvent: Decodable {
    var kind: String, step: String, at: Int64, by: String
    init(from decoder: Decoder) throws {
        var list = try decoder.unkeyedContainer()
        kind = try list.decode(String.self)
        step = try list.decode(String.self)
        at = try list.decode(Int64.self)
        by = try list.decode(String.self)
    }
}
struct CookInput: Decodable {
    var steps: [CookStep]; var cooks: [String]; var equipment: [String: Int]; var serveAt: Int64; var notBefore: Int64
    var events: [CookEvent]; var now: Int64
}

/// The fields that are there: nil is left out, as `JSONEncoder` leaves it.
func object(_ pairs: [String: Any?]) -> [String: Any] { pairs.compactMapValues { $0 } }

func line(_ l: RecipeMath.Line) -> [String: Any] {
    object(["key": l.key, "name": l.name, "amount": l.amount?.text, "unit": l.unit?.rawValue, "pack": l.pack?.text,
            "optional": l.optional, "approximate": l.approximate, "sources": l.sources.map(\.recipe)])
}

func parse(_ input: ParseInput) -> Any {
    let item = RecipeMath.parse(input.line)
    let scaled = RecipeMath.scale(item, from: input.from, to: input.to)
    let back = scaled.flatMap { RecipeMath.scale($0, from: input.to, to: input.from) }
    let shown = item.amount.map { RecipeMath.show($0, unit: item.unit) }
    return object(["amount": item.amount?.text, "unit": item.unit?.rawValue, "name": item.name, "note": item.note,
                   "optional": item.optional, "pack": item.pack?.text, "original": item.original, "shown": shown?.text,
                   "rounded": shown?.rounded, "scaled": scaled.map { $0.amount?.text ?? "-" }, "back": back.map { $0.amount?.text ?? "-" },
                   "key": RecipeMath.itemKey(item.name, unit: item.unit, hasAmount: item.amount != nil, pack: item.pack)])
}

func math(_ input: MathInput) -> Any {
    let unit = { (id: String) in RecipeMath.Unit(rawValue: id)! }
    guard let a = Fraction(input.a[0], input.a[1]), let b = Fraction(input.b[0], input.b[1]) else { return ["bad": true] }
    let amount = RecipeMath.Amount(a)
    let converted = RecipeMath.convert(amount, from: unit(input.from), to: unit(input.to),
                                       stated: input.stated.flatMap(RecipeMath.Convention.init(rawValue:)),
                                       assumed: RecipeMath.Convention(rawValue: input.assumed)!)
    let shown = RecipeMath.show(RecipeMath.Amount(a, b.compare(a) > 0 ? b : nil), unit: input.unit.flatMap(RecipeMath.Unit.init(rawValue:)))
    return object(["add": a.adding(b)?.text, "mul": a.multiplied(by: b)?.text, "div": a.divided(by: b)?.text, "compare": a.compare(b),
                   "convert": converted?.amount.text, "approximate": converted?.approximate, "shown": shown.text, "rounded": shown.rounded])
}

func combine(_ input: CombineInput) -> Any {
    let sources = input.sources.map {
        RecipeMath.Source(recipe: $0.recipe, ingredient: RecipeMath.parse($0.line),
                          convention: $0.convention.flatMap(RecipeMath.Convention.init(rawValue:)))
    }
    let lines = RecipeMath.combine(sources, assumed: RecipeMath.Convention(rawValue: input.assumed)!)
    let existing = input.existing.map { e -> RecipeMath.Existing in
        let item = RecipeMath.parse(e.line)
        return RecipeMath.Existing(id: e.id, name: item.name, amount: item.amount, unit: item.unit, pack: item.pack, userEdited: e.edited)
    }
    let allergens = RecipeMath.allergens(input.stated)
    return ["lines": lines.map(line), "statements": allergens.statements, "unknown": allergens.unknown,
            "proposals": RecipeMath.propose(lines, for: existing).map {
                object(["kind": $0.kind.rawValue, "item": $0.itemID, "line": line($0.line)])
            }]
}

func describe(_ failure: CookPlan.Failure) -> [String] {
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

func cook(_ input: CookInput) -> Any {
    let plain = CookPlan.Input(
        steps: input.steps.map { CookPlan.Step(id: $0.id, minutes: $0.minutes, handsOn: $0.handsOn, after: $0.after, equipment: $0.equipment) },
        cooks: input.cooks, equipment: input.equipment, serveAt: input.serveAt, notBefore: input.notBefore)
    switch CookPlan.plan(plain) {
    case .failure(let failure): return ["error": describe(failure)]
    case .success(let plan):
        let kinds: [String: CookPlan.EventKind] = ["started": .started, "paused": .paused, "resumed": .resumed, "finished": .finished]
        let events = input.events.map { CookPlan.Event(kind: kinds[$0.kind]!, step: $0.step, at: $0.at, by: $0.by) }
        let live = CookPlan.live(plain, plan: plan, events: events, now: input.now)
        return ["start": plan.start, "finish": plan.finish, "lateBy": plan.lateBy,
                "steps": plan.steps.map { object(["id": $0.id, "start": $0.start, "end": $0.end, "cook": $0.cook]) },
                "live": ["steps": live.steps.map {
                    object(["id": $0.id, "status": $0.status.rawValue, "endsAt": $0.endsAt, "remaining": $0.remaining, "by": $0.by,
                            "doneAt": $0.doneAt, "overdue": $0.overdue, "late": $0.lateToStart])
                }, "cooks": live.cooks.map { object(["id": $0.id, "current": $0.current, "next": $0.next]) }, "waiting": live.readyWaiting]]
    }
}

func learn(_ input: LearningInput) -> LearningOutput {
    var state = DestinationLearningState()
    for step in input.ops {
        let type = step.type ?? "", choice = step.choice ?? Destination(calendar: false)
        let day = step.day.flatMap(CivilDate.day) ?? 0
        switch step.op {
        case "record": state = DestinationLearning.record(state, type: type, sender: step.sender, choice: choice, today: day)
        case "undo": state = DestinationLearning.undo(state, type: type, sender: step.sender, choice: choice)
        case "correct": state = DestinationLearning.correct(state, type: type, sender: step.sender, from: choice, to: step.to!, today: day)
        case "reset": state = DestinationLearning.reset(state, key: step.key!)
        case "resetAll": state = DestinationLearningState()
        case "prune": state = DestinationLearning.prune(state, containers: step.containers!)
        default: fatalError("unknown step \(step.op)")
        }
    }
    return LearningOutput(rules: DestinationLearning.rules(state, today: CivilDate.day(input.today)!), keys: state.entries.map(\.key))
}

@main
struct ParityRun {
    static func main() throws {
        let arguments = CommandLine.arguments
        let engine = arguments[1], skip = Int(arguments[3])!
        let lines = try String(contentsOfFile: arguments[2], encoding: .utf8).split(separator: "\n")
        let decoder = JSONDecoder()
        for text in lines.dropFirst(skip) {
            let data = Data(text.utf8)
            func typed<Input: Decodable, Output: Encodable>(_ run: (Input) -> Output) -> Data? {
                guard let input = try? decoder.decode(Input.self, from: data) else { return nil }
                return try? JSONEncoder().encode(run(input))
            }
            func free<Input: Decodable>(_ run: (Input) -> Any) -> Data? {
                guard let input = try? decoder.decode(Input.self, from: data) else { return nil }
                return try? JSONSerialization.data(withJSONObject: run(input), options: .fragmentsAllowed)
            }
            func any(_ run: ([String: Any]) -> [String: Any]) -> Data? {
                guard let input = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
                return try? JSONSerialization.data(withJSONObject: run(input), options: .withoutEscapingSlashes)
            }
            let answer: Data?
            switch engine {
            case "shape": answer = typed(BookingShape.classify)
            case "stay": answer = typed(StayPlanner.plan)
            case "recipe_parse": answer = free(parse)
            case "recipe_math": answer = free(math)
            case "recipe_combine": answer = free(combine)
            case "cook": answer = free(cook)
            case "destination": answer = typed(DestinationSuggest.suggest)
            case "learning": answer = typed(learn)
            case "calendar": answer = typed(CalendarDraft.make)
            case "tripcopy": answer = typed { (input: TripCopyInput) in
                var next = 0
                return TripCopy.plan(input) { next += 1; return "new\(next)" }
            }
            case "triphub": answer = typed(TripHub.make)
            case "change": answer = typed(BookingChange.compare)
            case "item_facts": answer = any(ItemFactsAnswer.answer)
            case "item_dates": answer = any(ItemDatesAnswer.answer)
            case "list_purpose": answer = any(ListPurposeAnswer.answer)
            case "place_match": answer = any(PlaceMatchAnswer.answer)
            case "text_blocks": answer = any(TextBlocksAnswer.answer)
            case "item_details": answer = any(ItemDetailsAnswer.answer)
            default: fatalError("unknown engine")
            }
            FileHandle.standardOutput.write((answer ?? Data("{\"undecodable\":true}".utf8)) + Data("\n".utf8))
        }
    }
}
