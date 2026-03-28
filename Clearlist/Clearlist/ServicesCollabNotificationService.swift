//
//  ServicesCollabNotificationService.swift
//  Clearlist
//
//  Sends collaboration notifications via the Supabase `collab-notify` edge function.
//  Called after collaboration actions to notify affected users.
//

import Foundation

@MainActor
final class CollabNotificationService {

    static let shared = CollabNotificationService()

    private let supabase = SupabaseManager.shared

    private init() {}

    // MARK: - Notification Events

    /// Notify a user they've been invited to a list.
    func notifyInvitationReceived(
        recipientId: String,
        listId: String,
        listName: String,
        senderName: String
    ) async {
        await send(event: "invitation_received", listId: listId, listName: listName,
                   recipientId: recipientId, senderName: senderName)
    }

    /// Notify the list owner that an invitation was accepted.
    func notifyInvitationAccepted(
        ownerId: String,
        listId: String,
        listName: String,
        acceptedByName: String
    ) async {
        await send(event: "invitation_accepted", listId: listId, listName: listName,
                   recipientId: ownerId, senderName: acceptedByName)
    }

    /// Notify collaborators that an item was added.
    func notifyItemAdded(
        collaboratorIds: [String],
        listId: String,
        listName: String,
        itemName: String,
        senderName: String
    ) async {
        for recipientId in collaboratorIds {
            await send(event: "item_added", listId: listId, listName: listName,
                       recipientId: recipientId, senderName: senderName, itemName: itemName)
        }
    }

    /// Notify collaborators that an item was checked off.
    func notifyItemChecked(
        collaboratorIds: [String],
        listId: String,
        listName: String,
        itemName: String,
        senderName: String
    ) async {
        for recipientId in collaboratorIds {
            await send(event: "item_checked", listId: listId, listName: listName,
                       recipientId: recipientId, senderName: senderName, itemName: itemName)
        }
    }

    /// Notify collaborators that someone started shopping.
    func notifyStartedShopping(
        collaboratorIds: [String],
        listId: String,
        listName: String,
        senderName: String
    ) async {
        for recipientId in collaboratorIds {
            await send(event: "started_shopping", listId: listId, listName: listName,
                       recipientId: recipientId, senderName: senderName)
        }
    }

    // MARK: - Private

    private func send(
        event: String,
        listId: String,
        listName: String?,
        recipientId: String,
        senderName: String?,
        itemName: String? = nil
    ) async {
        // Don't notify yourself
        guard recipientId != supabase.currentUserId else { return }

        guard let token = try? await supabase.validToken(),
              let url = URL(string: "\(SupabaseManager.Config.edgeFunctionURL)/collab-notify")
        else { return }

        var body: [String: String] = [
            "event": event,
            "listId": listId,
            "recipientId": recipientId
        ]
        if let listName { body["listName"] = listName }
        if let senderName { body["senderName"] = senderName }
        if let itemName { body["itemName"] = itemName }

        guard let bodyData = try? JSONSerialization.data(withJSONObject: body) else { return }

        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = bodyData
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        request.setValue(SupabaseManager.Config.anonKey, forHTTPHeaderField: "apikey")
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.timeoutInterval = 10

        // Fire and forget — don't block on notification delivery
        _ = try? await URLSession.shared.data(for: request)
    }
}
