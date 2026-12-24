//
//  ServicesInboxDestinationFiling.swift
//  Clearlist
//
//  Filing a chosen destination (android/docs/API_CONTRACT.md §15): the places on this device that can be chosen, the
//  check made at the moment of filing (gone, archived, view only, wrong kind), and the applier's half of a choice.
//  It writes through the same records, marker and ledger as every other inbox action, so Undo and "exactly once" work
//  as before:
//    1. The records, the marker and the ledger are saved in one save. A kill before it leaves nothing; after it,
//       the marker stops a second filing and the ledger is what gets acknowledged.
//    2. The acknowledgement is kept in the journal until the server has it.
//  The calendar is not written here: the system's editor does that, and reports what the person did.
//

import Foundation
import SwiftData

// MARK: - The places on this device

/// The lists, groups, projects and trips this account can save to.
@MainActor
struct InboxPlaces {
    var lists: [ClearList]
    var scope: String
    var canAdd: (ClearList) -> Bool
    private let folders: Set<UUID>

    init(lists: [ClearList], scope: String, canAdd: @escaping (ClearList) -> Bool) {
        (self.lists, self.scope, self.canAdd) = (lists, scope, canAdd)
        folders = GroupTree.folderIDs(in: lists)
    }

    static func load(_ context: ModelContext, scope: String, canAdd: @escaping (ClearList) -> Bool) -> InboxPlaces {
        InboxPlaces(lists: (try? context.fetch(FetchDescriptor<ClearList>())) ?? [], scope: scope, canAdd: canAdd)
    }

    static func kind(of list: ClearList) -> String {
        if list.isGroup { return "group" }
        if list.layout == "project" { return "project" }
        return list.isItinerary ? "trip" : "list"
    }

    /// This account's to see: not deleted, not another account's copy or backup.
    private func isHere(_ list: ClearList) -> Bool {
        !list.isDeleted && list.isVisible(in: scope)
            && (list.isSharedRemotely || list.backupAccountScope == nil
                || list.backupAccountScope == AccountDataMigration.unassignedBackup || list.backupAccountScope == scope)
    }

    private func list(_ id: String) -> ClearList? {
        guard let id = UUID(uuidString: id) else { return nil }
        return lists.first { $0.id == id && isHere($0) }
    }

    /// Why this can't be saved to: a reason of `inbox_release`; nil when it can.
    private func problem(_ list: ClearList, kind: String) -> String? {
        if list.parentListID != nil || list.isTemplate || Self.kind(of: list) != kind { return "wrong_kind" }
        if list.isArchived { return "archived" }
        if let group = GroupTree.folder(of: list, among: folders), lists.contains(where: { $0.id == group && $0.isArchived }) { return "archived" }
        return canAdd(list) ? nil : "view_only"
    }

    /// The lists in a group that can take an item, the most recently used first (the first is the group's default).
    func lists(inGroup group: UUID) -> [ClearList] {
        GroupTree.lists(in: group, from: lists).filter { isHere($0) && problem($0, kind: Self.kind(of: $0)) == nil }
            .sorted { $0.updatedAt > $1.updatedAt }
    }

    enum Target {
        case list(ClearList)
        case unavailable(String)
    }

    /// Where the records of `destination` go. `inGroup`: the list picked inside a chosen group.
    func target(_ destination: Destination, inGroup: UUID? = nil) -> Target {
        guard let kind = destination.kind, let id = destination.id, let list = list(id) else { return .unavailable("gone") }
        if let problem = problem(list, kind: kind) { return .unavailable(problem) }
        guard kind == "group" else { return .list(list) }
        let inside = lists(inGroup: list.id)
        if let picked = inside.first(where: { $0.id == inGroup }) ?? (inGroup == nil ? inside.first : nil) { return .list(picked) }
        return .unavailable("gone")
    }

    /// Every place a person can choose, as `DestinationSuggest` reads them. A group with no list to take the item
    /// reads as not editable.
    var containers: [DestinationContainer] {
        lists.compactMap { list in
            guard isHere(list), list.parentListID == nil, !list.isTemplate else { return nil }
            let kind = Self.kind(of: list)
            let editable = canAdd(list) && (kind != "group" || !lists(inGroup: list.id).isEmpty)
            return DestinationContainer(
                id: list.id.uuidString.lowercased(), name: list.name, kind: kind,
                groupId: (GroupTree.folder(of: list, among: folders) ?? list.groupID)?.uuidString.lowercased(), editable: editable, archived: list.isArchived,
                shared: list.isSharedRemotely, lastUsed: Int(list.updatedAt.timeIntervalSince1970),
                lastDay: kind == "trip" ? TripTree.tripDays(rootID: list.id, in: lists).last : nil)
        }
    }

