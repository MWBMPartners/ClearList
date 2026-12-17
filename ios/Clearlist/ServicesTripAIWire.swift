//
//  ServicesTripAIWire.swift
//  Clearlist
//
//  AI trip itineraries, the wire (AI trips I1; API_CONTRACT §3.22–§3.28 and §3.30): the state object every AI trip
//  RPC and every `trip-ai` Edge op answers with (exactly 13 keys, its Suggestion exactly 27), the bodies of the
//  seven RPCs and the Edge ops, and the typed errors their refusals map to. Value types only, so tests and the
//  store pass them around freely. Android: `core/network` `TripAiWire.kt` (`TripAiWireTest`).
//
//  • TIMESTAMPS are whole-second UTC `Z` both ways. A reply is read with `SupabaseTimestamp.parse` (a fraction is
//    tolerated and dropped, never rounded up), and every request or cache write goes through `TripAIStamp.string`.
//  • IDS are lowercase in every request and every re-encoding (`UUID` itself encodes upper case).
//  • UNKNOWN KEYS are ignored; a status the app doesn't know is kept as text and `TripAISuggestion.isShown` hides
//    the draft. One undecodable suggestion is dropped from the state, never the whole state.
//

import Foundation

// MARK: - Words

nonisolated enum TripAIMode: String, Codable, Sendable {
    case shared, local
}

nonisolated enum TripAIRunStatus: String, Sendable {
    case questions, generating, ready, failed, cancelled, expired
}

nonisolated enum TripAIStage: String, Sendable {
    case model, places, schedule, publish
}

nonisolated enum TripAISuggestionStatus: String, Sendable {
    case suggested, accepted, discarded, superseded
}

nonisolated enum TripAIValidation: String, Sendable {
    case current
    case needsChecking = "needs_checking"
    case stale
}

nonisolated enum TripAIVote: String, Sendable {
    case yes, no
}

nonisolated enum TripAIConsentMode: String, Sendable {
    case once, always
}

/// The fixed taxonomy (§3.3): the apps hold every label.
nonisolated enum TripAITaxonomy {
    static let interests = ["food", "culture", "history", "nature", "shopping", "nightlife", "relaxation"]
    static let avoids = ["crowds", "nightlife", "strenuous", "expensive", "long_walks"]
    static let transports = ["walk", "car", "taxi", "transit"]
    static let paces = ["relaxed", "balanced", "busy"]
    static let budgets = ["low", "medium", "high"]
    static let travelModes = ["walk", "drive", "transit"]
    /// A run reads at most this many stops and days (§2.6 `MAX_RUN_NODES`, `MAX_RUN_DAYS`).
    static let maxScopeStops = 10
    static let maxScopeDays = 7
    static let maxAcceptBatch = 24
    static let maxDiscardBatch = 50
    static let maxReplaceIDs = 50
}

// MARK: - Timestamps and ids

nonisolated enum TripAIStamp {
    /// A reply's timestamp: any form `SupabaseTimestamp` reads, dropped to the whole second (a stamp is never
    /// rounded up, so it can't sit in the future of what the server wrote).
    static func parse(_ text: String?) -> Date? {
        SupabaseTimestamp.parse(text).map(wholeSecond)
    }

    static func wholeSecond(_ date: Date) -> Date {
        Date(timeIntervalSince1970: date.timeIntervalSince1970.rounded(.down))
    }

    /// `yyyy-MM-dd'T'HH:mm:ss'Z'`, rounded down to the whole second.
    static func string(_ date: Date) -> String {
        SupabaseTimestamp.string(from: wholeSecond(date))
    }

    static func lower(_ id: UUID) -> String { id.uuidString.lowercased() }
}

private nonisolated extension KeyedDecodingContainer {
    func stamp(_ key: Key) throws -> Date {
        guard let date = TripAIStamp.parse(try decode(String.self, forKey: key)) else {
            throw DecodingError.dataCorruptedError(forKey: key, in: self, debugDescription: "not a timestamp")
        }
        return date
    }

    func stampIfPresent(_ key: Key) throws -> Date? {
        guard contains(key), !(try decodeNil(forKey: key)) else { return nil }
        return try stamp(key)
    }

    func idIfPresent(_ key: Key) throws -> UUID? {
        guard contains(key), !(try decodeNil(forKey: key)) else { return nil }
        return try decode(UUID.self, forKey: key)
    }
}

private nonisolated extension KeyedEncodingContainer {
    mutating func encodeStamp(_ date: Date?, forKey key: Key) throws {
        try encode(date.map(TripAIStamp.string), forKey: key)
    }

    mutating func encodeID(_ id: UUID?, forKey key: Key) throws {
        try encode(id.map(TripAIStamp.lower), forKey: key)
    }

    mutating func encodeIDs(_ ids: [UUID], forKey key: Key) throws {
        try encode(ids.map(TripAIStamp.lower), forKey: key)
    }
}

// MARK: - The state object (§3.22)

