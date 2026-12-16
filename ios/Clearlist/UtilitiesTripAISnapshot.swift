//
//  UtilitiesTripAISnapshot.swift
//  Clearlist
//
//  The snapshot a local trip uploads (AI trips I1; API_CONTRACT §2.16 and §3.30 `localSnapshot`), built by the
//  same rules as the server's `clearlist_trip_ai_snapshot` for a shared trip. The canonical cases are
//  `ClearlistTests/TripAISnapshotVectors.json` (Android's `TripAiSnapshotTest` reads the same file): compared as
//  parsed JSON, nodes and plans ordered by their lowercase id.
//
//  • NODES are the trip and every live list below it whose parents are live (at most 3 deep). A name is cut to
//    its first 200 Unicode SCALARS (not Characters: an emoji of several scalars splits exactly as Postgres and
//    Kotlin code points do).
//  • ZONE: a node's own place's zone when the platform knows it BY NAME (`TimeZone.knownTimeZoneIdentifiers`; an
//    offset form such as "GMT+9" never counts), else its parent's, up to the root's, else nil. Never the device's
//    zone: a trip with no zone has no days. `place.tz` is that same validated zone, so the server's check
//    `zone == (place.tz ?? parent's zone)` holds.
//  • DAYS: the local dates of `eventAt` and of its effective end (else `eventAt`) in that zone; none without a
//    zone or a start.
//  • PLANS: live, in a live list of the snapshot, not crossed out unless ticked. Times are whole-second UTC `Z`,
//    rounded down; `endAt` is the stored end (only after a start, at most 7 days later, and then no duration),
//    never computed from a duration. `booked` is only whether a booking reference exists. `travelMode` is `walk`,
//    `drive` or `transit`, else nil. Places carry name, address, lat, lng and the validated tz, never `mapsId`.
//  • NOTHING ELSE: no notes, booking references, costs, links, assignees, members or other lists.
//
//  The rules live in `build` over plain rows, so the vectors run through it directly (deleted rows included) and
//  again through the SwiftData models (`make`).
//

import Foundation
import SwiftData

