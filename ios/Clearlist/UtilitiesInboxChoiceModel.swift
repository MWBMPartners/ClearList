//
//  UtilitiesInboxChoiceModel.swift
//  Clearlist
//
//  What the review screen offers for one proposed item (API_CONTRACT §15.1, A10): the places on this device, the
//  suggestion and whether it may be preselected. Built on the device from `BookingShape` (with every trip the person
//  has), `DestinationSuggest` and what they usually choose. A suggestion files nothing.
//

import Foundation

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
    var shape: ShapeResult?
    /// The level set for this type (§15.5).
    var level: String?

    /// Where the picker's calendar switch starts for `start`: off when the person asked to be asked (§15.5).
    func calendarStartsOn(_ start: Destination?) -> Bool { start?.calendar ?? (level != "ask" && calendarAvailable) }

    /// Nothing is preselected, or even shown, when the person asked to be asked.
    var suggestion: DestinationSuggestion? { level == "ask" ? nil : suggestions.first }

    func name(_ id: String?) -> String? {
        guard let id, let container = containers.first(where: { $0.id == id }) else { return nil }
        if let group = container.groupId, let parent = containers.first(where: { $0.id == group })?.name {
            return "\(parent) \u{203A} \(container.name)"
        }
        return container.name
    }

    func title(_ destination: Destination) -> String {
        InboxDestinationText.title(destination, name: name(destination.id), newTripName: newTripName)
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

    static func make(action: InboxActionRow, store: InboxStore, details: InboxJSON?, now: Date = Date()) -> InboxChoiceModel {
        let type = store.itemType(of: action)
        return make(action: action, details: details, places: store.places(), type: type, sender: store.sender(of: action),
                    learning: store.learning.state, level: store.levels[type],
                    calendarAvailable: !store.calendarDrafts(for: action).isEmpty, now: now)
    }
}