    /// The trips with days, for `BookingShape`: the server sees shared ones only.
    var shapeTrips: [ShapeTrip] {
        containers.filter { $0.kind == "trip" && !$0.archived }.compactMap { container in
            guard let id = UUID(uuidString: container.id), let trip = list(container.id) else { return nil }
            let days = TripTree.tripDays(rootID: id, in: lists)
            guard let first = days.first, let last = days.last else { return nil }
            let stops = TripTree.tree(rootID: id, in: lists).filter { $0.id != id }.map(\.name)
            let places = [trip.eventPlace, trip.placeName, trip.name].compactMap { $0 } + stops
            return ShapeTrip(id: container.id, start: first, end: last, places: places)
        }
    }
}

// MARK: - The applier's half

extension InboxApplier {
    /// Files a chosen action (`applying`, leased to this device) where the person said, and acknowledges it. The
    /// calendar, when chosen, is the editor's: with no place chosen nothing is filed here.
    func fileChoice(_ row: InboxActionRow) async -> InboxApplyResult {
        func done(_ outcome: InboxApplyOutcome, _ reply: InboxActionReply? = nil) -> InboxApplyResult {
            InboxApplyResult(actionID: row.id, outcome: outcome, reply: reply)
        }
        let account = scope()
        guard account != "guest", row.accountScope == account else { return done(.ignored(.otherAccount)) }
        let device = deviceID()
        guard let destination = row.chosen, row.state == "applying", row.claimDevice == device else { return done(.ignored(.notApproved)) }
        guard destination.kind != nil else { return done(.ignored(.notApplicable)) }
        let journal = InboxChoiceJournal(defaults: defaults, scope: account)
        let context = contextProvider()

        var written = Written()
        if !hasMarker(row.id, scope: account) {
            do { written = try writeChoice(row, destination: destination, list: journal.entry(row.id)?.list, scope: account, in: context) }
            catch let refusal as InboxChoiceRefusal {
                context.undoUnsaved()
                return await release(row, reason: refusal.reason)
            } catch {
                context.undoUnsaved()
                return await release(row, reason: "failed")
            }
        }
        let applied = written.fingerprints.isEmpty
            ? InboxAppliedLedger(defaults: defaults, scope: account).recorded(for: row.id) ?? [:]
            : written.fingerprints
        journal.update(row.id) { $0.applied = applied; $0.unsent = true }
        let reply = await sendAck(row.id)
        return done(.applied(created: written.created, duplicatesSkipped: written.duplicates, acknowledged: reply != nil,
                             suggestions: []), reply)
    }

    /// Hands the choice back: the item is asked again, with the reason.
    func release(_ row: InboxActionRow, reason: String) async -> InboxApplyResult {
        let account = scope()
        do {
            let reply = try await api.release(action: row.id, device: deviceID(), reason: reason)
            guard scope() == account else { return InboxApplyResult(actionID: row.id, outcome: .ignored(.otherAccount)) }
            InboxChoiceJournal(defaults: defaults, scope: account).clear(row.id)
            return InboxApplyResult(actionID: row.id, outcome: .sentToReview, reply: reply)
        } catch {
            return InboxApplyResult(actionID: row.id, outcome: .failed(InboxAPIError.from(thrown: error)), reply: nil)
        }
    }

    /// Sends what the journal still owes the server for `action`. nil when nothing went (it is tried again later).
    /// A refusal that says the item was decided again meanwhile drops it; the records stay.
    func sendAck(_ action: UUID) async -> InboxActionReply? {
        let account = scope()
        let journal = InboxChoiceJournal(defaults: defaults, scope: account)
        guard account != "guest", let entry = journal.entry(action), entry.unsent else { return nil }
        do {
            let reply = try await api.ackChoice(action: action, device: deviceID(), applied: entry.applied, calendar: entry.calendar)
            guard scope() == account else { return nil }
            journal.update(action) { $0.unsent = false }
            return reply
        } catch let error as InboxAPIError {
            if case .refused(let hint, _) = error, [.invalidState, .notChosen, .notFound, .claimed, .alreadyApplied].contains(hint) {
                journal.clear(action)
            }
            return nil
        } catch { return nil }
    }