nonisolated enum TripAISnapshot {
    // MARK: Rows in

    struct NodeRow: Sendable {
        var id: UUID
        var parentId: UUID?
        var name: String
        var eventAt: Date?
        var eventEndAt: Date?
        var place: Place?
        var deleted = false
    }

    struct PlanRow: Sendable {
        var id: UUID
        var listId: UUID
        var name: String
        var dayDate: String?
        var startAt: Date?
        var endAt: Date?
        var durationMinutes: Int?
        var place: Place?
        var travelMode: String?
        var hasBooking: Bool
        var checked: Bool
        var crossedOut: Bool
        var deleted = false
    }

    // MARK: Snapshot out

    struct PlaceOut: Equatable, Sendable {
        var name: String
        var address: String?
        var lat: Double
        var lng: Double
        var tz: String?

        var json: [String: Any] {
            ["name": name, "address": address.map { $0 as Any } ?? NSNull(), "lat": lat, "lng": lng,
             "tz": tz.map { $0 as Any } ?? NSNull()]
        }
    }

    struct Node: Equatable, Sendable {
        var id: UUID
        var parentId: UUID?
        var name: String
        var zone: String?
        var startDate: String?
        var endDate: String?
        var place: PlaceOut?

        var json: [String: Any] {
            ["id": TripAIStamp.lower(id), "parentId": parentId.map { TripAIStamp.lower($0) as Any } ?? NSNull(), "name": name,
             "zone": zone.map { $0 as Any } ?? NSNull(), "startDate": startDate.map { $0 as Any } ?? NSNull(),
             "endDate": endDate.map { $0 as Any } ?? NSNull(), "place": place?.json ?? NSNull()]
        }
    }

    struct Plan: Equatable, Sendable {
        var id: UUID
        var listId: UUID
        var name: String
        var dayDate: String?
        var startAt: Date?
        var endAt: Date?
        var durationMinutes: Int?
        var place: PlaceOut?
        var travelMode: String?
        var booked: Bool

        var json: [String: Any] {
            ["id": TripAIStamp.lower(id), "listId": TripAIStamp.lower(listId), "name": name,
             "dayDate": dayDate.map { $0 as Any } ?? NSNull(), "startAt": startAt.map { TripAIStamp.string($0) as Any } ?? NSNull(),
             "endAt": endAt.map { TripAIStamp.string($0) as Any } ?? NSNull(),
             "durationMinutes": durationMinutes.map { $0 as Any } ?? NSNull(), "place": place?.json ?? NSNull(),
             "travelMode": travelMode.map { $0 as Any } ?? NSNull(), "booked": booked]
        }
    }

    struct Snapshot: Equatable, Sendable {
        var nodes: [Node]
        var plans: [Plan]

        /// `{"nodes": […], "plans": […]}`, exactly the keys of §3.30, each list in lowercase id order.
        var json: [String: Any] { ["nodes": nodes.map(\.json), "plans": plans.map(\.json)] }
    }

    // MARK: Limits and words

    static let nameScalars = 200
    static let planNameScalars = 1000
    /// A stop reads at most 3 levels: the trip, a stop, a sub-stop.
    static let maxDepth = 3
    static let travelModes: Set<String> = ["walk", "drive", "transit"]

    /// The zones the platform knows by name (never an offset form such as "GMT+9").
    static let knownZones = Set(TimeZone.knownTimeZoneIdentifiers)

    /// The first `limit` Unicode scalars of `text`.
    static func cut(_ text: String, to limit: Int) -> String {
        guard text.unicodeScalars.count > limit else { return text }
        var scalars = String.UnicodeScalarView()
        scalars.append(contentsOf: text.unicodeScalars.prefix(limit))
        return String(scalars)
    }

    /// A place as the server holds it, its zone kept only when the platform knows it by name.
    static func place(_ place: Place?) -> PlaceOut? {
        guard let bounded = ServerBounds.place(place) else { return nil }
        let tz = bounded.timeZoneID.flatMap { knownZones.contains($0) ? $0 : nil }
        return PlaceOut(name: bounded.name, address: bounded.address, lat: bounded.latitude, lng: bounded.longitude, tz: tz)
    }

    // MARK: The rules

    /// The snapshot of the trip `trip` from every list and plan row of its account (rows of other trips and
    /// deleted rows are ignored).
    static func build(trip: UUID, lists: [NodeRow], plans: [PlanRow]) -> Snapshot {
        var byID: [UUID: NodeRow] = [:]
        for row in lists where !row.deleted && byID[row.id] == nil { byID[row.id] = row }
        guard let root = byID[trip] else { return Snapshot(nodes: [], plans: []) }

        // The trip, then each level of live children, so a parent's zone is known before its children's.
        var included: [NodeRow] = [root]
        var zones: [UUID: String] = [:]
        var depth: [UUID: Int] = [root.id: 1]
        var index = 0
        while index < included.count {
            let parent = included[index]
            index += 1
            if (depth[parent.id] ?? maxDepth) >= maxDepth { continue }
            let children = byID.values.filter { $0.parentId == parent.id && depth[$0.id] == nil }
                .sorted { TripAIStamp.lower($0.id) < TripAIStamp.lower($1.id) }
            for child in children {
                depth[child.id] = (depth[parent.id] ?? 1) + 1
                included.append(child)
            }
        }

        var nodes: [Node] = []
        for row in included {
            let own = place(row.place)
            let inherited = row.id == trip ? nil : row.parentId.flatMap { zones[$0] }
            let zone = own?.tz ?? inherited
            zones[row.id] = zone
            var startDate: String?, endDate: String?
            if let zone, let tz = TimeZone(identifier: zone), let start = row.eventAt {
                // The stored end counts only when it isn't before the start or beyond the longest event.
                let end = ServerBounds.eventEnd(row.eventEndAt, start: start) ?? start
                startDate = TripTime.localDate(start, zone: tz)
                endDate = TripTime.localDate(end, zone: tz)
            }
            nodes.append(Node(id: row.id, parentId: row.id == trip ? nil : row.parentId, name: cut(row.name, to: nameScalars),
                              zone: zone, startDate: startDate, endDate: endDate, place: own))
        }

        let live = Set(nodes.map(\.id))
        var seen: Set<UUID> = []
        var out: [Plan] = []
        for row in plans where !row.deleted && live.contains(row.listId) && (!row.crossedOut || row.checked) {
            guard seen.insert(row.id).inserted else { continue }
            let start = row.startAt.map { TripAIStamp.wholeSecond($0) }
            var end = row.endAt.map { TripAIStamp.wholeSecond($0) }
            if let e = end {
                // As the server keeps plans: an end only from a start on, at most 7 days later.
                if let start, e >= start, e.timeIntervalSince(start) <= TimeInterval(ServerBounds.maxPlanSpanSeconds) {} else { end = nil }
            }
            out.append(Plan(id: row.id, listId: row.listId, name: cut(row.name, to: planNameScalars),
                            dayDate: ServerBounds.dayDate(row.dayDate), startAt: start, endAt: end,
                            durationMinutes: end == nil ? ServerBounds.duration(row.durationMinutes) : nil,
                            place: place(row.place), travelMode: row.travelMode.flatMap { travelModes.contains($0) ? $0 : nil },
                            booked: row.hasBooking))
        }
        nodes.sort { TripAIStamp.lower($0.id) < TripAIStamp.lower($1.id) }
        out.sort { TripAIStamp.lower($0.id) < TripAIStamp.lower($1.id) }
        return Snapshot(nodes: nodes, plans: out)
    }

    // MARK: From the models

    /// The trip `root`'s snapshot from the lists on this device (the trip, its stops and sub-stops, with their
    /// plans), as the JSON `localSnapshot` takes. Only a local trip's is ever sent, and only after consent.
    @MainActor
    static func make(root: ClearList, lists: [ClearList]) -> [String: Any] {
        snapshot(root: root, lists: lists).json
    }

    @MainActor
    static func snapshot(root: ClearList, lists: [ClearList]) -> Snapshot {
        let tree = TripTree.tree(rootID: root.id, in: lists + [root])
        let rows = tree.map { list in
            NodeRow(id: list.id, parentId: list.id == root.id ? nil : list.parentListID, name: list.name,
                    eventAt: list.eventDate, eventEndAt: list.eventEndDate, place: list.place, deleted: list.isDeleted)
        }
        let plans = tree.flatMap { list in
            list.items.filter { !$0.isDeleted }.map { item in
                PlanRow(id: item.id, listId: list.id, name: item.name, dayDate: item.dayDate, startAt: item.startAt,
                        endAt: item.endAt, durationMinutes: item.durationMinutes, place: item.place,
                        travelMode: item.travelModeToNext, hasBooking: !(item.bookingRef ?? "").isEmpty,
                        checked: item.isChecked, crossedOut: item.crossedOutAt != nil)
            }
        }
        return build(trip: root.id, lists: rows, plans: plans)
    }

    // MARK: What the consent sheet lists

    /// One line of "View Data Being Shared": the same data the upload carries, in words.
    struct PreviewRow: Equatable, Identifiable, Sendable {
        enum Kind: Sendable { case trip, stop, plan }
        var id: UUID
        var kind: Kind
        var title: String
        /// Dates, the place with its coordinates, or a plan's time; nil when there is nothing to add.
        var detail: String?
    }

    /// The consent sheet's rows: each node (name, dates, place and coordinates) then each plan (name, time, place).
    @MainActor
    static func preview(root: ClearList, lists: [ClearList]) -> [PreviewRow] {
        preview(snapshot(root: root, lists: lists), trip: root.id)
    }

    static func preview(_ snapshot: Snapshot, trip: UUID) -> [PreviewRow] {
        func placeText(_ place: PlaceOut?) -> String? {
            place.map { "\($0.name) (\(String(format: "%.4f", $0.lat)), \(String(format: "%.4f", $0.lng)))" }
        }
        func join(_ parts: [String?]) -> String? {
            let kept = parts.compactMap { $0 }.filter { !$0.isEmpty }
            return kept.isEmpty ? nil : kept.joined(separator: " · ")
        }
        let ordered = snapshot.nodes.sorted { ($0.id == trip ? 0 : 1, TripAIStamp.lower($0.id)) < ($1.id == trip ? 0 : 1, TripAIStamp.lower($1.id)) }
        let nodeRows = ordered.map { node -> PreviewRow in
            let days = node.startDate.map { start in node.endDate.map { $0 == start ? start : "\(start) – \($0)" } ?? start }
            return PreviewRow(id: node.id, kind: node.id == trip ? .trip : .stop, title: node.name, detail: join([days, placeText(node.place)]))
        }
        let planRows = snapshot.plans.map { plan -> PreviewRow in
            let time = plan.startAt.map { TripAIStamp.string($0) }
            return PreviewRow(id: plan.id, kind: .plan, title: plan.name, detail: join([plan.dayDate, time, placeText(plan.place)]))
        }
        return nodeRows + planRows
    }
}
