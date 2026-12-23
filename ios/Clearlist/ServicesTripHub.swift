//
//  ServicesTripHub.swift
//  Clearlist
//
//  The trip hub's storage (V2 P7-1 to P7-4; docs/clearlist-v2/ARCHITECTURE.md A11, API_CONTRACT §18): reads a trip's lists
//  into the facts the pure rules take (`TripHub`, `BookingPlan`, `TripCopy`, `StayDraft`) and writes back what the person
//  accepted. Screens call these and nothing else; each write saves, or changes nothing. Only V2 screens may call them.
//  Android: `core/data` `TripHubRepository.kt`.
//

import Foundation
import SwiftData

extension ClearList {
    /// How many people go on this trip, 1 to 99.
    var tripTravellers: Int? {
        get { SyncedTrip(self).travellers }
        set {
            let value = newValue.map { min(max($0, 1), 99) } ?? (travellers == nil ? nil : 0)
            if value != travellers { travellers = value }
        }
    }

    /// The trip's budget. One that is out of bounds (`ServerBounds.cost`, more than nothing) is refused: it stays as it was.
    var tripBudget: TripHubMoney? {
        get {
            let trip = SyncedTrip(self)
            return trip.budgetMinor.map { TripHubMoney(minor: $0, currency: trip.budgetCurrency) }
        }
        set {
            let next = SyncedTrip(travellers: nil, stayDraft: nil, budgetMinor: newValue?.minor, budgetCurrency: newValue?.currency)
            guard (next.budgetMinor == nil) == (newValue == nil) else { return }
            let minor = next.budgetMinor ?? (projectBudgetMinor == nil ? nil : 0)
            if minor != projectBudgetMinor { projectBudgetMinor = minor }
            if next.budgetCurrency != projectBudgetCurrency { projectBudgetCurrency = next.budgetCurrency }
        }
    }
}

// MARK: - Facts

@MainActor
enum TripHubFacts {
    static func id(_ uuid: UUID) -> String { uuid.uuidString.lowercased() }

    /// A list in the trip that is a checklist, not a stop: a packing, to-do, shopping or gift list (`TripCopy`'s rule).
    static func isChecklist(_ list: ClearList, of root: ClearList) -> Bool {
        list.id != root.id && TripCopy.isChecklist(type: list.listType.rawValue, itinerary: list.isItinerary,
                                                   tripType: root.listType.rawValue)
    }

    /// The trip and its stops, without its checklists.
    static func nodes(_ root: ClearList, in lists: [ClearList]) -> [ClearList] {
        TripTree.tree(rootID: root.id, in: lists).filter { !isChecklist($0, of: root) }
    }

    /// The trip's packing lists. A trip that is itself of type packing has none: its stops look the same.
    static func packingLists(_ root: ClearList, in lists: [ClearList]) -> [ClearList] {
        TripTree.tree(rootID: root.id, in: lists).filter { $0.listType == .packing && isChecklist($0, of: root) }
    }

    /// What is on those lists, crossed-out items aside; nil without a packing list.
    static func packing(_ root: ClearList, in lists: [ClearList]) -> TripHubPacking? {
        let packing = packingLists(root, in: lists)
        guard !packing.isEmpty else { return nil }
        let items = packing.flatMap(TripPlanEdits.plans(of:)).filter { !$0.isCrossedOut }
        return TripHubPacking(left: items.filter(\.isOpen).count, total: items.count)
    }

    /// The plans on days still to come that overlap (`TripDayRows`), for Home and the hub alike.
    static func clashes(_ root: ClearList, in lists: [ClearList], now: Date) -> [HomeTripFact.Clash] {
        TripTree.tree(rootID: root.id, in: lists).flatMap { stop -> [HomeTripFact.Clash] in
            let today = TripTime.localDate(now, zone: TripTree.zone(of: stop, in: lists))
            return TripTree.days(of: stop, in: lists).filter { $0 >= today }.flatMap { day -> [HomeTripFact.Clash] in
                let plans = TripPlanEdits.plans(of: stop, on: day).filter { !$0.isChecked }
                let names = Dictionary(plans.map { ($0.id.uuidString, $0.name) }, uniquingKeysWith: { first, _ in first })
                return TripDayRows.overlapping(plans.map(TripPlanEdits.rowPlan)).map { planID, other in
                    .init(stopID: id(stop.id), day: day, planID: planID.lowercased(), planName: names[planID] ?? "", otherName: other)
                }
            }
        }
    }

