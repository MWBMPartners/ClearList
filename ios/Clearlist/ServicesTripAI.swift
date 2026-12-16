import Combine
import Foundation
import SwiftData

nonisolated struct TripAISuggestion: Codable, Identifiable, Equatable {
    var id: String
    var revision: Int
    var listId: String
    var name: String
    var dayDate: String?
    var startAt: String?
    var endAt: String?
    var zone: String
    var place: TripAIPlace?
    var reason: String
    var travelMinutes: Int?
    var travelMode: String
    var needsChecking: Bool
    var status: String
    var pollOpen: Bool
    var interested: Int
    var notInterested: Int
    var myVote: String?
    var acceptedItemId: String?
    var start: Date? { startAt.flatMap { ISO8601DateFormatter().date(from: $0) } }
    var end: Date? { endAt.flatMap { ISO8601DateFormatter().date(from: $0) } }
}

nonisolated struct TripAIPlace: Codable, Equatable {
    var name: String
    var address: String?
    var lat: Double
    var lng: Double
    var tz: String?
    var value: Place { Place(name: name, address: address, latitude: lat, longitude: lng, timeZoneID: tz) }
}

nonisolated struct TripAIState: Codable {
    struct Member: Codable, Identifiable { var id: String; var name: String?; var role: String }
    struct Run: Codable { var id: String; var status: String; var error: String? }
    struct Question: Codable, Identifiable {
        struct Option: Codable, Identifiable { var id: String; var label: String }
        var id: String; var title: String; var options: [Option]
    }
    var tripId: String
    var available: Bool
    var ownerId: String
    var canManage: Bool
    var adminIds: [String]
    var alwaysAllow: Bool
    var members: [Member]
    var suggestions: [TripAISuggestion]
    var run: Run?
    var questions: [Question]?
}

