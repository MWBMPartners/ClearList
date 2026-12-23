import Foundation

/// A generation distinguishes signing out and back into the same account.
struct AccountLease: Equatable, Sendable {
    let scope: String
    let generation: UUID
}

enum AccountOperation {
    @TaskLocal static var lease: AccountLease?
}

/// Shared by production networking and deterministic lifecycle tests.
struct AccountGeneration {
    private(set) var lease: AccountLease
    init(scope: String = "guest") { lease = AccountLease(scope: scope, generation: UUID()) }
    mutating func transition(to scope: String) {
        lease = AccountLease(scope: scope, generation: UUID())
    }
    func validate(_ candidate: AccountLease) throws {
        guard candidate == lease else { throw CancellationError() }
    }
}

/// Every request validates both its starting generation and the enclosing
/// operation's lease. Old operations cannot acquire the next account's token.
@MainActor
final class AccountRequestGate {
    private var identity: AccountGeneration
    private let transport: (URLRequest) async throws -> (Data, URLResponse)
    var lease: AccountLease { identity.lease }
    init(scope: String = "guest", transport: @escaping (URLRequest) async throws -> (Data, URLResponse) = {
        try await URLSession.shared.data(for: $0)
    }) {
        identity = AccountGeneration(scope: scope)
        self.transport = transport
    }
    func transition(to scope: String) { identity.transition(to: scope) }
    func validate(_ candidate: AccountLease) throws {
        try identity.validate(candidate)
        if let inherited = AccountOperation.lease { try identity.validate(inherited) }
        try Task.checkCancellation()
    }
    func send(_ request: URLRequest) async throws -> (Data, URLResponse) {
        let captured = lease
        try validate(captured)
        let result = try await transport(request)
        try validate(captured)
        return result
    }
}

import SwiftData

@Model
final class AppliedInboxOperation {
    var operationID: UUID = UUID()
    var accountScope: String = "guest"
    init(operationID: UUID, accountScope: String) {
        self.operationID = operationID
        self.accountScope = accountScope
    }
}

@MainActor
enum AccountDataMigration {
    static let unassignedBackup = "unassigned"

    static func bindNewPersonalList(_ list: ClearList) {
        let manager = SupabaseManager.shared
        list.backupAccountScope = manager.isAuthenticated ? manager.accountScope : unassignedBackup
    }

    static func prepare(in context: ModelContext, manager: SupabaseManager) throws {
        let defaults = UserDefaults.standard
        let ownerKey = "clearlist.legacyPersonalBackupOwner"
        let isFirstMigration = !defaults.bool(forKey: "clearlist.accountOwnershipMigrationComplete")
        let originalOwner = defaults.string(forKey: ownerKey) ?? manager.initialAccountScope
        if defaults.string(forKey: ownerKey) == nil { defaults.set(originalOwner, forKey: ownerKey) }
        let lists = try context.fetch(FetchDescriptor<ClearList>())
        for list in lists {
            if !list.isSharedRemotely, list.backupAccountScope == nil {
                list.backupAccountScope = isFirstMigration && originalOwner != "guest" ? originalOwner : unassignedBackup
            }
            if list.isSharedRemotely, list.sharedAccountScope == nil,
               let owner = manager.legacyOwnerScope {
                list.sharedAccountScope = owner
            }
        }
        try context.save()
        defaults.set(true, forKey: "clearlist.accountOwnershipMigrationComplete")
        // Legacy journals can only be migrated when a durable owner was known.
        if let owner = manager.legacyOwnerScope {
            for suffix in ["deletes", "upserts", "itemJournal", "listMetadata"] {
                let old = "clearlist.coopQueue.\(suffix)"
                let new = "clearlist.coopQueue.\(owner).\(suffix)"
                if defaults.object(forKey: new) == nil, let value = defaults.object(forKey: old) {
                    defaults.set(value, forKey: new)
                }
            }
        }
    }

    /// Account deletion: drop this account's AI scan consent and the approvals Ask ClearList applied. Another account's
    /// records stay.
    static func removeDeletedAccountConsent(scope: String, defaults: UserDefaults = .standard) {
        AIScanNotice.forget(accountID: scope, defaults: defaults)
        AskAppliedLedger(defaults: defaults, scope: scope).forget()
        CaptureLocationStore.forget(scope: scope, defaults: defaults)
        InboxDetailJournal.removeAll(scope: scope, defaults: defaults)
        PantryStore(scope: scope, defaults: defaults).forget()
    }

