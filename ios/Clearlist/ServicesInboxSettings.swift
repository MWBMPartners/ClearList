//
//  ServicesInboxSettings.swift
//  Clearlist
//
//  The Smart Inbox settings as the device reads and writes them (S1-12; Settings ▸ Smart Inbox binds to this).
//  Four server RPCs (CONTRACT 11, S1-01): `inbox_get_settings`, `inbox_set_settings`, `inbox_grant_consent` and
//  `inbox_revoke_consent`, each answering the whole settings object. The device flag that gates uploads
//  (`InboxSmartFiling`) follows the server's `smart_filing`, so another device's change reaches this one when
//  Settings opens. Also the one call that asks for a retained original's signed link (`inbox-api`, `original`).
//
//  Nothing here logs a body; the signed link is never stored.
//  Android: `core/network` (twin).
//

import Foundation
import Observation

/// Whether Smart Filing is on, for the screens that show the inbox only then. It follows the stored switch whoever writes it,
/// and announces a real change only: an `@AppStorage` would draw those screens again for every write to the shared settings.
@Observable
final class SmartFilingSwitch {
    static let shared = SmartFilingSwitch()
    private(set) var isOn: Bool

    @ObservationIgnored private let defaults: UserDefaults?
    @ObservationIgnored private var observer: (any NSObjectProtocol)?

    init(defaults: UserDefaults? = AppGroup.defaults) {
        self.defaults = defaults
        isOn = InboxSmartFiling.isEnabled(in: defaults)
        observer = NotificationCenter.default.addObserver(forName: UserDefaults.didChangeNotification, object: nil, queue: .main) { [weak self] _ in
            MainActor.assumeIsolated { self?.read() }
        }
    }

    deinit { observer.map(NotificationCenter.default.removeObserver) }

    private func read() {
        let stored = InboxSmartFiling.isEnabled(in: defaults)
        if stored != isOn { isOn = stored }
    }
}

/// The settings object the server answers.
nonisolated struct InboxSettings: Equatable, Sendable {
    var smartFiling = false
    /// `instant` or `overnight`.
    var defaultLane = "instant"
    var autoFile = false
    /// How long originals are kept after an import is filed or dismissed: 0, 30 or 90 (D7). 30 when the server says nothing.
    var retentionDays = 30
    /// Consent to the current policy is in force.
    var consentGiven = false
    var consentCurrentVersion: Int?
    /// The server's feature flags for this account. A missing flag reads as on (an older server has none).
    var ingestAvailable = true
    var autoFileAvailable = true

    /// What the server accepts for `retention_days`.
    static let retentionChoices = [0, 30, 90]

    init() {}

    init?(data: Data) {
        guard let object = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] else { return nil }
        smartFiling = object["smart_filing"] as? Bool ?? false
        defaultLane = (object["default_lane"] as? String).flatMap { ["instant", "overnight"].contains($0) ? $0 : nil } ?? "instant"
        autoFile = object["auto_file"] as? Bool ?? false
        retentionDays = (object["retention_days"] as? Int).flatMap { Self.retentionChoices.contains($0) ? $0 : nil } ?? 30
        let consent = object["consent"] as? [String: Any]
        consentGiven = consent?["given"] as? Bool ?? false
        consentCurrentVersion = consent?["current_version"] as? Int
        let flags = object["flags"] as? [String: Any]
        ingestAvailable = flags?["ingest"] as? Bool ?? true
        autoFileAvailable = flags?["auto_file"] as? Bool ?? true
    }
}

/// The settings RPCs and the original's link. `send` is the seam: production posts through the user's session.
@MainActor
struct InboxSettingsAPI {
    var send: (_ path: String, _ body: [String: Any]) async throws -> (status: Int, data: Data)

    static var live: InboxSettingsAPI {
        InboxSettingsAPI { path, body in
            try await SupabaseManager.shared.billRequest(path: path, method: "POST", body: body, timeout: 30)
        }
    }