/// Drafts never become model objects until an explicit server-confirmed acceptance.
@MainActor final class TripAI: ObservableObject {
    static let shared = TripAI()
    @Published private var states: [String: TripAIState] = [:]
    @Published private(set) var busy: Set<String> = []
    @Published var errors: [String: String] = [:]
    private let manager = SupabaseManager.shared
    private var observer: AnyCancellable?
    private var previousAccount: String?
    private init() {
        previousAccount = manager.currentUserId?.lowercased()
        observer = manager.objectWillChange.sink { [weak self] _ in
            Task { @MainActor [weak self] in self?.accountChanged() }
        }
    }
    private func accountChanged() {
        let next = manager.currentUserId?.lowercased()
        guard previousAccount != next else { return }
        if let old = previousAccount {
            for name in UserDefaults.standard.dictionaryRepresentation().keys
                where name.hasPrefix("clearlist.trip-ai.\(old).") && !name.hasSuffix(".applied") {
                UserDefaults.standard.removeObject(forKey: name)
            }
        }
        previousAccount = next; states = [:]; errors = [:]; busy = []
    }
    private var account: String { manager.currentUserId?.lowercased() ?? "signed-out" }
    private func key(_ id: UUID) -> String { "clearlist.trip-ai.\(account).\(id.uuidString.lowercased())" }
    func state(_ id: UUID) -> TripAIState? { states[key(id)] }
    func isBusy(_ id: UUID) -> Bool { busy.contains(key(id)) }
    func error(_ id: UUID) -> String? { errors[key(id)] }
    func report(_ error: Error, trip: UUID) { errors[key(trip)] = error.localizedDescription }
    func clearError(_ id: UUID) { errors[key(id)] = nil }
    func drafts(_ node: ClearList, day: String?) -> [TripAISuggestion] {
        (state(node.treeRootID)?.suggestions ?? []).filter {
            $0.listId == node.id.uuidString.lowercased() && $0.dayDate == day && $0.status == "suggested"
        }.sorted { ($0.startAt ?? "", $0.id) < ($1.startAt ?? "", $1.id) }
    }
    /// Assign each proposal to the next ordinary row, preserving existing row order and drag indices.
    func before(_ item: ListItem?, plans: [ListItem], node: ClearList, day: String?) -> [TripAISuggestion] {
        drafts(node, day: day).filter { draft in
            let next = plans.first { ($0.startAt ?? .distantFuture) > (draft.start ?? .distantFuture) }
            return next?.id == item?.id
        }
    }
    func refresh(root: ClearList, lists: [ClearList], context: ModelContext) async {
        guard manager.isAuthenticated else { return }
        let cacheKey = key(root.id)
        if states[cacheKey] == nil, let data = UserDefaults.standard.data(forKey: cacheKey) {
            states[cacheKey] = try? JSONDecoder().decode(TripAIState.self, from: data)
        }
        do { try await request("state", root: root, lists: lists, context: context) }
        catch { /* Cached drafts remain readable; explicit actions surface errors. */ }
    }
    func act(_ op: String, root: ClearList, lists: [ClearList], context: ModelContext, fields: [String: Any] = [:]) async {
        do { try await request(op, root: root, lists: lists, context: context, fields: fields) }
        catch { errors[key(root.id)] = error.localizedDescription }
    }
    func request(_ op: String, root: ClearList, lists: [ClearList], context: ModelContext, fields: [String: Any] = [:]) async throws {
        let cacheKey = key(root.id)
        let identity = account
        if op != "state" { busy.insert(cacheKey); errors[cacheKey] = nil }
        defer { if op != "state" { busy.remove(cacheKey) } }
        var body = fields
        body["op"] = op; body["tripId"] = root.id.uuidString.lowercased()
        if !root.isSharedRemotely { body["localSnapshot"] = Self.snapshot(root: root, lists: lists) }
        let reply = try await manager.billRequest(path: "/functions/v1/trip-ai", method: "POST", body: body,
                                                  timeout: op == "generate" || op == "questions" ? 110 : 30)
        guard identity == account else { return }
        guard (200..<300).contains(reply.status) else {
            if reply.status == 401 || reply.status == 403 {
                states[cacheKey] = nil; UserDefaults.standard.removeObject(forKey: cacheKey)
            }
            let error = (try? JSONSerialization.jsonObject(with: reply.data)) as? [String: Any]
            throw SupabaseError.httpError(statusCode: reply.status, message: error?["error"] as? String ?? "Couldn't update itinerary suggestions. Please try again.")
        }
        let result = try JSONDecoder().decode(TripAIState.self, from: reply.data)
        states[cacheKey] = result
        UserDefaults.standard.set(reply.data, forKey: cacheKey)
        if !root.isSharedRemotely {
            let applied = Set(UserDefaults.standard.stringArray(forKey: cacheKey + ".applied") ?? [])
            let added = try Self.applyAccepted(result, lists: lists, context: context, excluding: applied)
            UserDefaults.standard.set(Array(applied.union(added)), forKey: cacheKey + ".applied")
        }
        else if ["decide", "decideMany", "transfer"].contains(op) { await SharedListSyncEngine.shared.reconcileUnit(root.id) }
    }
    static func snapshot(root: ClearList, lists: [ClearList]) -> [String: Any] {
        let tree = TripTree.tree(rootID: root.id, in: lists)
        func place(_ p: Place?) -> Any {
            guard let p else { return NSNull() }
            return ["name": p.name, "lat": p.latitude, "lng": p.longitude,
                    "tz": p.timeZoneID as Any? ?? NSNull(), "address": p.address as Any? ?? NSNull()] as [String: Any]
        }
        func instant(_ d: Date?) -> Any { d.map { ISO8601DateFormatter().string(from: $0) } as Any? ?? NSNull() }
        let nodes: [[String: Any]] = tree.map { node in
            let zone = TripTree.zone(of: node, in: lists)
            return ["id": node.id.uuidString.lowercased(), "parentId": node.parentListID?.uuidString.lowercased() as Any? ?? NSNull(),
                    "name": node.name, "startDate": node.eventDate.map { TripTime.localDate($0, zone: zone) } as Any? ?? NSNull(),
                    "endDate": node.effectiveEventEnd.map { TripTime.localDate($0, zone: zone) } as Any? ?? NSNull(),
                    "zone": zone.identifier, "place": place(node.effectivePlace)]
        }
        let plans: [[String: Any]] = tree.flatMap { node in
            TripPlanEdits.plans(of: node).filter { !$0.isCrossedOut }.map { item in
                ["id": item.id.uuidString.lowercased(), "listId": node.id.uuidString.lowercased(), "name": item.name,
                 "dayDate": item.dayDate as Any? ?? NSNull(), "startAt": instant(item.startAt), "endAt": instant(item.endAt),
                 "durationMinutes": item.durationMinutes as Any? ?? NSNull(), "place": place(item.place),
                 "travelMode": TravelMode.effective(item.travelModeToNext, fallback: TravelDefaults.mode).rawValue]
            }
        }
        return ["nodes": nodes, "plans": plans]
    }
    @discardableResult
    static func applyAccepted(_ state: TripAIState, lists: [ClearList], context: ModelContext, excluding applied: Set<String> = []) throws -> Set<String> {
        var added: Set<String> = []
        for draft in state.suggestions where draft.status == "accepted" && !applied.contains(draft.acceptedItemId ?? "") {
            guard let id = draft.acceptedItemId.flatMap(UUID.init(uuidString:)),
                  let stop = lists.first(where: { $0.id.uuidString.lowercased() == draft.listId }),
                  !lists.flatMap(\.items).contains(where: { $0.id == id }) else { continue }
            let zone = TimeZone(identifier: draft.zone) ?? .current
            guard let item = TripPlanEdits.addPlan(PlanDraft(name: draft.name), day: draft.dayDate, to: stop,
                        days: TripTree.days(of: stop, in: lists), zone: zone, place: draft.place?.value, in: context, enabled: false) else { continue }
            item.id = id; item.name = draft.name; item.startAt = draft.start; item.endAt = draft.end
            item.durationMinutes = nil; item.travelModeToNext = draft.travelMode
            added.insert(id.uuidString.lowercased())
        }
        try context.save()
        return added
    }
}
