//
//  CollaborationService.swift
//  Clearlist
//
//  Created by Xavi Manasse on 24/02/2026.
//

import CloudKit
import Combine
import SwiftUI

// MARK: - Collaborator

/// A participant in a shared ClearList.
struct Collaborator: Identifiable {
    let id: String           // CKShare.Participant userRecordID.recordName
    let name: String
    let isCurrentUser: Bool

    var initial: String { String(name.prefix(1)).uppercased() }

    // Deterministic avatar color from ID hash
    static let avatarPalette = ["#2DD4BF", "#007AFF", "#5856D6", "#AF52DE", "#FF6B6B", "#34C759", "#FF9500"]
    var avatarColorHex: String {
        Collaborator.avatarPalette[abs(id.hashValue) % Collaborator.avatarPalette.count]
    }

    /// Deterministic color from a display name — used in activity feed where only the name is known.
    static func avatarColorHex(for name: String) -> String {
        avatarPalette[abs(name.hashValue) % avatarPalette.count]
    }
}

#if canImport(UIKit)
extension Collaborator {
    init?(participant: CKShare.Participant) {
        guard let recordID = participant.userIdentity.userRecordID else { return nil }
        self.id = recordID.recordName
        let components = participant.userIdentity.nameComponents
        self.name = components.map { PersonNameComponentsFormatter().string(from: $0) } ?? "Collaborator"
        self.isCurrentUser = participant.role == .owner
    }
}
#endif

// MARK: - CollaborationService

// PHASE 1: CKShare creation + UICloudSharingController invitation UI.
// Collaborator edits are not yet synced back — see Phase 2 TODO below.
//
// PHASE 2 TODO: CKSubscription + CKFetchRecordZoneChangesOperation for bidirectional item sync.
// Architecture:
//   1. Mirror each ListItem as a child CKRecord ("ListItem" type) of the ClearList CKRecord.
//   2. Register CKDatabaseSubscription on the shared CloudKit database.
//   3. On silent push: CKFetchRecordZoneChangesOperation with stored server change tokens.
//   4. Upsert fetched changes into SwiftData on MainActor.
//   5. Collaborator writes back via CKModifyRecordsOperation on the shared zone.
//   6. Extract to ServicesCloudSyncEngine.swift (dedicated actor with token persistence).

// MARK: - CloudKit Availability Error

enum ClearlistCloudKitError: LocalizedError {
    case simulatorUnsupported
    case notSignedIn

    var errorDescription: String? {
        switch self {
        case .simulatorUnsupported:
            return "CloudKit sharing isn't available in the Simulator. Test on a real device with iCloud signed in."
        case .notSignedIn:
            return "Please sign in to iCloud in Settings to use list sharing."
        }
    }
}

// MARK: -

actor CollaborationService {
    static let shared = CollaborationService()

    // Computed to avoid calling CKContainer.default() at actor init time,
    // which can crash before the CloudKit subsystem is ready.
    private var container: CKContainer { .default() }

    // MARK: Availability Check

    /// Throws before touching any CloudKit API if sharing can't work.
    /// Prevents EXC_BREAKPOINT crashes in the Simulator or when iCloud is unavailable.
    private func checkAvailability() async throws {
        #if targetEnvironment(simulator)
        throw ClearlistCloudKitError.simulatorUnsupported
        #else
        let status = try await container.accountStatus()
        guard status == .available else {
            throw ClearlistCloudKitError.notSignedIn
        }
        #endif
    }

    // MARK: Share

    /// Creates (or fetches existing) CKShare for a list.
    /// Returns (share, shareRecordName) — caller is responsible for persisting the recordName on the model.
    /// Takes primitive values to avoid capturing non-Sendable ClearList across the actor boundary.
    func shareOrFetch(
        listID: UUID,
        currentShareRecordName: String?,
        name: String,
        emoji: String
    ) async throws -> (CKShare, String) {
        try await checkAvailability()
        // Fetch existing share if already shared
        if let existingName = currentShareRecordName {
            let shareID = CKRecord.ID(recordName: existingName)
            if let record = try? await container.privateCloudDatabase.record(for: shareID),
               let share = record as? CKShare {
                return (share, existingName)
            }
        }
        // Create CKRecord mirror of the ClearList
        let rootID = CKRecord.ID(recordName: "clearlist-\(listID.uuidString)")
        let root = CKRecord(recordType: "ClearList", recordID: rootID)
        root["name"] = name as CKRecordValue
        root["emoji"] = emoji as CKRecordValue

        // Attach CKShare (invite-only)
        let share = CKShare(rootRecord: root)
        share[CKShare.SystemFieldKey.title] = "\(emoji) \(name)" as CKRecordValue
        share.publicPermission = .none

        try await saveRecords([root, share])
        return (share, share.recordID.recordName)
    }

    // MARK: Participants

    /// Returns current participants for a shared list. Takes the recordName directly
    /// to avoid capturing non-Sendable ClearList across the actor boundary.
    func participants(shareRecordName: String?) async throws -> [Collaborator] {
        guard let name = shareRecordName else { return [] }
        let shareID = CKRecord.ID(recordName: name)
        guard let record = try? await container.privateCloudDatabase.record(for: shareID),
              let share = record as? CKShare else { return [] }
        #if canImport(UIKit)
        return await MainActor.run {
            share.participants.compactMap { Collaborator(participant: $0) }
        }
        #else
        return []
        #endif
    }

    // MARK: Accept Invitations

    /// Called from ClearlistApp's AppDelegate when the OS delivers a CKShare.Metadata.
    /// Phase 2: after accepting, fetch the shared CKRecord and create a local ClearList in SwiftData.
    #if canImport(UIKit)
    func accept(shareMetadata: CKShare.Metadata) async throws {
        try await container.accept(shareMetadata)
    }
    #endif

    // MARK: Private Helpers

    private func saveRecords(_ records: [CKRecord]) async throws {
        try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<Void, Error>) in
            let op = CKModifyRecordsOperation(recordsToSave: records, recordIDsToDelete: nil)
            op.modifyRecordsResultBlock = { result in continuation.resume(with: result) }
            container.privateCloudDatabase.add(op)
        }
    }
}

// MARK: - CloudSharingController (iOS only)

#if canImport(UIKit)
import UIKit

struct CloudSharingController: UIViewControllerRepresentable {
    let share: CKShare
    let container: CKContainer
    let onDone: () -> Void

    func makeUIViewController(context: Context) -> UICloudSharingController {
        let ctrl = UICloudSharingController(share: share, container: container)
        ctrl.availablePermissions = [.allowReadWrite, .allowPrivate, .allowPublic]
        ctrl.delegate = context.coordinator
        return ctrl
    }

    func updateUIViewController(_ uiViewController: UICloudSharingController, context: Context) {}

    func makeCoordinator() -> Coordinator { Coordinator(onDone: onDone) }

    class Coordinator: NSObject, UICloudSharingControllerDelegate {
        let onDone: () -> Void
        init(onDone: @escaping () -> Void) { self.onDone = onDone }

        func cloudSharingControllerDidSaveShare(_ csc: UICloudSharingController) { onDone() }
        func cloudSharingControllerDidStopSharing(_ csc: UICloudSharingController) { onDone() }
        func cloudSharingController(_ csc: UICloudSharingController,
                                    failedToSaveShareWithError error: Error) { onDone() }
        func itemTitle(for csc: UICloudSharingController) -> String? { nil }
    }
}
#endif
