import Foundation

/// Durable local edits and their common ancestor. Keeping both sides allows a
/// restart to merge a collaborator's changes without discarding offline work.
struct OfflineItemJournal: Codable {
    struct Entry: Codable {
        let listID: UUID
        var fields: SyncedItemFields
        var baseline: SyncedItemFields?
        var revision: UUID
    }
    struct Acknowledged: Codable {
        let listID: UUID
        let fields: SyncedItemFields
    }

    private(set) var entries: [String: Entry] = [:]
    private(set) var acknowledged: [String: Acknowledged] = [:]
    private(set) var deletions: [String: UUID] = [:]

    init() {}

    private enum CodingKeys: String, CodingKey { case entries, acknowledged, deletions }

    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        entries = try values.decodeIfPresent([String: Entry].self, forKey: .entries) ?? [:]
        acknowledged = try values.decodeIfPresent([String: Acknowledged].self, forKey: .acknowledged) ?? [:]
        deletions = try values.decodeIfPresent([String: UUID].self, forKey: .deletions) ?? [:]
    }

    @discardableResult
    mutating func record(itemID: UUID, listID: UUID, fields: SyncedItemFields, baseline: SyncedItemFields?) -> UUID {
        let revision = UUID()
        guard deletions[itemID.uuidString] == nil else { return revision }
        entries[itemID.uuidString] = Entry(listID: listID, fields: fields,
                                         baseline: baseline ?? acknowledged[itemID.uuidString]?.fields,
                                         revision: revision)
        return revision
    }

    mutating func merge(remote: SyncedItemFields, itemID: UUID) -> SyncedItemFields? {
        guard var entry = entries[itemID.uuidString] else { return nil }
        // A pending insert has no ancestor yet; its captured local data wins.
        let merged = entry.baseline.map { remote.merging(localEdits: entry.fields, since: $0) } ?? entry.fields
        entry.fields = merged
        entry.baseline = remote
        entry.revision = UUID()
        entries[itemID.uuidString] = entry
        return merged
    }

    mutating func remember(_ fields: SyncedItemFields, itemID: UUID, listID: UUID) {
        guard deletions[itemID.uuidString] == nil else { return }
        acknowledged[itemID.uuidString] = Acknowledged(listID: listID, fields: fields)
    }

    /// Migration comparison point for a previously synced local row. Never
    /// assume a known pending edit is acknowledged. The caller also forces a
    /// full pull; this snapshot identifies only edits made after startup.
    @discardableResult
    mutating func seedMissingBaseline(_ fields: SyncedItemFields, itemID: UUID, listID: UUID,
                                     hasLegacyPendingEdit: Bool) -> Bool {
        let key = itemID.uuidString
        guard acknowledged[key] == nil, entries[key] == nil, deletions[key] == nil,
              !hasLegacyPendingEdit else { return false }
        remember(fields, itemID: itemID, listID: listID)
        return true
    }

    /// Drops a baseline that turned out not to describe a server row (a full
    /// pull didn't return the item), so its next push is a full insert.
    mutating func forgetBaseline(itemID: UUID) {
        acknowledged.removeValue(forKey: itemID.uuidString)
    }

    mutating func acknowledge(itemID: UUID, sent: Entry) {
        guard entries[itemID.uuidString] != nil else { return }
        remember(sent.fields, itemID: itemID, listID: sent.listID)
        if entries[itemID.uuidString]?.revision == sent.revision {
            entries.removeValue(forKey: itemID.uuidString)
        } else {
            // A newer edit (including a reversal) was queued while the request
            // was suspended. Its next PATCH is relative to the request that
            // actually completed, never the ancestor from before that request.
            entries[itemID.uuidString]?.baseline = sent.fields
        }
    }

    mutating func remove(itemID: UUID) {
        entries.removeValue(forKey: itemID.uuidString)
        acknowledged.removeValue(forKey: itemID.uuidString)
    }

    mutating func recordDeletion(itemID: UUID, listID: UUID) {
        remove(itemID: itemID)
        deletions[itemID.uuidString] = listID
    }

    mutating func acknowledgeDeletion(itemID: UUID) {
        deletions.removeValue(forKey: itemID.uuidString)
    }

    mutating func remove(listID: UUID) {
        entries = entries.filter { $0.value.listID != listID }
        acknowledged = acknowledged.filter { $0.value.listID != listID }
        deletions = deletions.filter { $0.value != listID }
    }
}

/// One network request per item at a time. A second caller leaves its durable
/// entry for the active loop, which reads it only after the prior acknowledgment.
@MainActor
final class SerialItemPushCoordinator {
    private var inFlight: Set<UUID> = []
    private(set) var sentFields: [UUID: SyncedItemFields] = [:]
    private var idleWaiters: [UUID: [CheckedContinuation<Void, Never>]] = [:]

    func waitUntilIdle(itemID: UUID) async {
        guard inFlight.contains(itemID) else { return }
        await withCheckedContinuation { idleWaiters[itemID, default: []].append($0) }
    }

    func flush(itemID: UUID, next: () -> OfflineItemJournal.Entry?,
               send: (OfflineItemJournal.Entry) async throws -> Void,
               acknowledge: (OfflineItemJournal.Entry) -> Void) async {
        guard inFlight.insert(itemID).inserted else { return }
        defer {
            inFlight.remove(itemID)
            sentFields.removeValue(forKey: itemID)
            for waiter in idleWaiters.removeValue(forKey: itemID) ?? [] { waiter.resume() }
        }
        while let entry = next() {
            do {
                sentFields[itemID] = entry.fields
                try await send(entry)
                acknowledge(entry)
            } catch { return }
        }
    }
}