nonisolated struct TripAIPlace: Codable, Equatable, Hashable, Sendable {
    var name: String
    var address: String?
    var lat: Double
    var lng: Double
    var tz: String?
    var mapsId: String?

    private enum CodingKeys: String, CodingKey { case name, address, lat, lng, tz, mapsId }

    init(name: String, address: String?, lat: Double, lng: Double, tz: String?, mapsId: String?) {
        self.name = name; self.address = address; self.lat = lat; self.lng = lng; self.tz = tz; self.mapsId = mapsId
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        name = try c.decode(String.self, forKey: .name)
        address = try c.decodeIfPresent(String.self, forKey: .address)
        lat = try c.decode(Double.self, forKey: .lat)
        lng = try c.decode(Double.self, forKey: .lng)
        tz = try c.decodeIfPresent(String.self, forKey: .tz)
        mapsId = try c.decodeIfPresent(String.self, forKey: .mapsId)
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(name, forKey: .name)
        try c.encode(address, forKey: .address)
        try c.encode(lat, forKey: .lat)
        try c.encode(lng, forKey: .lng)
        try c.encode(tz, forKey: .tz)
        try c.encode(mapsId, forKey: .mapsId)
    }

    /// The app's `Place` (the plan's place fields), as `addAccepted` stores it.
    var value: Place {
        Place(name: name, address: address, latitude: lat, longitude: lng, appleMapsID: mapsId, timeZoneID: tz)
    }
}

/// `{"listIds": […], "days": […]}`: what a run covers (a request's scope and `run.scope`).
nonisolated struct TripAIScope: Codable, Equatable, Hashable, Sendable {
    var listIds: [UUID]
    var days: [String]

    private enum CodingKeys: String, CodingKey { case listIds, days }

    init(listIds: [UUID], days: [String]) {
        self.listIds = listIds
        self.days = days
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        listIds = try c.decode([UUID].self, forKey: .listIds)
        days = try c.decode([String].self, forKey: .days)
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encodeIDs(listIds, forKey: .listIds)
        try c.encode(days, forKey: .days)
    }

    /// The request's form: lowercase ids and each id or day once, in the order given.
    var body: [String: Any] {
        var seenIDs: Set<UUID> = [], seenDays: Set<String> = []
        return ["listIds": listIds.filter { seenIDs.insert($0).inserted }.map(TripAIStamp.lower),
                "days": days.filter { seenDays.insert($0).inserted }]
    }
}

nonisolated struct TripAIConsent: Codable, Equatable, Sendable {
    var always: Bool
    var grantedAt: Date?

    private enum CodingKeys: String, CodingKey { case always, grantedAt }

    init(always: Bool, grantedAt: Date?) {
        self.always = always
        self.grantedAt = grantedAt
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        always = try c.decode(Bool.self, forKey: .always)
        grantedAt = try c.stampIfPresent(.grantedAt)
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encode(always, forKey: .always)
        try c.encodeStamp(grantedAt, forKey: .grantedAt)
    }
}

nonisolated struct TripAIRun: Codable, Equatable, Sendable {
    var id: UUID
    /// A word of `TripAIRunStatus`, or one this build doesn't know (shown as a run in progress of unknown kind).
    var status: String
    var stage: String?
    var mine: Bool
    var requestedBy: UUID
    var scope: TripAIScope?
    var error: String?
    /// Only the requester's own run carries it (the key is absent or null otherwise).
    var consentExpiresAt: Date?
    var createdAt: Date
    var updatedAt: Date

    private enum CodingKeys: String, CodingKey {
        case id, status, stage, mine, requestedBy, scope, error, consentExpiresAt, createdAt, updatedAt
    }

    init(id: UUID, status: String, stage: String? = nil, mine: Bool, requestedBy: UUID, scope: TripAIScope? = nil,
         error: String? = nil, consentExpiresAt: Date? = nil, createdAt: Date, updatedAt: Date) {
        self.id = id; self.status = status; self.stage = stage; self.mine = mine; self.requestedBy = requestedBy
        self.scope = scope; self.error = error; self.consentExpiresAt = consentExpiresAt
        self.createdAt = createdAt; self.updatedAt = updatedAt
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(UUID.self, forKey: .id)
        status = try c.decode(String.self, forKey: .status)
        stage = try c.decodeIfPresent(String.self, forKey: .stage)
        mine = try c.decode(Bool.self, forKey: .mine)
        requestedBy = try c.decode(UUID.self, forKey: .requestedBy)
        scope = try c.decodeIfPresent(TripAIScope.self, forKey: .scope)
        error = try c.decodeIfPresent(String.self, forKey: .error)
        consentExpiresAt = try c.stampIfPresent(.consentExpiresAt)
        createdAt = try c.stamp(.createdAt)
        updatedAt = try c.stamp(.updatedAt)
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encodeID(id, forKey: .id)
        try c.encode(status, forKey: .status)
        try c.encode(stage, forKey: .stage)
        try c.encode(mine, forKey: .mine)
        try c.encodeID(requestedBy, forKey: .requestedBy)
        try c.encode(scope, forKey: .scope)
        try c.encode(error, forKey: .error)
        if let consentExpiresAt { try c.encodeStamp(consentExpiresAt, forKey: .consentExpiresAt) }
        try c.encodeStamp(createdAt, forKey: .createdAt)
        try c.encodeStamp(updatedAt, forKey: .updatedAt)
    }

    var statusValue: TripAIRunStatus? { TripAIRunStatus(rawValue: status) }
    var stageValue: TripAIStage? { stage.flatMap(TripAIStage.init(rawValue:)) }
    var isGenerating: Bool { statusValue == .generating }
}

