//
//  UtilitiesInboxChoiceModel.swift
//  Clearlist
//
//  What the review screen offers for one proposed item (API_CONTRACT §15.1, A10): the places on this device, the
//  suggestion and whether it may be preselected. Built on the device from `BookingShape` (with every trip the person
//  has), `DestinationSuggest` and what they usually choose. A suggestion files nothing.
//

import Foundation
import SwiftData

@MainActor
struct InboxChoiceModel {
    var details: InboxDetails?
    /// A booking, which alone can go in the calendar or on a trip.
    var dated = false
    var containers: [DestinationContainer] = []
    var suggestions: [DestinationSuggestion] = []
    var preselect = false
    /// The calendar can be chosen: a dated item with a date to put in it.
    var calendarAvailable = false
    var newTripName: String?
    /// What a new list for this could be called (`item.save` only): none of the person's fits it.
    var newListName: String?
    var shape: ShapeResult?
    /// The level set for this type (§15.5).
    var level: String?
    /// A thing kept as an item may go on a trip without a date of its own.
    var takesTrips = false
    /// Why the first suggestion may or may not be chosen for the person (`item.save` only).
    var check: DestinationCheck?

    /// Where the picker's calendar switch starts for `start`: off when the person asked to be asked (§15.5).
    func calendarStartsOn(_ start: Destination?) -> Bool { start?.calendar ?? (level != "ask" && calendarAvailable) }

    /// Nothing is preselected, or even shown, when the person asked to be asked.
    var suggestion: DestinationSuggestion? { level == "ask" || newListName != nil ? nil : suggestions.first }

    /// The suggested place, or a list to make. `newList` is only this app's word: the list is made before anything is sent.
    var offered: Destination? { newListName == nil ? suggestion?.destination : Self.newList }
    static let newList = Destination(calendar: false, kind: "newList", id: nil)

    func name(_ id: String?) -> String? {
        guard let id, let container = containers.first(where: { $0.id == id }) else { return nil }
        if let group = container.groupId, let parent = containers.first(where: { $0.id == group })?.name {
            return "\(parent) \u{203A} \(container.name)"
        }
        return container.name
    }

    func title(_ destination: Destination) -> String {
        InboxDestinationText.title(destination, name: name(destination.id), newTripName: newTripName, newListName: newListName)
    }

    static func make(action: InboxActionRow, details json: InboxJSON?, places: InboxPlaces, type: String, sender: String?,
                     learning: DestinationLearningState, level: String?, calendarAvailable: Bool,
                     now: Date = Date()) -> InboxChoiceModel {
        let details = InboxDetails(json)
        let dated = action.isDatedItem
        var model = InboxChoiceModel(details: details, dated: dated, containers: places.containers, level: level)
        model.calendarAvailable = dated && calendarAvailable
        let plans = action.plansPayload["plans"]?.array ?? []
        model.newTripName = action.payload["new_trip"]?["title"]?.string ?? plans.first?["title"]?.string
        if dated {
            // The app's own engine with all the person's trips; the server's answer only if it can't run.
            if var input = details?.shapeInput {
                input.trips = places.shapeTrips
                model.shape = BookingShape.classify(input)
            } else {
                model.shape = details?.shapeResult
            }
        }
        let first = plans.first
        let result = DestinationSuggest.suggest(DestinationInput(
            type: type, title: first?["title"]?.string ?? action.payload["title"]?.string, place: first?["place"]?.string,
            sender: sender, startDate: (first?["starts_at"]?.string ?? first?["start_date"]?.string).map { String($0.prefix(10)) },
            shape: model.shape, containers: model.containers, learning: learning,
            today: TripTime.localDate(now, zone: .autoupdatingCurrent)))
        var suggestions = result.suggestions
        var preselect = result.preselect
        // The server reuses an earlier import's trip for a related booking.
        if dated, suggestions.first?.reason != "learned", let trip = action.payload["new_ids"]?["trip"]?.string?.lowercased(),
           let container = DestinationSuggest.eligible(model.containers).first(where: { $0.id == trip && $0.kind == "trip" }) {
            let earlier = DestinationSuggestion(calendar: model.calendarAvailable, kind: "trip", id: trip, reason: "earlierBooking")
            suggestions.removeAll { $0.kind == "trip" && $0.id == trip }
            suggestions.insert(earlier, at: 0)
            preselect = container.shared != true
        }
        var seen: Set<Destination> = []
        model.suggestions = suggestions.compactMap { suggestion in
            var suggestion = suggestion
            if !model.calendarAvailable { suggestion.calendar = false }
            // Only bookings go on a trip; a link or a shopping item goes on a list, group or project.
            if !dated, suggestion.kind == "trip" || suggestion.kind == "newTrip" { return nil }
            guard suggestion.calendar || suggestion.kind != nil, seen.insert(suggestion.destination).inserted else { return nil }
            return suggestion
        }
        model.preselect = preselect && level != "ask" && model.suggestions.first == suggestions.first.map { first in
            var first = first
            if !model.calendarAvailable { first.calendar = false }
            return first
        }
        return model
    }

