//
//  ServicesInboxNotify.swift
//  Clearlist
//
//  Smart Inbox notifications on the device (S2-13; CONTRACT 16.6): the digest and urgent-alert preferences
//  (`inbox_get_notify_prefs` / `inbox_set_notify_prefs`), the route a tapped digest or alert opens (the inbox
//  sheet), and the BGAppRefresh task that pulls inbox state in the background so approved items are applied
//  without opening the app.
//
//  The server sends a count and a kind only ("3 items need a look"; `inbox`: digest | urgent), plus an opaque
//  `importID` for one urgent alert. Nothing here reads or logs a document's text.
//  Android: `core/network` and the notification routing (A-05, twin).
//

import Foundation
import Observation
#if canImport(BackgroundTasks) && canImport(UIKit)
import BackgroundTasks
#endif

// MARK: Preferences

/// The notification preferences the server answers.
nonisolated struct InboxNotifyPrefs: Equatable, Sendable {
    var digest = false
    /// "HH:MM", in the account's time zone.
    var digestTime = "08:00"
    var urgentAlerts = true
    var timeZone: String?

    init() {}

    init?(data: Data) {
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return nil }
        digest = object["digest"] as? Bool ?? false
        digestTime = (object["digest_time"] as? String).flatMap { Self.parse($0) != nil ? $0 : nil } ?? "08:00"
        urgentAlerts = object["urgent_alerts"] as? Bool ?? true
        timeZone = object["time_zone"] as? String
    }

    /// Hour and minute of "HH:MM", or nil.
    static func parse(_ text: String) -> (hour: Int, minute: Int)? {
        let parts = text.split(separator: ":", omittingEmptySubsequences: false)
        guard parts.count == 2, parts[0].count == 2, parts[1].count == 2,
              let hour = Int(parts[0]), let minute = Int(parts[1]), (0..<24).contains(hour), (0..<60).contains(minute) else { return nil }
        return (hour, minute)
    }

    static func text(hour: Int, minute: Int) -> String { String(format: "%02d:%02d", min(max(hour, 0), 23), min(max(minute, 0), 59)) }
}

/// The two preference RPCs. `transport` is the seam: production posts through the user's session.
@MainActor
struct InboxNotifyAPI {
    var transport: InboxTransport

    static var live: InboxNotifyAPI { InboxNotifyAPI(transport: SupabaseInboxTransport(supabase: SupabaseManager.shared)) }

    private func call(_ name: String, _ body: [String: Any]) async throws -> InboxNotifyPrefs {
        let reply: (status: Int, data: Data)
        do { reply = try await transport.rpc(name, body) }
        catch { throw InboxAPIError.from(thrown: error) }
        guard (200..<300).contains(reply.status) else { throw InboxAPIError.from(status: reply.status, data: reply.data) }
        guard let prefs = InboxNotifyPrefs(data: reply.data) else { throw InboxAPIError.malformed }
        return prefs
    }

    func get() async throws -> InboxNotifyPrefs { try await call("inbox_get_notify_prefs", [:]) }

    /// Only the keys named change (`digest`, `urgent_alerts`, `digest_time`).
    func set(_ patch: [String: Any]) async throws -> InboxNotifyPrefs { try await call("inbox_set_notify_prefs", ["p_prefs": patch]) }
}

/// What Settings ▸ Smart Inbox shows and does for the digest and urgent alerts.
@MainActor @Observable
final class InboxNotifyModel {
    private(set) var prefs = InboxNotifyPrefs()
    private(set) var isLoaded = false
    private(set) var isSaving = false
    private(set) var message: String?

    @ObservationIgnored private let api: InboxNotifyAPI

    init(api: InboxNotifyAPI? = nil) { self.api = api ?? .live }

    func load() async {
        do { adopt(try await api.get()) }
        catch { message = "ClearList couldn't read your notification settings." }
    }

    func setDigest(_ on: Bool) async { await run { self.adopt(try await self.api.set(["digest": on])) } }

    func setUrgentAlerts(_ on: Bool) async { await run { self.adopt(try await self.api.set(["urgent_alerts": on])) } }

    func setDigestTime(hour: Int, minute: Int) async {
        await run { self.adopt(try await self.api.set(["digest_time": InboxNotifyPrefs.text(hour: hour, minute: minute)])) }
    }

    private func run(_ work: @escaping () async throws -> Void) async {
        isSaving = true
        message = nil
        defer { isSaving = false }
        do { try await work() }
        catch { message = "ClearList couldn't save that. Check your connection and try again." }
    }

