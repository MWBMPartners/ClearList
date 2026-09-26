//
//  ServicesRealtimeClient.swift
//  Clearlist
//
//  Minimal Supabase Realtime client (Phoenix channel protocol) built on
//  URLSessionWebSocketTask — dependency-free, matching the project's
//  convention of talking to Supabase with plain URLSession (see
//  ServicesSupabaseManager.swift).
//
//  Supports exactly what SharedListSyncEngine needs:
//    • postgres_changes subscriptions (INSERT/UPDATE/DELETE, filtered)
//    • presence (track own state, observe joins/leaves)
//    • heartbeat keep-alive + exponential-backoff auto-reconnect
//    • per-channel access_token refresh (RLS-authorized streams)
//
//  PROTOCOL CRIB SHEET (Phoenix / Supabase Realtime v2)
//  ────────────────────────────────────────────────────
//  Socket:  wss://<project>.supabase.co/realtime/v1/websocket?apikey=<anon>&vsn=1.0.0
//  Frame:   {"topic","event","payload","ref","join_ref"?} as JSON text
//  Join:    event "phx_join", payload {config:{broadcast,presence,postgres_changes},access_token}
//  Server → "phx_reply" (join ack), "postgres_changes", "presence_state",
//           "presence_diff", "phx_error", "phx_close", "system"
//  Heartbeat: topic "phoenix", event "heartbeat" every ~25 s.
//

import Foundation

// MARK: - Public Types

/// A row-level change streamed from Postgres.
struct RealtimePostgresChange {
    enum Kind: String {
        case insert = "INSERT"
        case update = "UPDATE"
        case delete = "DELETE"
    }
    let kind: Kind
    let table: String
    /// New row values (INSERT / UPDATE). Empty for DELETE.
    let record: [String: Any]
    /// Old row values (DELETE; PK-only unless REPLICA IDENTITY FULL).
    let oldRecord: [String: Any]
}

/// One subscription spec passed at join time.
struct RealtimePostgresBinding {
    let event: String      // "*", "INSERT", "UPDATE", "DELETE"
    let table: String
    let filter: String?    // e.g. "list_id=eq.<uuid>"

    var payload: [String: Any] {
        var dict: [String: Any] = ["event": event, "schema": "public", "table": table]
        if let filter { dict["filter"] = filter }
        return dict
    }
}

/// A member currently tracked in channel presence.
struct RealtimePresenceMember {
    let key: String
    let payload: [String: Any]
}

// MARK: - Channel

/// One joined topic. Created via `RealtimeClient.channel(topic:)`.
@MainActor
final class RealtimeChannel {
    let topic: String

    var onPostgresChange: ((RealtimePostgresChange) -> Void)?
    var onPresenceChange: (([RealtimePresenceMember]) -> Void)?

    fileprivate var bindings: [RealtimePostgresBinding] = []
    fileprivate var presenceKey: String?
    fileprivate var presencePayload: [String: Any]?
    fileprivate var isJoined = false
    fileprivate var joinRef: String = ""
    /// key → metas array, mirroring Phoenix presence state.
    fileprivate var presenceState: [String: [[String: Any]]] = [:]

    init(topic: String) {
        self.topic = topic
    }

    fileprivate var presenceMembers: [RealtimePresenceMember] {
        presenceState.compactMap { key, metas in
            guard let first = metas.first else { return nil }
            return RealtimePresenceMember(key: key, payload: first)
        }
    }
}

// MARK: - Client

@MainActor
final class RealtimeClient {

    // ── Configuration ──────────────────────────────────────────────────────
    private var socketURL: URL?
    private var tokenProvider: () -> String? = { nil }

    // ── State ──────────────────────────────────────────────────────────────
    private(set) var isConnected = false
    /// Called after a successful (re)connect + rejoin so the owner can
    /// delta-pull anything missed while the socket was down.
    var onReconnected: (() -> Void)?

    private var task: URLSessionWebSocketTask?
    private var channels: [String: RealtimeChannel] = [:]
    private var refCounter = 0
    private var heartbeatTask: Task<Void, Never>?
    private var receiveTask: Task<Void, Never>?
    private var reconnectTask: Task<Void, Never>?
    private var reconnectAttempt = 0
    private var manuallyClosed = false
    /// Set by a reconnect; the first acknowledged join fires `onReconnected`.
    private var awaitingRejoin = false

