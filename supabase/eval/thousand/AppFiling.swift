//
//  AppFiling.swift
//
//  Where the app would offer to put a booking, a link or shopping: not by what it is about, as a plain item (Filing.swift), but
//  by `InboxChoiceModel.make`'s own steps: `BookingShape` with the person's trips, then `DestinationSuggest` with what they
//  usually did with that type of booking. `make` itself takes the app's SwiftData lists, so its steps are repeated here;
//  everything that decides is the app's own code. real.mjs builds it together with Filing.swift, whose people and lists it reads.
//

import Foundation

struct Booking: Decodable {
    var kind: String, type: String, sender: String?, title: String?, place: String?, startDate: String?, shapeInput: ShapeInput?, shapeResult: ShapeResult?
}
/// `earlier`: the filings, by id, that came as a booking too, with the type each had. `trips`: each trip's first and last day, then the names of
/// the lists in it. One step of `make` can't happen here: the server's trip from an earlier booking, as these trips are on the phone only.
struct Ask: Decodable { var me: Person, day: Int, booking: Booking, earlier: [String: String], trips: [String: [String]] }

@main
struct AppFiling {
    static func offers(_ q: Ask) -> [String: Any] {
        var lists = q.me.lists, state = DestinationLearningState(), used: [String: Int] = [:], at: [String: String] = [:]
        func place(_ key: String) -> Destination { Destination(calendar: true, kind: lists.first { $0.key == key }?.kind ?? "list", id: key) }
        for s in q.me.history.sorted(by: { $0.day < $1.day }) {
            switch s.op {
            case "file":
                if let type = q.earlier[s.id!] { state = DestinationLearning.record(state, type: type, sender: nil, choice: place(s.list!), today: s.day) }
                (used[s.list!], at[s.id!]) = (s.day * 86_400, s.list!)
            case "move": used[s.to!] = s.day * 86_400
            case "archive": lists[lists.firstIndex { $0.key == s.list! }!].archived = true
            case "rename": lists[lists.firstIndex { $0.key == s.list! }!].name = s.name!
            default: lists.removeAll { $0.key == s.list! }
            }
        }
        let b = q.booking, dated = b.kind == "trip.add_plans", calendarAvailable = dated && b.startDate != nil
        let groups = Set(lists.filter { $0.kind == "group" }.map(\.key))
        let containers = lists.map { l in
            DestinationContainer(id: l.key, name: l.name, kind: l.kind ?? "list", groupId: l.in.flatMap { groups.contains($0) ? $0 : nil }, editable: l.role != "viewer", archived: l.archived ?? false,
                                 shared: l.by != nil || !(l.shared ?? []).isEmpty, lastUsed: used[l.key] ?? 0, lastDay: l.ends.map { String($0.prefix(10)) })
        }
        var shape: ShapeResult?
        if dated {
            if var input = b.shapeInput {
                input.trips = lists.filter { $0.kind == "trip" && !($0.archived ?? false) }.compactMap { l in
                    q.trips[l.key].map { ShapeTrip(id: l.key, start: $0[0], end: $0[1], places: [l.name] + $0.dropFirst(2)) }
                }
                shape = BookingShape.classify(input)
            } else { shape = b.shapeResult }
        }
        let result = DestinationSuggest.suggest(DestinationInput(type: b.type, title: b.title, place: b.place, sender: b.sender, startDate: b.startDate, shape: shape, containers: containers, learning: state, today: Filing.today(q.day)))
        var seen: Set<Destination> = []
        let shown: [DestinationSuggestion] = result.suggestions.compactMap { s in
            var s = s
            if !calendarAvailable { s.calendar = false }
            if !dated, s.kind == "trip" || s.kind == "newTrip" { return nil }
            guard s.calendar || s.kind != nil, seen.insert(s.destination).inserted else { return nil }
            return s
        }
        let kept = result.preselect && shown.first == result.suggestions.first.map { first in
            var first = first
            if !calendarAvailable { first.calendar = false }
            return first
        }
        let places = shown.filter { $0.id != nil }
        return ["offered": places.compactMap(\.id), "why": places.map(\.reason), "chosen": (kept ? shown.first?.id : nil) ?? NSNull(), "first": shown.first.map { $0.id == nil ? $0.kind ?? "calendar" : "place" } ?? "nothing", "preselected": kept]
    }

    static func main() {
        while let line = readLine() {
            let q = try! JSONDecoder().decode(Ask.self, from: Data(line.utf8))
            print(String(decoding: try! JSONSerialization.data(withJSONObject: offers(q), options: [.sortedKeys]), as: UTF8.self))
            fflush(stdout)
        }
    }
}