    /// What `SavedPlaces.rows` takes: the trip's and its stops' ideas, their plans with a place, and its checklists' items
    /// with a place.
    static func savedPlaces(_ root: ClearList, in lists: [ClearList]) -> [SavedPlaces.Entry] {
        TripTree.tree(rootID: root.id, in: lists).flatMap { list -> [SavedPlaces.Entry] in
            let checklist = isChecklist(list, of: root)
            let days = Set(checklist ? [] : TripTree.days(of: list, in: lists))
            return TripPlanEdits.plans(of: list).compactMap { item -> SavedPlaces.Entry? in
                let place = item.place
                let day = item.dayDate.flatMap { days.contains($0) ? $0 : nil }
                let idea = !checklist && day == nil
                guard idea || place != nil else { return nil }
                return SavedPlaces.Entry(id: id(item.id), name: item.name, placeName: place?.name, lat: place?.latitude,
                                         lng: place?.longitude, mapsID: place?.appleMapsID, day: day,
                                         list: checklist ? list.name : nil, crossedOut: item.isCrossedOut)
            }
        }
    }

    /// What `TripHub.make` takes. `bills` are those the trip's bills list shows (`TripBills.scope`).
    static func input(_ root: ClearList, in lists: [ClearList], bills: [BillSnapshot] = [], now: Date = Date()) -> TripHubInput {
        let days = TripTree.tripDays(rootID: root.id, in: lists)
        return TripHubInput(
            today: TripTime.localDate(now, zone: TripTree.zone(of: root, in: lists)), now: TripTime.epoch(now),
            startDay: days.first, endDay: days.last,
            // A checklist's items aren't plans, unless someone gave one a day or a booking reference.
            plans: TripTree.tree(rootID: root.id, in: lists).flatMap { list -> [ListItem] in
                let items = TripPlanEdits.plans(of: list)
                return isChecklist(list, of: root) ? items.filter { $0.dayDate != nil || $0.bookingRef != nil } : items
            }.map(plan),
            clashes: clashes(root, in: lists, now: now).map {
                TripHubClash(planID: $0.planID, day: $0.day, planName: $0.planName, otherName: $0.otherName)
            },
            packing: packing(root, in: lists), budgets: root.tripBudget.map { [$0] } ?? [],
            bills: bills.map { TripHubMoney(minor: BillMath.split($0.input).map { Int($0.total) }, currency: $0.currency) })
    }

    /// What `TripTravel.make` takes: the stops and the plans, each day read in its stop's zone.
    static func travel(_ root: ClearList, in lists: [ClearList], now: Date = Date()) -> TripTravelInput {
        let nodes = nodes(root, in: lists)
        let stops = nodes.filter { $0.id != root.id }.map { stop in
            let days = TripTree.days(of: stop, in: lists)
            return TripTravelStop(name: stop.name, place: stop.placeName, first: days.first, last: days.last)
        }
        let plans = nodes.flatMap { stop -> [TripTravelPlan] in
            let zone = TripTree.zone(of: stop, in: lists)
            return TripPlanEdits.plans(of: stop).map { item in
                TripTravelPlan(id: id(item.id), name: item.name, kind: item.bookingSaid?.facts.type, day: item.dayDate,
                               start: item.startAt.map(TripTime.epoch), endDay: item.endAt.map { TripTime.localDate($0, zone: zone) },
                               end: item.endAt.map(TripTime.epoch), cancelled: item.isCrossedOut)
            }
        }
        return TripTravelInput(today: TripTime.localDate(now, zone: TripTree.zone(of: root, in: lists)), stops: stops, plans: plans)
    }