    private func adopt(_ value: InboxNotifyPrefs) {
        prefs = value
        isLoaded = true
        message = nil
    }
}

// MARK: Routing

/// What a tapped Smart Inbox push asks for: the inbox sheet, and for one urgent alert the import it names. Stored in
/// the defaults, as `AlertRoute` does, so the home screen opens the sheet whether the app was running or launching.
nonisolated struct InboxNotifyRoute: Equatable, Sendable {
    static let openKey = "clearlist.openInbox"
    static let importKey = "clearlist.openInboxImportID"

    /// `digest` or `urgent`.
    var kind: String
    var importID: String?

    /// Nil unless the push is a Smart Inbox one (`inbox`: digest | urgent).
    init?(userInfo: [AnyHashable: Any]) {
        guard let kind = userInfo["inbox"] as? String, ["digest", "urgent"].contains(kind) else { return nil }
        self.kind = kind
        importID = (userInfo["importID"] as? String).flatMap(UUID.init(uuidString:))?.uuidString.lowercased()
    }

    func store(in defaults: UserDefaults) {
        if let importID { defaults.set(importID, forKey: Self.importKey) } else { defaults.removeObject(forKey: Self.importKey) }
        defaults.set(true, forKey: Self.openKey)
    }

    /// True once for a pending request; the keys are cleared, so one tap opens the inbox once. The import's id, if any, is returned.
    static func consume(in defaults: UserDefaults = .standard) -> (open: Bool, importID: String?) {
        guard defaults.bool(forKey: openKey) else { return (false, nil) }
        let id = defaults.string(forKey: importKey)
        defaults.removeObject(forKey: openKey)
        defaults.removeObject(forKey: importKey)
        return (true, id)
    }
}

// MARK: Background refresh

/// The BGAppRefresh task that reads the inbox state and applies approved items while the app is closed. Registered once at
/// launch and scheduled when the app goes to the background; it runs only while smart filing is on and an account is active.
@MainActor
enum InboxBackgroundRefresh {
    /// Listed in Info.plist `BGTaskSchedulerPermittedIdentifiers`.
    static let identifier = "com.mwbm.Clearlist.inbox-refresh"
    /// The earliest the system is asked to run it again; it decides the real time.
    static let interval: TimeInterval = 4 * 60 * 60

    /// The pull itself: nothing unless smart filing is on and a signed-in account is active. True when it ran.
    static func pull(enabled: Bool, scope: String?, refresh: () async -> Void) async -> Bool {
        guard enabled, let scope, !scope.isEmpty, scope != "guest" else { return false }
        await refresh()
        return true
    }

    #if canImport(BackgroundTasks) && canImport(UIKit)
    /// Call before the app finishes launching.
    static func register() {
        BGTaskScheduler.shared.register(forTaskWithIdentifier: identifier, using: nil) { task in
            nonisolated(unsafe) let task = task
            Task { @MainActor in handle(task) }
        }
    }

    /// Asks for the next run; a refusal (Background App Refresh off) is fine, the foreground read still happens.
    /// Soon (15 min) when a file the share extension held still waits to be read; otherwise `interval`. Only the app can
    /// schedule it: the extension's own requests would run in the extension and need its own plist identifier, and the
    /// app's handler (Vision, the drain) is not in its process. The app schedules on every background and every run.
    static func schedule(enabled: Bool = InboxSmartFiling.isEnabled) {
        guard enabled else { return }
        let request = BGAppRefreshTaskRequest(identifier: identifier)
        let scope = try? AppGroupService.activeAccountScope()
        let held = scope.flatMap { scope in (try? InboxOutbox.appGroup()?.heldItems(scope: scope))?.isEmpty == false } ?? false
        request.earliestBeginDate = Date(timeIntervalSinceNow: InboxReadPolicy.refreshInterval(hasHeldItems: held))
        try? BGTaskScheduler.shared.submit(request)
    }

    private static func handle(_ task: BGTask) {
        schedule()
        let work = Task { @MainActor in
            let scope = try? AppGroupService.activeAccountScope()
            // Files the share extension held are read now (Vision) and then everything waiting is sent, before the pull.
            // A cancelled task leaves a held file held; nothing unread is uploaded.
            let ran = await pull(enabled: InboxSmartFiling.isEnabled, scope: scope) {
                if let scope { _ = await InboxUploader.app?.drain(scope: scope) }
                await InboxStore.shared.refresh()
            }
            task.setTaskCompleted(success: ran && !Task.isCancelled)
        }
        task.expirationHandler = { work.cancel() }
    }
    #endif
}