    /// For `item.save`: what the thing means and where its capture was started decide, never a list's name alone.
    static func makeItem(action: InboxActionRow, places: InboxPlaces, origin: InboxJSON?, belongs: [String]? = nil, choice: ReadingChoice? = nil,
                         learning: DestinationLearningState, memory: FilingMemory = FilingMemory(), now: Date = Date()) -> InboxChoiceModel {
        // "Kept for later" is offered by itself, never as a place among the lists.
        let kept = InboxKeptList.id(for: places.scope).uuidString.lowercased()
        var model = InboxChoiceModel(containers: places.containers.filter { $0.id != kept })
        model.takesTrips = true
        let facts = InboxFacts.read(action.applyPayload["facts"])
        let title = action.applyPayload["title"]?.string
        let started = origin.flatMap { origin -> Destination? in
            guard let kind = origin["kind"]?.string, kind != "item", let id = origin["id"]?.string else { return nil }
            return Destination(calendar: false, kind: kind, id: id.lowercased())
        }
        let ids = Set(DestinationSuggest.eligible(model.containers).filter { $0.kind != "group" }.map(\.id))
        let profiles = profiles(places, ids: ids, memory: memory)
        var input = DestinationInput(
            type: DestinationItemType.notSure.rawValue, title: title, containers: model.containers, learning: learning,
            today: TripTime.localDate(now, zone: .autoupdatingCurrent),
            capture: CaptureContext(meaning: CaptureMeaning(facts, title: title, belongs: belongs), startedIn: started,
                                    rules: memory.rules.map(\.rule), profiles: profiles, account: places.scope,
                                    learned: MeaningLearningState(account: places.scope, state: memory.meaning), choice: choice))
        var result = DestinationSuggest.suggest(input)
        if let meaning = input.capture?.meaning, !result.suggestions.contains(where: { $0.id != nil && $0.reason != "recent" }) {
            // Nothing finds a list: one whose words mean about the same may be offered, last.
            input.capture?.alike = WordMeaning.alike(meaning, places.lists.compactMap { list in
                let id = list.id.uuidString.lowercased()
                guard ids.contains(id) else { return nil }
                return WordMeaning.Words(id: id, name: list.name, purpose: list.purpose,
                                         items: list.items.filter { !$0.isDeleted }.sorted { $0.createdAt > $1.createdAt }.prefix(WordMeaning.maxItems).map(\.name))
            })
            result = DestinationSuggest.suggest(input)
        }
        if !result.suggestions.contains(where: { $0.id != nil && $0.reason != "recent" }), let word = belongs?.first,
           !model.containers.contains(where: { $0.name.caseInsensitiveCompare(word) == .orderedSame }) {
            model.newListName = word.prefix(1).uppercased() + word.dropFirst()
        }
        model.check = result.check
        model.suggestions = result.suggestions.filter { $0.kind != nil && $0.kind != "newTrip" && !$0.calendar }
        model.preselect = result.preselect && model.suggestions.first == result.suggestions.first
        return model
    }

    /// What each of those lists is about, from what is in it, the items the person placed themselves and what those would be
    /// kept under. An item counts for the list it is on now.
    static func profiles(_ places: InboxPlaces, ids: Set<String>, memory: FilingMemory) -> [ListProfile] {
        let since = Habit.since(memory.chosen)
        return places.lists.compactMap { list in
            let id = list.id.uuidString.lowercased()
            guard ids.contains(id) else { return nil }
            let items = list.items.filter { !$0.isDeleted }.sorted { $0.createdAt > $1.createdAt }.prefix(ListPurpose.maxItems)
                .map { item in
                    let details = item.details
                    // A row that only shows an item, or a copy of it in a shared list, stands for that item.
                    let held = [item.id, item.sameItemID].compactMap { $0?.uuidString.lowercased() }.first { since[$0] != nil }
                    return PurposeItem(title: item.name, type: details.type, concepts: details.concepts,
                                       chosen: held != nil, belongs: held.flatMap { memory.belongs?[$0] }, since: held.flatMap { since[$0] })
                }
            return ListPurpose.profile(id: id, name: list.name, purpose: list.purpose, kindWords: list.listType.everydayWords, items: items,
                                       about: memory.about?.words(for: id, named: list.name))
        }
    }

    static func make(action: InboxActionRow, store: InboxStore, details: InboxJSON?, now: Date = Date()) -> InboxChoiceModel {
        var model = made(action: action, store: store, details: details, now: now)
        if !model.dated, model.level != "ask", let usual = store.usual(for: action) { model.lead(with: usual) }
        return model
    }

    /// Where the last things like it went comes first, but for where it was started and a rule of the person's own.
    mutating func lead(with usual: FilingPatterns.Found) {
        guard let place = Destination(place: usual.place),
              let container = DestinationSuggest.eligible(containers).first(where: { $0.id == place.id && $0.kind == place.kind }) else { return }
        suggestions.removeAll { $0.destination == place && $0.reason != "startedHere" && $0.reason != "rule" }
        let first = suggestions.prefix { $0.reason == "startedHere" || $0.reason == "rule" }.count
        if first > 0, suggestions.first?.destination == place { return }
        suggestions.insert(DestinationSuggestion(calendar: false, kind: place.kind, id: place.id, reason: "pattern", count: usual.run,
                                                 words: [usual.pattern.words(.library)]), at: first)
        suggestions = Array(suggestions.prefix(DestinationSuggest.maxSuggestions))
        newListName = nil
        // Two alike is a hint, three a habit. A list others see is never chosen for the person.
        if first == 0 { preselect = usual.run > FilingPatterns.hint && container.shared != true }
    }

    private static func made(action: InboxActionRow, store: InboxStore, details: InboxJSON?, now: Date) -> InboxChoiceModel {
        if action.kind == "item.save" {
            let row = store.importRow(action.importID), subject = row?.subject(of: action), places = store.places()
            return makeItem(action: action, places: places, origin: row?.origin,
                            belongs: subject?["belongs"]?.array?.compactMap(\.string), choice: ListAboutReader.shared.choice(subject?["choice"], places),
                            learning: store.learning.state, memory: store.filingMemory.memory, now: now)
        }
        let type = store.itemType(of: action)
        return make(action: action, details: details, places: store.places(), type: type, sender: store.sender(of: action),
                    learning: store.learning.state, level: store.levels[type],
                    calendarAvailable: !store.calendarDrafts(for: action).isEmpty, now: now)
    }
}