nonisolated struct TripAISuggestion: Codable, Equatable, Identifiable, Sendable {
    var id: UUID
    var revision: Int
    /// The stop it sits on.
    var listId: UUID
    var name: String
    var category: String
    var dayDate: String?
    var startAt: Date?
    var endAt: Date?
    var zone: String
    var place: TripAIPlace?
    var reason: String
    var travelMinutes: Int?
    var travelMode: String
    var transport: String
    var routeSource: String?
    var routeCheckedAt: Date?
    var validation: String
    var status: String
    var pollOpen: Bool
    var pollRevisedAt: Date?
    var interested: Int
    var notInterested: Int
    var myVote: String?
    var acceptedItemId: UUID?
    var decidedBy: UUID?
    var decidedAt: Date?
    var createdAt: Date

    /// The contract's 27 keys, in its order.
    nonisolated static let keys = [
        "id", "revision", "listId", "name", "category", "dayDate", "startAt", "endAt", "zone", "place", "reason",
        "travelMinutes", "travelMode", "transport", "routeSource", "routeCheckedAt", "validation", "status", "pollOpen",
        "pollRevisedAt", "interested", "notInterested", "myVote", "acceptedItemId", "decidedBy", "decidedAt", "createdAt",
    ]

    private enum CodingKeys: String, CodingKey {
        case id, revision, listId, name, category, dayDate, startAt, endAt, zone, place, reason, travelMinutes
        case travelMode, transport, routeSource, routeCheckedAt, validation, status, pollOpen, pollRevisedAt
        case interested, notInterested, myVote, acceptedItemId, decidedBy, decidedAt, createdAt
    }

    init(id: UUID, revision: Int = 1, listId: UUID, name: String, category: String = "culture", dayDate: String? = nil,
         startAt: Date? = nil, endAt: Date? = nil, zone: String = "UTC", place: TripAIPlace? = nil, reason: String = "",
         travelMinutes: Int? = nil, travelMode: String = "walk", transport: String = "walk", routeSource: String? = nil,
         routeCheckedAt: Date? = nil, validation: String = "current", status: String = "suggested", pollOpen: Bool = false,
         pollRevisedAt: Date? = nil, interested: Int = 0, notInterested: Int = 0, myVote: String? = nil,
         acceptedItemId: UUID? = nil, decidedBy: UUID? = nil, decidedAt: Date? = nil, createdAt: Date) {
        self.id = id; self.revision = revision; self.listId = listId; self.name = name; self.category = category
        self.dayDate = dayDate; self.startAt = startAt; self.endAt = endAt; self.zone = zone; self.place = place
        self.reason = reason; self.travelMinutes = travelMinutes; self.travelMode = travelMode; self.transport = transport
        self.routeSource = routeSource; self.routeCheckedAt = routeCheckedAt; self.validation = validation
        self.status = status; self.pollOpen = pollOpen; self.pollRevisedAt = pollRevisedAt; self.interested = interested
        self.notInterested = notInterested; self.myVote = myVote; self.acceptedItemId = acceptedItemId
        self.decidedBy = decidedBy; self.decidedAt = decidedAt; self.createdAt = createdAt
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        id = try c.decode(UUID.self, forKey: .id)
        revision = try c.decode(Int.self, forKey: .revision)
        listId = try c.decode(UUID.self, forKey: .listId)
        name = try c.decode(String.self, forKey: .name)
        category = try c.decode(String.self, forKey: .category)
        dayDate = try c.decodeIfPresent(String.self, forKey: .dayDate)
        startAt = try c.stampIfPresent(.startAt)
        endAt = try c.stampIfPresent(.endAt)
        zone = try c.decode(String.self, forKey: .zone)
        place = try c.decodeIfPresent(TripAIPlace.self, forKey: .place)
        reason = try c.decode(String.self, forKey: .reason)
        travelMinutes = try c.decodeIfPresent(Int.self, forKey: .travelMinutes)
        travelMode = try c.decode(String.self, forKey: .travelMode)
        transport = try c.decode(String.self, forKey: .transport)
        routeSource = try c.decodeIfPresent(String.self, forKey: .routeSource)
        routeCheckedAt = try c.stampIfPresent(.routeCheckedAt)
        validation = try c.decode(String.self, forKey: .validation)
        status = try c.decode(String.self, forKey: .status)
        pollOpen = try c.decode(Bool.self, forKey: .pollOpen)
        pollRevisedAt = try c.stampIfPresent(.pollRevisedAt)
        interested = try c.decode(Int.self, forKey: .interested)
        notInterested = try c.decode(Int.self, forKey: .notInterested)
        myVote = try c.decodeIfPresent(String.self, forKey: .myVote)
        acceptedItemId = try c.idIfPresent(.acceptedItemId)
        decidedBy = try c.idIfPresent(.decidedBy)
        decidedAt = try c.stampIfPresent(.decidedAt)
        createdAt = try c.stamp(.createdAt)
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encodeID(id, forKey: .id)
        try c.encode(revision, forKey: .revision)
        try c.encodeID(listId, forKey: .listId)
        try c.encode(name, forKey: .name)
        try c.encode(category, forKey: .category)
        try c.encode(dayDate, forKey: .dayDate)
        try c.encodeStamp(startAt, forKey: .startAt)
        try c.encodeStamp(endAt, forKey: .endAt)
        try c.encode(zone, forKey: .zone)
        try c.encode(place, forKey: .place)
        try c.encode(reason, forKey: .reason)
        try c.encode(travelMinutes, forKey: .travelMinutes)
        try c.encode(travelMode, forKey: .travelMode)
        try c.encode(transport, forKey: .transport)
        try c.encode(routeSource, forKey: .routeSource)
        try c.encodeStamp(routeCheckedAt, forKey: .routeCheckedAt)
        try c.encode(validation, forKey: .validation)
        try c.encode(status, forKey: .status)
        try c.encode(pollOpen, forKey: .pollOpen)
        try c.encodeStamp(pollRevisedAt, forKey: .pollRevisedAt)
        try c.encode(interested, forKey: .interested)
        try c.encode(notInterested, forKey: .notInterested)
        try c.encode(myVote, forKey: .myVote)
        try c.encodeID(acceptedItemId, forKey: .acceptedItemId)
        try c.encodeID(decidedBy, forKey: .decidedBy)
        try c.encodeStamp(decidedAt, forKey: .decidedAt)
        try c.encodeStamp(createdAt, forKey: .createdAt)
    }

    var statusValue: TripAISuggestionStatus? { TripAISuggestionStatus(rawValue: status) }
    var validationValue: TripAIValidation? { TripAIValidation(rawValue: validation) }
    var myVoteValue: TripAIVote? { myVote.flatMap(TripAIVote.init(rawValue:)) }

    /// A build hides a draft whose status it doesn't know (§3.1), and `superseded` ones never come.
    var isShown: Bool { statusValue != nil && statusValue != .superseded }
    var isTimed: Bool { startAt != nil }
}

