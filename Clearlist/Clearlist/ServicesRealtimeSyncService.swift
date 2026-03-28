//
//  ServicesRealtimeSyncService.swift
//  Clearlist
//
//  Real-time sync for shared lists via Supabase Realtime (WebSocket).
//  Subscribes to changes on list_items and shared_list_activity for
//  lists the current user owns or collaborates on.
//
//  Architecture:
//    - One WebSocket connection per session (shared across all lists)
//    - Subscribes to Postgres changes via Supabase Realtime channels
//    - Publishes updates via Combine so views can react instantly
//

import Foundation
import Combine

// MARK: - Realtime Event Models

struct RealtimeItemChange: Identifiable {
    let id = UUID()
    let listId: String
    let itemId: String
    let action: ChangeAction
    let payload: [String: Any]
    let timestamp: Date

    enum ChangeAction: String {
        case insert = "INSERT"
        case update = "UPDATE"
        case delete = "DELETE"
    }
}

struct RealtimeActivityEvent: Identifiable {
    let id = UUID()
    let listId: String
    let userId: String
    let action: String
    let itemName: String?
    let metadata: [String: Any]?
    let createdAt: Date
}

struct RealtimePresenceEvent: Identifiable {
    let id = UUID()
    let listId: String
    let userId: String
    let displayName: String?
    let status: String
    let isJoining: Bool
}

// MARK: - Realtime Sync Service

@MainActor
final class RealtimeSyncService: ObservableObject {

    static let shared = RealtimeSyncService()

    // Publishers for views to observe
    @Published var lastItemChange: RealtimeItemChange?
    @Published var lastActivityEvent: RealtimeActivityEvent?
    @Published var lastPresenceEvent: RealtimePresenceEvent?
    @Published var isConnected = false

    /// Active list IDs being monitored.
    @Published private(set) var subscribedListIds: Set<String> = []

    private var webSocketTask: URLSessionWebSocketTask?
    private var heartbeatTimer: Timer?
    private var reconnectAttempts = 0
    private let maxReconnectAttempts = 5
    private var channelRef = 0

    /// Maps channel topic → list ID for routing incoming messages.
    private var channelTopics: [String: String] = [:]

    private let supabase = SupabaseManager.shared
    private let decoder = JSONDecoder()

    private init() {}

    // MARK: - Connection Lifecycle

    /// Connect to Supabase Realtime WebSocket.
    func connect() async {
        guard webSocketTask == nil,
              let token = try? await supabase.validToken()
        else { return }

        let wsURL = SupabaseManager.Config.supabaseURL
            .replacingOccurrences(of: "https://", with: "wss://")
            + "/realtime/v1/websocket?apikey=\(SupabaseManager.Config.anonKey)&vsn=1.0.0"

        guard let url = URL(string: wsURL) else { return }

        var request = URLRequest(url: url)
        request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")

        let session = URLSession(configuration: .default)
        webSocketTask = session.webSocketTask(with: request)
        webSocketTask?.resume()

        isConnected = true
        reconnectAttempts = 0
        startHeartbeat()
        receiveMessages()
    }

    /// Disconnect and clean up.
    func disconnect() {
        heartbeatTimer?.invalidate()
        heartbeatTimer = nil
        webSocketTask?.cancel(with: .normalClosure, reason: nil)
        webSocketTask = nil
        isConnected = false
        subscribedListIds.removeAll()
        channelTopics.removeAll()
    }

    // MARK: - Channel Subscription

    /// Subscribe to real-time changes for a specific shared list.
    func subscribeToList(_ listId: String) {
        guard isConnected, !subscribedListIds.contains(listId) else { return }
        subscribedListIds.insert(listId)

        // Subscribe to list_items changes for this list
        let itemTopic = "realtime:public:list_items:list_id=eq.\(listId)"
        channelTopics[itemTopic] = listId
        sendJoin(topic: itemTopic)

        // Subscribe to shared_list_activity for this list
        let activityTopic = "realtime:public:shared_list_activity:list_id=eq.\(listId)"
        channelTopics[activityTopic] = listId
        sendJoin(topic: activityTopic)

        // Subscribe to presence for this list
        let presenceTopic = "realtime:public:shared_list_presence:list_id=eq.\(listId)"
        channelTopics[presenceTopic] = listId
        sendJoin(topic: presenceTopic)
    }

    /// Unsubscribe from a specific list.
    func unsubscribeFromList(_ listId: String) {
        guard subscribedListIds.contains(listId) else { return }
        _ = subscribedListIds.remove(listId)

        let topics = channelTopics.filter { $0.value == listId }.map(\.key)
        for topic in topics {
            sendLeave(topic: topic)
            channelTopics.removeValue(forKey: topic)
        }
    }

    // MARK: - WebSocket Messaging

    private func sendJoin(topic: String) {
        channelRef += 1
        let message: [String: Any] = [
            "topic": topic,
            "event": "phx_join",
            "payload": ["config": ["postgres_changes": [
                ["event": "*", "schema": "public"]
            ]]],
            "ref": "\(channelRef)"
        ]
        sendJSON(message)
    }

