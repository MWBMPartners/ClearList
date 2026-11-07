//
//  ServicesSharedListItemMerge.swift
//  Clearlist
//
//  The replicated fields of a shared ListItem, and the three-way merge used
//  when a collaborator's change arrives while local edits are still unsent.
//

import Foundation

/// What the server's columns accept: CHECK constraints on text and
/// numeric(10,2) money. Values are brought into range at the sync boundary,
/// so local == server and a push can never be rejected (and retried) forever.
// Pure value/string utilities with no actor state: callable from any context
// (incl. the nonisolated Codable/value members below), not main-actor-bound.
nonisolated enum ServerBounds {
    static let nameLength = 1000
    static let notesLength = 10_000
    static let displayNameLength = 200
    static let maxAmount = 99_999_999.99
    /// `list_items.link`'s CHECK (20261107120000): at most 2048 characters.
    static let linkLength = 2048

    /// A link the server's CHECK accepts, unchanged, else nil: it starts with
    /// "https://", has at most `linkLength` Unicode scalars (Postgres
    /// `char_length`), and no whitespace, control, zero-width character (set S,
    /// `LinkURL.isRefused`) or backslash. A link is dropped, never cut: a cut
    /// URL is a different, broken page.
    static func link(_ value: String?) -> String? {
        guard let value, value.unicodeScalars.starts(with: "https://".unicodeScalars) else { return nil }
        var count = 0
        for scalar in value.unicodeScalars {
            count += 1
            guard count <= linkLength, scalar != "\\", !LinkURL.isRefused(scalar) else { return nil }
        }
        return value
    }

    /// Finite and within 0…100 000; a non-finite quantity becomes 1.
    static func quantity(_ value: Double) -> Double {
        value.isFinite ? min(max(value, 0), 100_000) : 1
    }

    /// Prices and budgets: finite and within 0…maxAmount; non-finite becomes nil.
    static func amount(_ value: Double?) -> Double? {
        guard let value, value.isFinite else { return nil }
        return min(max(value, 0), maxAmount)
    }

    /// Latest instant stored as whole seconds: 9999-12-31T23:59:59Z, the last
    /// date an ISO 8601 four-digit year (and so the server's timestamp parser)
    /// accepts without ambiguity.
    static let latestEpochSecond: Int = 253_402_300_799

    /// Whole seconds since 1970 for a stored timestamp, or nil when the date is
    /// not a real instant. `Int(Double)` traps on NaN, infinity and values
    /// beyond Int's range, and a companion device or an older build can hand
    /// over any Date (e.g. `.distantFuture` or one decoded from a huge number),
    /// so clamp first: before 1970 becomes 0, after year 9999 the last second.
    static func epochSeconds(_ date: Date) -> Int? {
        let seconds = date.timeIntervalSince1970
        guard seconds.isFinite else { return nil }
        let clamped = min(max(seconds.rounded(.down), 0), Double(latestEpochSecond))
        return Int(exactly: clamped)
    }

    /// The Date for stored whole seconds, brought into the same range.
    static func date(epochSeconds: Int) -> Date {
        Date(timeIntervalSince1970: TimeInterval(min(max(epochSeconds, 0), latestEpochSecond)))
    }

    /// Postgres `char_length` counts Unicode scalars; cut at a Character
    /// boundary so an emoji or accented letter is never split.
    static func text(_ value: String, limit: Int) -> String {
        guard value.unicodeScalars.count > limit else { return value }
        var scalars = 0
        var end = value.startIndex
        for character in value {
            scalars += character.unicodeScalars.count
            guard scalars <= limit else { break }
            end = value.index(after: end)
        }
        return String(value[..<end])
    }

    // MARK: Places and date ranges (20261107140000, 20261107140100)

    /// `grocery_lists.place_address`'s CHECK: 1-500 characters.
    static let addressLength = 500
    /// `place_maps_id`: 1-200 printable ASCII characters.
    static let mapsIDLength = 200
    /// `place_tz`: at most 64 characters.
    static let timeZoneIDLength = 64
    /// The longest event (`grocery_lists_event_consistency`, 20261107140100): an end
    /// more than 366 days after the start is dropped.
    static let maxEventSpanSeconds = 366 * 86_400

    /// A coordinate to 6 decimal places (about 11 cm), half away from zero, -0
    /// becoming 0. The same IEEE operations as Android's `ServerBounds.coordinate`,
    /// so both agree bit for bit.
    static func coordinate(_ v: Double) -> Double {
        let r = (v.sign == .minus ? -1.0 : 1.0) * (abs(v) * 1_000_000 + 0.5).rounded(.down) / 1_000_000
        return r == 0 ? 0 : r
    }

    /// The place the server's CHECKs accept, field by field (design §1.1), or nil:
    /// - the name trimmed, cut to `displayNameLength` and trimmed again (so the rule
    ///   is idempotent); empty means no place;
    /// - the address's lines (split at `\n`/`\r`) trimmed, empty ones dropped,
    ///   joined with ", ", cut to `addressLength` and trimmed; empty means none;
    /// - each coordinate finite and in range (else no place), then `coordinate`;
    /// - the Maps ID and the zone kept only when valid: **dropped**, never cut.
    /// `place(place(p)) == place(p)`.
    static func place(_ p: Place?) -> Place? {
        guard let p else { return nil }
        let name = trimmed(text(trimmed(p.name), limit: displayNameLength))
        guard !name.isEmpty,
              p.latitude.isFinite, (-90.0...90.0).contains(p.latitude),
              p.longitude.isFinite, (-180.0...180.0).contains(p.longitude) else { return nil }
        return Place(name: name, address: address(p.address),
                     latitude: coordinate(p.latitude), longitude: coordinate(p.longitude),
                     appleMapsID: mapsID(p.appleMapsID), timeZoneID: timeZoneID(p.timeZoneID))
    }

    /// The address on one line (see `place`), or nil when nothing is left.
    static func address(_ value: String?) -> String? {
        guard let value else { return nil }
        let lines = value.components(separatedBy: CharacterSet(charactersIn: "\n\r")).map(trimmed).filter { !$0.isEmpty }
        let joined = trimmed(text(lines.joined(separator: ", "), limit: addressLength))
        return joined.isEmpty ? nil : joined
    }

    /// An Apple Maps place ID: 1-`mapsIDLength` scalars, each U+0021...U+007E; else nil.
    static func mapsID(_ value: String?) -> String? {
        guard let value, !value.isEmpty else { return nil }
        var count = 0
        for scalar in value.unicodeScalars {
            count += 1
            guard count <= mapsIDLength, (0x21...0x7E).contains(scalar.value) else { return nil }
        }
        return value
    }

    /// An IANA zone name the server's pattern accepts
    /// (`^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}$`, at most `timeZoneIDLength`),
    /// checked by character as Android does; else nil.
    static func timeZoneID(_ value: String?) -> String? {
        guard let value, !value.isEmpty, value.unicodeScalars.count <= timeZoneIDLength else { return nil }
        let parts = value.unicodeScalars.split(separator: "/", omittingEmptySubsequences: false)
        guard (1...3).contains(parts.count) else { return nil }
        for (index, part) in parts.enumerated() {
            guard let first = part.first else { return nil }
            if index == 0, !isASCIILetter(first) { return nil }
            guard part.allSatisfy({ isASCIILetter($0) || ("0"..."9").contains($0) || "_+-".unicodeScalars.contains($0) }) else {
                return nil
            }
        }
        return value
    }

    /// The end when it counts: both set, the end not before the start, and at most
    /// 366 days after it, compared in whole seconds as they're stored. Otherwise nil.
    /// A kept end is returned unchanged.
    static func eventEnd(_ end: Date?, start: Date?) -> Date? {
        guard let end, let start,
              eventEndSeconds(epochSeconds(end), start: epochSeconds(start)) != nil else { return nil }
        return end
    }

    /// `eventEnd` in stored whole seconds.
    static func eventEndSeconds(_ end: Int?, start: Int?) -> Int? {
        guard let end, let start, end >= start, end - start <= maxEventSpanSeconds else { return nil }
        return end
    }

    /// Trimmed of whitespace and newlines (Android `SwiftText.trimmed`).
    private static func trimmed(_ value: String) -> String {
        value.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    private static func isASCIILetter(_ scalar: Unicode.Scalar) -> Bool {
        ("A"..."Z").contains(scalar) || ("a"..."z").contains(scalar)
    }
}

extension ListItem {
    /// Brings the synced fields within `ServerBounds`, writing only what changes.
    func fitServerBounds() {
        let name = ServerBounds.text(self.name, limit: ServerBounds.nameLength)
        if name != self.name { self.name = name }
        let notes = notes.map { ServerBounds.text($0, limit: ServerBounds.notesLength) }
        if notes != self.notes { self.notes = notes }
        let quantity = ServerBounds.quantity(self.quantity)
        if quantity != self.quantity { self.quantity = quantity }
        let price = ServerBounds.amount(estimatedPrice)
        if price != estimatedPrice { estimatedPrice = price }
        let assignee = assignedTo.map { ServerBounds.text($0, limit: ServerBounds.displayNameLength) }
        if assignee != assignedTo { assignedTo = assignee }
        let link = ServerBounds.link(self.link)
        if link != self.link { self.link = link }
        let crossedOutBy = crossedOutBy.map { ServerBounds.text($0, limit: ServerBounds.displayNameLength) }
        if crossedOutBy != self.crossedOutBy { self.crossedOutBy = crossedOutBy }
    }
}

extension ClearList {
    /// Brings the synced list fields within `ServerBounds` (items separately).
    func fitServerBounds() {
        let name = ServerBounds.text(self.name, limit: ServerBounds.nameLength)
        if name != self.name { self.name = name }
        let budget = ServerBounds.amount(self.budget)
        if budget != self.budget { self.budget = budget }
        // The place and the text naming it are fitted as a pair: a text that named
        // the raw place names the bounded one, so fitting never makes it stale.
        let raw = self.place
        let place = ServerBounds.place(raw)
        let named = raw.map { ClearList.sameText(eventPlace, $0.name) } ?? false
        let text = named && place != nil ? place?.name : eventPlace.map { ServerBounds.text($0, limit: ServerBounds.displayNameLength) }
        if !ClearList.sameText(text, eventPlace) { eventPlace = text }
        if place != raw { self.place = place }
        let end = ServerBounds.eventEnd(eventEndDate, start: eventDate)
        if end != eventEndDate { eventEndDate = end }
    }
}

struct SyncedItemFields: Equatable, Codable {
    var name: String
    var emoji: String
    var quantity: Double
    var unit: String
    var category: String
    var isChecked: Bool
    var sortOrder: Int
    var notes: String?
    var price: Double?
    var recipeSource: String?
    var checkedBy: String?
    /// Whole seconds: the server returns microseconds, so a round trip must
    /// not look like an edit.
    var checkedAt: Int?
    /// Who's getting it: a member's account (lowercased) and/or a name.
    var assigneeID: String?
    var assigneeName: String?
    /// Whole seconds, like `checkedAt`.
    var dueAt: Int?
    /// The item's https link (`list_items.link`), within `ServerBounds.link`.
    /// Journals written before links decode it as nil.
    var link: String?
    /// Crossed out (`list_items.crossed_out_at`, 20261107130000): whole seconds,
    /// like `checkedAt`. With `crossedOutBy`, one merge group, separate from the
    /// check group. The raw values travel even while the item is checked (a tick
    /// wins on display; the server's trigger clears the pair). Journals written
    /// before cross-outs decode both as nil.
    var crossedOutAt: Int?
    /// Who crossed it out: a display name, like `checkedBy`, within `displayNameLength`.
    var crossedOutBy: String?

    init(_ item: ListItem) {
        name = item.name
        emoji = item.emoji
        quantity = ServerBounds.quantity(item.quantity)
        unit = item.unit
        category = item.category.rawValue
        isChecked = item.isChecked
        sortOrder = item.sortOrder
        notes = item.notes
        price = ServerBounds.amount(item.estimatedPrice)
        recipeSource = item.recipeSource
        checkedBy = item.checkedBy
        checkedAt = item.checkedAt.flatMap(ServerBounds.epochSeconds)
        assigneeID = item.assignedToUserID?.lowercased()
        assigneeName = item.assignedTo.map { ServerBounds.text($0, limit: ServerBounds.displayNameLength) }
        dueAt = item.dueDate.flatMap(ServerBounds.epochSeconds)
        link = ServerBounds.link(item.link)
        crossedOutAt = item.crossedOutAt.flatMap(ServerBounds.epochSeconds)
        crossedOutBy = item.crossedOutBy.map { ServerBounds.text($0, limit: ServerBounds.displayNameLength) }
    }

    /// Remote values, keeping the local emoji/category when the server's are
    /// missing or unknown to this app version. Numbers are clamped: another
    /// client (or the web) can store values this app would never produce.
    init(_ remote: RemoteListItem, fallback item: ListItem) {
        name = remote.name
        emoji = remote.emoji.flatMap { $0.isEmpty ? nil : $0 } ?? item.emoji
        quantity = ServerBounds.quantity(remote.quantity)
        unit = remote.unit
        category = AisleCategory(rawValue: remote.category) != nil ? remote.category : item.category.rawValue
        isChecked = remote.isChecked
        sortOrder = remote.sortOrder
        notes = remote.notes
        price = ServerBounds.amount(remote.price)
        recipeSource = remote.recipeSource
        checkedBy = remote.checkedBy
        checkedAt = SupabaseTimestamp.parse(remote.checkedAt).flatMap(ServerBounds.epochSeconds)
        assigneeID = remote.assigneeID?.lowercased()
        assigneeName = remote.assigneeName
        dueAt = SupabaseTimestamp.parse(remote.dueAt).flatMap(ServerBounds.epochSeconds)
        link = ServerBounds.link(remote.link)
        crossedOutAt = SupabaseTimestamp.parse(remote.crossedOutAt).flatMap(ServerBounds.epochSeconds)
        crossedOutBy = remote.crossedOutBy
    }

    /// Remote state with every field the user changed locally since `base`
    /// kept. Without a base, remote wins outright.
    func merging(localEdits local: SyncedItemFields, since base: SyncedItemFields?) -> SyncedItemFields {
        guard let base else { return self }
        var result = self
        func keep<T: Equatable>(_ field: WritableKeyPath<SyncedItemFields, T>) {
            if local[keyPath: field] != base[keyPath: field] {
                result[keyPath: field] = local[keyPath: field]
            }
        }
        keep(\.name); keep(\.emoji); keep(\.quantity); keep(\.unit)
        keep(\.category); keep(\.sortOrder); keep(\.notes); keep(\.price)
        keep(\.recipeSource); keep(\.dueAt); keep(\.link)
        // Checked state, who and when travel together. The condition mirrors
        // `changes(since:)` so a local re-attribution (checkedBy/checkedAt changed
        // without isChecked flipping) is carried forward, not silently dropped.
        let localCheckEdit = local.isChecked != base.isChecked
            || local.checkedBy != base.checkedBy
            || local.checkedAt != base.checkedAt
        if localCheckEdit {
            result.isChecked = local.isChecked
            result.checkedBy = local.checkedBy
            result.checkedAt = local.checkedAt
        }
        // The assignee's account and name are one choice.
        if local.assigneeID != base.assigneeID || local.assigneeName != base.assigneeName {
            result.assigneeID = local.assigneeID
            result.assigneeName = local.assigneeName
        }
        // Crossed out, who and when: one group, independent of the check group,
        // except when the remote tick wins (the check group is the remote's, and
        // it ticked an item that was open at the base). Then the remote pair is
        // taken too: the server's trigger has cleared it, so a local cross-out
        // sent now would only be dropped, and that write would still restamp the
        // row's `last_modified_by` with this person, whose next "collected" batch
        // would then claim the other person's tick. A local tick still sends its
        // nulls (design §2.4 rule 1).
        let remoteTickWins = !localCheckEdit && result.isChecked && !base.isChecked
        if !remoteTickWins, local.crossedOutAt != base.crossedOutAt || local.crossedOutBy != base.crossedOutBy {
            result.crossedOutAt = local.crossedOutAt
            result.crossedOutBy = local.crossedOutBy
        }
        return result
    }

    /// The optional item columns `fullBodyFields` leaves out until set, each with
    /// the migration that adds it. A full row with a single writer, the owner's
    /// own rows (the first share and the personal backup: API_CONTRACT §5.2, §8),
    /// sends every one of them, null when unset (`soleWriterBodyFields`): those
    /// rows have the same ids, so a value cleared after a backup must be cleared
    /// on the server before the list is shared, or the next pull brings it back.
    /// A server without a column answers PGRST204 to every such row, so a column
    /// joins this list only once its migration is live or ROLLOUT requires it
    /// before the apps ship.
    static let optionalColumns = ["assignee_id", "assignee_name",       // 20261017120000 (live)
                                  "due_at",                            // 20261019120000 (live)
                                  "link",                              // 20261107120000
                                  "crossed_out_at", "crossed_out_by"]  // 20261107130000

    /// Every replicated column → value, with explicit NULLs, for full-row upserts.
    /// The assignee columns only when set: a server without them (before
    /// 20261017120000) still accepts every unassigned item. Likewise `due_at`,
    /// `link` (20261107120000) and the cross-out pair (20261107130000), which
    /// goes as a pair with an explicit null for a missing half. Only once set,
    /// too, because a shared list's full row (an insert, or the fallback when a
    /// PATCH matched no live row) can land on a row other members write: a
    /// merge-duplicates upsert with nulls would erase what they set.
    var fullBodyFields: [String: Any] {
        var fields = baseBodyFields
        if assigneeID != nil || assigneeName != nil {
            fields["assignee_id"] = assigneeID.map { $0 as Any } ?? NSNull()
            fields["assignee_name"] = assigneeName.map { $0 as Any } ?? NSNull()
        }
        if let dueAt { fields["due_at"] = SupabaseTimestamp.string(from: ServerBounds.date(epochSeconds: dueAt)) }
        if let link { fields["link"] = link }
        if crossedOutAt != nil || crossedOutBy != nil {
            fields["crossed_out_at"] = crossedOutAtValue
            fields["crossed_out_by"] = crossedOutBy.map { $0 as Any } ?? NSNull()
        }
        return fields
    }

    /// `fullBodyFields` plus each of `optionalColumns` it left out, as an explicit
    /// null: for a row only its owner writes (`SupabaseRows.item(soleWriter:)`).
    /// Every such row has the same keys, so a bulk upsert is one column group.
    var soleWriterBodyFields: [String: Any] {
        var fields = fullBodyFields
        for column in Self.optionalColumns where fields[column] == nil { fields[column] = NSNull() }
        return fields
    }

    /// `crossed_out_at` on the wire: a whole-second UTC `Z` string, or NSNull.
    private var crossedOutAtValue: Any {
        crossedOutAt.map { SupabaseTimestamp.string(from: ServerBounds.date(epochSeconds: $0)) as Any } ?? NSNull()
    }

    private var baseBodyFields: [String: Any] {
        ["name": name, "emoji": emoji, "quantity": quantity, "unit": unit,
         "category": category, "is_checked": isChecked, "sort_order": sortOrder,
         "notes": notes.map { $0 as Any } ?? NSNull(),
         "price": price.map { $0 as Any } ?? NSNull(),
         "recipe_source": recipeSource.map { $0 as Any } ?? NSNull(),
         "checked_by": checkedBy.map { $0 as Any } ?? NSNull(),
         "checked_at": checkedAt.map { SupabaseTimestamp.string(from: ServerBounds.date(epochSeconds: $0)) as Any } ?? NSNull()]
    }

    func changes(since base: SyncedItemFields) -> [String: Any] {
        var patch: [String: Any] = [:]
        func add<T: Equatable>(_ column: String, _ field: KeyPath<SyncedItemFields, T>, _ value: (T) -> Any) {
            if self[keyPath: field] != base[keyPath: field] { patch[column] = value(self[keyPath: field]) }
        }
        add("name", \.name) { $0 }
        add("emoji", \.emoji) { $0 }
        add("quantity", \.quantity) { $0 }
        add("unit", \.unit) { $0 }
        add("category", \.category) { $0 }
        add("sort_order", \.sortOrder) { $0 }
        add("notes", \.notes) { $0.map { $0 as Any } ?? NSNull() }
        add("price", \.price) { $0.map { $0 as Any } ?? NSNull() }
        add("recipe_source", \.recipeSource) { $0.map { $0 as Any } ?? NSNull() }
        if isChecked != base.isChecked || checkedBy != base.checkedBy || checkedAt != base.checkedAt {
            patch["is_checked"] = isChecked
            patch["checked_by"] = checkedBy ?? NSNull()
            patch["checked_at"] = checkedAt.map {
                SupabaseTimestamp.string(from: ServerBounds.date(epochSeconds: $0))
            } ?? NSNull()
        }
        if assigneeID != base.assigneeID || assigneeName != base.assigneeName {
            patch["assignee_id"] = assigneeID ?? NSNull()
            patch["assignee_name"] = assigneeName ?? NSNull()
        }
        add("due_at", \.dueAt) { $0.map { SupabaseTimestamp.string(from: ServerBounds.date(epochSeconds: $0)) as Any } ?? NSNull() }
        add("link", \.link) { $0.map { $0 as Any } ?? NSNull() }
        // The cross-out pair always travels together; restoring sends both as null.
        if crossedOutAt != base.crossedOutAt || crossedOutBy != base.crossedOutBy {
            patch["crossed_out_at"] = crossedOutAtValue
            patch["crossed_out_by"] = crossedOutBy ?? NSNull()
        }
        return patch
    }

    func apply(to item: ListItem) {
        if item.name != name { item.name = name }
        if item.emoji != emoji { item.emoji = emoji }
        if item.quantity != quantity { item.quantity = quantity }
        if item.unit != unit { item.unit = unit }
        if let aisle = AisleCategory(rawValue: category), item.category != aisle { item.category = aisle }
        if item.isChecked != isChecked { item.isChecked = isChecked }
        if item.sortOrder != sortOrder { item.sortOrder = sortOrder }
        if item.notes != notes { item.notes = notes }
        if item.estimatedPrice != price { item.estimatedPrice = price }
        if item.recipeSource != recipeSource { item.recipeSource = recipeSource }
        if item.checkedBy != checkedBy { item.checkedBy = checkedBy }
        let localSeconds = item.checkedAt.flatMap(ServerBounds.epochSeconds)
        if localSeconds != checkedAt || (item.checkedAt != nil && localSeconds == nil) {
            item.checkedAt = checkedAt.map(ServerBounds.date(epochSeconds:))
        }
        if item.assignedToUserID?.lowercased() != assigneeID { item.assignedToUserID = assigneeID }
        if item.assignedTo != assigneeName { item.assignedTo = assigneeName }
        if item.dueDate.flatMap(ServerBounds.epochSeconds) != dueAt { item.dueDate = dueAt.map(ServerBounds.date(epochSeconds:)) }
        if item.link != link { item.link = link }
        // Whole seconds, keeping the local sub-second instant (as `checkedAt`).
        let crossedOutSeconds = item.crossedOutAt.flatMap(ServerBounds.epochSeconds)
        if crossedOutSeconds != crossedOutAt || (item.crossedOutAt != nil && crossedOutSeconds == nil) {
            item.crossedOutAt = crossedOutAt.map(ServerBounds.date(epochSeconds:))
        }
        if item.crossedOutBy != crossedOutBy { item.crossedOutBy = crossedOutBy }
    }
}

/// Who added a shared item and when, as every member reads it ("Added 2 min
/// ago by Sam"). Neither field is replicated by `SyncedItemFields`: each is
/// written once, on insert, and the server freezes `added_by` afterwards.
enum ItemAttribution {
    /// The row for an item the server hasn't seen yet. Every shared-list
    /// insert, including the existing items of a list being shared, is built
    /// here, so this is where the item is attributed to the person adding it:
    /// once, and only to a real display name, never a placeholder. `soleWriter`
    /// is for the first share, whose rows are still the owner's alone
    /// (`SupabaseRows.item(soleWriter:)`).
    static func firstPushRow(_ item: ListItem, listID: UUID, userID: String?, adderName: String?,
                             soleWriter: Bool = false) -> [String: Any] {
        if item.addedBy == nil, let name = displayName(adderName) { item.addedBy = name }
        return SupabaseRows.item(item, listID: listID, userID: userID, soleWriter: soleWriter)
    }

    /// A remote row applied locally: its name fills a missing local one, and
    /// a copy inserted just now takes the server's creation time.
    static func receive(_ remote: RemoteListItem, into item: ListItem, isNew: Bool, insertedAt: Date = Date()) {
        if item.addedBy == nil, let name = displayName(remote.addedBy) { item.addedBy = name }
        if isNew, let server = SupabaseTimestamp.parse(remote.createdAt) {
            item.createdAt = createdAt(server: server, insertedAt: insertedAt)
        }
    }

    /// The server's creation time to the second, so every member reads the
    /// same "Added …", with this device's own sub-second instant. Each of a
    /// user's devices inserts its own copy of a remote row and CloudKit mirrors
    /// them all: identical timestamps would tie `SharedCopyDeduplicator`'s
    /// earliest-created rule, and two devices could each delete the other's copy.
    static func createdAt(server: Date, insertedAt: Date) -> Date {
        let second = server.timeIntervalSinceReferenceDate.rounded(.down)
        let local = insertedAt.timeIntervalSinceReferenceDate
        let fraction = local - local.rounded(.down)
        guard second.isFinite, fraction.isFinite else { return server }
        return Date(timeIntervalSinceReferenceDate: second + fraction)
    }

    /// "Crossed out by Sam" for a trimmed, non-empty name (only shared lists
    /// sign a cross-out), else nil: the row keeps its usual second line.
    /// Pass the name only while the item `isCrossedOut`.
    static func crossedOutText(by name: String?) -> String? {
        guard let name = name?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty else { return nil }
        return "Crossed out by \(name)"
    }

    /// "Added 2 min ago", plus "by Sam" on a shared list that knows who added it.
    static func addedText(relative: String, addedBy: String?, isShared: Bool) -> String {
        guard isShared, let name = addedBy?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty else {
            return "Added \(relative)"
        }
        return "Added \(relative) by \(name)"
    }

    private static func displayName(_ raw: String?) -> String? {
        guard let name = raw?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty else { return nil }
        return ServerBounds.text(name, limit: ServerBounds.displayNameLength)
    }
}