    /// All the records, the marker and the ledger, in one save.
    private func writeChoice(_ row: InboxActionRow, destination: Destination, list: UUID?, scope: String,
                             in context: ModelContext) throws -> Written {
        let places = InboxPlaces.load(context, scope: scope, canAdd: canAdd)
        func target() throws -> ClearList {
            switch places.target(destination, inGroup: list) {
            case .list(let list): return list
            case .unavailable(let reason): throw InboxChoiceRefusal(reason: reason)
            }
        }
        var written: Written
        switch row.kind {
        case "item.save":
            let payload = try InboxPayloads.itemSave(row.applyPayload)
            written = try writeSavedItem(payload, to: destination.kind == "keep"
                                         ? InboxKeptList.find(or: context, account: scope) : try target(), in: context,
                                         taken: CaptureLocationStore(defaults: defaults, scope: scope).record(item: payload.itemID)?.fix)
        case "item.set_details":
            written = try writeDetails(try InboxPayloads.setDetails(row.applyPayload), actionID: row.id, scope: scope, in: context)
        case "trip.add_plans":
            var plans = row.plansPayload
            // `event.create` carries no trip; a new one still takes the name and id the action has for it.
            if destination.kind == "newTrip", var object = plans.object, object["new_trip"] == nil, var ids = object["new_ids"]?.object,
               let details = row.payload["new_trip"], let id = row.payload["new_ids"]?["trip"] {
                object["new_trip"] = details
                ids["trip"] = id
                object["new_ids"] = .object(ids)
                plans = .object(object)
            }
            let payload = try InboxPayloads.trip(plans)
            let here = existingItemIDs(payload.planIDs, in: context)
            var skip = Set(payload.planIDs.indices.filter { here.contains(payload.planIDs[$0]) })
            if destination.kind == "newTrip" {
                written = Written()
                written.duplicates = skip.count
                // The trip under this choice's own id may be here already (made by another device, or left by a
                // filing that never finished): it takes the plans, so there is never a second one (§15.3).
                if skip.count < payload.plans.count, let id = payload.tripID,
                   case .list(let trip) = places.target(Destination(calendar: false, kind: "trip", id: id.uuidString.lowercased())) {
                    written.fingerprints[id.uuidString.lowercased()] = InboxFingerprint.trip(trip)
                    addPlans(payload, to: trip, skip: skip, lists: places.lists, written: &written, in: context)
                } else if skip.count < payload.plans.count {
                    let trip = makeTrip(payload, in: context, idTaken: places.lists.contains { $0.id == payload.tripID })
                    if payload.newTrip == nil { trip.name = payload.plans[0].title }
                    written.created = 1
                    if let id = payload.tripID, trip.id == id { written.fingerprints[id.uuidString.lowercased()] = InboxFingerprint.trip(trip) }
                    addPlans(payload, to: trip, skip: skip, lists: places.lists, written: &written, in: context)
                }
            } else if destination.kind == "trip" {
                let trip = try target()
                // A booking already on this trip under its reference is not added again.
                let refs = Set(TripTree.tree(rootID: trip.id, in: places.lists).flatMap(\.items)
                    .filter { !$0.isDeleted && !keepsSameReference(row.id) }.compactMap { $0.bookingRef.map(InboxTripMatcher.normalizedReference) })
                for (index, plan) in payload.plans.enumerated() {
                    if let ref = plan.reference.map(InboxTripMatcher.normalizedReference), !ref.isEmpty, refs.contains(ref) { skip.insert(index) }
                }
                written = Written()
                written.duplicates = 0
                addPlans(payload, to: trip, skip: skip, lists: places.lists, written: &written, in: context)
            } else {
                written = addEntries(payload, to: try target(), skip: skip, in: context)
            }
        case "list.add_link":
            written = writeLink(try InboxPayloads.link(row.applyPayload), to: try target(), in: context)
        case "list.add_items":
            let payload = try InboxPayloads.items(row.applyPayload)
            written = writeItems(payload, to: try target(), in: context)
        default:
            throw InboxChoiceRefusal(reason: "failed")
        }
        addMarker(row.id, scope: scope, in: context)
        let ledger = InboxAppliedLedger(defaults: defaults, scope: scope)
        ledger.set(written.fingerprints, for: row.id)
        do { try context.save() } catch {
            ledger.clear(row.id)
            throw WriteFailure.save
        }
        return written
    }

    /// Bookings as items on a list or a project, which shows no times of its own, so the day and time go in the notes.
    private func addEntries(_ payload: InboxTripPayload, to list: ClearList, skip: Set<Int>, in context: ModelContext) -> Written {
        var written = Written()
        written.duplicates = skip.count
        for (index, plan) in payload.plans.enumerated() where !skip.contains(index) {
            let order = list.nextSortOrder
            guard let item = makePlan(plan, id: payload.planIDs[index], in: list, zone: .autoupdatingCurrent, context: context) else { continue }
            item.sortOrder = order
            var when = item.dayDate.flatMap(InboxDestinationText.day)
            if let start = item.startAt, let day = when { when = "\(day) at \(start.formatted(date: .omitted, time: .shortened))" }
            item.notes = [when, item.notes].compactMap { $0 }.joined(separator: ". ").nilIfEmpty
            written.fingerprints[payload.planIDs[index].uuidString.lowercased()] = InboxFingerprint.plan(item)
            written.created += 1
        }
        if written.created > 0 { list.markAsUpdated() }
        return written
    }
}

/// The chosen place can't take the item; `reason` is one of `inbox_release`'s.
struct InboxChoiceRefusal: Error { let reason: String }

private extension String {
    var nilIfEmpty: String? { isEmpty ? nil : self }
}
