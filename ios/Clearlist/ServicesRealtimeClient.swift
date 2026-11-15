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
struct RealtimePostgresBinding: Equatable {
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
    let payload: [String: Any]
}

// MARK: - Channel

/// One joined topic. Created via `RealtimeClient.channel(topic:)`.
@MainActor
final class RealtimeChannel {
    let topic: String

    var onPostgresChange: ((RealtimePostgresChange) -> Void)?
    var onPresenceChange: (([RealtimePresenceMember]) -> Void)?
    /// Called each time a join of this channel is acknowledged (a first join, a re-join with new bindings, a
    /// rejoin after a reconnect), after `onReconnected` when that fires.
    var onJoined: (() -> Void)?

    fileprivate var bindings: [RealtimePostgresBinding] = []
    fileprivate var presenceKey: String?
    fileprivate var presencePayload: [String: Any]?
    // The join's state is readable for tests (`Cycle1RealtimeTests`); only the client changes it.
    fileprivate(set) var isJoined = false
    /// Ref of the latest join; frames tagged with an older join are dropped.
    fileprivate(set) var joinRef: String = ""
    /// Pending retry of a rejected or server-closed join.
    fileprivate(set) var rejoinTask: Task<Void, Never>?
    fileprivate(set) var rejoinAttempt = 0
    /// key → metas array, mirroring Phoenix presence state.
    fileprivate(set) var presenceState: [String: [[String: Any]]] = [:]

    init(topic: String) {
        self.topic = topic
    }

    fileprivate var presenceMembers: [RealtimePresenceMember] {
        presenceState.values.compactMap { metas in metas.first.map { RealtimePresenceMember(payload: $0) } }
    }
}

// MARK: - Client

@MainActor
final class RealtimeClient {

    // ── Configuration ──────────────────────────────────────────────────────
    private var socketURL: URL?
    private var tokenProvider: () -> String? = { nil }

    // ── State ──────────────────────────────────────────────────────────────
    /// Called after a successful (re)connect + rejoin, or a retried channel join,
    /// so the owner can delta-pull anything missed while the stream was down.
    var onReconnected: (() -> Void)?

    private var task: URLSessionWebSocketTask?
    private var channels: [String: RealtimeChannel] = [:]
    private var refCounter = 0
    private var heartbeatTask: Task<Void, Never>?
    // The heartbeat and reconnect state is readable for tests (`Cycle1RealtimeTests`).
    /// Ref of the last heartbeat; still unanswered at the next tick means the socket is dead.
    private(set) var pendingHeartbeatRef: String?
    private var receiveTask: Task<Void, Never>?
    private(set) var reconnectTask: Task<Void, Never>?
    private(set) var reconnectAttempt = 0
    private var manuallyClosed = false
    /// Set when the socket drops; the first acknowledged join afterwards fires `onReconnected`.
    private(set) var awaitingRejoin = false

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
        reconnectTask?.cancel(); reconnectTask = nil

        let socket = URLSession.shared.webSocketTask(with: url)
        task = socket
        socket.resume()
        // Frames can be queued now; the backoff resets only once a channel
        // join is acknowledged, so a failing server isn't retried every second.

        startHeartbeat()
        startReceiving()