nonisolated struct TripAIState: Codable, Equatable, Sendable {
    var tripId: UUID
    var mode: TripAIMode
    var available: Bool
    var policyVersion: Int
    var isOwner: Bool
    var canManage: Bool
    var ownerId: UUID
    var adminIds: [UUID]
    var memberCount: Int
    var consent: TripAIConsent
    var run: TripAIRun?
    var suggestions: [TripAISuggestion]
    var serverTime: Date

    /// The contract's 13 keys, in its order.
    nonisolated static let keys = [
        "tripId", "mode", "available", "policyVersion", "isOwner", "canManage", "ownerId", "adminIds", "memberCount",
        "consent", "run", "suggestions", "serverTime",
    ]

    private enum CodingKeys: String, CodingKey {
        case tripId, mode, available, policyVersion, isOwner, canManage, ownerId, adminIds, memberCount
        case consent, run, suggestions, serverTime
    }

    init(tripId: UUID, mode: TripAIMode, available: Bool = true, policyVersion: Int = 1, isOwner: Bool = true,
         canManage: Bool = true, ownerId: UUID, adminIds: [UUID] = [], memberCount: Int = 1,
         consent: TripAIConsent = TripAIConsent(always: false, grantedAt: nil), run: TripAIRun? = nil,
         suggestions: [TripAISuggestion] = [], serverTime: Date) {
        self.tripId = tripId; self.mode = mode; self.available = available; self.policyVersion = policyVersion
        self.isOwner = isOwner; self.canManage = canManage; self.ownerId = ownerId; self.adminIds = adminIds
        self.memberCount = memberCount; self.consent = consent; self.run = run; self.suggestions = suggestions
        self.serverTime = serverTime
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        tripId = try c.decode(UUID.self, forKey: .tripId)
        mode = try c.decode(TripAIMode.self, forKey: .mode)
        available = try c.decode(Bool.self, forKey: .available)
        policyVersion = try c.decode(Int.self, forKey: .policyVersion)
        isOwner = try c.decode(Bool.self, forKey: .isOwner)
        canManage = try c.decode(Bool.self, forKey: .canManage)
        ownerId = try c.decode(UUID.self, forKey: .ownerId)
        adminIds = try c.decode([UUID].self, forKey: .adminIds)
        memberCount = try c.decode(Int.self, forKey: .memberCount)
        consent = try c.decode(TripAIConsent.self, forKey: .consent)
        run = try c.decodeIfPresent(TripAIRun.self, forKey: .run)
        // A draft this build can't read is dropped, never the whole state (a newer server may add shapes).
        var list = try c.nestedUnkeyedContainer(forKey: .suggestions)
        var drafts: [TripAISuggestion] = []
        while !list.isAtEnd {
            if let draft = try? list.decode(TripAISuggestion.self) { drafts.append(draft) } else { _ = try? list.decode(SkippedValue.self) }
        }
        suggestions = drafts
        serverTime = try c.stamp(.serverTime)
    }

    func encode(to encoder: Encoder) throws {
        var c = encoder.container(keyedBy: CodingKeys.self)
        try c.encodeID(tripId, forKey: .tripId)
        try c.encode(mode, forKey: .mode)
        try c.encode(available, forKey: .available)
        try c.encode(policyVersion, forKey: .policyVersion)
        try c.encode(isOwner, forKey: .isOwner)
        try c.encode(canManage, forKey: .canManage)
        try c.encodeID(ownerId, forKey: .ownerId)
        try c.encodeIDs(adminIds, forKey: .adminIds)
        try c.encode(memberCount, forKey: .memberCount)
        try c.encode(consent, forKey: .consent)
        try c.encode(run, forKey: .run)
        try c.encode(suggestions, forKey: .suggestions)
        try c.encodeStamp(serverTime, forKey: .serverTime)
    }

    /// Steps over any JSON value (the unkeyed container only advances once something decodes).
    private struct SkippedValue: Decodable { init(from decoder: Decoder) throws {} }

    /// "Haven't voted" (§3.22): the members who haven't voted on this draft's current revision.
    func notVoted(_ draft: TripAISuggestion) -> Int { max(0, memberCount - draft.interested - draft.notInterested) }

    /// The drafts a screen shows: known statuses, never `superseded`.
    var shownSuggestions: [TripAISuggestion] { suggestions.filter(\.isShown) }
    var polling: Bool { suggestions.contains { $0.pollOpen && $0.statusValue == .suggested } }

    /// This state with `draft` in place of the one with its id (a vote's or a poll's reply is one Suggestion).
    func replacing(_ draft: TripAISuggestion) -> TripAIState {
        var copy = self
        if let index = copy.suggestions.firstIndex(where: { $0.id == draft.id }) { copy.suggestions[index] = draft }
        return copy
    }
}