    private static func plan(_ item: ListItem) -> TripHubPlan {
        let isStay = item.name.hasPrefix(StayPlanNames.checkIn) || item.name.hasPrefix(StayPlanNames.checkOut)
        return TripHubPlan(id: id(item.id), name: item.name, day: item.dayDate, start: item.startAt.map(TripTime.epoch),
                           booking: isStay || item.bookingSaid != nil || item.cancelBy != nil, bookingRef: item.bookingRef,
                           hasPlace: item.placeName?.isEmpty == false, done: item.isChecked, cancelled: item.isCrossedOut,
                           cancelBy: item.cancelBy?.by.text, costMinor: item.costMinor, currency: item.currency)
    }
}

// MARK: - Packing

@MainActor
enum TripPacking {
    /// Adds a packing list to the trip. Nil, with nothing changed, when this person can't shape the trip, it is full, or it
    /// is of type packing itself. An existing list joins through `TripTreeEdits.moveIntoTrip` and keeps its type.
    static func addList(to root: ClearList, in lists: [ClearList], context: ModelContext) throws -> ClearList? {
        guard root.listType != .packing,
              let list = TripTreeEdits.addStop(named: "Packing", place: nil, firstDay: nil, lastDay: nil, under: root, lists: lists,
                                               in: context) else { return nil }
        list.listType = .packing
        list.emoji = "🧳"
        try saveOrRollBack(context)
        SharedListSyncEngine.shared.treeListAdded(list)
        return list
    }
}

@MainActor
private func saveOrRollBack(_ context: ModelContext) throws {
    do { try context.save() } catch { context.undoUnsaved(); throw error }
}

// MARK: - Bookings

/// A new message about a booking against its plan. For a stay, `item` is its check-in plan (`checkIn(for:)`).
@MainActor
enum TripBookingEdits {
    /// The check-in plan of the stay a check-out plan ends, else the plan itself.
    static func checkIn(for item: ListItem, in lists: [ClearList]) -> ListItem {
        guard item.name.hasPrefix(StayPlanNames.checkOut), let day = item.dayDate else { return item }
        let name = StayPlanNames.checkIn + item.name.dropFirst(StayPlanNames.checkOut.count)
        return siblings(item, in: lists).filter { $0.name == name && ($0.dayDate ?? "9999") < day }
            .max { ($0.dayDate ?? "") < ($1.dayDate ?? "") } ?? item
    }

    /// The check-out plan that ends this check-in's stay.
    static func checkOut(of item: ListItem, in lists: [ClearList]) -> ListItem? {
        guard item.name.hasPrefix(StayPlanNames.checkIn), let day = item.dayDate else { return nil }
        let name = StayPlanNames.checkOut + item.name.dropFirst(StayPlanNames.checkIn.count)
        return siblings(item, in: lists).filter { $0.name == name && ($0.dayDate ?? "") > day }
            .min { ($0.dayDate ?? "") < ($1.dayDate ?? "") }
    }

    /// The plan and what the message says, for `BookingPlan.compare`. `said` is what the last one said, from the inbox
    /// (its `booking` and `sent_at`, §15.1); nil reads what this device kept.
    static func input(_ item: ListItem, captured: BookingFacts, sentAt: Int?, said: BookingSaid? = nil, cancels: Bool = false,
                      zoneAssumed: Bool = false, in lists: [ClearList]) -> BookingPlanInput {
        let said = said ?? item.bookingSaid
        return BookingPlanInput(plan: read(item, in: lists), zone: zone(item, in: lists).identifier, said: said?.facts, saidAt: said?.sentAt,
                                captured: captured, capturedAt: sentAt, cancelled: item.isCrossedOut, cancels: cancels, zoneAssumed: zoneAssumed)
    }

    /// Writes the changes the person accepted, each only where the plan still holds the value it replaces, and saves. The
    /// person's other plans are not moved. `place` is the new place looked up; without it only its name is kept, on this
    /// device, because the old place's position no longer fits. `remembers` keeps what the message said on the plan: false
    /// when the inbox filed it, as the inbox keeps its own.
    @discardableResult
    static func accept(_ changes: [BookingFieldChange], _ input: BookingPlanInput, on item: ListItem, place: Place? = nil,
                       remembers: Bool, in lists: [ClearList], context: ModelContext) throws -> BookingEdit {
        var input = input
        input.plan = read(item, in: lists)
        input.cancelled = item.isCrossedOut
        let edit = BookingPlan.accept(changes, input)
        write(edit, to: item, end: checkOut(of: item, in: lists), place: place, in: lists)
        if remembers { item.bookingSaid = BookingSaid(facts: input.captured, sentAt: input.capturedAt) }
        try saveOrRollBack(context)
        return edit
    }

