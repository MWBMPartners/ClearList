import Foundation

struct SyncedListMetadata: Codable, Equatable {
    var name: String
    var emoji: String
    var accentColorHex: String
    var budget: Double?
    /// Event details: whole seconds, and a place within the server's bound.
    var eventAt: Int?
    var eventPlace: String?
    /// The event's end (`event_end_at`, 20261107140000): whole seconds; nil without
    /// a start, before it, or more than 366 days after it (`ServerBounds.eventEndSeconds`).
    /// With `eventAt`, the dates merge group. Journals written before M4 decode it as nil.
    var eventEndAt: Int? = nil
    /// The structured place (`place_*`), within `ServerBounds.place`. With
    /// `eventPlace`, the place merge group. Journals written before M4 decode it as nil.
    var place: Place? = nil

    init(name: String, emoji: String, accentColorHex: String, budget: Double?,
         eventAt: Int? = nil, eventPlace: String? = nil, eventEndAt: Int? = nil, place: Place? = nil) {
        self.name = name; self.emoji = emoji
        self.accentColorHex = accentColorHex; self.budget = ServerBounds.amount(budget)
        self.eventAt = eventAt; self.eventPlace = eventPlace
        self.eventEndAt = eventEndAt; self.place = place
    }

    init(_ list: ClearList) {
        name = list.name; emoji = list.emoji
        accentColorHex = list.accentColorHex; budget = ServerBounds.amount(list.budget)
        eventAt = list.eventDate.flatMap(ServerBounds.epochSeconds)
        eventPlace = list.eventPlace.map { ServerBounds.text($0, limit: ServerBounds.displayNameLength) }
        eventEndAt = ServerBounds.eventEndSeconds(list.eventEndDate.flatMap(ServerBounds.epochSeconds), start: eventAt)
        // The effective place: one `eventPlace` no longer names (an older build edited the text) is never sent.
        place = ServerBounds.place(list.effectivePlace)
    }

    /// Remote places are re-bounded (unlike `event_place`): rounding is idempotent,
    /// and another writer's 7-decimal coordinate must not look like a local edit.
    /// `"infinity"` timestamps parse as absent (`SupabaseTimestamp.parse`).
    init(_ list: RemoteList) {
        name = list.name; emoji = list.emoji
        accentColorHex = list.accentColorHex; budget = ServerBounds.amount(list.budget)
        eventAt = SupabaseTimestamp.parse(list.eventAt).flatMap(ServerBounds.epochSeconds)
        eventPlace = list.eventPlace
        eventEndAt = ServerBounds.eventEndSeconds(SupabaseTimestamp.parse(list.eventEndAt).flatMap(ServerBounds.epochSeconds),
                                                  start: eventAt)
        place = ServerBounds.place(Place(list))
    }

    /// Field by field; `eventPlace` scalar by scalar (`ClearList.sameText`), not by Swift's canonical equivalence,
    /// as the server compares text.
    static func == (a: Self, b: Self) -> Bool {
        a.name == b.name && a.emoji == b.emoji && a.accentColorHex == b.accentColorHex && a.budget == b.budget
            && a.eventAt == b.eventAt && ClearList.sameText(a.eventPlace, b.eventPlace)
            && a.eventEndAt == b.eventEndAt && a.place == b.place
    }

    /// The event columns for a full row, only those that are set: `event_at`,
    /// `event_end_at`, `event_place`, and the six `place_*` (explicit nulls for its
    /// missing optionals) once there's a place. A list that never had an end or a
    /// place sends neither, so servers before 20261107140000 still take it.
    var eventFields: [String: Any] {
        var fields: [String: Any] = [:]
        if let eventAt { fields["event_at"] = Self.timestamp(eventAt) }
        if let eventEndAt { fields["event_end_at"] = Self.timestamp(eventEndAt) }
        if let eventPlace { fields["event_place"] = eventPlace }
        if let place { fields.merge(place.columns) { _, new in new } }
        return fields
    }

    /// `eventFields` with every event column, null when unset, for a list row
    /// only its owner writes (`SupabaseRows.list(soleWriter:)`: the first share
    /// and the personal backup): `event_at` and `event_place` (20261019120000,
    /// live), `event_end_at` and the six `place_*` (20261107140000, which ROLLOUT
    /// requires before the apps ship). An event, end or place removed after a
    /// backup is then removed on the server too, before anyone joins.
    var soleWriterEventFields: [String: Any] {
        var fields = eventFields
        let unset: [String: Any] = ["event_at": NSNull(), "event_end_at": NSNull(), "event_place": NSNull()]
        fields.merge(unset.merging(Place.clearedColumns) { kept, _ in kept }) { set, _ in set }
        return fields
    }

    /// A whole-second UTC `Z` timestamp.
    private static func timestamp(_ seconds: Int) -> String {
        SupabaseTimestamp.string(from: ServerBounds.date(epochSeconds: seconds))
    }

    /// The server's copy (`self`) with every field the user changed since
    /// `baseline` kept. Without a baseline nothing proves a local value is an
    /// edit rather than a stale copy (a list rejoined after revocation, or one
    /// that reached this device through iCloud), so the server's copy wins:
    /// keeping local values here would PATCH them over every member's list.
    func merging(local: Self, baseline: Self?) -> Self {
        guard let baseline else { return self }
        var result = self
        if local.name != baseline.name { result.name = local.name }
        if local.emoji != baseline.emoji { result.emoji = local.emoji }
        if local.accentColorHex != baseline.accentColorHex { result.accentColorHex = local.accentColorHex }
        if local.budget != baseline.budget { result.budget = local.budget }
        // Two merge groups (M4 design §1.6): each merges as a whole, so a
        // concurrent text edit and place pick (or start and end) can't mix into a
        // mismatched pair. Any local change to a group keeps all of its local fields.
        if local.eventAt != baseline.eventAt || local.eventEndAt != baseline.eventEndAt {
            result.eventAt = local.eventAt
            result.eventEndAt = local.eventEndAt
        }
        if !ClearList.sameText(local.eventPlace, baseline.eventPlace) || local.place != baseline.place {
            result.eventPlace = local.eventPlace
            result.place = local.place
        }
        return result
    }