    private func settings(_ name: String, _ body: [String: Any]) async throws -> InboxSettings {
        let reply: (status: Int, data: Data)
        do { reply = try await send("/rest/v1/rpc/\(name)", body) }
        catch { throw InboxAPIError.from(thrown: error) }
        guard (200..<300).contains(reply.status) else { throw InboxAPIError.from(status: reply.status, data: reply.data) }
        guard let value = InboxSettings(data: reply.data) else { throw InboxAPIError.malformed }
        return value
    }

    func get() async throws -> InboxSettings { try await settings("inbox_get_settings", [:]) }

    /// Only the keys named change (`smart_filing`, `default_lane`, `auto_file`, `retention_days`).
    func set(_ patch: [String: Any]) async throws -> InboxSettings { try await settings("inbox_set_settings", ["p_settings": patch]) }

    func grantConsent(version: Int) async throws -> InboxSettings { try await settings("inbox_grant_consent", ["p_version": version]) }

    func revokeConsent() async throws -> InboxSettings { try await settings("inbox_revoke_consent", [:]) }

    /// Whether learned rules may file by themselves (API_CONTRACT §15.8); nil from a server that can't stop just those.
    func learnedFiling() async throws -> Bool? { try await learned("inbox_learned_filing", [:]) }

    func setLearnedFiling(_ on: Bool) async throws -> Bool? { try await learned("inbox_set_learned_filing", ["p_on": on]) }

    private func learned(_ name: String, _ body: [String: Any]) async throws -> Bool? {
        let reply: (status: Int, data: Data)
        do { reply = try await send("/rest/v1/rpc/\(name)", body) }
        catch { throw InboxAPIError.from(thrown: error) }
        if reply.status == 404, BillWire.errorCode(reply.data) == "PGRST202" { return nil }
        guard (200..<300).contains(reply.status) else { throw InboxAPIError.from(status: reply.status, data: reply.data) }
        guard let on = ((try? JSONSerialization.jsonObject(with: reply.data)) as? [String: Any])?["learned_filing"] as? Bool
        else { throw InboxAPIError.malformed }
        return on
    }

    /// A signed link to the import's retained original, good for about a minute.
    func originalLink(importID: UUID) async throws -> URL {
        let reply: (status: Int, data: Data)
        do { reply = try await send("/functions/v1/inbox-api", ["op": "original", "import_id": importID.uuidString.lowercased()]) }
        catch { throw InboxAPIError.from(thrown: error) }
        guard (200..<300).contains(reply.status) else { throw InboxAPIError.from(status: reply.status, data: reply.data) }
        guard let object = (try? JSONSerialization.jsonObject(with: reply.data)) as? [String: Any],
              let text = object["url"] as? String, let url = URL(string: text), url.scheme?.lowercased() == "https"
        else { throw InboxAPIError.malformed }
        return url
    }
}

/// What Settings ▸ Smart Inbox shows and does.
@MainActor @Observable
final class InboxSettingsModel {
    private(set) var settings = InboxSettings()
    /// Whether learned rules may file; nil until read, and where the server can't stop just those.
    private(set) var learnedFiling: Bool?
    private(set) var isLoaded = false
    private(set) var isSaving = false
    /// A plain sentence for the last failure, or nil.
    private(set) var message: String?

    @ObservationIgnored private let api: InboxSettingsAPI
    @ObservationIgnored private let setDevice: @MainActor (Bool) -> Void
    @ObservationIgnored private let forgetCalendar: @MainActor () -> Void

    init(api: InboxSettingsAPI? = nil, setDevice: @escaping @MainActor (Bool) -> Void = { InboxSettingsModel.followOnDevice($0) },
         forgetCalendar: @escaping @MainActor () -> Void = { InboxStore.shared.forgetKeptCalendar() }) {
        self.api = api ?? .live
        self.setDevice = setDevice
        self.forgetCalendar = forgetCalendar
    }