    /// The booking was cancelled: its plans are crossed out, never deleted. A plan already ticked is left.
    static func cancel(_ item: ListItem, myName: String?, in lists: [ClearList], context: ModelContext) throws {
        for plan in [item, checkOut(of: item, in: lists)].compactMap({ $0 }) where !plan.isCrossedOut {
            plan.setCrossedOut(true, by: plan.list?.isSharedRemotely == true ? myName : nil)
            plan.list?.markAsUpdated()
        }
        try saveOrRollBack(context)
    }

    static func read(_ item: ListItem, in lists: [ClearList]) -> BookedPlan {
        let out = checkOut(of: item, in: lists)
        let until = InboxPlanRecord.untilDay(item.notes)
        let end = out == nil ? (item.endAt ?? (item.durationMinutes == nil ? nil : item.planEnd)) : out?.startAt
        return BookedPlan(name: item.name, day: item.dayDate, start: item.startAt.map(TripTime.epoch),
                          end: end.map(TripTime.epoch), endDay: out == nil ? until : end == nil ? out?.dayDate : nil,
                          endIsOwnPlan: out != nil, hasNotes: item.notes?.isEmpty == false && until == nil,
                          place: item.placeName, bookingRef: item.bookingRef, costMinor: item.costMinor, currency: item.currency,
                          cancelBy: item.cancelByText?.isEmpty == false ? item.cancelByText : nil)
    }

    private static func write(_ edit: BookingEdit, to item: ListItem, end out: ListItem?, place: Place?, in lists: [ClearList]) {
        let plan = edit.plan, applied = Set(edit.applied)
        if applied.contains("number") { item.name = plan.name }
        if applied.contains("place") {
            // A stay's check-out goes with it, while it is still at the same place.
            for stay in [item, out?.placeName == item.placeName ? out : nil].compactMap({ $0 }) {
                stay.place = place.map { var named = $0; named.name = plan.place ?? $0.name; return named }
                if place == nil { stay.placeName = plan.place }
            }
        }
        if applied.contains("cost") {
            item.costMinor = plan.costMinor
            item.currency = plan.currency
        }
        if applied.contains("cancelBy") { item.cancelByText = plan.cancelBy }
        if applied.contains("start") || applied.contains("end") {
            if let out {
                if applied.contains("end") {
                    let zone = zone(out, in: lists)
                    move(out, start: plan.end, end: nil, day: plan.end.map { TripTime.localDate(epoch: $0, zone: zone) } ?? plan.endDay)
                }
                if applied.contains("start") { move(item, start: plan.start, end: item.endAt.map(TripTime.epoch), day: plan.day) }
            } else {
                move(item, start: plan.start, end: plan.end, day: plan.day)
                if applied.contains("end"), plan.hasNotes != true { item.notes = plan.endDay.map { "Until \($0)" } }
            }
        }
        item.fitServerBounds()
        item.list?.markAsUpdated()
    }

    /// The new times; on a new day the plan goes last among the untimed. Nothing else on either day moves in time.
    private static func move(_ item: ListItem, start: Int?, end: Int?, day: String?) {
        let oldDay = item.dayDate
        let start = start.map { Date(timeIntervalSince1970: TimeInterval($0)) }, end = end.map { Date(timeIntervalSince1970: TimeInterval($0)) }
        if item.startAt != start { item.startAt = start }
        if item.endAt != end { item.endAt = end }
        if end != nil, item.durationMinutes != nil { item.durationMinutes = nil }
        if item.dayDate != day { item.dayDate = day }
        guard let stop = item.list else { return }
        if day != oldDay, let day {
            let others = TripPlanEdits.plans(of: stop).filter { $0.dayDate == day && $0.id != item.id }
            item.sortOrder = (others.map(\.sortOrder).max() ?? -1) + 1
        }
        for day in Set([oldDay, day].compactMap { $0 }) { TripPlanEdits.normalize(day: day, in: stop) }
        stop.markAsUpdated()
    }