// MARK: - Other replies

/// `{"questions": {"interests": […], "avoid": […]}}`: the server's ordered ids (§3.30).
nonisolated struct TripAIQuestions: Codable, Equatable, Sendable {
    var interests: [String]
    var avoid: [String]
}

nonisolated struct TripAIConflict: Equatable, Sendable {
    var suggestionId: UUID
    /// `overlap`, `travel`, `outside_stop`, `stop_gone`, `revision_changed` or `not_suggested`.
    var reason: String
}

/// `clearlist_set_trip_admin`'s reply.
nonisolated struct TripAIAdmins: Codable, Equatable, Sendable {
    var tripId: UUID
    var adminIds: [UUID]
    var memberRole: String
}

/// A decision's item: a draft and the revision the person saw.
nonisolated struct TripAIItem: Equatable, Hashable, Sendable {
    var suggestionId: UUID
    var revision: Int
    var json: [String: Any] { ["suggestionId": TripAIStamp.lower(suggestionId), "revision": revision] }
}

/// The nine keys of §3.3, every one required by the server.
nonisolated struct TripAIPreferences: Equatable, Sendable {
    var interests: [String]
    var transport: [String]
    var pace: String
    var budget: String
    var startHour: Int
    var endHour: Int
    var maxWalkMinutes: Int
    var avoid: [String]
    var children = false
    var stepFree = false
    var meals = false

    var body: [String: Any] {
        ["interests": interests, "transport": transport, "pace": pace, "budget": budget, "startHour": startHour,
         "endHour": endHour, "maxWalkMinutes": maxWalkMinutes, "avoid": avoid,
         "needs": ["children": children, "stepFree": stepFree, "meals": meals]]
    }

    /// Whether the server would take it (`invalid_preferences` otherwise): the bounds of §3.3.
    var isValid: Bool {
        func distinct(_ list: [String], within allowed: [String], _ count: ClosedRange<Int>) -> Bool {
            count.contains(list.count) && Set(list).count == list.count && list.allSatisfy(allowed.contains)
        }
        return distinct(interests, within: TripAITaxonomy.interests, 1...7)
            && distinct(transport, within: TripAITaxonomy.transports, 1...4)
            && TripAITaxonomy.paces.contains(pace) && TripAITaxonomy.budgets.contains(budget)
            && (6...20).contains(startHour) && (startHour + 2...23).contains(endHour)
            && (0...240).contains(maxWalkMinutes) && maxWalkMinutes % 15 == 0
            && distinct(avoid, within: TripAITaxonomy.avoids, 0...5)
    }
}

