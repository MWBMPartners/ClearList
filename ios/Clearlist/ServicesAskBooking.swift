//
//  ServicesAskBooking.swift
//  Clearlist
//
//  "Move my theatre booking into the London trip" (ClearList V2 G4; BRIEF journey E): a proposal on this device, moved
//  only when the person taps, with an undo. No network and no model. Words are OWNER REVIEW.
//

import Foundation
import SwiftData

extension AskActions {
    /// The card that offers the move, or nil when the words aren't that.
    func bookingMove(_ text: String) -> AskCommandCard? {
        let all = lists
        // Only lists this person may take an item from and trips they may add to.
        let trips = all.filter { $0.isTripNode && !$0.isStop && canEdit($0) }
        var things: [BookingMove.Thing] = []
        for list in all where canEdit(list) && !list.isProject {
            for item in items(of: list) where !item.isCrossedOut && syncEngine.canRemove(item, from: list) {
                let booked = !(item.bookingRef ?? "").isEmpty || item.bookingSaidJSON != nil || item.startAt != nil || item.dayDate != nil
                things.append(.init(id: Self.id(item.id), name: item.name, placeID: Self.id(list.treeRootID), booked: booked))
            }
        }
        guard let match = BookingMove.read(text, things: things, trips: trips.map { .init(id: Self.id($0.id), name: $0.name) }) else { return nil }

        var buttons: [AskCommandCard.Button] = []
        var rows: [AskCommandCard.Row] = []
        let single = match.items.count == 1 && match.trips.count == 1
        for itemID in match.items {
            for tripID in match.trips {
                guard buttons.count < BookingMove.maxChoices, let (item, list) = item(itemID), let trip = list_(tripID),
                      list.treeRootID != trip.id else { continue }
                if single {
                    rows.append(.init(text: "\(item.name), now on \(list.name)", listID: list.id))
                    if let note = moveNotice(item, from: list, to: trip) { rows.append(.init(text: note)) }
                    buttons.append(.init(title: "Move", press: .moveBooking(itemID: itemID, tripID: tripID), prominent: true))
                } else {
                    var label = "\(item.name), from \(list.name)"
                    if match.trips.count > 1 { label += ", to \(trip.name)" }
                    if trip.isSharedRemotely { label += " (shared)" }
                    buttons.append(.init(title: label, press: .moveBooking(itemID: itemID, tripID: tripID)))
                }
            }
        }
        guard !buttons.isEmpty else { return nil }
        let title = single ? "Move it into \(list_(match.trips[0])?.name ?? "the trip")?" : "Which one should move?"
        return AskCommandCard(title: title, rows: rows, buttons: buttons, text: text)
    }

    private func list_(_ id: String) -> ClearList? { list(id) }

    /// What changes for other people, said before the tap.
    private func moveNotice(_ item: ListItem, from: ClearList, to: ClearList) -> String? {
        if to.isSharedRemotely {
            let goes = shown(item, person: people(for: to).contains { $0.id == item.assigneeKey })
            return "Others on \(to.name) will see it" + (goes.isEmpty ? "." : ", with its \(AskCommandText.list(goes)).")
        }
        return from.isSharedRemotely ? "Others on \(from.name) will no longer see it." : nil
    }

    /// The item as it goes to another list: what `moveBooking` copies, and so what the notice names, one description for
    /// both. Everything a booking holds goes; only what belongs to the list it was on stays there.
    static func travelling(_ item: ListItem) -> ListItem {
        let new = ListTemplates.copy(of: item, keepChecked: true)
        new.dueDate = item.dueDate
        new.photoData = item.photoData
        new.mealJSON = nil
        new.mealShoppingJSON = nil
        new.assignedTo = nil
        new.assignedToUserID = nil
        new.travelModeToNext = nil
        return new
    }

    /// What of it the others on a shared list will see, in words. `person`: who has it goes too.
    private func shown(_ item: ListItem, person: Bool) -> [String] {
        let goes = Self.travelling(item)
        let parts: [(Bool, String)] = [
            (!(goes.bookingRef ?? "").isEmpty, "booking reference"),
            (!(goes.notes ?? "").isEmpty, "note"),
            (goes.costMinor != nil || goes.estimatedPrice != nil, "price"),
            (goes.link != nil, "link"),
            (ItemFactsWire.forList(goes.factsJSON) != nil, "details"),
            (goes.startAt != nil || goes.endAt != nil || goes.dayDate != nil, "date and time"),
            (goes.place != nil, "place"),
            (!(goes.cancelByText ?? "").isEmpty, "cancel-by date"),
            (goes.dueDate != nil, "reminder date"),
            (!(goes.recipeSource ?? "").isEmpty, "recipe name"),
            (person, "name of who has it"),
        ]
        return parts.filter(\.0).map(\.1)
    }