    private static func zone(_ item: ListItem, in lists: [ClearList]) -> TimeZone {
        item.list.map { TripTree.zone(of: $0, in: lists) } ?? .autoupdatingCurrent
    }

    /// The live plans of the item's trip.
    private static func siblings(_ item: ListItem, in lists: [ClearList]) -> [ListItem] {
        guard let list = item.list else { return [] }
        return TripTree.tree(rootID: list.treeRootID, in: lists).flatMap(TripPlanEdits.plans(of:)).filter { $0.id != item.id && !$0.isCrossedOut }
    }
}

// MARK: - Copying a finished trip

/// What the preview shows and Copy writes.
struct TripCopyPreview {
    var result: TripCopyResult
    /// Copied names that still hold a booking reference: point them out before the copy is made.
    var namesWithReferences: [TripCopyName]
}

@MainActor
enum TripCopyWriter {
    /// `token` is made once, when the preview opens, and kept while it is open: the copy's ids come from it, so Copy tapped
    /// twice, or again after a crash, finds the trip already made. `votes` counts an item's votes.
    static func preview(_ root: ClearList, in lists: [ClearList], newStartDay: String, parts: [String], token: UUID, members: Int = 0,
                        bills: Int = 0, votes: (UUID) -> Int = { _ in 0 }, now: Date = Date()) -> TripCopyPreview {
        let input = TripCopyInput(
            rootID: TripHubFacts.id(root.id), newStartDay: newStartDay, deviceZone: TimeZone.autoupdatingCurrent.identifier,
            now: TripTime.epoch(now), parts: parts,
            lists: TripTree.tree(rootID: root.id, in: lists).map { read($0, in: lists, votes: votes) }, members: members, bills: bills)
        var next = 0
        let result = TripCopy.plan(input) {
            next += 1
            return TripHubFacts.id(NamedID.uuid("clearlist.tripcopy.\(TripHubFacts.id(token)).\(next)"))
        }
        return TripCopyPreview(result: result, namesWithReferences: TripCopy.namesWithReferences(input, result))
    }

