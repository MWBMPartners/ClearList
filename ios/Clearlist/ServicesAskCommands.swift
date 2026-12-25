//
//  ServicesAskCommands.swift
//  Clearlist
//
//  What Home shows for a sentence `NativeCommand` understood (ClearList V2 P5-1): a change shows what it did, with
//  Undo; a change the engine only proposes waits for one tap; two readings are choices; a refusal says who can do it
//  and opens that screen. All on this device: no network, no model. Words are OWNER REVIEW.
//

import Foundation
import SwiftData

struct AskCommandCard {
    enum Press {
        case undo
        case open(UUID)
        /// A proposal accepted, or one reading picked.
        case run(NativeCommand.Outcome)
        /// The typed words as an item after all.
        case addAsItem
        /// A booking into a trip, tapped (`ServicesAskBooking`).
        case moveBooking(itemID: String, tripID: String)
        /// Both readings of an "and": take this one back and add the other.
        case instead([NativeCommand.NewItem], listID: UUID)
        case share(UUID)
        case balances(UUID)
        case lists, groups
        /// Receipts, searched for these words, or one of them (`ServicesAskReceipts`).
        case receipts(ReceiptsOpening)
        case dismiss
    }

    struct Button {
        let title: String
        let press: Press
        var prominent = false
    }

    struct Row {
        let text: String
        var listID: UUID? = nil
        /// An amount, at the other end of the line.
        var amount: String? = nil
        var receiptID: UUID? = nil
    }

    var title: String
    var rows: [Row] = []
    var buttons: [Button] = []
    var undo: (@MainActor () -> String)?
    var needsNotifications = false
    /// What was typed.
    var text = ""
}

@MainActor
struct AskCommands {
    var actions: AskActions

    enum Result {
        case card(AskCommandCard)
        /// Only what is seen changes, and Back undoes it: it just happens.
        case open(UUID)
    }

    static let rowLimit = 12

    private static func note(_ title: String, _ rows: [AskCommandCard.Row] = [], _ buttons: [AskCommandCard.Button] = []) -> Result {
        .card(AskCommandCard(title: title, rows: rows, buttons: buttons))
    }

    private static func dayText(_ day: String) -> String {
        guard let date = TripTime.instant(day: day, minute: 720, zone: .current) else { return day }
        return date.formatted(.dateTime.weekday(.wide).day().month(.wide))
    }

    private static func label(_ items: [NativeCommand.NewItem]) -> String {
        items.map(\.name).joined(separator: ", ")
    }

    func applied(_ outcome: AskApplied) -> Result {
        switch outcome {
        case .closed(let message): return Self.note(message)
        case .done(let change):
            var buttons: [AskCommandCard.Button] = []
            if let listID = change.listID { buttons.append(.init(title: "Open", press: .open(listID))) }
            if change.undo != nil { buttons.append(.init(title: "Undo", press: .undo)) }
            return .card(AskCommandCard(title: change.message, buttons: buttons, undo: change.undo,
                                        needsNotifications: change.needsNotifications))
        }
    }