    /// This phone's switch follows the server's. When that turns it on (by the toggle here, or because it was turned on
    /// elsewhere), the inbox starts now: the capture key is registered, so what is added next is sent rather than left
    /// waiting until the app is next brought to the front.
    static func followOnDevice(_ on: Bool, defaults: UserDefaults? = AppGroup.defaults,
                               start: @escaping @MainActor () async -> Void = { await InboxStore.shared.foreground() }) {
        let turnedOn = on && !InboxSmartFiling.isEnabled(in: defaults)
        InboxSmartFiling.setEnabled(on, in: defaults)
        Task { @MainActor in
            InboxStore.shared.publishWidgetSnapshot()
            if turnedOn { await start() }
        }
    }

    /// Reads the server's settings; the device flag follows `smart_filing`.
    func load() async {
        do { adopt(try await api.get()) }
        catch { fail("ClearList couldn't read your Smart Inbox settings.") }
    }

    /// `load`, with the learned rules' own switch. Read first, so that a failure never shows the wrong switch.
    func loadWithLearned() async {
        do {
            let learned = try await api.learnedFiling()
            adopt(try await api.get())
            learnedFiling = learned
        } catch { fail("ClearList couldn't read your Smart Inbox settings.") }
    }

    func setLearnedFiling(_ on: Bool) async { await run { self.learnedFiling = try await self.api.setLearnedFiling(on) } }

    /// The first switch-on: records consent to the current policy, then turns smart filing on.
    func agreeAndEnable() async {
        guard let version = settings.consentCurrentVersion else {
            message = "Smart Inbox isn't available on your account yet."
            return
        }
        await run {
            if !self.settings.consentGiven { self.adopt(try await self.api.grantConsent(version: version)) }
            self.adopt(try await self.api.set(["smart_filing": true]))
        }
    }

    func setSmartFiling(_ on: Bool) async { await run { self.adopt(try await self.api.set(["smart_filing": on])) } }

    func setDefaultLane(_ lane: String) async {
        guard ["instant", "overnight"].contains(lane) else { return }
        await run { self.adopt(try await self.api.set(["default_lane": lane])) }
    }

    func setAutoFile(_ on: Bool) async { await run { self.adopt(try await self.api.set(["auto_file": on])) } }

    /// How long originals are kept (0, 30 or 90 days); anything else is ignored.
    func setRetention(_ days: Int) async {
        guard InboxSettings.retentionChoices.contains(days) else { return }
        await run { self.adopt(try await self.api.set(["retention_days": days])) }
    }

    /// Withdraws consent and stops smart filing here, so nothing more is sent.
    func withdrawConsent() async {
        await run {
            self.adopt(try await self.api.revokeConsent())
            self.forgetCalendar()
            if self.settings.smartFiling { self.adopt(try await self.api.set(["smart_filing": false])) }
        }
    }

    private func run(_ work: @escaping () async throws -> Void) async {
        isSaving = true
        message = nil
        defer { isSaving = false }
        do { try await work() }
        catch { fail("ClearList couldn't save that. Check your connection and try again.") }
    }

    private func adopt(_ value: InboxSettings) {
        settings = value
        isLoaded = true
        message = nil
        setDevice(value.smartFiling)
    }

    private func fail(_ text: String) { message = text }
}

extension InboxStore {
    /// The app came to the front: reads the inbox and registers the capture key, but only once smart filing is on, so
    /// someone who never turned it on sees no new network use. (A UI test's seeded inbox is read too.)
    static func foregroundIfEnabled(scope: String?) {
        #if DEBUG
        if UITestInboxSeed.isActive {
            Task { await shared.foreground(scope: nil) }
            return
        }
        #endif
        guard let scope, InboxSmartFiling.isEnabled else { return }
        Task {
            await shared.foreground(scope: scope)
            await ListAboutReader.shared.comeForward()   // nothing unless the person turned it on
            if V2Flags.shell() { ListAboutWatch.shared.start() }   // where the phone's own model can do it
        }
    }
}