    /// Makes the copy: one new personal trip in one save, or nothing. The trip already made comes back as it is. `source`
    /// gives the colours. Nil for a refused preview.
    static func write(_ result: TripCopyResult, source: [ClearList], context: ModelContext) throws -> ClearList? {
        guard result.status == "ok", let first = result.lists.first, let rootID = UUID(uuidString: first.id) else { return nil }
        let made = FetchDescriptor<ClearList>(predicate: #Predicate { $0.id == rootID })
        if let trip = try context.fetch(made).first { return trip }
        // Anything else unsaved is kept, whatever happens to the copy.
        try context.save()
        let colours = Dictionary(source.map { (TripHubFacts.id($0.id), $0.accentColorHex) }, uniquingKeysWith: { first, _ in first })
        var lists: [ClearList] = []
        for draft in result.lists {
            guard let id = UUID(uuidString: draft.id) else { continue }
            let list = ClearList(id: id, name: draft.name, emoji: draft.emoji, listType: draft.type.flatMap(ListType.init(rawValue:)) ?? .general,
                                 accentColorHex: colours[draft.sourceID] ?? "#2DD4BF")
            list.layout = draft.itinerary ? TripLayout.itinerary : nil
            if let place = draft.place { set(place, on: list) }
            if let root = lists.first {
                list.parentListID = draft.parentID.flatMap(UUID.init(uuidString:)) ?? root.id
                list.rootListID = root.id
                list.sortOrderInParent = ServerBounds.sortOrderInParent(draft.order)
                list.fileUnderTrip()
                TripTreeEdits.inheritSharing(list, from: root)
            } else {
                AccountDataMigration.bindNewPersonalList(list)
                list.tripBudget = draft.budgetMinor.map { TripHubMoney(minor: $0, currency: draft.currency) }
            }
            context.insert(list)
            lists.append(list)
            let zone = TripTree.zone(of: list, in: lists)
            list.eventDate = draft.firstDay.flatMap { TripTime.noon(day: $0, zone: zone) }
            list.eventEndDate = draft.firstDay == nil ? nil : draft.lastDay.flatMap { TripTime.noon(day: $0, zone: zone) }
            for item in draft.items.compactMap(item) {
                context.insert(item)
                list.items.append(item)
            }
            list.fitServerBounds()
        }
        try saveOrRollBack(context)
        return lists.first
    }

    private static func set(_ place: TripCopyPlace, on list: ClearList) {
        list.eventPlace = place.name
        list.place = self.place(place)
    }

    private static func place(_ place: TripCopyPlace) -> Place? {
        Place.complete(name: place.name, address: place.address, latitude: place.latitude, longitude: place.longitude,
                       appleMapsID: nil, timeZoneID: place.zone)
    }

    private static func item(_ draft: TripCopyItemDraft) -> ListItem? {
        guard let id = UUID(uuidString: draft.id) else { return nil }
        func date(_ epoch: Int?) -> Date? { epoch.map { Date(timeIntervalSince1970: TimeInterval($0)) } }
        let item = ListItem(id: id, name: draft.name, emoji: draft.emoji ?? "", quantity: draft.quantity ?? 1, unit: draft.unit ?? "each",
                            category: draft.category.flatMap(AisleCategory.init(rawValue:)) ?? .other, notes: draft.notes,
                            sortOrder: draft.sortOrder ?? 0)
        item.link = draft.link
        item.dayDate = draft.day
        item.startAt = date(draft.start)
        item.endAt = date(draft.end)
        item.durationMinutes = draft.durationMinutes
        item.travelModeToNext = draft.travelModeToNext
        item.dueDate = date(draft.due)
        if let place = draft.place {
            item.place = self.place(place)
            if item.placeName == nil { item.placeName = place.name }
        }
        item.fitServerBounds()
        return item
    }

    private static func read(_ list: ClearList, in lists: [ClearList], votes: (UUID) -> Int) -> TripCopyList {
        let zone = TripTree.zone(of: list, in: lists)
        let budget = list.tripBudget
        return TripCopyList(
            id: TripHubFacts.id(list.id), parentID: list.parentListID.map(TripHubFacts.id), name: list.name, emoji: list.emoji,
            type: list.listType.rawValue, itinerary: list.isItinerary, order: list.sortOrderInParent,
            place: read(list.effectivePlace, named: list.eventPlace), firstDay: list.eventDate.map { TripTime.localDate($0, zone: zone) },
            lastDay: list.effectiveEventEnd.map { TripTime.localDate($0, zone: zone) }, budgetMinor: budget?.minor, currency: budget?.currency,
            items: TripPlanEdits.plans(of: list).map { item in
                TripCopyItem(id: TripHubFacts.id(item.id), name: item.name, emoji: item.emoji, quantity: item.quantity, unit: item.unit,
                             category: item.category.rawValue, notes: item.notes, link: item.link, day: item.dayDate,
                             start: item.startAt.map(TripTime.epoch), end: item.endAt.map(TripTime.epoch), durationMinutes: item.durationMinutes,
                             travelModeToNext: item.travelModeToNext, place: read(item.place, named: item.placeName), sortOrder: item.sortOrder,
                             due: item.dueDate.map(TripTime.epoch), bookingRef: item.bookingRef, costMinor: item.costMinor,
                             attachments: item.photoData == nil ? 0 : 1, assigned: item.assignedTo != nil || item.assignedToUserID != nil,
                             ticked: item.isChecked, crossedOut: item.isCrossedOut, votes: votes(item.id))
            })
    }

    private static func read(_ place: Place?, named name: String?) -> TripCopyPlace? {
        guard let place else { return name.flatMap { $0.isEmpty ? nil : TripCopyPlace(name: $0) } }
        return TripCopyPlace(name: place.name, address: place.address, latitude: place.latitude, longitude: place.longitude,
                             zone: place.timeZoneID, providerID: place.appleMapsID)
    }
}

// MARK: - Where to stay

@MainActor
enum StayDrafts {
    static func read(_ root: ClearList) -> StayDraft.Reading { StayDraft.read(root.stayDraftJSON) }