    /// `projectURL` is the https Supabase URL; `tokenProvider` must return the
    /// CURRENT user JWT (realtime re-checks RLS with it).
    func configure(projectURL: String, apiKey: String, tokenProvider: @escaping () -> String?) {
        self.tokenProvider = tokenProvider
        var comps = URLComponents(string: projectURL)
        comps?.scheme = "wss"
        comps?.path = "/realtime/v1/websocket"
        comps?.queryItems = [
            URLQueryItem(name: "apikey", value: apiKey),
            URLQueryItem(name: "vsn",    value: "1.0.0")
        ]
        socketURL = comps?.url
    }

    // ── Connect / Disconnect ───────────────────────────────────────────────

    func connect() {
        guard task == nil, let url = socketURL else { return }
        manuallyClosed = false

        let socket = URLSession.shared.webSocketTask(with: url)
        task = socket
        socket.resume()
        // Frames can be queued now; the backoff resets only once a channel
        // join is acknowledged, so a failing server isn't retried every second.
        isConnected = true

        startHeartbeat()
        startReceiving()

        // (Re)join every registered channel.
        for channel in channels.values {
            sendJoin(channel)
        }
    }

    func disconnect() {
        manuallyClosed = true
        heartbeatTask?.cancel(); heartbeatTask = nil
        receiveTask?.cancel();   receiveTask = nil
        reconnectTask?.cancel(); reconnectTask = nil
        task?.cancel(with: .goingAway, reason: nil)
        task = nil
        isConnected = false
        for channel in channels.values { channel.isJoined = false }
    }

    /// True when there is a live socket; used by the scene-active probe.
    var hasLiveSocket: Bool { task != nil && isConnected }

    // ── Channels ───────────────────────────────────────────────────────────

    /// Returns the existing channel for `topic` or registers a new one.
    func channel(topic: String) -> RealtimeChannel {
        if let existing = channels[topic] { return existing }
        let ch = RealtimeChannel(topic: topic)
        channels[topic] = ch
        return ch
    }

    /// Joins a channel with the given Postgres bindings and (optionally)
    /// presence tracking. Safe to call again — re-sends the join frame.
    func join(
        _ channel: RealtimeChannel,
        postgresChanges: [RealtimePostgresBinding],
        presenceKey: String? = nil,
        presencePayload: [String: Any]? = nil
    ) {
        channel.bindings = postgresChanges
        channel.presenceKey = presenceKey
        channel.presencePayload = presencePayload
        connect()
        if isConnected { sendJoin(channel) }
    }

    func leave(topic: String) {
        guard let channel = channels.removeValue(forKey: topic) else { return }
        guard channel.isJoined else { return }
        send([
            "topic":   topic,
            "event":   "phx_leave",
            "payload": [String: Any](),
            "ref":     nextRef()
        ])
        channel.isJoined = false
        if channels.isEmpty { disconnect() }
    }

    /// Pushes a fresh JWT to all joined channels (call after token refresh).
    func refreshAccessToken() {
        guard let token = tokenProvider() else { return }
        for channel in channels.values where channel.isJoined {
            send([
                "topic":   channel.topic,
                "event":   "access_token",
                "payload": ["access_token": token],
                "ref":     nextRef()
            ])
        }
    }

    // ── Frame Sending ──────────────────────────────────────────────────────

    private func sendJoin(_ channel: RealtimeChannel) {
        let ref = nextRef()
        channel.joinRef = ref

        var config: [String: Any] = [
            "broadcast": ["self": false, "ack": false],
            "postgres_changes": channel.bindings.map(\.payload)
        ]
        if let key = channel.presenceKey {
            config["presence"] = ["key": key]
        }

        var payload: [String: Any] = ["config": config]
        if let token = tokenProvider() {
            payload["access_token"] = token
        }

        send([
            "topic":    channel.topic,
            "event":    "phx_join",
            "payload":  payload,
            "ref":      ref,
            "join_ref": ref
        ])
    }

    private func sendPresenceTrack(_ channel: RealtimeChannel) {
        guard let payload = channel.presencePayload else { return }
        send([
            "topic": channel.topic,
            "event": "presence",
            "payload": [
                "type":    "presence",
                "event":   "track",
                "payload": payload
            ],
            "ref": nextRef()
        ])
    }

    private func send(_ frame: [String: Any]) {
        guard let task,
              let data = try? JSONSerialization.data(withJSONObject: frame),
              let text = String(data: data, encoding: .utf8) else { return }
        task.send(.string(text)) { [weak self] error in
            guard error != nil else { return }
            Task { @MainActor [weak self] in self?.handleSocketFailure() }
        }
    }