    func changes(since baseline: Self?) -> [String: Any] {
        var result: [String: Any] = [:]
        if baseline?.name != name { result["name"] = name }
        if baseline?.emoji != emoji { result["emoji"] = emoji }
        if baseline?.accentColorHex != accentColorHex { result["accent_color_hex"] = accentColorHex }
        if baseline == nil || baseline?.budget != budget { result["budget"] = budget.map { $0 as Any } ?? NSNull() }
        // Each group is PATCHed whole. Unset columns stay out of a first push, and
        // an end or a place that was never set is never sent (older servers lack
        // those columns); clearing one sends null.
        if baseline?.eventAt != eventAt || baseline?.eventEndAt != eventEndAt {
            if baseline != nil || eventAt != nil {
                result["event_at"] = eventAt.map { Self.timestamp($0) as Any } ?? NSNull()
            }
            if baseline?.eventEndAt != nil || eventEndAt != nil {
                result["event_end_at"] = eventEndAt.map { Self.timestamp($0) as Any } ?? NSNull()
            }
        }
        if !ClearList.sameText(baseline?.eventPlace, eventPlace) || baseline?.place != place {
            if baseline != nil || eventPlace != nil {
                result["event_place"] = eventPlace.map { $0 as Any } ?? NSNull()
            }
            if baseline?.place != nil || place != nil {
                result.merge(place?.columns ?? Place.clearedColumns) { _, new in new }
            }
        }
        return result
    }

    func apply(to list: ClearList) {
        if list.name != name { list.name = name }
        if list.emoji != emoji { list.emoji = emoji }
        if list.accentColorHex != accentColorHex { list.accentColorHex = accentColorHex }
        if list.budget != budget { list.budget = budget }
        if list.eventDate.flatMap(ServerBounds.epochSeconds) != eventAt { list.eventDate = eventAt.map(ServerBounds.date(epochSeconds:)) }
        if list.eventEndDate.flatMap(ServerBounds.epochSeconds) != eventEndAt {
            list.eventEndDate = eventEndAt.map(ServerBounds.date(epochSeconds:))
        }
        // The text and the place come from the same merged group, so they never disagree.
        if !ClearList.sameText(list.eventPlace, eventPlace) { list.eventPlace = eventPlace }
        if list.place != place { list.place = place }
    }
}

struct ListMetadataJournal: Codable {
    struct Entry: Codable {
        var fields: SyncedListMetadata
        var baseline: SyncedListMetadata?
        var revision = UUID()
    }
    private(set) var pending: [String: Entry] = [:]
    private(set) var acknowledged: [String: SyncedListMetadata] = [:]

    mutating func record(_ fields: SyncedListMetadata, listID: UUID) {
        let key = listID.uuidString
        // Keep a reversal while an older version may already be in flight.
        // Its acknowledgment will rebase this entry and send the reversal.
        if fields == acknowledged[key], pending[key] == nil { return }
        if pending[key]?.fields == fields { return }
        pending[key] = Entry(fields: fields, baseline: acknowledged[key])
    }

    mutating func receive(_ remote: SyncedListMetadata, local: SyncedListMetadata, listID: UUID) -> SyncedListMetadata {
        let key = listID.uuidString
        let merged: SyncedListMetadata
        if let entry = pending[key] {
            merged = remote.merging(local: local, baseline: entry.baseline)
        } else if let baseline = acknowledged[key] {
            merged = remote.merging(local: local, baseline: baseline)
        } else {
            merged = remote
        }
        acknowledged[key] = remote
        pending.removeValue(forKey: key)
        record(merged, listID: listID)
        return merged
    }

    /// Takes the server's copy as both the state and the baseline (a fresh
    /// join or a rejoin): no unsent local edit survives, nothing is sent.
    mutating func adopt(_ remote: SyncedListMetadata, listID: UUID) {
        acknowledged[listID.uuidString] = remote
        pending.removeValue(forKey: listID.uuidString)
    }

    /// A shared list with no baseline (journal lost, list arrived through
    /// iCloud, upgrade) would send every field of its next edit. Assume the
    /// local copy is what the server last held, so only later edits are sent;
    /// the next pull, merged against it, then takes the server's values for
    /// every field not edited since. A pending entry is never replaced.
    @discardableResult
    mutating func seedMissingBaseline(_ local: SyncedListMetadata, listID: UUID) -> Bool {
        let key = listID.uuidString
        guard acknowledged[key] == nil, pending[key] == nil else { return false }
        acknowledged[key] = local
        return true
    }

    mutating func acknowledge(_ entry: Entry, listID: UUID) {
        let key = listID.uuidString
        guard pending[key] != nil else { return }
        acknowledged[key] = entry.fields
        if pending[key]?.revision == entry.revision {
            pending.removeValue(forKey: key)
        } else {
            pending[key]?.baseline = entry.fields
        }
    }

    mutating func remove(listID: UUID) {
        pending.removeValue(forKey: listID.uuidString)
        acknowledged.removeValue(forKey: listID.uuidString)
    }
}
