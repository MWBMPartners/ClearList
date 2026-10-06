import Foundation

struct SyncedListMetadata: Codable, Equatable {
    var name: String
    var emoji: String
    var accentColorHex: String
    var budget: Double?

    init(name: String, emoji: String, accentColorHex: String, budget: Double?) {
        self.name = name; self.emoji = emoji
        self.accentColorHex = accentColorHex; self.budget = ServerBounds.amount(budget)
    }

    init(_ list: ClearList) {
        name = list.name; emoji = list.emoji
        accentColorHex = list.accentColorHex; budget = ServerBounds.amount(list.budget)
    }

    init(_ list: RemoteList) {
        name = list.name; emoji = list.emoji
        accentColorHex = list.accentColorHex; budget = ServerBounds.amount(list.budget)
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
        return result
    }

    func changes(since baseline: Self?) -> [String: Any] {
        var result: [String: Any] = [:]
        if baseline?.name != name { result["name"] = name }
        if baseline?.emoji != emoji { result["emoji"] = emoji }
        if baseline?.accentColorHex != accentColorHex { result["accent_color_hex"] = accentColorHex }
        if baseline == nil || baseline?.budget != budget { result["budget"] = budget.map { $0 as Any } ?? NSNull() }
        return result
    }

    func apply(to list: ClearList) {
        if list.name != name { list.name = name }
        if list.emoji != emoji { list.emoji = emoji }
        if list.accentColorHex != accentColorHex { list.accentColorHex = accentColorHex }
        if list.budget != budget { list.budget = budget }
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