    /// `boxListID`: the list the box shows. `chosen`: the person tapped this, so it is done rather than proposed.
    func result(for outcome: NativeCommand.Outcome, boxListID: UUID?, chosen: Bool = false) -> Result {
        let gone = Self.note("That isn't there any more.")
        switch outcome {
        case .add(let listID, let items, let other, let now):
            guard let list = actions.list(listID) else { return gone }
            // Into the list the box shows, as quick add; another list was only said, so it is offered first.
            guard chosen || now || list.id == boxListID else {
                return Self.note("Add \(Self.label(items)) to \(list.name)?", [], [.init(title: "Add", press: .run(outcome), prominent: true)])
            }
            var result = applied(actions.add(items, to: list, typed: true))
            if let other, case .card(var card) = result, card.undo != nil {
                card.buttons.append(.init(title: "Add as \(AskCommandText.list(other.map { "\u{201C}\($0.name)\u{201D}" })) Instead",
                                          press: .instead(other, listID: list.id)))
                result = .card(card)
            }
            return result

        case .open(let id):
            if let list = actions.list(id) { return .open(list.id) }
            return recipe(id) ?? gone

        case .show(let id):
            guard let list = actions.list(id) else { return recipe(id) ?? gone }
            let open = actions.items(of: list).filter { !$0.isChecked && !$0.isCrossedOut }
            var rows = open.prefix(Self.rowLimit).map { AskCommandCard.Row(text: $0.name, listID: list.id) }
            if open.count > rows.count { rows.append(.init(text: "and \(open.count - rows.count) more", listID: list.id)) }
            return Self.note(open.isEmpty ? "Nothing left on \(list.name)" : "Left on \(list.name)", rows,
                             [.init(title: "Open", press: .open(list.id))])

        case .due(let scope, let from, let to):
            return due(scope, from: from, to: to)

        case .setDate(let itemID, let kind, let day, let time):
            guard let (item, list) = actions.item(itemID) else { return gone }
            if chosen { return applied(actions.remind(itemID: itemID, day: day, time: time)) }
            let when = Self.dayText(day) + (time.map { " at \(AskDays.time($0, locale: .current))" } ?? "")
            let rows = item.dueDate.map { [AskCommandCard.Row(text: "Now due \($0.formatted(date: .abbreviated, time: .shortened))")] } ?? []
            let title = kind == .due ? "Make \(item.name) due \(when)?" : "Remind you about \(item.name) on \(when)?"
            return Self.note(title, rows + [.init(text: "On \(list.name)", listID: list.id)],
                             [.init(title: kind == .due ? "Set Due Date" : "Set Reminder", press: .run(outcome), prominent: true)])

        case .tick(let itemID, let done):
            guard let (item, list) = actions.item(itemID) else { return gone }
            if chosen { return applied(actions.mark(itemID: itemID, done: done)) }
            return Self.note("\(done ? "Tick off" : "Untick") \(item.name) on \(list.name)?", [],
                             [.init(title: done ? "Tick Off" : "Untick", press: .run(outcome), prominent: true)])

        case .scaleRecipe(let id, let from, let to):
            guard let recipe = actions.context.askRecipe(id) else { return gone }
            let lines = (try? JSONDecoder().decode([String].self, from: Data(recipe.ingredientsJSON.utf8))) ?? []
            let rows = lines.map { line -> AskCommandCard.Row in
                guard let scaled = RecipeMath.scale(RecipeMath.parse(line), from: Int64(from), to: Int64(to)), let amount = scaled.amount
                else { return .init(text: line) }
                let parts = [RecipeMath.show(amount, unit: scaled.unit).text, scaled.unit?.rawValue ?? "", scaled.name, scaled.note.map { "(\($0))" } ?? ""]
                return .init(text: parts.filter { !$0.isEmpty }.joined(separator: " "))
            }
            return Self.note("\(recipe.name) for \(to) (from \(from))", rows)

        case .scaleLine(let amount, let unit, let name, let rounded):
            return Self.note([amount, unit ?? "", name].filter { !$0.isEmpty }.joined(separator: " "),
                             rounded ? [.init(text: "Rounded for the kitchen.")] : [])

        case .convert(let conversion):
            var rows: [AskCommandCard.Row] = []
            if conversion.rounded { rows.append(.init(text: "Rounded. Exactly \(conversion.exact) \(conversion.unit).")) }
            if conversion.approximate { rows.append(.init(text: "UK and US measures differ, so this is approximate.")) }
            return Self.note("\(conversion.from) is \(conversion.shown) \(conversion.unit)", rows)

        case .daysUntil(let id, let day, let days, let weeks):
            let name = actions.list(id)?.name ?? Self.dayText(day)
            let count = abs(days), whole = count / 7, rest = count % 7
            func some(_ n: Int, _ word: String) -> String { "\(n) \(word)\(n == 1 ? "" : "s")" }
            let span = weeks && whole > 0 ? some(whole, "week") + (rest > 0 ? " and \(some(rest, "day"))" : "") : some(count, "day")
            let title = days == 0 ? "\(name) is today" : days > 0 ? "\(span) until \(name)" : "\(name) was \(span) ago"
            return Self.note(title, id == nil ? [] : [.init(text: Self.dayText(day))])

        case .dayInfo(let id, let day, _):
            let name = actions.list(id)?.name
            return Self.note(name.map { "\($0) starts on \(Self.dayText(day))" } ?? Self.dayText(day))

        case .clashes(let id, let from, let to):
            let trips = HomeFactsCollector.trips(in: actions.lists, accountScope: SupabaseManager.shared.accountScope, now: actions.now())
                .filter { id == nil || $0.id == id }
            let rows = trips.flatMap { trip in
                trip.clashes.filter { $0.day >= from && $0.day <= to }.map {
                    AskCommandCard.Row(text: "\($0.planName) and \($0.otherName), \(Self.dayText($0.day)) (\(trip.name))",
                                       listID: UUID(uuidString: trip.id))
                }
            }
            return Self.note(rows.isEmpty ? "No clashes in your trip plans" : "Plans that clash", Array(rows.prefix(Self.rowLimit)))

        case .choose(let reason, let candidates):
            let title = switch reason {
            case .list: "Which list?"
            case .date: "Which day?"
            case .split: "One item, or more?"
            case .item: "Which item?"
            case .target: "Which one?"
            }
            return Self.note(title, [], candidates.map { candidate in
                .init(title: buttonTitle(reason, candidate, among: candidates), press: .run(candidate.outcome))
            })

        case .refused(let refusal, let place, let targetID):
            let list = actions.list(targetID)
            var buttons: [AskCommandCard.Button] = []
            switch place {
            case .list, .askOwner:
                buttons.append(list.map { .init(title: "Open \($0.name)", press: .open($0.id)) } ?? .init(title: "Go to Lists", press: .lists))
            case .shareSheet, .members:
                if let list, !InboxKeptList.isKeptPrivate(list) {
                    buttons.append(.init(title: "Share \(list.name)", press: .share(list.id)))
                } else {
                    buttons.append(place == .members ? .init(title: "Go to Folders", press: .groups) : .init(title: "Go to Lists", press: .lists))
                }
            case .balances:
                buttons.append(list.map { .init(title: "Balances for \($0.name)", press: .balances($0.id)) } ?? .init(title: "Go to Lists", press: .lists))
            case .messagingApp:
                break
            }
            return Self.note(AskCommandText.refusal(refusal), [], buttons)

        case .notUnderstood(let reason):
            return Self.note(reason == .alreadySo ? "It's already so." : "ClearList didn't understand that.")
        }
    }

