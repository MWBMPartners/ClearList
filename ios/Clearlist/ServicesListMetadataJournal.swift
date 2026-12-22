import Foundation

/// The `project_*` columns (API_CONTRACT §14.1). Only a list that is or was a project has them, so no other list's
/// writes change.
struct SyncedProject: Codable, Equatable {
    var type: String? = nil
    /// The budget pair: both or neither.
    var budgetMinor: Int? = nil
    var budgetCurrency: String? = nil

    init(type: String?, budgetMinor: Int?, budgetCurrency: String?) {
        self.type = type
        let valid = budgetMinor.map { (1...Int(ProjectSummary.maxMinor)).contains($0) } == true
            && budgetCurrency.map { $0.utf8.count == 3 && $0.utf8.allSatisfy { (65...90).contains($0) } } == true
        self.budgetMinor = valid ? budgetMinor : nil
        self.budgetCurrency = valid ? budgetCurrency : nil
    }

    func hasSameBudget(_ other: SyncedProject?) -> Bool {
        other?.budgetMinor == budgetMinor && other?.budgetCurrency == budgetCurrency
    }
}

/// What the trip hub keeps on a trip's row (API_CONTRACT §18.1). Only an itinerary has one, so no other list's writes
/// change.
struct SyncedTrip: Codable, Equatable {
    var travellers: Int? = nil
    /// `StayDraft.text`, whether or not this version can read it. One value: the last editor's, whole.
    var stayDraft: String? = nil
    /// The budget pair: both or neither.
    var budgetMinor: Int? = nil
    var budgetCurrency: String? = nil
    /// The row didn't say what the draft is (`RemoteList.sendsStayDraft`); `ListMetadataJournal.receive` fills it in.
    var lacksDraft: Bool? = nil

    init() {}

    init(travellers: Int?, stayDraft: String?, budgetMinor: Int?, budgetCurrency: String?) {
        self.travellers = travellers.flatMap { (1...99).contains($0) ? $0 : nil }
        self.stayDraft = ServerBounds.stored(stayDraft, limit: StayDraft.maxLength)
        if budgetMinor != 0, let budget = ServerBounds.cost(budgetMinor, budgetCurrency) {
            self.budgetMinor = budget.minor
            self.budgetCurrency = budget.currency
        }
    }

    init(_ list: ClearList) {
        self.init(travellers: list.travellers, stayDraft: list.stayDraftJSON,
                  budgetMinor: list.projectBudgetMinor, budgetCurrency: list.projectBudgetCurrency)
    }

    func hasSameBudget(_ other: Self) -> Bool {
        budgetMinor == other.budgetMinor && budgetCurrency == other.budgetCurrency
    }

    /// The columns that are set.
    var columns: [String: Any] { changes(since: Self()) }

    /// Each column that differs; clearing one sends null.
    func changes(since baseline: Self) -> [String: Any] {
        var result: [String: Any] = [:]
        if travellers != baseline.travellers { result["travellers"] = travellers.map { $0 as Any } ?? NSNull() }
        if stayDraft != baseline.stayDraft { result["stay_draft"] = stayDraft.map { $0 as Any } ?? NSNull() }
        if !hasSameBudget(baseline) {
            result["project_budget_minor"] = budgetMinor.map { $0 as Any } ?? NSNull()
            result["project_budget_currency"] = budgetCurrency.map { $0 as Any } ?? NSNull()
        }
        return result
    }

    func merging(local: Self, baseline: Self) -> Self {
        var result = self
        if local.travellers != baseline.travellers { result.travellers = local.travellers }
        if local.stayDraft != baseline.stayDraft { result.stayDraft = local.stayDraft }
        if !local.hasSameBudget(baseline) {
            result.budgetMinor = local.budgetMinor
            result.budgetCurrency = local.budgetCurrency
        }
        return result
    }