    private func sendLeave(topic: String) {
        channelRef += 1
        let message: [String: Any] = [
            "topic": topic,
            "event": "phx_leave",
            "payload": [:] as [String: String],
            "ref": "\(channelRef)"
        ]
        sendJSON(message)
    }

    private func startHeartbeat() {
        heartbeatTimer?.invalidate()
        heartbeatTimer = Timer.scheduledTimer(withTimeInterval: 30, repeats: true) { [weak self] _ in
            Task { @MainActor in
                self?.sendHeartbeat()
            }
        }
    }

    private func sendHeartbeat() {
        channelRef += 1
        let message: [String: Any] = [
            "topic": "phoenix",
            "event": "heartbeat",
            "payload": [:] as [String: String],
            "ref": "\(channelRef)"
        ]
        sendJSON(message)
    }

    private func sendJSON(_ dict: [String: Any]) {
        guard let data = try? JSONSerialization.data(withJSONObject: dict),
              let text = String(data: data, encoding: .utf8)
        else { return }
        webSocketTask?.send(.string(text)) { _ in }
    }

    // MARK: - Receive Loop

    private func receiveMessages() {
        webSocketTask?.receive { [weak self] result in
            Task { @MainActor in
                switch result {
                case .success(let message):
                    switch message {
                    case .string(let text):
                        self?.handleMessage(text)
                    case .data(let data):
                        if let text = String(data: data, encoding: .utf8) {
                            self?.handleMessage(text)
                        }
                    @unknown default:
                        break
                    }
                    // Continue listening
                    self?.receiveMessages()

                case .failure:
                    self?.handleDisconnect()
                }
            }
        }
    }

    private func handleMessage(_ text: String) {
        guard let data = text.data(using: .utf8),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let event = json["event"] as? String,
              let topic = json["topic"] as? String
        else { return }

        // Skip system events
        guard event == "postgres_changes" || event == "INSERT" || event == "UPDATE" || event == "DELETE" else { return }

        guard let payload = json["payload"] as? [String: Any] else { return }

        // Route to appropriate handler based on topic
        if topic.contains("list_items") {
            handleItemChange(payload: payload, topic: topic)
        } else if topic.contains("shared_list_activity") {
            handleActivityChange(payload: payload, topic: topic)
        } else if topic.contains("shared_list_presence") {
            handlePresenceChange(payload: payload, topic: topic)
        }
    }

    private func handleItemChange(payload: [String: Any], topic: String) {
        guard let listId = channelTopics[topic],
              let record = payload["record"] as? [String: Any] ?? (payload["data"] as? [String: Any])?["record"] as? [String: Any],
              let itemId = record["id"] as? String,
              let type = payload["type"] as? String ?? (payload["data"] as? [String: Any])?["type"] as? String
        else { return }

        let change = RealtimeItemChange(
            listId: listId,
            itemId: itemId,
            action: RealtimeItemChange.ChangeAction(rawValue: type) ?? .update,
            payload: record,
            timestamp: .now
        )
        lastItemChange = change
    }

    private func handleActivityChange(payload: [String: Any], topic: String) {
        guard let listId = channelTopics[topic],
              let record = payload["record"] as? [String: Any] ?? (payload["data"] as? [String: Any])?["record"] as? [String: Any],
              let userId = record["user_id"] as? String,
              let action = record["action"] as? String
        else { return }

        let event = RealtimeActivityEvent(
            listId: listId,
            userId: userId,
            action: action,
            itemName: record["item_name"] as? String,
            metadata: record["metadata"] as? [String: Any],
            createdAt: .now
        )
        lastActivityEvent = event
    }

    private func handlePresenceChange(payload: [String: Any], topic: String) {
        guard let listId = channelTopics[topic],
              let record = payload["record"] as? [String: Any] ?? (payload["data"] as? [String: Any])?["record"] as? [String: Any],
              let userId = record["user_id"] as? String,
              let status = record["status"] as? String
        else { return }

        let type = payload["type"] as? String ?? (payload["data"] as? [String: Any])?["type"] as? String ?? "INSERT"

        let event = RealtimePresenceEvent(
            listId: listId,
            userId: userId,
            displayName: record["display_name"] as? String,
            status: status,
            isJoining: type != "DELETE"
        )
        lastPresenceEvent = event
    }

    // MARK: - Reconnection

    private func handleDisconnect() {
        isConnected = false
        heartbeatTimer?.invalidate()
        webSocketTask = nil

        guard reconnectAttempts < maxReconnectAttempts else { return }
        reconnectAttempts += 1

        let delay = pow(2.0, Double(reconnectAttempts))
        let savedListIds = subscribedListIds
        subscribedListIds.removeAll()
        channelTopics.removeAll()

        Task {
            try? await Task.sleep(for: .seconds(delay))
            await connect()
            for listId in savedListIds {
                subscribeToList(listId)
            }
        }
    }
}
