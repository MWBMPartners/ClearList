//
//  WatchStandaloneController.swift
//  ClearlistWatch
//
//  Runs standalone mode (docs/widgets/DESIGN.md §8.6): decides the mode, signs in and out, pulls on launch, on
//  foreground and every 15 minutes through a background refresh, and flushes the same three outbox kinds the paired
//  Watch queues when the network is reachable. The server's reply wins, and the lists are pulled again. It does
//  nothing while `CLEARLIST_WATCH_STANDALONE` is off.
//

import Foundation
import AuthenticationServices
import Combine
import CryptoKit
import Network
import WatchConnectivity
import WatchKit

@MainActor
final class WatchStandaloneController: ObservableObject {
    static let shared = WatchStandaloneController()
    static let refreshTaskID = "clearlist.watch.pull"
    static let refreshInterval: TimeInterval = 15 * 60

    @Published private(set) var mode: WatchMode = .paired
    @Published private(set) var isSignedIn = false
    @Published private(set) var isOnline = true
    @Published var notice: String?
    /// The list a code just opened; Home shows it and clears this.
    @Published var joinedListID: String?

    let client: WatchStandaloneClient
    private let monitor = NWPathMonitor()
    private var isFlushing = false
    private var started = false

    init(client: WatchStandaloneClient? = nil) {
        let client = client ?? WatchStandaloneClient()
        self.client = client
        isSignedIn = client.isSignedIn
    }

    var isStandalone: Bool { mode == .standalone }

    // MARK: Mode

    /// Checked at launch and when the phone's reachability changes. Before the session has activated the answer isn't
    /// known, and the Watch stays as it is.
    func resolveMode(session: WCSession = .default) {
        guard session.activationState == .activated else { return }
        let resolved = WatchMode.resolve(isCompanionAppInstalled: session.isCompanionAppInstalled)
        guard resolved != mode else { return }
        mode = resolved
        if resolved == .standalone { start() }
    }

    func start() {
        guard WatchStandalone.isEnabled, !started else { return }
        started = true
        monitor.pathUpdateHandler = { [weak self] path in
            let online = path.status == .satisfied
            Task { @MainActor in
                guard let self else { return }
                let regained = online && !self.isOnline
                self.isOnline = online
                if regained { await self.syncNow() }
            }
        }
        monitor.start(queue: DispatchQueue(label: "clearlist.watch.path"))
        Task { await syncNow() }
    }

    // MARK: Sign in

    /// The request for the Sign in with Apple button: a raw nonce kept for the exchange, its SHA-256 sent to Apple (§1.1).
    static func makeNonce() -> (raw: String, hashed: String) {
        var bytes = [UInt8](repeating: 0, count: 32)
        _ = SecRandomCopyBytes(kSecRandomDefault, bytes.count, &bytes)
        let raw = bytes.map { String(format: "%02x", $0) }.joined()
        return (raw, SHA256.hash(data: Data(raw.utf8)).map { String(format: "%02x", $0) }.joined())
    }

    func signIn(with result: Result<ASAuthorization, Error>, rawNonce: String) async {
        switch result {
        case .failure(let error):
            if (error as? ASAuthorizationError)?.code != .canceled { notice = "Couldn't sign in. Try again." }
        case .success(let authorization):
            guard let credential = authorization.credential as? ASAuthorizationAppleIDCredential,
                  let token = credential.identityToken.flatMap({ String(data: $0, encoding: .utf8) }) else {
                notice = "Couldn't sign in. Try again."
                return
            }
            do {
                try await client.signIn(identityToken: token, rawNonce: rawNonce)
                isSignedIn = true
                notice = nil
                await syncNow()
            } catch {
                notice = "Couldn't sign in. Try again."
            }
        }
    }

    /// Sign Out, from "Settings" at the foot of Home: the session, and everything the Watch holds of the account.
    func signOut() {
        let scope = client.userID
        client.signOut()
        isSignedIn = false
        if let scope { try? AppGroupService.removeAccountData(scope: scope) }
        WatchConnectivityManager.shared.clearForSignOut()
    }

    // MARK: Pull and flush

    func syncNow() async {
        guard isStandalone, client.isSignedIn, isOnline else { return }
        await flush()
        await pull()
    }

    func pull() async {
        guard isStandalone, client.isSignedIn else { return }
        do {
            let lists = try await client.pull()
            if let scope = client.userID { WatchConnectivityManager.shared.applyStandalone(lists: lists, scope: scope) }
            schedule()
        } catch WatchClientError.notSignedIn {
            isSignedIn = false
        } catch {
            // Offline or a server hiccup: the lists on screen stay, and the next pull tries again.
        }
    }

    /// Sends every queued operation in order. A network failure stops (the rest would fail the same way) and leaves the
    /// queue; a definite answer from the server, whatever it is, clears the operation, and the pull that follows shows the
    /// truth (§8.6 "The server's reply wins").
    func flush() async {
        guard isStandalone, client.isSignedIn, !isFlushing, let scope = client.userID else { return }
        isFlushing = true
        defer { isFlushing = false }
        guard let messages = try? WatchOutbox.messages(scope: scope), !messages.isEmpty else { return }
        let manager = WatchConnectivityManager.shared
        var done = Set<UUID>()
        for message in messages {
            do {
                try await send(message, manager: manager)
                done.insert(message.id)
            } catch let error as WatchHTTPError {
                if error.status == 408 || error.status == 429 || error.status >= 500 { break }
                done.insert(message.id)
                notice = error.message
            } catch WatchClientError.notSignedIn {
                isSignedIn = false
                break
            } catch {
                break
            }
        }
        try? WatchOutbox.clear(done, scope: scope)
        manager.operationsSettled()
    }

    private func send(_ message: WatchOutboxMessage, manager: WatchConnectivityManager) async throws {
        let payload = message.payload
        let listID = payload["listID"] as? String ?? ""
        switch message.kind {
        case .toggle:
            guard let itemID = payload["itemID"] as? String, let checked = payload["isChecked"] as? Bool else { return }
            let name = client.myName(in: listID)
            let reply = try await client.setTick(itemID: itemID, checked: checked, checkedBy: name)
            if reply == .pending { await client.notify(listID: listID, kind: "pending") }
            if reply == .refused { notice = ItemRules.tickRefusal }
        case .add:
            guard let text = payload["text"] as? String else { return }
            let order = manager.lists.first { $0.id == listID }?.items.count ?? 0
            try await client.addItem(listID: listID, name: text, sortOrder: order,
                                     addedBy: client.myName(in: listID))
        case .review:
            guard let ids = payload["itemIDs"] as? [String], let action = payload["action"] as? String else { return }
            try await client.review(listID: listID, itemIDs: ids, action: action)
        }
    }

    // MARK: Join with a Code

    /// §3.44. On success the lists are pulled, and Home opens the list.
    func join(code: String) async -> WatchJoinCode.Outcome {
        let outcome = await client.redeemJoinCode(code)
        if case .joined(let listID) = outcome {
            await pull()
            joinedListID = listID
        }
        return outcome
    }

    // MARK: Background refresh

    /// Asks watchOS for a refresh in 15 minutes.
    func schedule() {
        guard WatchStandalone.isEnabled, isStandalone else { return }
        WKApplication.shared().scheduleBackgroundRefresh(withPreferredDate: .now.addingTimeInterval(Self.refreshInterval), userInfo: nil) { _ in }
    }

    func backgroundPull() async {
        await syncNow()
        schedule()
    }
}