    /// Compared as sent, so one taken away here (0 or "") stays marked.
    func apply(to list: ClearList) {
        let held = Self(list)
        if held.travellers != travellers { list.travellers = travellers }
        if held.stayDraft != stayDraft { list.stayDraftJSON = stayDraft }
        if !held.hasSameBudget(self) {
            list.projectBudgetMinor = budgetMinor
            list.projectBudgetCurrency = budgetCurrency
        }
    }
}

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
    /// The structure group (`layout`, `parent_list_id`, `root_list_id`, `sort_order_in_parent`; 20261107150000,
    /// M5 design §1.7): owner-only, merged and sent as a whole. Ids lowercased. Journals written before M5
    /// decode them as nil.
    var layout: String? = nil
    var parentListID: String? = nil
    var rootListID: String? = nil
    var sortOrderInParent: Int? = nil
    /// The group the list is in (`group_id`, 20261219100000): the fifth structure column, owner-only like the
    /// other four (docs/groups/DESIGN.md D15). Lowercased. Journals written before groups decode it as nil.
    var groupID: String? = nil
    /// Nil for a list that is no project, and for a server that doesn't say (before 20261223100000): never a
    /// reason to clear what the device holds. Journals written before projects decode it as nil.
    var project: SyncedProject? = nil
    /// Nil for a list that is no trip, and for a server that doesn't say (before 20261228100000): never a reason to clear
    /// what the device holds. Journals written before it decode it as nil.
    var trip: SyncedTrip? = nil
    /// What the list is for (20270101100000). "" is none; nil when the server doesn't say or the device never had one,
    /// which is never a reason to clear what the other holds.
    var purpose: String? = nil

    init(name: String, emoji: String, accentColorHex: String, budget: Double?,
         eventAt: Int? = nil, eventPlace: String? = nil, eventEndAt: Int? = nil, place: Place? = nil,
         layout: String? = nil, parentListID: String? = nil, rootListID: String? = nil, sortOrderInParent: Int? = nil,
         groupID: String? = nil) {
        self.name = name; self.emoji = emoji
        self.accentColorHex = accentColorHex; self.budget = ServerBounds.amount(budget)
        self.eventAt = eventAt; self.eventPlace = eventPlace
        self.eventEndAt = eventEndAt; self.place = place
        self.layout = ServerBounds.layout(layout)
        self.parentListID = parentListID?.lowercased(); self.rootListID = rootListID?.lowercased()
        self.sortOrderInParent = ServerBounds.sortOrderInParent(sortOrderInParent)
        self.groupID = groupID?.lowercased()
    }

    init(_ list: ClearList) {
        name = list.name; emoji = list.emoji
        accentColorHex = list.accentColorHex; budget = ServerBounds.amount(list.budget)
        eventAt = list.eventDate.flatMap(ServerBounds.epochSeconds)
        eventPlace = list.eventPlace.map { ServerBounds.text($0, limit: ServerBounds.displayNameLength) }
        eventEndAt = ServerBounds.eventEndSeconds(list.eventEndDate.flatMap(ServerBounds.epochSeconds), start: eventAt)
        // The effective place: one `eventPlace` no longer names (an older build edited the text) is never sent.
        place = ServerBounds.place(list.effectivePlace)
        layout = ServerBounds.layout(list.layout)
        parentListID = list.parentListID?.uuidString.lowercased()
        rootListID = list.rootListID?.uuidString.lowercased()
        sortOrderInParent = ServerBounds.sortOrderInParent(list.sortOrderInParent)
        groupID = list.groupID?.uuidString.lowercased()
        if list.layout == ProjectLayout.project || list.projectType != nil {
            project = SyncedProject(type: list.projectType, budgetMinor: list.projectBudgetMinor, budgetCurrency: list.projectBudgetCurrency)
        }
        if list.isItinerary { trip = SyncedTrip(list) }
        purpose = UniversalColumns.live ? list.purpose.map { ServerBounds.text($0, limit: ServerBounds.purposeLength) } : nil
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
        layout = ServerBounds.layout(list.layout)
        parentListID = list.parentListID?.lowercased()
        rootListID = list.rootListID?.lowercased()
        sortOrderInParent = ServerBounds.sortOrderInParent(list.sortOrderInParent)
        groupID = list.groupID?.lowercased()
        if list.sendsProjectColumns, list.layout == ProjectLayout.project || list.projectType != nil {
            project = SyncedProject(type: list.projectType, budgetMinor: list.projectBudgetMinor, budgetCurrency: list.projectBudgetCurrency)
        }
        if list.sendsTripColumns, list.layout == TripLayout.itinerary {
            var trip = SyncedTrip(travellers: list.travellers, stayDraft: list.stayDraft,
                                  budgetMinor: list.projectBudgetMinor, budgetCurrency: list.projectBudgetCurrency)
            trip.lacksDraft = list.sendsStayDraft ? nil : true
            self.trip = trip
        }
        purpose = list.sendsPurpose ? list.purpose ?? "" : nil
    }

    /// Field by field; `eventPlace` scalar by scalar (`ClearList.sameText`), not by Swift's canonical equivalence,
    /// as the server compares text.
    static func == (a: Self, b: Self) -> Bool {
        a.name == b.name && a.emoji == b.emoji && a.accentColorHex == b.accentColorHex && a.budget == b.budget
            && a.eventAt == b.eventAt && ClearList.sameText(a.eventPlace, b.eventPlace)
            && a.eventEndAt == b.eventEndAt && a.place == b.place && a.hasSameStructure(as: b) && a.project == b.project
            && a.trip ?? SyncedTrip() == b.trip ?? SyncedTrip()
            && a.purpose ?? "" == b.purpose ?? ""
    }

    // MARK: Structure (M5)

    /// The five structure fields are equal.
    func hasSameStructure(as other: Self) -> Bool {
        layout == other.layout && parentListID == other.parentListID && rootListID == other.rootListID
            && sortOrderInParent == other.sortOrderInParent && groupID == other.groupID
    }

    /// Whether any structure field is set (a trip, or a list in one).
    var hasStructure: Bool {
        layout != nil || parentListID != nil || rootListID != nil || sortOrderInParent != nil || groupID != nil
    }

    /// A copy with `other`'s four structure fields (members always take the server's shape; a refused or
    /// corrected shape snaps back to it).
    func adoptingStructure(of other: Self) -> Self {
        var copy = self
        copy.layout = other.layout; copy.parentListID = other.parentListID
        copy.rootListID = other.rootListID; copy.sortOrderInParent = other.sortOrderInParent
        copy.groupID = other.groupID
        return copy
    }

    /// A copy with the remote row's four structure fields.
    func adoptingStructure(of remote: RemoteList) -> Self { adoptingStructure(of: Self(remote)) }

    /// A copy with the structure the server returned from a PATCH (`patchListMetadataRow`).
    func adoptingStructure(of shape: RemoteListShape) -> Self {
        var copy = self
        copy.layout = ServerBounds.layout(shape.layout); copy.parentListID = shape.parentListID?.lowercased()
        copy.rootListID = shape.rootListID?.lowercased(); copy.sortOrderInParent = ServerBounds.sortOrderInParent(shape.sortOrderInParent)
        copy.groupID = shape.groupID?.lowercased()
        return copy
    }

    /// The structure columns for a full row: all four (values or null) once any is set, else none, so a list
    /// that was never in a trip sends none (servers before 20261107150000 take it). Only the owner's or a
    /// personal copy's rows carry them (`SupabaseRows.list`).
    var structureFields: [String: Any] {
        hasStructure ? structureColumns : [:]
    }

    /// All four structure columns, null when unset: for a row only its owner writes (the first share, the
    /// personal backup), so a list moved out of a trip or turned back into a list is reshaped on the server too.
    var soleWriterStructureFields: [String: Any] { structureColumns }

    private var structureColumns: [String: Any] {
        ["layout": layout.map { $0 as Any } ?? NSNull(),
         "parent_list_id": parentListID.map { $0 as Any } ?? NSNull(),
         "root_list_id": rootListID.map { $0 as Any } ?? NSNull(),
         "sort_order_in_parent": sortOrderInParent.map { $0 as Any } ?? NSNull(),
         "group_id": groupID.map { $0 as Any } ?? NSNull()]
    }

    /// The structure columns a patch carries (`patchListMetadataRow` asks for the stored shape back).
    static let structureColumnNames: Set<String> = ["layout", "parent_list_id", "root_list_id", "sort_order_in_parent", "group_id"]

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

    /// The project columns for a full row: only what is set.
    var projectFields: [String: Any] {
        var fields: [String: Any] = [:]
        if let type = project?.type { fields["project_type"] = type }
        if let minor = project?.budgetMinor, let currency = project?.budgetCurrency {
            fields["project_budget_minor"] = minor
            fields["project_budget_currency"] = currency
        }
        return fields
    }

    /// `projectFields` with a cleared budget as nulls, for a row only its owner writes.
    var soleWriterProjectFields: [String: Any] {
        guard project != nil else { return [:] }
        return projectFields.merging(["project_budget_minor": NSNull(), "project_budget_currency": NSNull()]) { set, _ in set }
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
        var result = self
        // A server that says nothing about the project leaves the device's.
        if result.project == nil { result.project = local.project }
        // A server that says nothing about the trip leaves the device's.
        if result.trip == nil { result.trip = local.trip }
        if result.purpose == nil { result.purpose = local.purpose }
        guard let baseline else { return result }
        if local.name != baseline.name { result.name = local.name }
        if local.emoji != baseline.emoji { result.emoji = local.emoji }
        if local.accentColorHex != baseline.accentColorHex { result.accentColorHex = local.accentColorHex }
        if local.budget != baseline.budget { result.budget = local.budget }
        if local.purpose ?? "" != baseline.purpose ?? "" { result.purpose = local.purpose }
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
        // The structure group as a whole (M5 §4.8): only the owner's copy ever has a local change to keep;
        // members pass a local copy that already took the server's shape.
        if !local.hasSameStructure(as: baseline) { result = result.adoptingStructure(of: local) }
        // The type on its own, the budget pair as a whole.
        if let mine = local.project, project != nil {
            if mine.type != baseline.project?.type { result.project?.type = mine.type }
            if !mine.hasSameBudget(baseline.project) {
                result.project?.budgetMinor = mine.budgetMinor
                result.project?.budgetCurrency = mine.budgetCurrency
            }
        }
        if let trip, let mine = local.trip { result.trip = trip.merging(local: mine, baseline: baseline.trip ?? SyncedTrip()) }
        return result
    }

    /// The patch to send. `includeStructure` is false for anyone but the owner, whose shape the server keeps
    /// anyway: structure columns are then never sent. When true, all four go once the group differs from the
    /// baseline (a first push only when one is set).
    func changes(since baseline: Self?, includeStructure: Bool) -> [String: Any] {
        var result = changes(since: baseline)
        if includeStructure, baseline.map({ !hasSameStructure(as: $0) }) ?? hasStructure {
            result.merge(structureColumns) { _, new in new }
        }
        return result
    }

    /// The patch without structure columns (any other field as `changes(since:includeStructure:)`).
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
        if let project {
            // The type is never cleared: an older app's other layout plus a type is how a project is known again.
            if let type = project.type, type != baseline?.project?.type { result["project_type"] = type }
            if !project.hasSameBudget(baseline?.project), baseline?.project != nil || project.budgetMinor != nil {
                result["project_budget_minor"] = project.budgetMinor.map { $0 as Any } ?? NSNull()
                result["project_budget_currency"] = project.budgetCurrency.map { $0 as Any } ?? NSNull()
            }
        }
        if let trip { result.merge(trip.changes(since: baseline?.trip ?? SyncedTrip())) { _, new in new } }
        if let purpose, purpose != baseline?.purpose ?? "" { result["purpose"] = purpose.isEmpty ? NSNull() : purpose as Any }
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
        applyStructure(to: list)
        if let project {
            if list.projectType != project.type { list.projectType = project.type }
            if list.projectBudgetMinor != project.budgetMinor { list.projectBudgetMinor = project.budgetMinor }
            if list.projectBudgetCurrency != project.budgetCurrency { list.projectBudgetCurrency = project.budgetCurrency }
        }
        trip?.apply(to: list)
        if let purpose, list.purpose ?? "" != purpose { list.purpose = purpose }
    }

    /// The four structure fields, each only when it differs. A parent or root id that isn't a uuid reads as nil.
    func applyStructure(to list: ClearList) {
        if list.layout != layout { list.layout = layout }
        let parent = parentListID.flatMap(UUID.init(uuidString:))
        if list.parentListID != parent { list.parentListID = parent }
        let root = rootListID.flatMap(UUID.init(uuidString:))
        if list.rootListID != root { list.rootListID = root }
        if list.sortOrderInParent != sortOrderInParent { list.sortOrderInParent = sortOrderInParent }
        let group = groupID.flatMap(UUID.init(uuidString:))
        if list.groupID != group { list.groupID = group }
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
    /// Lists whose `acknowledged` entry is only `seedMissingBaseline`'s assumption, not a state the server
    /// was seen to hold (M5: a stop that reached this device through iCloud and is absent from the server
    /// must be uploaded, not removed, §4.4). Optional, so journals written before M5 decode (as none).
    private var seededKeys: Set<String>? = nil

    /// Whether the server was seen to hold this list (pulled, adopted or acknowledged), as opposed to a
    /// seeded assumption or nothing.
    func hasServerBaseline(_ listID: UUID) -> Bool {
        let key = listID.uuidString
        return acknowledged[key] != nil && seededKeys?.contains(key) != true
    }

    private mutating func confirm(_ key: String) {
        guard seededKeys?.remove(key) != nil, seededKeys?.isEmpty == true else { return }
        seededKeys = nil
    }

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
        var remote = remote
        if remote.trip?.lacksDraft == true {
            remote.trip?.lacksDraft = nil
            remote.trip?.stayDraft = (acknowledged[key] ?? local).trip?.stayDraft
        }
        let merged: SyncedListMetadata
        if let entry = pending[key] {
            merged = remote.merging(local: local, baseline: entry.baseline)
        } else if let baseline = acknowledged[key] {
            merged = remote.merging(local: local, baseline: baseline)
        } else {
            merged = remote
        }
        acknowledged[key] = remote
        confirm(key)
        pending.removeValue(forKey: key)
        record(merged, listID: listID)
        return merged
    }

    /// Takes the server's copy as both the state and the baseline (a fresh
    /// join or a rejoin): no unsent local edit survives, nothing is sent.
    mutating func adopt(_ remote: SyncedListMetadata, listID: UUID) {
        acknowledged[listID.uuidString] = remote
        confirm(listID.uuidString)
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
        seededKeys = (seededKeys ?? []).union([key])
        return true
    }

    mutating func acknowledge(_ entry: Entry, listID: UUID) {
        let key = listID.uuidString
        guard pending[key] != nil else { return }
        acknowledged[key] = entry.fields
        confirm(key)
        if pending[key]?.revision == entry.revision {
            pending.removeValue(forKey: key)
        } else {
            pending[key]?.baseline = entry.fields
        }
    }

    /// `entry` was sent, but the server stored another shape (it corrected a root, kept a layout on a trip
    /// with stops, or kept the old shape for a non-owner): the stored shape becomes the baseline, and a
    /// newer pending entry that still carries the sent shape takes the stored one, so the shape snaps back
    /// instead of being sent again (M5 §4.6). Returns the stored fields.
    @discardableResult
    mutating func acknowledge(_ entry: Entry, listID: UUID, storedShape: RemoteListShape) -> SyncedListMetadata {
        let key = listID.uuidString
        let stored = entry.fields.adoptingStructure(of: storedShape)
        guard pending[key] != nil else { return stored }
        acknowledged[key] = stored
        confirm(key)
        if pending[key]?.revision == entry.revision {
            pending.removeValue(forKey: key)
        } else if var newer = pending[key] {
            newer.baseline = stored
            if newer.fields.hasSameStructure(as: entry.fields) { newer.fields = newer.fields.adoptingStructure(of: stored) }
            if newer.fields == stored { pending.removeValue(forKey: key) } else { pending[key] = newer }
        }
        return stored
    }

    /// The server refused the pending entry's shape (HTTP 400, `23514 clearlist_tree:`): its structure goes
    /// back to the baseline's (none without one), and everything else stays pending. Returns the entry to send
    /// next, or nil when only the shape differed.
    mutating func dropStructure(listID: UUID) -> Entry? {
        let key = listID.uuidString
        guard var entry = pending[key] else { return nil }
        let baseline = entry.baseline ?? acknowledged[key]
        entry.fields = baseline.map { entry.fields.adoptingStructure(of: $0) }
            ?? entry.fields.adoptingStructure(of: SyncedListMetadata(name: "", emoji: "", accentColorHex: "", budget: nil))
        if let baseline, entry.fields == baseline {
            pending.removeValue(forKey: key)
            return nil
        }
        pending[key] = entry
        return entry
    }

    mutating func remove(listID: UUID) {
        pending.removeValue(forKey: listID.uuidString)
        acknowledged.removeValue(forKey: listID.uuidString)
        confirm(listID.uuidString)
    }
}