/// `edit`'s `changes`: only what the person changed. The time group goes all together (`dayDate`, `startAt`,
/// `endAt`, each possibly null: all null makes an Idea, a day alone an untimed plan on that day).
nonisolated struct TripAIChanges: Equatable, Sendable {
    struct Time: Equatable, Sendable {
        var dayDate: String?
        var startAt: Date?
        var endAt: Date?
    }
    var name: String?
    var listId: UUID?
    var travelMode: String?
    var time: Time?

    init(name: String? = nil, listId: UUID? = nil, travelMode: String? = nil, time: Time? = nil) {
        self.name = name; self.listId = listId; self.travelMode = travelMode; self.time = time
    }

    var isEmpty: Bool { name == nil && listId == nil && travelMode == nil && time == nil }

    var body: [String: Any] {
        var out: [String: Any] = [:]
        if let name { out["name"] = name }
        if let listId { out["listId"] = TripAIStamp.lower(listId) }
        if let travelMode { out["travelMode"] = travelMode }
        if let time {
            out["dayDate"] = time.dayDate.map { $0 as Any } ?? NSNull()
            out["startAt"] = time.startAt.map { TripAIStamp.string($0) as Any } ?? NSNull()
            out["endAt"] = time.endAt.map { TripAIStamp.string($0) as Any } ?? NSNull()
        }
        return out
    }
}

// MARK: - Errors (§3.2, §3.30)

nonisolated enum TripAIError: Error, Equatable, Sendable {
    // PostgREST (§3.2)
    /// `PGRST202`: the server lacks the feature; hide every AI control.
    case unavailable
    case forbidden
    case accountUnavailable
    case adminsOnly
    case invalidRequest
    case revisionChanged, notSuggested, pollClosed, localDraft, notRestorable, owner, notMember, notTrip, tooMany
    // Edge (§3.30)
    case invalidBody, bodyTooLarge
    case consentRequired
    case runActive(TripAIState?)
    case conflict([TripAIConflict])
    case tripChanged
    case invalidSnapshot, snapshotRequired, snapshotNotAllowed, invalidPreferences, runNotFound
    case scopeInvalid(reason: String?)
    case tripIncomplete(listIds: [UUID])
    case checksRequired(suggestionIds: [UUID])
    case rateLimited(retryAfter: Int?)
    case generationUnavailable(retryAfter: Int?)
    case budgetExhausted(retryAfter: Int?)
    // Transport and anything else
    case unauthorized
    case offline
    case cancelled
    case server(status: Int)
    case malformedReply
    case unknown(status: Int, code: String?)

    /// The apps refresh the state after a refusal instead of retrying (§3.2); not after trouble reaching the server.
    var refreshesState: Bool {
        switch self {
        case .unavailable, .unauthorized, .offline, .cancelled, .server, .malformedReply, .unknown, .accountUnavailable,
             .invalidBody, .bodyTooLarge, .rateLimited, .generationUnavailable, .budgetExhausted, .invalidPreferences,
             .invalidSnapshot, .snapshotRequired, .snapshotNotAllowed:
            return false
        default:
            return true
        }
    }

    /// What the person reads.
    var message: String { TripAIText.message(for: self) }
}