    private func nextRef() -> String {
        refCounter += 1
        return String(refCounter)
    }

    // ── Heartbeat ──────────────────────────────────────────────────────────

    private func startHeartbeat() {
        heartbeatTask?.cancel()
        heartbeatTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(25))
                guard !Task.isCancelled else { return }
                self?.send([
                    "topic":   "phoenix",
                    "event":   "heartbeat",
                    "payload": [String: Any](),
                    "ref":     self?.nextRef() ?? "0"
                ])
            }
        }
    }

    // ── Receiving ──────────────────────────────────────────────────────────

    private func startReceiving() {
        receiveTask?.cancel()
        receiveTask = Task { [weak self] in
            while !Task.isCancelled {
                guard let socket = self?.task else { return }
                do {
                    let message = try await socket.receive()
                    self?.handle(message: message)
                } catch {
                    guard !Task.isCancelled else { return }
                    self?.handleSocketFailure()
                    return
                }
            }
        }
    }

    private func handle(message: URLSessionWebSocketTask.Message) {
        guard case .string(let text) = message,
              let data = text.data(using: .utf8),
              let frame = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let topic = frame["topic"] as? String,
              let event = frame["event"] as? String else { return }

        let payload = frame["payload"] as? [String: Any] ?? [:]

        guard let channel = channels[topic] else { return }   // phoenix heartbeats etc.

        switch event {
        case "phx_reply":
            let status = payload["status"] as? String
            if status == "ok", (frame["ref"] as? String) == channel.joinRef, !channel.isJoined {
                channel.isJoined = true
                reconnectAttempt = 0
                sendPresenceTrack(channel)
                if awaitingRejoin {
                    awaitingRejoin = false
                    onReconnected?()
                }
            }

        case "postgres_changes":
            guard let dataDict = payload["data"] as? [String: Any],
                  let typeRaw  = dataDict["type"] as? String,
                  let kind     = RealtimePostgresChange.Kind(rawValue: typeRaw),
                  let table    = dataDict["table"] as? String else { return }
            let change = RealtimePostgresChange(
                kind:      kind,
                table:     table,
                record:    dataDict["record"]     as? [String: Any] ?? [:],
                oldRecord: dataDict["old_record"] as? [String: Any] ?? [:]
            )
            channel.onPostgresChange?(change)

        case "presence_state":
            channel.presenceState = Self.parsePresenceState(payload)
            channel.onPresenceChange?(channel.presenceMembers)

        case "presence_diff":
            let joins  = Self.parsePresenceState(payload["joins"]  as? [String: Any] ?? [:])
            let leaves = Self.parsePresenceState(payload["leaves"] as? [String: Any] ?? [:])
            for (key, metas) in joins { channel.presenceState[key] = metas }
            for key in leaves.keys { channel.presenceState.removeValue(forKey: key) }
            channel.onPresenceChange?(channel.presenceMembers)

        case "phx_error", "phx_close":
            channel.isJoined = false
            if isConnected { sendJoin(channel) }

        default:
            break
        }
    }

    /// `{"<key>": {"metas": [{...}]}}` → key → metas
    private static func parsePresenceState(_ raw: [String: Any]) -> [String: [[String: Any]]] {
        var out: [String: [[String: Any]]] = [:]
        for (key, value) in raw {
            guard let entry = value as? [String: Any],
                  let metas = entry["metas"] as? [[String: Any]] else { continue }
            out[key] = metas
        }
        return out
    }

    // ── Reconnect ──────────────────────────────────────────────────────────

    private func handleSocketFailure() {
        guard !manuallyClosed else { return }
        heartbeatTask?.cancel(); heartbeatTask = nil
        receiveTask?.cancel();   receiveTask = nil
        task?.cancel(with: .abnormalClosure, reason: nil)
        task = nil
        isConnected = false
        for channel in channels.values { channel.isJoined = false }
        scheduleReconnect()
    }

    private func scheduleReconnect() {
        guard reconnectTask == nil, !channels.isEmpty else { return }
        let delay = min(30.0, pow(2.0, Double(reconnectAttempt)))   // 1,2,4,8,16,30…
        reconnectAttempt += 1
        reconnectTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(delay))
            guard !Task.isCancelled else { return }
            await MainActor.run {
                guard let self else { return }
                self.reconnectTask = nil
                guard !self.manuallyClosed, self.task == nil else { return }
                self.awaitingRejoin = true
                self.connect()
            }
        }
    }
}