    private func buttonTitle(_ reason: NativeCommand.ChoiceReason, _ candidate: NativeCommand.Candidate,
                             among candidates: [NativeCommand.Candidate]) -> String {
        if reason == .date { return Self.dayText(candidate.label) }
        // Two lists of one name are told apart by how many items each holds, as Home shows them.
        if reason == .list, candidates.filter({ $0.label == candidate.label }).count > 1,
           case .add(let listID, _, _, _) = candidate.outcome, let list = actions.list(listID) {
            return "\(candidate.label) \u{00B7} \(actions.items(of: list).count)"
        }
        // Two items of one name are told apart by their lists.
        if case .tick(let itemID, _) = candidate.outcome, let (_, list) = actions.item(itemID) { return "\(candidate.label), on \(list.name)" }
        if case .setDate(let itemID, _, _, _) = candidate.outcome, let (_, list) = actions.item(itemID) { return "\(candidate.label), on \(list.name)" }
        return candidate.label
    }

    private func recipe(_ id: String) -> Result? {
        guard let recipe = actions.context.askRecipe(id) else { return nil }
        if let list = recipe.list, actions.list(AskActions.id(list.id)) != nil { return .open(list.id) }
        return Self.note(recipe.name, [.init(text: "This recipe isn't on a list.")])
    }

    private func due(_ scope: NativeCommand.DueScope, from: String?, to: String?) -> Result {
        let me = actions.syncEngine.myUserIDForRules
        let now = actions.now()
        let found = actions.lists.flatMap { list in actions.items(of: list).map { (list, $0) } }.filter { list, item in
            guard !item.isChecked, !item.isCrossedOut else { return false }
            switch scope {
            case .assigned:
                if let me, list.isSharedRemotely { return item.assignedToUserID?.lowercased() == me }
                return actions.people(for: list).first { $0.isMe }.map { $0.id == item.assigneeKey } ?? false
            case .overdue:
                return item.dueDate.map { $0 < now } ?? false
            case .due:
                guard let from, let to, let due = item.dueDate else { return false }
                let day = TripTime.localDate(due, zone: .current)
                return day >= from && day <= to
            }
        }.sorted { ($0.1.dueDate ?? .distantFuture) < ($1.1.dueDate ?? .distantFuture) }
        var rows = found.prefix(Self.rowLimit).map { list, item in
            let when = item.dueDate.map { ", due \($0.formatted(date: .abbreviated, time: .omitted))" } ?? ""
            return AskCommandCard.Row(text: "\(item.name) on \(list.name)\(when)", listID: list.id)
        }
        if found.count > rows.count { rows.append(.init(text: "and \(found.count - rows.count) more")) }
        let title = switch scope {
        case .assigned: rows.isEmpty ? "Nothing is assigned to you" : "Assigned to you"
        case .overdue: rows.isEmpty ? "Nothing is overdue" : "Overdue"
        case .due:
            (rows.isEmpty ? "Nothing due " : "Due ") + (from == to ? Self.dayText(from ?? "")
                : "\(Self.dayText(from ?? "")) to \(Self.dayText(to ?? ""))")
        }
        return Self.note(title, rows)
    }
}

extension ModelContext {
    func askRecipe(_ id: String) -> Recipe? {
        guard let id = UUID(uuidString: id) else { return nil }
        return (try? fetch(FetchDescriptor<Recipe>(predicate: #Predicate { $0.id == id })))?.first
    }
}