nonisolated extension TripAIError {
    /// A refusal's reply, PostgREST (`{code, message, details, hint}`) or the Edge function (`{error, code, …}`).
    static func from(status: Int, data: Data) -> TripAIError {
        let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] ?? [:]
        let code = object["code"] as? String
        if status == 401 { return .unauthorized }
        if let code, isPostgREST(code) {
            return fromPostgREST(status: status, code: code, message: object["message"] as? String ?? "",
                                 hint: object["hint"] as? String)
        }
        if let code { return fromEdge(status: status, code: code, object: object) }
        return status >= 500 ? .server(status: status) : .unknown(status: status, code: nil)
    }

    /// A request that never got an answer.
    static func from(thrown error: Error) -> TripAIError {
        if let known = error as? TripAIError { return known }
        if error is CancellationError { return .cancelled }
        if error is URLError { return .offline }
        if case SupabaseError.notAuthenticated = error { return .unauthorized }
        return .offline
    }

    /// SQLSTATEs are five characters of capitals and digits; PostgREST's own codes start `PGRST`.
    private static func isPostgREST(_ code: String) -> Bool {
        code.hasPrefix("PGRST") || (code.count == 5 && code.unicodeScalars.allSatisfy { ("A"..."Z").contains($0) || ("0"..."9").contains($0) })
    }

    private static func fromPostgREST(status: Int, code: String, message: String, hint: String?) -> TripAIError {
        switch code {
        case "PGRST202":
            return .unavailable
        case "42501":
            if hint == "account_unavailable" { return .accountUnavailable }
            return message.hasPrefix("Only trip admins") ? .adminsOnly : .forbidden
        case "22023":
            return .invalidRequest
        case "23514" where message.hasPrefix("clearlist_trip_ai: "):
            switch hint {
            case "revision_changed": return .revisionChanged
            case "not_suggested": return .notSuggested
            case "poll_closed": return .pollClosed
            case "local_draft": return .localDraft
            case "not_restorable": return .notRestorable
            case "owner": return .owner
            case "not_member": return .notMember
            case "not_trip": return .notTrip
            case "too_many": return .tooMany
            default: return .unknown(status: status, code: hint ?? code)
            }
        default:
            return status >= 500 ? .server(status: status) : .unknown(status: status, code: code)
        }
    }

    private static func fromEdge(status: Int, code: String, object: [String: Any]) -> TripAIError {
        func ids(_ key: String) -> [UUID] { (object[key] as? [String])?.compactMap(UUID.init(uuidString:)) ?? [] }
        func retry() -> Int? { (object["retryAfter"] as? NSNumber).map { $0.intValue } }
        switch code {
        case "invalid_body": return .invalidBody
        case "body_too_large": return .bodyTooLarge
        case "account_unavailable": return .accountUnavailable
        case "forbidden": return .forbidden
        case "consent_required": return .consentRequired
        case "run_active":
            let state = (object["state"] as? [String: Any])
                .flatMap { try? JSONSerialization.data(withJSONObject: $0) }
                .flatMap { try? JSONDecoder().decode(TripAIState.self, from: $0) }
            return .runActive(state)
        case "conflict":
            let rows = (object["conflicts"] as? [[String: Any]] ?? []).compactMap { row -> TripAIConflict? in
                guard let id = (row["suggestionId"] as? String).flatMap(UUID.init(uuidString:)),
                      let reason = row["reason"] as? String else { return nil }
                return TripAIConflict(suggestionId: id, reason: reason)
            }
            return .conflict(rows)
        case "trip_changed": return .tripChanged
        case "invalid_request": return .invalidRequest
        case "invalid_snapshot": return .invalidSnapshot
        case "snapshot_required": return .snapshotRequired
        case "snapshot_not_allowed": return .snapshotNotAllowed
        case "invalid_preferences": return .invalidPreferences
        case "run_not_found": return .runNotFound
        case "scope_invalid": return .scopeInvalid(reason: object["reason"] as? String)
        case "trip_incomplete": return .tripIncomplete(listIds: ids("listIds"))
        case "checks_required": return .checksRequired(suggestionIds: ids("suggestionIds"))
        case "rate_limited": return .rateLimited(retryAfter: retry())
        case "generation_unavailable": return .generationUnavailable(retryAfter: retry())
        case "budget_exhausted": return .budgetExhausted(retryAfter: retry())
        default: return status >= 500 ? .server(status: status) : .unknown(status: status, code: code)
        }
    }
}

// MARK: - Paths and bodies

