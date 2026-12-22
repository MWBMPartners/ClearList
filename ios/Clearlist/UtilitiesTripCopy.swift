//
//  UtilitiesTripCopy.swift
//  Clearlist
//
//  Copying a finished trip (V2 brief §2.8): from the trip's facts and a new first day, what a copy would contain and
//  what it leaves out, and why. Pure: nothing is written here, and ids come from the caller. Dates move by whole days;
//  a time stays at the same clock time in its stop's zone, across clock changes (`TripTime.instant`'s rule) and leap
//  days. A draft has no field for anything that belongs to the old trip's bookings, money or people, so the writer
//  can't copy it by mistake.
//  Android: `core/features-logic` `TripCopy.kt`, the same answers on ClearlistTests/TripCopyVectors.json.
//

import Foundation

// MARK: - Input

nonisolated struct TripCopyPlace: Codable, Equatable, Sendable {
    var name: String
    var address: String?
    var latitude: Double?
    var longitude: Double?
    var zone: String?
    /// The map provider's id: never copied.
    var providerID: String?
}

nonisolated struct TripCopyItem: Codable, Equatable, Sendable {
    var id: String
    var name: String
    var emoji: String?
    var quantity: Double?
    var unit: String?
    var category: String?
    var notes: String?
    var link: String?
    var day: String?
    /// Seconds since 1970, as `end` and `due`.
    var start: Int?
    var end: Int?
    var durationMinutes: Int?
    var travelModeToNext: String?
    var place: TripCopyPlace?
    var sortOrder: Int?
    /// When to be reminded.
    var due: Int?
    // Read only to say what is left out.
    var bookingRef: String?
    var costMinor: Int?
    var attachments: Int?
    var assigned: Bool?
    var ticked: Bool?
    var crossedOut: Bool?
    var votes: Int?
}

nonisolated struct TripCopyList: Codable, Equatable, Sendable {
    var id: String
    var parentID: String?
    var name: String
    var emoji: String?
    /// The list's `ListType`.
    var type: String?
    /// Its layout is the itinerary one.
    var itinerary: Bool?
    var order: Int?
    var place: TripCopyPlace?
    var firstDay: String?
    var lastDay: String?
    var budgetMinor: Int?
    var currency: String?
    var items: [TripCopyItem]?
}

nonisolated struct TripCopyInput: Codable, Equatable, Sendable {
    var rootID: String
    var newStartDay: String
    var deviceZone: String
    var now: Int
    /// plans, places (ideas), lists (packing and to-do), notes (on plans), budget.
    var parts: [String]
    /// The trip's tree, in any order.
    var lists: [TripCopyList]
    var members: Int?
    var bills: Int?
}

// MARK: - Result

nonisolated struct TripCopyItemDraft: Codable, Equatable, Sendable {
    var id: String
    var sourceID: String
    /// plan, place or listItem.
    var kind: String
    var name: String
    var emoji: String?
    var quantity: Double?
    var unit: String?
    var category: String?
    var notes: String?
    var link: String?
    var day: String?
    var start: Int?
    var end: Int?
    var durationMinutes: Int?
    var travelModeToNext: String?
    var place: TripCopyPlace?
    var sortOrder: Int?
    var due: Int?
}

nonisolated struct TripCopyListDraft: Codable, Equatable, Sendable {
    var id: String
    var sourceID: String
    var parentID: String?
    var name: String
    var emoji: String?
    var type: String?
    var itinerary: Bool
    var order: Int?
    var place: TripCopyPlace?
    var firstDay: String?
    var lastDay: String?
    var budgetMinor: Int?
    var currency: String?
    var items: [TripCopyItemDraft]
}

nonisolated struct TripCopyCounts: Codable, Equatable, Sendable {
    var lists = 0
    var plans = 0
    var places = 0
    var listItems = 0
    var notes = 0
    var budgets = 0
    var reminders = 0
}

nonisolated struct TripCopyLeftOut: Codable, Equatable, Sendable {
    var what: String
    /// oldBooking, oldTrip, people, private, done, past, cancelled, notChosen, tooDeep or tooMany.
    var why: String
    var count: Int
}