    static func adoptUnassignedPersonalLists(in context: ModelContext, scope: String) throws {
        guard scope != "guest" else { throw SupabaseError.notAuthenticated }
        for list in try context.fetch(FetchDescriptor<ClearList>()) where
            !list.isSharedRemotely && (list.backupAccountScope == nil || list.backupAccountScope == unassignedBackup) {
            list.backupAccountScope = scope
        }
        try context.save()
    }

    /// Explicit recovery produces fresh personal IDs; it never replays an
    /// unknown legacy account's edits to a server or changes the original copy. `manager` (nil: the shared one) and
    /// `defaults`: the app's; tests pass their own.
    static func recoverLegacyCopies(in context: ModelContext, manager: SupabaseManager? = nil,
                                    defaults: UserDefaults = .standard) throws {
        guard (manager ?? .shared).isAuthenticated else { throw SupabaseError.notAuthenticated }
        let journal = defaults.data(forKey: "clearlist.coopQueue.itemJournal")
            .flatMap { try? JSONDecoder().decode(OfflineItemJournal.self, from: $0) }
        let metadata = defaults.data(forKey: "clearlist.coopQueue.listMetadata")
            .flatMap { try? JSONDecoder().decode(ListMetadataJournal.self, from: $0) }
        for original in try context.fetch(FetchDescriptor<ClearList>()) where
            original.isSharedRemotely && original.sharedAccountScope == nil && !original.legacyRecoveryCompleted {
            let copy = ClearList(name: original.name + " (Recovered)", emoji: original.emoji,
                                 listType: original.listType, accentColorHex: original.accentColorHex)
            copy.backupAccountScope = unassignedBackup
            copy.budget = original.budget
            copy.purpose = original.purpose
            metadata?.pending[original.id.uuidString]?.fields.apply(to: copy)
            context.insert(copy)
            var copiedIDs = Set<UUID>()
            for source in original.items where journal?.deletions[source.id.uuidString] == nil {
                let item = ListTemplates.copy(of: source, keepChecked: true)
                journal?.entries[source.id.uuidString]?.fields.apply(to: item)
                item.list = copy
                context.insert(item)
                copiedIDs.insert(source.id)
            }
            for (id, entry) in journal?.entries ?? [:] where entry.listID == original.id {
                guard let itemID = UUID(uuidString: id), !copiedIDs.contains(itemID), journal?.deletions[id] == nil else { continue }
                let item = ListItem(name: entry.fields.name)
                entry.fields.apply(to: item)
                item.list = copy
                context.insert(item)
            }
            original.legacyRecoveryCompleted = true
        }
        do { try context.save() }
        catch { context.undoUnsaved(); throw error }
    }
}

/// Codable solely for secure Keychain storage. No provider code exchange occurs
/// on-device, including retries after the backend has revoked the login session.
struct AccountDeletionAttempt: Codable, Equatable {
    let scope: String
    let bearer: String
    let authorizationCode: String
    let identityToken: String
    let nonce: String

    func request(baseURL: String, anonKey: String) throws -> URLRequest {
        guard let url = URL(string: baseURL + "/functions/v1/delete-account") else { throw SupabaseError.invalidURL }
        var request = URLRequest(url: url, timeoutInterval: 60)
        request.httpMethod = "POST"
        request.setValue("Bearer \(bearer)", forHTTPHeaderField: "Authorization")
        request.setValue(anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.httpBody = try JSONSerialization.data(withJSONObject: [
            "authorizationCode": authorizationCode, "identityToken": identityToken, "nonce": nonce
        ], options: [.sortedKeys])
        return request
    }
}

struct PersistedAuthState: Codable {
    let version: Int
    let session: SupabaseSession?
    let deletionAttempt: AccountDeletionAttempt?
    init(session: SupabaseSession?, deletionAttempt: AccountDeletionAttempt?) {
        version = 2
        self.session = session
        self.deletionAttempt = deletionAttempt
    }
}

/// The production finalizer keeps durable proof until all local cleanup and the
/// atomic signed-out state write succeed. Its final commit cannot throw.
enum AccountDeletionFinalizer {
    static func finish(prepare: () throws -> Void,
                       persistSignedOutState: () throws -> Void,
                       commit: () -> Void) throws {
        try prepare()
        try persistSignedOutState()
        commit()
    }
}

/// Reject duplicate destructive requests before the first suspension (including
/// token refresh), so a second window cannot replace an in-flight proof.
@MainActor
final class AccountDeletionFlight {
    private var inFlight = false
    func run<T>(_ operation: () async throws -> T) async throws -> T {
        guard !inFlight else {
            throw SupabaseError.accountLifecycle("A deletion request is already running. Please wait for it to finish.")
        }
        inFlight = true
        defer { inFlight = false }
        return try await operation()
    }
}