    /// The trip as the draft, `StayPlanner` and `accept` read it.
    static func trip(_ root: ClearList, in lists: [ClearList]) -> StayTrip {
        let nodes = TripHubFacts.nodes(root, in: lists)
        let ids = Set(nodes.map(\.id))
        return StayTrip(
            days: TripTree.tripDays(rootID: root.id, in: lists),
            nodes: nodes.map { node in
                StayTripNode(id: TripHubFacts.id(node.id), days: TripTree.days(of: node, in: lists),
                             hasStops: TripTree.children(of: node.id, in: lists).contains { ids.contains($0.id) })
            },
            plans: nodes.flatMap { node in
                TripPlanEdits.plans(of: node).map { item in
                    let length = item.startAt.flatMap { start in item.endAt.map { Int($0.timeIntervalSince(start) / 60) } }
                    return StayTripPlan(id: TripHubFacts.id(item.id), node: TripHubFacts.id(node.id), name: item.name, day: item.dayDate,
                                        minutes: item.durationMinutes ?? length, lat: item.place?.latitude, lng: item.place?.longitude,
                                        cancelled: item.isCrossedOut)
                }
            })
    }

    /// Stores the draft, or nil to take it away. False, with nothing changed, when it isn't valid or a newer app wrote the
    /// one that is there.
    static func save(_ draft: StayDraft?, on root: ClearList, context: ModelContext) throws -> Bool {
        guard read(root) != .newer else { return false }
        if let draft {
            guard let text = draft.text else { return false }
            if root.stayDraftJSON != text { root.stayDraftJSON = text }
        } else {
            clear(root)
        }
        root.markAsUpdated()
        try saveOrRollBack(context)
        return true
    }

    /// Writes the draft's stays as plans, and `days` (activity id to day, from the option on screen; empty for the stays
    /// alone) for activities that have none, then takes the draft away: one save, or nothing. A plan already made from this
    /// draft isn't made again. Nil when there is no draft this version can read.
    static func accept(on root: ClearList, days: [String: String] = [:], in lists: [ClearList], context: ModelContext) throws -> StayAcceptance? {
        guard case .draft(let draft) = read(root) else { return nil }
        let acceptance = draft.accept(trip(root, in: lists), days: days)
        guard acceptance.status == "ok" else { return acceptance }
        // Anything else unsaved is kept, whatever happens here.
        try context.save()
        let nodes = Dictionary(TripHubFacts.nodes(root, in: lists).map { (TripHubFacts.id($0.id), $0) }, uniquingKeysWith: { first, _ in first })
        let items = Dictionary(nodes.values.flatMap(TripPlanEdits.plans(of:)).map { (TripHubFacts.id($0.id), $0) }, uniquingKeysWith: { first, _ in first })
        for stay in acceptance.stays {
            guard let node = nodes[stay.node], let base = draft.bases.first(where: { $0.id == stay.base }) else { continue }
            let zone = TripTree.zone(of: node, in: lists)
            let place = Place(name: base.name, address: base.address, latitude: base.lat, longitude: base.lng, timeZoneID: base.zone)
            let plans = TripStay.drafts(name: base.name, place: place, first: stay.checkIn, last: stay.checkOut, zone: zone, stopID: stay.node)
            for (plan, id) in zip(plans, [stay.checkInID, stay.checkOutID]) where items[id] == nil {
                TripPlanEdits.addImported(plan, id: UUID(uuidString: id) ?? UUID(), to: node, zone: zone, in: context)
            }
        }
        for write in acceptance.days {
            guard let item = items[write.item], let node = item.list else { continue }
            TripPlanEdits.move(item, toDay: write.day, in: node, zone: TripTree.zone(of: node, in: lists), enabled: false)
        }
        clear(root)
        root.markAsUpdated()
        try saveOrRollBack(context)
        return acceptance
    }

    private static func clear(_ root: ClearList) {
        if root.stayDraftJSON != nil, root.stayDraftJSON != "" { root.stayDraftJSON = "" }
    }
}