nonisolated struct TripCopyResult: Codable, Equatable, Sendable {
    /// ok or refused.
    var status: String
    /// tripNotFound or badStartDay.
    var refusal: String?
    var dayShift: Int?
    var firstDay: String?
    var lastDay: String?
    /// The new root first, parents before children.
    var lists: [TripCopyListDraft]
    var counts: TripCopyCounts
    var leftOut: [TripCopyLeftOut]
}

/// A copied name that still holds a booking reference: the rules leave a field out, but can't take part of a name away.
nonisolated struct TripCopyName: Codable, Equatable, Sendable {
    /// The draft's id, a list's or an item's.
    var id: String
    var sourceID: String
    var name: String
}

// MARK: - The copy

nonisolated enum TripCopy {
    /// `TripLayout.maxDepth` and `maxLists`, repeated so this file needs no model.
    static let maxDepth = 3
    /// Seconds either side of 1970; a time beyond it is damaged and is left behind.
    static let maxTime: UInt = 100_000_000_000
    static let maxLists = 50
    static let checklistTypes: Set<String> = ["packing", "todo", "grocery", "gift"]

    /// A list nested in a trip is a checklist rather than a stop when it isn't an itinerary, or is of another checklist
    /// kind than the trip (a packing list moved into it).
    static func isChecklist(type: String?, itinerary: Bool, tripType: String?) -> Bool {
        !itinerary || (type != tripType && checklistTypes.contains(type ?? ""))
    }

    static func plan(_ input: TripCopyInput, newID: () -> String) -> TripCopyResult {
        func refused(_ why: String) -> TripCopyResult {
            TripCopyResult(status: "refused", refusal: why, lists: [], counts: TripCopyCounts(), leftOut: [])
        }
        var byID: [String: TripCopyList] = [:]
        for list in input.lists where byID[list.id] == nil { byID[list.id] = list }
        guard let root = byID[input.rootID] else { return refused("tripNotFound") }
        guard let newStart = dayIndex(input.newStartDay) else { return refused("badStartDay") }

        var children: [String: [TripCopyList]] = [:]
        for list in byID.values where list.id != root.id {
            if let parent = list.parentID { children[parent, default: []].append(list) }
        }
        for key in children.keys {
            children[key]?.sort { a, b in
                let x = (a.order ?? 0, a.firstDay ?? "9999"), y = (b.order ?? 0, b.firstDay ?? "9999")
                return x != y ? x < y : a.id.utf8.lexicographicallyPrecedes(b.id.utf8)
            }
        }

        func isChecklist(_ list: TripCopyList) -> Bool {
            list.id != root.id && Self.isChecklist(type: list.type, itinerary: list.itinerary == true, tripType: root.type)
        }

        var left: [String: Int] = [:]
        func leave(_ what: String, _ why: String, _ count: Int = 1) {
            if count > 0 { left["\(what)|\(why)", default: 0] += count }
        }

        // Breadth first from the root: each list once, whatever cycles the data holds.
        struct Node { var list: TripCopyList; var depth: Int; var zone: TimeZone; var excluded: String? }
        // Named zones only, the ones both platforms read alike ("EST" and "+05:00" don't).
        func named(_ name: String?) -> TimeZone? { name.flatMap { BookingShape.isZone($0) ? TimeZone(identifier: $0) : nil } }
        let device = named(input.deviceZone) ?? .gmt
        func zone(_ list: TripCopyList, _ inherited: TimeZone) -> TimeZone {
            named(list.place?.zone) ?? inherited
        }
        var queue = [Node(list: root, depth: 1, zone: zone(root, device), excluded: nil)]
        var seen: Set<String> = [root.id]
        var index = 0, kept = 0
        let parts = Set(input.parts)
        while index < queue.count {
            var node = queue[index]
            if node.excluded == nil {
                if node.depth > maxDepth {
                    node.excluded = "tooDeep"
                } else if isChecklist(node.list), !parts.contains("lists") {
                    node.excluded = "notChosen"
                } else if kept >= maxLists {
                    node.excluded = "tooMany"
                } else {
                    kept += 1
                }
                queue[index] = node
            }
            for child in children[node.list.id] ?? [] where seen.insert(child.id).inserted {
                queue.append(Node(list: child, depth: node.depth + 1, zone: zone(child, node.zone), excluded: node.excluded))
            }
            index += 1
        }

        let itinerary = queue.filter { !isChecklist($0.list) }.map(\.list)
        let oldDays = itinerary.flatMap { [$0.firstDay, $0.lastDay] + ($0.items ?? []).map(\.day) }.compactMap(dayIndex)
        let shift = oldDays.min().map { newStart - $0 }
        func moved(_ day: String?) -> String? {
            guard let shift, let day else { return nil }
            // Nil past year 9999 or before 0: the platforms write those differently.
            return TripTime.addingDays(shift, to: day).flatMap { TripTime.parseDay($0) == nil ? nil : $0 }
        }
        /// The same clock time in the zone, `shift` days on.
        func moved(_ instant: Int?, _ zone: TimeZone) -> Int? {
            guard shift != nil, let instant, instant.magnitude <= maxTime,
                  let day = moved(TripTime.localDate(epoch: instant, zone: zone)),
                  let next = TripTime.instant(day: day, minute: TripTime.minuteOfDay(epoch: instant, zone: zone), zone: zone)
            else { return nil }
            return TripTime.epoch(next)
        }

        let references = references(queue.map(\.list))
        func quotesAReference(_ text: String) -> Bool { quotes(references, text) }

        var counts = TripCopyCounts()
        var drafts: [TripCopyListDraft] = []
        var newIDs: [String: String] = [:]
        func place(_ place: TripCopyPlace?) -> TripCopyPlace? {
            guard var place else { return nil }
            if place.providerID != nil {
                leave("providerIDs", "oldTrip")
                place.providerID = nil
            }
            return place
        }

        for node in queue {
            let list = node.list
            let checklist = isChecklist(list)
            if let why = node.excluded {
                leave("lists", why)
                leave("listItems", why, list.items?.count ?? 0)
                continue
            }
            let id = newID()
            newIDs[list.id] = id
            var draft = TripCopyListDraft(
                id: id, sourceID: list.id, parentID: list.id == root.id ? nil : list.parentID.flatMap { newIDs[$0] }, name: list.name,
                emoji: list.emoji, type: list.type, itinerary: list.itinerary == true, order: list.order, place: place(list.place),
                items: [])
            if !checklist {
                draft.firstDay = moved(list.firstDay)
                draft.lastDay = moved(list.lastDay)
            }
            if list.budgetMinor != nil {
                if parts.contains("budget") {
                    draft.budgetMinor = list.budgetMinor
                    draft.currency = list.currency
                    counts.budgets += 1
                } else {
                    leave("budgets", "notChosen")
                }
            }
            let items = (list.items ?? []).sorted { a, b in
                let x = (a.day ?? "9999", a.sortOrder ?? 0), y = (b.day ?? "9999", b.sortOrder ?? 0)
                return x != y ? x < y : a.id.utf8.lexicographicallyPrecedes(b.id.utf8)
            }
            for item in items {
                let kind = checklist ? "listItem" : item.day == nil ? "place" : "plan"
                let what = kind == "listItem" ? "listItems" : kind == "place" ? "places" : "plans"
                if !checklist {
                    if item.crossedOut == true {
                        leave(what, "cancelled")
                        continue
                    }
                    if !parts.contains(what) {
                        leave(what, "notChosen")
                        continue
                    }
                }
                let booked = !(item.bookingRef ?? "").isEmpty
                if booked { leave("bookingReferences", "oldBooking") }
                if item.costMinor != nil { leave("prices", "oldBooking") }
                leave("attachments", "oldBooking", item.attachments ?? 0)
                leave("votes", "people", item.votes ?? 0)
                if item.assigned == true { leave("assignments", "people") }
                if item.ticked == true { leave("ticks", "done") }

                var copy = TripCopyItemDraft(
                    id: newID(), sourceID: item.id, kind: kind, name: item.name, emoji: item.emoji, quantity: item.quantity,
                    unit: item.unit, category: item.category, travelModeToNext: item.travelModeToNext, place: place(item.place),
                    sortOrder: item.sortOrder)
                if let notes = item.notes {
                    if booked || quotesAReference(notes) {
                        leave("notes", "oldBooking")
                    } else if !checklist, !parts.contains("notes") {
                        leave("notes", "notChosen")
                    } else {
                        copy.notes = notes
                        if !checklist { counts.notes += 1 }
                    }
                }
                if let link = item.link {
                    if booked || quotesAReference(link) { leave("links", "oldBooking") } else { copy.link = link }
                }
                if kind == "plan" {
                    copy.day = moved(item.day)
                    copy.start = moved(item.start, node.zone)
                    copy.durationMinutes = item.durationMinutes
                    if let start = copy.start, let from = item.start, let end = item.end, end.magnitude <= maxTime {
                        let next = moved(end, node.zone) ?? start
                        // A clock change can turn a short plan inside out: then it keeps its length.
                        copy.end = next >= start ? next : start + (end - from)
                    }
                }
                if let due = item.due {
                    if let next = moved(due, node.zone), next > input.now {
                        copy.due = next
                        counts.reminders += 1
                    } else {
                        leave("reminders", "past")
                    }
                }
                switch kind {
                case "plan": counts.plans += 1
                case "place": counts.places += 1
                default: counts.listItems += 1
                }
                draft.items.append(copy)
            }
            drafts.append(draft)
        }
        counts.lists = drafts.count
        leave("members", "people", input.members ?? 0)
        leave("bills", "private", input.bills ?? 0)

        let days = drafts.flatMap { [$0.firstDay, $0.lastDay] + $0.items.map(\.day) }.compactMap { $0 }.sorted()
        let leftOut = left.map { key, count in
            let pair = key.split(separator: "|")
            return TripCopyLeftOut(what: String(pair[0]), why: String(pair[1]), count: count)
        }.sorted { ($0.what, $0.why) < ($1.what, $1.why) }
        return TripCopyResult(status: "ok", dayShift: shift, firstDay: days.first, lastDay: days.last, lists: drafts, counts: counts,
                              leftOut: leftOut)
    }

    /// The lists' and items' names in `result` that hold one of the trip's booking references, for the preview to point out.
    static func namesWithReferences(_ input: TripCopyInput, _ result: TripCopyResult) -> [TripCopyName] {
        let references = references(input.lists)
        return result.lists.flatMap { list in
            [TripCopyName(id: list.id, sourceID: list.sourceID, name: list.name)]
                + list.items.map { TripCopyName(id: $0.id, sourceID: $0.sourceID, name: $0.name) }
        }.filter { quotes(references, $0.name) }
    }

    /// Short ones are left out: "12" is in too many names.
    private static func references(_ lists: [TripCopyList]) -> [String] {
        lists.flatMap { $0.items ?? [] }.compactMap { squashed($0.bookingRef) }.filter { $0.unicodeScalars.count >= 5 }
    }

    private static func quotes(_ references: [String], _ text: String) -> Bool {
        let text = squashed(text) ?? ""
        return references.contains { text.range(of: $0, options: .literal) != nil }
    }

    private static func dayIndex(_ day: String?) -> Int? {
        day.flatMap(TripTime.parseDay).map { TripTime.daysFromCivil($0.0, $0.1, $0.2) }
    }

    /// Letters and digits, upper case with no accents, to find a reference however it was typed.
    private static func squashed(_ text: String?) -> String? {
        var kept = String.UnicodeScalarView()
        for scalar in (text ?? "").uppercased().decomposedStringWithCanonicalMapping.unicodeScalars {
            switch scalar.properties.generalCategory {
            case .uppercaseLetter, .lowercaseLetter, .titlecaseLetter, .modifierLetter, .otherLetter,
                 .decimalNumber, .letterNumber, .otherNumber:
                kept.append(scalar)
            default:
                continue
            }
        }
        return kept.isEmpty ? nil : String(kept)
    }
}