    /// The original exactly, for Undo: the copy that travels leaves some of it behind.
    private static func exact(_ item: ListItem) -> ListItem {
        let new = travelling(item)
        (new.dayDate, new.travelModeToNext, new.sortOrder, new.createdAt) = (item.dayDate, item.travelModeToNext, item.sortOrder, item.createdAt)
        (new.mealJSON, new.mealShoppingJSON) = (item.mealJSON, item.mealShoppingJSON)
        (new.assignedTo, new.assignedToUserID) = (item.assignedTo, item.assignedToUserID)
        (new.addedBy, new.addedByUserID, new.checkedByUserID) = (item.addedBy, item.addedByUserID, item.checkedByUserID)
        (new.crossedOutAt, new.crossedOutBy) = (item.crossedOutAt, item.crossedOutBy)
        new.sameItemID = item.sameItemID
        return new
    }

    /// Moves the item as the person said. The same item isn't kept in both places.
    func moveBooking(itemID: String, tripID: String) -> AskApplied {
        guard let (item, source) = item(itemID), let trip = list(tripID), trip.isTripNode else {
            return .closed(AskStep.from(state: "not_found").closedMessage)
        }
        guard canEdit(source), canEdit(trip), syncEngine.canRemove(item, from: source), syncEngine.canAdd(to: trip) else {
            return .closed(AskStep.from(state: "refused").closedMessage)
        }
        let zone = TripTree.zone(of: trip, in: lists)
        let day = item.dayDate ?? item.startAt.map { TripTime.localDate($0, zone: zone) }
            ?? item.dueDate.map { TripTime.localDate($0, zone: .current) }
        let inTrip = day.map { TripTree.tripDays(rootID: trip.id, in: lists).contains($0) } ?? false
        let moved = copy(item, from: source, to: trip, day: inTrip ? day : nil)
        let movedID = Self.id(moved.id), movedRevision = revision(ofItem: movedID)
        let sourceID = Self.id(source.id)
        let original = Self.exact(item)
        ItemPlaces.moveShown(from: item.id, to: moved.id, in: context)
        remove(item, from: source)
        try? context.save()
        var message = "Moved \(moved.name) into \(trip.name)"
        if day != nil && !inTrip { message += ". Its date isn't one of the trip's days, so it has no day there" }
        return .done(AskChange(message: message, listID: trip.id) {
            guard let (item, list) = self.item(movedID), Self.id(list.id) == tripID, self.revision(ofItem: movedID) == movedRevision,
                  let back = self.list(sourceID) else { return "It has changed since, so it was left as it is." }
            guard self.canEdit(back), self.canEdit(list), self.syncEngine.canRemove(item, from: list), self.syncEngine.canAdd(to: back) else {
                return AskStep.undone(state: "refused", kept: 0)
            }
            // Its own copy each time, as one that has been deleted again can't be inserted twice.
            let restored = Self.exact(original)
            self.context.insert(restored)
            back.addItem(restored)
            self.syncEngine.itemAdded(restored, in: back)
            ItemPlaces.moveShown(from: item.id, to: restored.id, in: self.context)
            self.remove(item, from: list)
            try? self.context.save()
            return "Undone."
        })
    }

    private func revision(ofItem id: String) -> String? { revision(of: AskBound(type: "item", id: id, revision: "", shared: false)) }

    private func remove(_ item: ListItem, from list: ClearList) {
        syncEngine.itemWillBeDeleted(item, from: list)
        list.removeItem(item)
        context.delete(item)
    }

    /// The item with everything a booking holds. Who has it goes only between places that person is on.
    private func copy(_ item: ListItem, from source: ClearList, to target: ClearList, day: String?) -> ListItem {
        let new = Self.travelling(item)
        new.sortOrder = target.nextSortOrder
        new.dayDate = day
        if let person = people(for: target).first(where: { $0.id == item.assigneeKey }) { new.assign(to: person) }
        context.insert(new)
        target.addItem(new)
        syncEngine.itemAdded(new, in: target)
        target.markAsUpdated()
        source.markAsUpdated()
        return new
    }
}