nonisolated enum TripAIWire {
    static let statePath = "/rest/v1/rpc/clearlist_trip_ai_state"
    static let votePath = "/rest/v1/rpc/clearlist_trip_ai_vote"
    static let pollPath = "/rest/v1/rpc/clearlist_trip_ai_poll"
    static let discardPath = "/rest/v1/rpc/clearlist_trip_ai_discard"
    static let restorePath = "/rest/v1/rpc/clearlist_trip_ai_restore"
    static let revokePath = "/rest/v1/rpc/clearlist_trip_ai_revoke_consent"
    static let adminPath = "/rest/v1/rpc/clearlist_set_trip_admin"
    static let edgePath = "/functions/v1/trip-ai"
    static let zeroID = "00000000-0000-0000-0000-000000000000"

    static func lower(_ id: UUID) -> String { TripAIStamp.lower(id) }

    // RPC bodies (§3.22–§3.28): exactly the contract's parameters, no caller id.
    static func stateBody(trip: UUID) -> [String: Any] { ["p_trip": lower(trip)] }
    static let probeBody: [String: Any] = ["p_trip": zeroID]

    static func voteBody(suggestion: UUID, revision: Int, value: TripAIVote?) -> [String: Any] {
        ["p_suggestion": lower(suggestion), "p_revision": revision, "p_value": value.map { $0.rawValue as Any } ?? NSNull()]
    }

    static func pollBody(suggestion: UUID, revision: Int, open: Bool) -> [String: Any] {
        ["p_suggestion": lower(suggestion), "p_revision": revision, "p_open": open]
    }

    static func discardBody(items: [TripAIItem]) -> [String: Any] { ["p_items": items.map(\.json)] }

    static func restoreBody(suggestion: UUID, revision: Int) -> [String: Any] {
        ["p_suggestion": lower(suggestion), "p_revision": revision]
    }

    static func revokeBody(trip: UUID) -> [String: Any] { ["p_trip": lower(trip)] }

    static func adminBody(trip: UUID, member: UUID, enabled: Bool) -> [String: Any] {
        ["p_trip": lower(trip), "p_member": lower(member), "p_enabled": enabled]
    }

    // Edge bodies (§3.30): every body has `op` and `tripId`; unknown keys are refused, so only what an op takes.

    /// `localSnapshot` joins only when given: `consent` and `cancel` have no parameter for it, and a shared trip
    /// sends none (the store decides from `state.mode`).
    static func edgeBody(op: String, trip: UUID, fields: [String: Any] = [:], localSnapshot: [String: Any]? = nil) -> [String: Any] {
        var body = fields
        body["op"] = op
        body["tripId"] = lower(trip)
        if let localSnapshot { body["localSnapshot"] = localSnapshot }
        return body
    }

    static func consentBody(trip: UUID, mode: TripAIConsentMode) -> [String: Any] {
        edgeBody(op: "consent", trip: trip, fields: ["mode": mode.rawValue])
    }

    static func questionsBody(trip: UUID, run: UUID, scope: TripAIScope, localSnapshot: [String: Any]?) -> [String: Any] {
        edgeBody(op: "questions", trip: trip, fields: ["runId": lower(run), "scope": scope.body], localSnapshot: localSnapshot)
    }

    static func generateBody(trip: UUID, run: UUID, preferences: TripAIPreferences, replaceIds: [UUID],
                             localSnapshot: [String: Any]?) -> [String: Any] {
        var fields: [String: Any] = ["runId": lower(run), "preferences": preferences.body]
        if !replaceIds.isEmpty {
            var seen: Set<UUID> = []
            fields["replaceIds"] = replaceIds.filter { seen.insert($0).inserted }.map(lower)
        }
        return edgeBody(op: "generate", trip: trip, fields: fields, localSnapshot: localSnapshot)
    }

    static func cancelBody(trip: UUID, run: UUID) -> [String: Any] {
        edgeBody(op: "cancel", trip: trip, fields: ["runId": lower(run)])
    }

    static func acceptBody(trip: UUID, items: [TripAIItem], acknowledgeChecks: Bool, localSnapshot: [String: Any]?) -> [String: Any] {
        var fields: [String: Any] = ["items": items.map(\.json)]
        if acknowledgeChecks { fields["acknowledgeChecks"] = true }
        return edgeBody(op: "accept", trip: trip, fields: fields, localSnapshot: localSnapshot)
    }

    static func editBody(trip: UUID, suggestion: UUID, revision: Int, changes: TripAIChanges, acknowledgeChecks: Bool,
                         localSnapshot: [String: Any]?) -> [String: Any] {
        var fields: [String: Any] = ["suggestionId": lower(suggestion), "revision": revision, "changes": changes.body]
        if acknowledgeChecks { fields["acknowledgeChecks"] = true }
        return edgeBody(op: "edit", trip: trip, fields: fields, localSnapshot: localSnapshot)
    }

    // Replies

    static func state(from data: Data) throws -> TripAIState {
        do { return try JSONDecoder().decode(TripAIState.self, from: data) } catch { throw TripAIError.malformedReply }
    }

    static func suggestion(from data: Data) throws -> TripAISuggestion {
        do { return try JSONDecoder().decode(TripAISuggestion.self, from: data) } catch { throw TripAIError.malformedReply }
    }

    static func questions(from data: Data) throws -> TripAIQuestions {
        struct Reply: Decodable { let questions: TripAIQuestions }
        do { return try JSONDecoder().decode(Reply.self, from: data).questions } catch { throw TripAIError.malformedReply }
    }

    /// `acceptedItemIds`: suggestion id → the new plan's id.
    static func acceptedItemIDs(from data: Data) throws -> [UUID: UUID] {
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let map = object["acceptedItemIds"] as? [String: String] else { throw TripAIError.malformedReply }
        var out: [UUID: UUID] = [:]
        for (key, value) in map {
            guard let suggestion = UUID(uuidString: key), let item = UUID(uuidString: value) else { throw TripAIError.malformedReply }
            out[suggestion] = item
        }
        return out
    }

    static func revoked(from data: Data) throws -> Bool {
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let revoked = object["revoked"] as? Bool else { throw TripAIError.malformedReply }
        return revoked
    }

    static func admins(from data: Data) throws -> TripAIAdmins {
        do { return try JSONDecoder().decode(TripAIAdmins.self, from: data) } catch { throw TripAIError.malformedReply }
    }

    /// The availability probe's answer (§3.22): 200, or 403 `42501` (a refusal means the function exists), is
    /// present; 404 `PGRST202` is absent; anything else is inconclusive (nil).
    static func availability(status: Int, data: Data) -> Bool? {
        if (200..<300).contains(status) { return true }
        switch TripAIError.from(status: status, data: data) {
        case .unavailable: return false
        case .forbidden, .adminsOnly, .accountUnavailable, .invalidRequest: return true
        default: return nil
        }
    }
}