        // The one join each registered channel gets on this socket.
        for channel in channels.values {
            sendJoin(channel)
        }
    }

    func disconnect() {
        manuallyClosed = true
        awaitingRejoin = false
        reconnectTask?.cancel(); reconnectTask = nil
        closeSocket(code: .goingAway)
    }

    /// Drops the socket and everything tied to it; channels stay registered
    /// so the next `connect()` rejoins them.
    private func closeSocket(code: URLSessionWebSocketTask.CloseCode) {
        heartbeatTask?.cancel(); heartbeatTask = nil
        receiveTask?.cancel();   receiveTask = nil
        pendingHeartbeatRef = nil
        task?.cancel(with: code, reason: nil)
        task = nil
        for channel in channels.values {
            channel.isJoined = false
            channel.rejoinTask?.cancel(); channel.rejoinTask = nil
        }
    }

    // ── Channels ───────────────────────────────────────────────────────────

    /// Returns the existing channel for `topic` or registers a new one.
    func channel(topic: String) -> RealtimeChannel {
        if let existing = channels[topic] { return existing }
        let ch = RealtimeChannel(topic: topic)
        channels[topic] = ch
        return ch
    }

    /// Joins a channel with the given Postgres bindings and (optionally)
    /// presence tracking. Safe to call again — the new join supersedes the old.
    func join(
        _ channel: RealtimeChannel,
        postgresChanges: [RealtimePostgresBinding],
        presenceKey: String? = nil,
        presencePayload: [String: Any]? = nil
    ) {
        channel.bindings = postgresChanges
        channel.presenceKey = presenceKey
        channel.presencePayload = presencePayload
        if task == nil {
            connect()   // joins every registered channel, this one included
        } else {
            sendJoin(channel)
        }
    }

    /// Replaces what this device tracks in a channel's presence (e.g. "shopping now").
    func updatePresence(_ channel: RealtimeChannel, payload: [String: Any]) {
        channel.presencePayload = payload
        if channel.isJoined { sendPresenceTrack(channel) }
    }

    func leave(topic: String) {
        guard let channel = channels.removeValue(forKey: topic) else { return }
        channel.rejoinTask?.cancel(); channel.rejoinTask = nil
        channel.isJoined = false
        // Sent even while the join is unacknowledged, so the server never keeps it.
        send([
            "topic":   topic,
            "event":   "phx_leave",
            "payload": [String: Any](),
            "ref":     nextRef()
        ])
        if channels.isEmpty { disconnect() }
    }

    /// Call after a token refresh: pushes the fresh JWT to joined channels and
    /// rejoins the rest with it (e.g. a join rejected for an expired token).
    func refreshAccessToken() {
        guard task != nil, let token = tokenProvider() else { return }
        for channel in channels.values {
            if channel.isJoined {
                send([
                    "topic":   channel.topic,
                    "event":   "access_token",
                    "payload": ["access_token": token],
                    "ref":     nextRef()
                ])
            } else {
                sendJoin(channel)
            }
        }
    }

    // ── Frame Sending ──────────────────────────────────────────────────────

    /// The join each channel gets on connect, on a re-join and on a retry. Internal for tests, which have no socket:
    /// it gives the channel its join's ref (the frame itself is dropped without a socket).
    func sendJoin(_ channel: RealtimeChannel) {
        channel.rejoinTask?.cancel(); channel.rejoinTask = nil
        channel.isJoined = false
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
        // JSONSerialization raises (uncatchably) on an invalid object, e.g. a
        // non-finite number in a presence payload; such a frame is dropped.
        guard let socket = task, JSONSerialization.isValidJSONObject(frame),
              let data = try? JSONSerialization.data(withJSONObject: frame),
              let text = String(data: data, encoding: .utf8) else { return }
        socket.send(.string(text)) { [weak self] error in
            guard error != nil else { return }
            Task { @MainActor [weak self] in
                // Sends still queued on a replaced socket fail; that says nothing about the current one.
                guard let self, self.task === socket else { return }
                self.handleSocketFailure()
            }
        }
    }

    private func nextRef() -> String {
        refCounter &+= 1
        return String(refCounter)
    }

    // ── Heartbeat ──────────────────────────────────────────────────────────

    private func startHeartbeat() {
        heartbeatTask?.cancel()
        pendingHeartbeatRef = nil
        heartbeatTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .seconds(25))
                guard !Task.isCancelled, let self, self.heartbeatTick() else { return }
            }
        }
    }

    /// One heartbeat (every 25 s): when the last one is still unanswered, the socket is treated as dropped and
    /// the heartbeat stops (false); otherwise the next is sent (true). Internal for tests, which tick it themselves.
    func heartbeatTick() -> Bool {
        guard pendingHeartbeatRef == nil else {
            // Half-open socket: nothing is arriving, so reconnect and catch up.
            handleSocketFailure()
            return false
        }
        let ref = nextRef()
        pendingHeartbeatRef = ref
        send([
            "topic":   "phoenix",
            "event":   "heartbeat",
            "payload": [String: Any](),
            "ref":     ref
        ])
        return true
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
        guard case .string(let text) = message else { return }
        receive(text: text)
    }

    /// One text frame from the server: the socket's arrive here through `handle(message:)`, and tests deliver
    /// theirs directly.
    func receive(text: String) {
        guard let data = text.data(using: .utf8),
              let frame = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let topic = frame["topic"] as? String,
              let event = frame["event"] as? String else { return }

        let payload = frame["payload"] as? [String: Any] ?? [:]
        let ref = frame["ref"] as? String

        if topic == "phoenix" {
            if let ref, ref == pendingHeartbeatRef { pendingHeartbeatRef = nil }
            return
        }
        guard let channel = channels[topic],
              Self.belongsToCurrentJoin(event: event, ref: ref, joinRef: frame["join_ref"] as? String,
                                        currentJoinRef: channel.joinRef) else { return }

        switch event {
        case "phx_reply":
            // Only the reply to the latest join matters; replies to other pushes are ignored.
            guard ref == channel.joinRef, !channel.isJoined else { return }
            guard payload["status"] as? String == "ok" else {
                scheduleRejoin(channel)
                return
            }
            // A rejected or server-closed join left a gap in this channel's stream too.
            let missedChanges = awaitingRejoin || channel.rejoinAttempt > 0
            channel.isJoined = true
            channel.rejoinAttempt = 0
            reconnectAttempt = 0
            sendPresenceTrack(channel)
            if missedChanges {
                awaitingRejoin = false
                onReconnected?()
            }
            channel.onJoined?()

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
            scheduleRejoin(channel)

        default:
            break
        }
    }

    /// Whether a frame belongs to the channel's latest join rather than one it
    /// superseded (whose close must not un-join the live channel). Protocol v1
    /// omits `join_ref`, but lifecycle events carry the join's ref in `ref`.
    nonisolated static func belongsToCurrentJoin(
        event: String, ref: String?, joinRef: String?, currentJoinRef: String
    ) -> Bool {
        if let joinRef { return joinRef == currentJoinRef }
        guard let ref, event == "phx_close" || event == "phx_error" else { return true }
        return ref == currentJoinRef
    }

    /// `{"<key>": {"metas": [{...}]}}` → key → metas
    static func parsePresenceState(_ raw: [String: Any]) -> [String: [[String: Any]]] {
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
        closeSocket(code: .abnormalClosure)
        awaitingRejoin = true
        scheduleReconnect()
    }

    private func scheduleReconnect() {
        guard reconnectTask == nil, !channels.isEmpty else { return }
        let delay = Self.backoffDelay(attempt: reconnectAttempt)
        reconnectAttempt = min(reconnectAttempt + 1, 64)
        reconnectTask = Task { [weak self] in
            try? await Task.sleep(for: .seconds(delay))
            guard !Task.isCancelled, let self else { return }
            self.reconnectTask = nil
            // Every channel may have been left while waiting.
            guard !self.manuallyClosed, !self.channels.isEmpty else { return }
            self.connect()
        }
    }

    /// Retries a rejected or server-closed join with the reconnect backoff.
    private func scheduleRejoin(_ channel: RealtimeChannel) {
        guard channel.rejoinTask == nil else { return }
        let delay = Self.backoffDelay(attempt: channel.rejoinAttempt)
        channel.rejoinAttempt = min(channel.rejoinAttempt + 1, 64)
        channel.rejoinTask = Task { [weak self, weak channel] in
            try? await Task.sleep(for: .seconds(delay))
            guard !Task.isCancelled, let self, let channel else { return }
            channel.rejoinTask = nil
            guard self.task != nil else { return }
            self.sendJoin(channel)
        }
    }

    /// 1, 2, 4, 8, 16, then 30 s for every later attempt.
    nonisolated static func backoffDelay(attempt: Int) -> Double {
        min(30.0, pow(2.0, Double(attempt)))
    }
}
